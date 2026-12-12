package dev.cain.archive

import android.content.Context
import android.database.Cursor
import android.database.sqlite.*
import java.io.*
import java.util.UUID

private fun Cursor.str(i: Int): String? = if (isNull(i)) null else getString(i)

private fun Cursor.number(i: Int): Double? = if (isNull(i)) null else getDouble(i)

private inline fun <T> Cursor.collect(block: (Cursor) -> T): List<T> = use {
    buildList { while (it.moveToNext()) add(block(it)) }
}

class Store(private val context: Context) : SQLiteOpenHelper(context, "archive.db", null, 2) {
    val dir = File(context.filesDir, "sources").apply { mkdirs() }

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        listOf(
                "CREATE TABLE src(s INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, uri TEXT NOT NULL, file TEXT NOT NULL, bytes INTEGER NOT NULL)",
                "CREATE TABLE conv(v INTEGER PRIMARY KEY AUTOINCREMENT,s INTEGER NOT NULL REFERENCES src ON DELETE CASCADE,cid TEXT NOT NULL,title TEXT NOT NULL,created REAL,updated REAL,tip TEXT,n INTEGER NOT NULL,start INTEGER NOT NULL,end INTEGER NOT NULL, UNIQUE(s,cid))",
                "CREATE INDEX version_by_id ON conv(cid,updated,v)",
                "CREATE TABLE node(v INTEGER NOT NULL REFERENCES conv ON DELETE CASCADE,id TEXT NOT NULL,parent TEXT,role TEXT,type TEXT,model TEXT,time REAL,aux INTEGER NOT NULL,start INTEGER NOT NULL,end INTEGER NOT NULL,preview TEXT NOT NULL,chars INTEGER NOT NULL,PRIMARY KEY(v,id))",
                "CREATE INDEX nodes_by_role_model ON node(role,model,v)",
                "CREATE TABLE body(v INTEGER NOT NULL REFERENCES conv ON DELETE CASCADE,id TEXT NOT NULL,p INTEGER NOT NULL,txt TEXT NOT NULL,prior TEXT NOT NULL,PRIMARY KEY(v,id,p))",
                "CREATE VIRTUAL TABLE grams USING fts4(tokens)",
                "CREATE TRIGGER remove_postings AFTER DELETE ON body BEGIN DELETE FROM grams WHERE docid=old.rowid; END",
                "CREATE TABLE reading(cid TEXT PRIMARY KEY,fav INTEGER NOT NULL DEFAULT 0,tip TEXT,anchor TEXT,offset INTEGER DEFAULT 0)",
            )
            .forEach(db::execSQL)
        addArchiveTables(db)
    }

    private fun addArchiveTables(db: SQLiteDatabase) {
        listOf(
                "ALTER TABLE src ADD COLUMN digest TEXT",
                "ALTER TABLE src ADD COLUMN isZip INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE src ADD COLUMN skipped INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE conv ADD COLUMN local TEXT NOT NULL DEFAULT ''",
                "CREATE TABLE member(s INTEGER REFERENCES src(s) ON DELETE CASCADE,local TEXT,path TEXT,hash TEXT,mime TEXT,bytes INTEGER,kind TEXT,matches INTEGER,PRIMARY KEY(s,local))",
                "CREATE TABLE asset_key(s INTEGER REFERENCES src(s) ON DELETE CASCADE,token TEXT,local TEXT,PRIMARY KEY(s,token,local))",
                "CREATE TABLE asset_name(s INTEGER REFERENCES src(s) ON DELETE CASCADE,local TEXT,label TEXT,PRIMARY KEY(s,local))",
                "CREATE TABLE related(s INTEGER REFERENCES src(s) ON DELETE CASCADE,target TEXT,field TEXT,label TEXT,local TEXT,a INTEGER,b INTEGER,kind TEXT)",
                "CREATE INDEX joins_by_id ON related(s,target)",
            )
            .forEach(db::execSQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) addArchiveTables(db)
    }

    private fun <T> transaction(action: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val value = action(db)
            db.setTransactionSuccessful()
            return value
        } finally {
            db.endTransaction()
        }
    }

    private fun SQLiteDatabase.lastId(): Long =
        rawQuery("SELECT last_insert_rowid()", null).use {
            it.moveToFirst()
            it.getLong(0)
        }

    private fun rows(sql: String, vararg args: Any?) =
        readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray())

    private fun deleteOrphanState(db: SQLiteDatabase) =
        db.execSQL(
            "DELETE FROM reading WHERE NOT EXISTS(SELECT 1 FROM conv WHERE conv.cid=reading.cid)"
        )

    @Synchronized
    fun cleanup() {
        val live = rows("SELECT file FROM src").collect { it.getString(0) }.toSet()
        dir.listFiles()?.filter { it.name !in live }?.forEach { it.deleteRecursively() }
    }

    fun file(source: Long): File =
        rows("SELECT file FROM src WHERE s=?", source).use {
            check(it.moveToFirst())
            File(dir, it.getString(0))
        }

    fun sources() =
        rows(
                "SELECT s,name,bytes,(SELECT COUNT(*) FROM conv c WHERE c.s=src.s),(SELECT COALESCE(SUM(n),0) FROM conv c WHERE c.s=src.s),isZip,(SELECT count(*) FROM member m WHERE m.s=src.s AND kind='shard'),(SELECT count(*) FROM member m WHERE m.s=src.s AND kind='media'),skipped FROM src ORDER BY s DESC"
            )
            .collect {
                Source(
                    it.getLong(0),
                    it.getString(1),
                    it.getLong(2),
                    it.getInt(3),
                    it.getInt(4),
                    it.getInt(5) != 0,
                    it.getInt(6),
                    it.getInt(7),
                    it.getInt(8),
                )
            }

    @Synchronized
    fun remove(source: Long?) {
        val files = if (source == null) sources().map { file(it.key) } else listOf(file(source))
        transaction { db ->
            if (source == null) db.delete("src", null, null)
            else db.delete("src", "s=?", arrayOf(source.toString()))
            deleteOrphanState(db)
        }
        files.forEach { it.deleteRecursively() }
    }

    /**
     * Copy first, validate and index in one transaction. Cancellation leaves the prior version
     * intact.
     */
    @Synchronized
    fun import(
        name: String,
        uri: String,
        declared: Long,
        input: InputStream,
        replace: Long?,
        check: () -> Unit = {},
        progress: (Long, Long, Int) -> Unit = { _, _, _ -> },
    ): Boolean =
        ingest(name, uri, declared, input, replace, check) { step ->
            progress(step.done, step.size, step.conversations)
        }

    @Synchronized
    fun ingest(
        name: String,
        uri: String,
        declared: Long,
        input: InputStream,
        replace: Long?,
        check: () -> Unit = {},
        notify: (Step) -> Unit = {},
    ): Boolean {
        val root = File(dir, UUID.randomUUID().toString())
        if (!root.mkdir()) throw IOException()
        var committed = false
        var obsolete = emptyList<File>()
        try {
            val pack =
                PackageReader(root, check, notify).read(input, declared, name) { sha, zip ->
                    val same =
                        rows("SELECT s,uri FROM src WHERE digest=?", sha).collect {
                            it.getLong(0) to it.getString(1)
                        }
                    same.any { (id, path) ->
                        if (replace != null) id == replace else path == uri || zip
                    }
                } ?: return false
            val old =
                rows("SELECT s FROM src WHERE uri=? OR s=?", uri, replace ?: -1).collect {
                    it.getLong(0)
                }
            obsolete = old.map(::file)
            var conversations = 0
            transaction { db ->
                db.execSQL(
                    "INSERT INTO src(name,uri,file,bytes,digest,isZip,skipped) VALUES(?,?,?,?,?,?,?)",
                    arrayOf<Any>(
                        name,
                        uri,
                        root.name,
                        pack.bytes,
                        pack.digest,
                        if (pack.zip) 1 else 0,
                        pack.skipped,
                    ),
                )
                val source = db.lastId()
                fun addMember(m: Member, kind: String) {
                    db.execSQL(
                        "INSERT INTO member VALUES(?,?,?,?,?,?,?,0)",
                        arrayOf<Any>(source, m.local, m.path, m.hash, m.mime, m.bytes, kind),
                    )
                }
                fun relate(m: Member, target: String, field: String, label: String, v: Span) {
                    db.execSQL(
                        "INSERT INTO related VALUES(?,?,?,?,?,?,?,?)",
                        arrayOf<Any>(
                            source,
                            target,
                            field,
                            label,
                            m.local,
                            v.start,
                            v.end,
                            v.kind.toString(),
                        ),
                    )
                }
                fun alias(token: String, local: String) {
                    if (token.isNotBlank())
                        db.execSQL(
                            "INSERT OR IGNORE INTO asset_key VALUES(?,?,?)",
                            arrayOf<Any>(source, token, local),
                        )
                }
                pack.binaries.forEachIndexed { i, m ->
                    notify(
                        Step(
                            Stage.RELATIONS,
                            item = i + 1,
                            items = pack.binaries.size + pack.sidecars.size,
                            member = m.path,
                        )
                    )
                    check()
                    addMember(m, "media")
                    (assetKeys(m.base) + m.base + m.path + m.base.substringBeforeLast('.'))
                        .distinct()
                        .forEach { alias(it, m.local) }
                }
                val groups = mutableListOf<Pair<Member, Span>>()
                pack.sidecars.forEachIndexed { i, m ->
                    check()
                    addMember(m, "meta")
                    notify(
                        Step(
                            Stage.RELATIONS,
                            item = pack.binaries.size + i + 1,
                            items = pack.binaries.size + pack.sidecars.size,
                            member = m.path,
                        )
                    )
                    val file = File(root, m.local)
                    val hits =
                        if (m.mime == "text/html") {
                            val prefix =
                                file.inputStream().use {
                                    val b = ByteArray(262144)
                                    val len = it.read(b)
                                    if (len > 0) String(b, 0, len, Charsets.UTF_8) else ""
                                }
                            val title =
                                Regex("(?is)<title[^>]*>([^<>]{1,256})</title>")
                                    .find(prefix)
                                    ?.groupValues
                                    ?.get(1)
                            if (title != null)
                                relate(m, "@package", "html", title, Span(0, m.bytes, ' '))
                            // Inspect local paths as text. Do not follow links or interpret
                            // scripts.
                            val paths =
                                Regex("""(?i)\b(?:href|src)\s*=\s*["']([^"'?#]{1,512})["']""")
                                    .findAll(prefix)
                                    .map { it.groupValues[1] }
                                    .filter { ':' !in it }
                                    .map { it.substringAfterLast('/') }
                                    .distinct()
                                    .take(512)
                                    .toList()
                            paths.count { locals(source, it).size == 1 } +
                                if (title != null) 1 else 0
                        } else
                            try {
                                JsonFile(file, check).use { j ->
                                    Relations(j)
                                        .scan(
                                            m,
                                            { keys, label ->
                                                val aliases =
                                                    keys.flatMap { assetKeys(it) + it }.distinct()
                                                val exact =
                                                    keys
                                                        .filter { it.contains('/') }
                                                        .flatMap { locals(source, it) }
                                                        .distinct()
                                                val matched =
                                                    exact.ifEmpty {
                                                        aliases
                                                            .flatMap { token ->
                                                                locals(source, token)
                                                            }
                                                            .distinct()
                                                    }
                                                if (matched.size == 1) {
                                                    for (k in aliases) if (k != label)
                                                        alias(k, matched.single())
                                                    if (label != null)
                                                        db.execSQL(
                                                            "INSERT OR IGNORE INTO asset_name VALUES(?,?,?)",
                                                            arrayOf<Any>(
                                                                source,
                                                                matched.single(),
                                                                label.take(1024),
                                                            ),
                                                        )
                                                }
                                            },
                                            { target, field, label, span ->
                                                relate(m, target, field, label, span)
                                            },
                                            { span -> groups += m to span },
                                        )
                                }
                            } catch (e: IOException) {
                                -1
                            }
                    db.execSQL(
                        "UPDATE member SET matches=? WHERE s=? AND local=?",
                        arrayOf<Any>(hits, source, m.local),
                    )
                }
                val total = pack.parts.sumOf { it.bytes }
                var processed = 0L
                db.compileStatement("INSERT INTO body(v,id,p,txt,prior) VALUES(?,?,?,?,?)").use {
                    body ->
                    fun index(m: Member, part: Int, group: Span?) {
                        check()
                        val offset = processed
                        if (group == null) {
                            addMember(m, "shard")
                            val previous = old.singleOrNull()
                            if (previous != null) {
                                val unchanged =
                                    rows(
                                            "SELECT local FROM member WHERE s=? AND path=? AND hash=? AND kind='shard' AND matches=(SELECT COUNT(*) FROM conv x WHERE x.s=member.s AND x.local=member.local)",
                                            previous,
                                            m.path,
                                            m.hash,
                                        )
                                        .collect { it.getString(0) }
                                        .singleOrNull()
                                if (unchanged != null) {
                                    val reuse =
                                        rows(
                                                "SELECT count(*) FROM conv WHERE s=? AND local=?",
                                                previous,
                                                unchanged,
                                            )
                                            .use {
                                                it.moveToFirst()
                                                it.getInt(0)
                                            }
                                    if (
                                        reuse > 0 &&
                                            pack.parts.size ==
                                                rows(
                                                        "SELECT count(*) FROM member WHERE s=? AND kind='shard'",
                                                        previous,
                                                    )
                                                    .use {
                                                        it.moveToFirst()
                                                        it.getInt(0)
                                                    }
                                    ) {
                                        val moved =
                                            db.compileStatement(
                                                    "UPDATE OR IGNORE conv SET s=?,local=? WHERE s=? AND local=?"
                                                )
                                                .use {
                                                    it.bindLong(1, source)
                                                    it.bindString(2, m.local)
                                                    it.bindLong(3, previous)
                                                    it.bindString(4, unchanged)
                                                    it.executeUpdateDelete()
                                                }
                                        if (moved == reuse) {
                                            db.execSQL(
                                                "UPDATE member SET matches=? WHERE s=? AND local=?",
                                                arrayOf<Any>(moved, source, m.local),
                                            )
                                            conversations += moved
                                            processed += m.bytes
                                            notify(
                                                Step(
                                                    Stage.INDEX,
                                                    processed,
                                                    total,
                                                    part,
                                                    pack.parts.size,
                                                    conversations,
                                                    m.path,
                                                )
                                            )
                                            return
                                        }
                                    }
                                }
                            }
                        }
                        JsonFile(File(root, m.local), check).use { json ->
                            val format = ArchiveFormat(json)
                            var examined = 0
                            fun visit(span: Span) {
                                examined++
                                check()
                                val (h, mapping) = format.header(span)
                                val newer =
                                    rows(
                                            "SELECT 1 FROM conv WHERE s=? AND cid=? AND updated IS NOT NULL AND updated>CAST(? AS REAL)",
                                            source,
                                            h.id,
                                            h.updated ?: -1.0,
                                        )
                                        .use { it.moveToFirst() }
                                if (newer) return
                                db.execSQL(
                                    "INSERT OR REPLACE INTO conv(s,cid,title,created,updated,tip,n,start,end,local) VALUES(?,?,?,?,?,?,0,?,?,?)",
                                    arrayOf<Any?>(
                                        source,
                                        h.id,
                                        h.title,
                                        h.created,
                                        h.updated,
                                        h.current,
                                        span.start,
                                        span.end,
                                        m.local,
                                    ),
                                )
                                val v = db.lastId()
                                var totalMessages = 0
                                json.children(mapping) { id, raw ->
                                    check()
                                    val buf = StringBuilder()
                                    var page = 0
                                    var prior = ""
                                    fun flush() {
                                        if (buf.isEmpty()) return
                                        val txt = buf.toString()
                                        body.bindLong(1, v)
                                        body.bindString(2, id)
                                        body.bindLong(3, page++.toLong())
                                        body.bindString(4, txt)
                                        body.bindString(5, prior)
                                        val row = body.executeInsert()
                                        db.execSQL(
                                            "INSERT INTO grams(docid,tokens) VALUES(?,?)",
                                            arrayOf<Any>(row, gramTokens(prior + txt)),
                                        )
                                        prior = (prior + txt).takeLast(256)
                                        buf.setLength(0)
                                    }
                                    val n =
                                        format.entry(id, raw) { partText ->
                                            buf.append(partText)
                                            if (buf.length >= 4096) flush()
                                        }
                                    flush()
                                    db.execSQL(
                                        "INSERT INTO node VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                                        arrayOf<Any?>(
                                            v,
                                            n.id,
                                            n.parent,
                                            n.role,
                                            n.type,
                                            n.model,
                                            n.time,
                                            if (n.auxiliary) 1 else 0,
                                            raw.start,
                                            raw.end,
                                            n.preview,
                                            n.chars,
                                        ),
                                    )
                                    if (n.role != null) totalMessages++
                                    if (totalMessages % 32 == 0 && group == null)
                                        notify(
                                            Step(
                                                Stage.INDEX,
                                                offset + raw.end,
                                                total,
                                                part,
                                                pack.parts.size,
                                                conversations,
                                                m.path,
                                            )
                                        )
                                    true
                                }
                                db.execSQL(
                                    "UPDATE conv SET n=? WHERE v=?",
                                    arrayOf<Any>(totalMessages, v),
                                )
                                conversations++
                                if (group == null)
                                    notify(
                                        Step(
                                            Stage.INDEX,
                                            offset + span.end,
                                            total,
                                            part,
                                            pack.parts.size,
                                            conversations,
                                            m.path,
                                        )
                                    )
                            }
                            if (group == null) {
                                format.conversations(::visit)
                                db.execSQL(
                                    "UPDATE member SET matches=? WHERE s=? AND local=?",
                                    arrayOf<Any>(examined, source, m.local),
                                )
                            } else visit(group)
                        }
                        if (group == null) processed += m.bytes
                    }
                    pack.parts.forEachIndexed { i, m -> index(m, i + 1, null) }
                    for ((m, span) in groups) index(m, 0, span)
                }
                if (pack.zip && conversations == 0) throw PackageError(ImportIssue.NO_DATA)
                old.forEach { db.delete("src", "s=?", arrayOf(it.toString())) }
                deleteOrphanState(db)
                check()
            }
            committed = true
            notify(Step(Stage.FINISHED, pack.bytes, pack.bytes, conversations = conversations))
            return true
        } finally {
            if (!committed) root.deleteRecursively()
            else obsolete.forEach { it.deleteRecursively() }
        }
    }

    fun original(v: Version): File {
        val root = file(v.source)
        return if (v.local.isBlank()) root else File(root, v.local)
    }

    private fun locals(source: Long, key: String) =
        rows("SELECT local FROM asset_key WHERE s=? AND token=? LIMIT 2", source, key).collect {
            it.getString(0)
        }

    fun resource(source: Long, request: AssetRequest): Resource {
        val ids = request.ids.flatMap(::assetKeys).distinct()
        val matches = ids.flatMap { locals(source, it) }.distinct()
        val local =
            when {
                matches.size == 1 -> matches.single()
                ids.isEmpty() && request.name != null -> locals(source, request.name).singleOrNull()
                else -> null
            }
        if (local != null) {
            val member =
                rows(
                        "SELECT path,bytes,mime,(SELECT label FROM asset_name WHERE s=? AND local=?) FROM member WHERE s=? AND local=?",
                        source,
                        local,
                        source,
                        local,
                    )
                    .use { c ->
                        if (!c.moveToFirst()) return@use null
                        val f = File(file(source), local)
                        Resource(
                            f.takeIf { it.isFile },
                            request.name ?: c.str(3) ?: c.getString(0).substringAfterLast('/'),
                            c.getString(2),
                            c.getLong(1),
                            local,
                        )
                    }
            if (member != null) return member
        }
        return Resource(
            null,
            request.name.orEmpty(),
            request.mime.orEmpty(),
            request.size ?: 0,
            ids.firstOrNull().orEmpty(),
        )
    }

    fun extras(source: Long, target: String): List<Related> =
        rows(
                "SELECT m.path,m.local,m.bytes,m.hash,m.mime,r.field,r.label,r.a,r.b,r.kind FROM related r JOIN member m ON m.s=r.s AND m.local=r.local WHERE r.s=? AND r.target=? LIMIT 256",
                source,
                target,
            )
            .collect {
                Related(
                    Member(
                        it.getString(0),
                        it.getString(1),
                        it.getLong(2),
                        it.getString(3),
                        it.getString(4),
                    ),
                    it.getString(5),
                    it.getString(6),
                    Span(it.getLong(7), it.getLong(8), it.getString(9).first()),
                )
            }

    fun mediaPage(source: Long, search: String, offset: Int): List<Resource> {
        val folder = file(source)
        return rows(
                """SELECT m.path,m.local,m.bytes,m.mime,a.label
            FROM member m LEFT JOIN asset_name a ON a.s=m.s AND a.local=m.local
            WHERE m.s=? AND m.kind='media' AND
            (instr(lower(m.path),lower(?))>0 OR instr(lower(a.label),lower(?))>0)
            ORDER BY m.path LIMIT 41 OFFSET ?""",
                source,
                search,
                search,
                offset,
            )
            .collect {
                Resource(
                    File(folder, it.getString(1)),
                    it.str(4) ?: it.getString(0).substringAfterLast('/'),
                    it.getString(3),
                    it.getLong(2),
                    it.getString(1),
                )
            }
    }

    fun packageFiles(source: Long) =
        rows(
                "SELECT path,local,bytes,hash,mime,matches FROM member WHERE s=? AND kind='meta' ORDER BY path",
                source,
            )
            .collect {
                Member(
                    it.getString(0),
                    it.getString(1),
                    it.getLong(2),
                    it.getString(3),
                    it.getString(4),
                ) to it.getInt(5)
            }

    private val projection =
        """c.v,c.s,c.cid,c.title,c.created,c.updated,c.tip,c.n,c.start,c.end,
        COALESCE((SELECT fav FROM reading r WHERE r.cid=c.cid),0),
        (SELECT group_concat(src.name,' · ') FROM src JOIN conv cv ON cv.s=src.s WHERE cv.cid=c.cid),c.local"""

    private fun version(it: Cursor) =
        Version(
            it.getLong(0),
            it.getLong(1),
            it.getString(2),
            it.getString(3),
            it.number(4),
            it.number(5),
            it.str(6),
            it.getInt(7),
            Span(it.getLong(8), it.getLong(9), '{'),
            it.getInt(10) != 0,
            it.getString(11),
            it.getString(12),
        )

    fun versions(cid: String) =
        rows("SELECT $projection FROM conv c WHERE c.cid=? ORDER BY c.updated DESC,c.v DESC", cid)
            .collect(::version)

    fun one(key: Long) =
        rows("SELECT $projection FROM conv c WHERE c.v=?", key).collect(::version).firstOrNull()

    fun search(f: Filter, limit: Int = 100, offset: Int = 0): List<Hit> {
        val args = ArrayList<String>()
        val where = ArrayList<String>()
        fun add(clause: String, arg: Any) {
            where += clause
            args += arg.toString()
        }
        if (f.source != 0L) add("c.s=?", f.source)
        if (f.favorites) where += "EXISTS(SELECT 1 FROM reading r WHERE r.cid=c.cid AND r.fav=1)"
        val date = if (f.created) "c.created" else "c.updated"
        f.since?.let { add("$date>=?", it) }
        f.until?.let { add("$date<?", it) }
        val eligible =
            "SELECT c.* FROM conv c" +
                if (where.isEmpty()) "" else " WHERE " + where.joinToString(" AND ")
        val role = ArrayList<String>()
        val roleArgs = ArrayList<String>()
        if (f.role.isNotEmpty()) {
            role += "n.role=?"
            roleArgs += f.role
        }
        if (f.model.isNotEmpty()) {
            role += "n.model=?"
            roleArgs += f.model
        }
        val roleClause = if (role.isEmpty()) "" else " AND " + role.joinToString(" AND ")
        val q = f.query.trim().take(256)
        val title =
            "SELECT c.cid,c.v,NULL AS id,0 AS p FROM eligible c WHERE 1=1" +
                (if (q.isEmpty()) "" else " AND instr(lower(c.title),lower(?))>0") +
                (if (role.isEmpty()) ""
                else " AND EXISTS(SELECT 1 FROM node n WHERE n.v=c.v $roleClause)")
        if (q.isNotEmpty()) args += q
        args += roleArgs
        val body =
            if (q.isNotEmpty() && !f.titleOnly) {
                args += roleArgs
                val words = gramTokens(q)
                val candidates =
                    if (words.isEmpty()) ""
                    else {
                        args +=
                            words.split(' ').filter { it.isNotEmpty() }.take(6).joinToString(" ")
                        " AND b.rowid IN(SELECT docid FROM grams WHERE grams MATCH ?)"
                    }
                args += q
                """ UNION ALL SELECT c.cid,c.v,n.id,MIN(b.p) FROM eligible c JOIN node n ON n.v=c.v
                JOIN body b ON b.v=n.v AND b.id=n.id WHERE n.role IS NOT NULL $roleClause $candidates
                AND instr(lower(b.prior||b.txt),lower(?))>0 GROUP BY c.v,n.id"""
            } else ""
        // Group by conversation and mapping ID. Return the newest source that actually contained
        // the match.
        // SQLite's single MAX selects the other columns from the same row. v breaks timestamp ties.
        val sql =
            """WITH eligible AS ($eligible), matches AS ($title $body),
            best AS (SELECT m.cid,m.v,m.id,m.p,MAX(printf('%022.5f:%020d',COALESCE(c.updated,0),c.v)) AS preference
                 FROM matches m JOIN eligible c ON c.v=m.v GROUP BY m.cid,m.id)
            SELECT $projection,best.id,COALESCE(b.prior||b.txt,''),best.p
            FROM best JOIN conv c ON c.v=best.v LEFT JOIN body b ON b.v=best.v AND b.id=best.id AND b.p=best.p
            ORDER BY $date DESC,c.cid,best.id IS NOT NULL,b.rowid LIMIT ? OFFSET ?"""
        args += limit.toString()
        args += offset.toString()
        return rows(sql, *args.toTypedArray()).collect {
            val page = it.getInt(15)
            val raw = it.str(14).orEmpty()
            val at = raw.indexOf(q, ignoreCase = true).coerceAtLeast(0)
            Hit(
                version(it),
                it.str(13),
                raw.substring((at - 36).coerceAtLeast(0), minOf(raw.length, at + 112)),
                page,
            )
        }
    }

    /**
     * FTS4 postings prefilter for literal substring search, including CJK. Verify every candidate.
     */
    private fun gramTokens(text: String): String {
        if (text.length < 3) return ""
        val found = java.util.BitSet(4096)
        var a = 0
        var b = 0
        for (i in text.indices) {
            val c = text[i].let { if (it in 'A'..'Z') it.code + 32 else it.code }
            if (i >= 2) found.set(((a * 31 + b) * 31 + c) and 4095)
            a = b
            b = c
        }
        return buildString {
            var bit = found.nextSetBit(0)
            while (bit >= 0) {
                if (isNotEmpty()) append(' ')
                append('g')
                append(bit.toString(36))
                bit = found.nextSetBit(bit + 1)
            }
        }
    }

    fun options(column: String): List<String> {
        require(column == "model" || column == "role")
        return rows("SELECT DISTINCT $column FROM node WHERE $column IS NOT NULL ORDER BY $column")
            .collect { it.getString(0) }
    }

    fun tree(v: Version) =
        Tree(
            rows(
                    "SELECT id,parent,role,type,model,time,aux,start,end,preview,chars FROM node WHERE v=? ORDER BY start",
                    v.key,
                )
                .collect {
                    Entry(
                        it.getString(0),
                        it.str(1),
                        it.str(2),
                        it.str(3),
                        it.str(4),
                        it.number(5),
                        it.getInt(6) != 0,
                        Span(it.getLong(7), it.getLong(8), '{'),
                        it.getString(9),
                        it.getInt(10),
                    )
                },
            v.current,
        )

    fun bodyPage(v: Long, id: String, p: Int) =
        rows("SELECT txt FROM body WHERE v=? AND id=? AND p=?", v, id, p).use {
            if (it.moveToFirst()) it.getString(0) else ""
        }

    fun pages(v: Long, id: String) =
        rows("SELECT count(*) FROM body WHERE v=? AND id=?", v, id).use {
            it.moveToFirst()
            it.getInt(0)
        }

    fun writeBody(v: Long, id: String, writer: Writer) {
        rows("SELECT txt FROM body WHERE v=? AND id=? ORDER BY p", v, id).use {
            while (it.moveToNext()) writer.write(it.getString(0))
        }
    }

    fun reading(cid: String) =
        rows("SELECT tip,anchor,offset FROM reading WHERE cid=?", cid).use {
            if (it.moveToFirst()) Triple(it.str(0), it.str(1), it.getInt(2))
            else Triple(null, null, 0)
        }

    fun position(cid: String, tip: String?, anchor: String?, offset: Int) = transaction { db ->
        if (!exists(cid)) return@transaction
        db.execSQL("INSERT OR IGNORE INTO reading(cid) VALUES(?)", arrayOf(cid))
        db.execSQL(
            "UPDATE reading SET tip=?,anchor=?,offset=? WHERE cid=?",
            arrayOf<Any?>(tip, anchor, offset, cid),
        )
    }

    private fun exists(cid: String) =
        rows("SELECT 1 FROM conv WHERE cid=? LIMIT 1", cid).use { it.moveToFirst() }

    fun favorite(cid: String, on: Boolean) = transaction { db ->
        if (!exists(cid)) return@transaction
        db.execSQL("INSERT OR IGNORE INTO reading(cid) VALUES(?)", arrayOf(cid))
        db.execSQL("UPDATE reading SET fav=? WHERE cid=?", arrayOf<Any>(if (on) 1 else 0, cid))
    }

    fun isInput(uri: String) = rows("SELECT 1 FROM src WHERE uri=?", uri).use { it.moveToFirst() }

    fun export(v: Version, format: String, out: OutputStream) {
        if (format == "json") {
            JsonFile(original(v)).use { j -> j.input(v.raw).use { it.copyTo(out) } }
            return
        }
        val words = Words.saved(context)
        val t = tree(v)
        val active = t.path(t.defaultEnd)
        val seen = active.mapTo(hashSetOf()) { it.id }
        out.bufferedWriter().use { w ->
            val md = format == "md"
            fun heading(s: String, level: Int) {
                w.appendLine(if (md) "#".repeat(level) + " " + s else s)
                w.appendLine()
            }
            fun message(n: Entry) {
                if (n.role == null) return
                heading(words.role(n), 3)
                w.appendLine(words(R.string.ancestry, n.id, n.parent ?: words(R.string.absent)))
                w.appendLine()
                writeBody(v.key, n.id, w)
                w.appendLine()
                w.appendLine()
            }
            heading(v.title, 1)
            heading(words(R.string.current_branch), 2)
            active.forEach(::message)
            val rest = t.nodes.filter { it.id !in seen }
            if (rest.isNotEmpty()) heading(words(R.string.other_branches), 2)
            // DFS starts at each off-path branch root. The ID and parent preserve shared history.
            val todo = ArrayDeque<Entry>()
            rest
                .filter { it.parent in seen || it.parent !in t.byId }
                .asReversed()
                .forEach(todo::addLast)
            fun drain() {
                while (todo.isNotEmpty()) {
                    val n = todo.removeLast()
                    if (seen.add(n.id)) {
                        message(n)
                        t.children[n.id].orEmpty().asReversed().forEach(todo::addLast)
                    }
                }
            }
            drain()
            rest.forEach {
                if (it.id !in seen) {
                    todo.addLast(it)
                    drain()
                }
            }
        }
    }
}
