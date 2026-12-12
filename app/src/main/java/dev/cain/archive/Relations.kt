package dev.cain.archive

import java.io.File
import java.util.Locale

data class Related(val member: Member, val field: String, val label: String, val raw: Span)

data class Resource(
    val file: File?,
    val name: String,
    val mime: String,
    val size: Long,
    val id: String,
)

data class AssetRequest(
    val ids: List<String>,
    val name: String? = null,
    val mime: String? = null,
    val size: Long? = null,
)

data class Citation(val title: String?, val url: String?)

data class MediaPart(val text: String? = null, val request: AssetRequest? = null)

data class MessageInfo(
    val parts: List<MediaPart>,
    val attachments: List<AssetRequest>,
    val refs: Map<String, Citation>,
    val messageId: String?,
    val sources: List<Citation>,
)

internal fun cleanId(value: String): String =
    value
        .trim()
        .substringAfter("://")
        .substringAfterLast('/')
        .substringBefore('?')
        .removeSuffix(".dat")

private val idToken = Regex("""(?:file[-_]|libfile_)[A-Za-z0-9_-]+""")

internal fun assetKeys(raw: String): List<String> {
    val id = cleanId(raw)
    return buildList {
        if (id.isNotBlank()) add(id)
        if (id.startsWith("file-inline-libfile_")) {
            val token = id.removePrefix("file-inline-").substringBefore("_libfilecontent_")
            if (token.length > 8) add(token)
        }
    }
}

fun webUrl(s: String?): String? =
    s?.takeIf { value ->
        value.length <= 8192 &&
            runCatching {
                    val u = java.net.URI(value)
                    u.scheme?.lowercase(Locale.ROOT) in setOf("https", "http") && u.host != null
                }
                .getOrDefault(false)
    }

private fun JsonFile.field(s: Span?, key: String) = fields(s, key)[key]

/** Only identifiers physically present in a record can form a join. Arrays are walked lazily. */
class Relations(private val j: JsonFile) {
    private val ids =
        setOf(
            "id",
            "file_id",
            "asset_id",
            "asset_pointer",
            "library_file_id",
            "file_name",
            "filename",
            "name",
            "path",
            "export_path",
            "file_path",
            "archive_path",
            "original_name",
            "original_filename",
            "download_filename",
            "storage_path",
        )

    fun scan(
        member: Member,
        link: (List<String>, String?) -> Unit,
        related: (String, String, String, Span) -> Unit,
        group: (Span) -> Unit,
    ): Int {
        val origin = member.base.lowercase(Locale.ROOT)
        var matches = 0
        val fileRecords =
            origin in
                setOf(
                    "library_files.json",
                    "conversation_asset_file_names.json",
                    "export_manifest.json",
                )
        fun walk(s: Span, key: String, parentLabel: String?, inheritedId: String?, depth: Int) {
            if (depth > 40) return
            if (!s.container) {
                if (
                    fileRecords &&
                        s.kind == '"' &&
                        s.size < 8192 &&
                        (idToken.matches(key) || key.endsWith(".dat"))
                ) {
                    val v = j.scalar(s) ?: return
                    link(
                        listOf(key, v),
                        v.takeUnless { it.endsWith(".dat") || idToken.matches(it) },
                    )
                    matches++
                }
                return
            }
            val values = linkedMapOf<String, String>()
            var mapping = false
            if (s.kind == '{')
                j.children(s) { k, v ->
                    if (k == "mapping" && v.kind == '{') mapping = true
                    if (
                        !v.container &&
                            v.size < 16384 &&
                            (k in ids ||
                                k in
                                    setOf(
                                        "title",
                                        "summary",
                                        "conversation_summary",
                                        "short_summary",
                                        "conversation_id",
                                        "conversationId",
                                        "message_id",
                                        "messageId",
                                        "section_name",
                                        "group_name",
                                        "rating",
                                        "feedback",
                                        "share_id",
                                        "share_url",
                                        "shared_conversation_id",
                                        "url",
                                        "export_time",
                                        "export_date",
                                        "version",
                                    ))
                    ) {
                        j.scalar(v)?.let { values[k] = it }
                    }
                    true
                }
            fun first(vararg names: String) =
                names.firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }
            if (mapping && origin == "group_chats.json" && first("conversation_id", "id") != null) {
                group(s)
                matches++
                return
            }
            val keyId = key.takeIf { it.length in 8..180 && (it.contains('-') || it.contains('_')) }
            val cid = first("conversation_id", "conversationId")
            val mid = first("message_id", "messageId")
            val explicit = cid ?: inheritedId
            val label = first("section_name", "group_name", "title", "name") ?: parentLabel
            if (fileRecords) {
                val tokens = values.filterKeys { it in ids }.values.toMutableList()
                if (keyId != null) tokens += keyId
                if (tokens.any { idToken.containsMatchIn(it) || it.endsWith(".dat") }) {
                    val name =
                        first(
                            "original_name",
                            "original_filename",
                            "download_filename",
                            "name",
                            "filename",
                            "file_name",
                        )
                    link(tokens.distinct(), name?.takeUnless { it.endsWith(".dat") })
                    matches++
                }
            }
            fun keep(target: String?, field: String, value: String?) {
                if (target.isNullOrBlank() || value.isNullOrBlank()) return
                related(target, field, value.take(8192), s)
                matches++
            }
            when (origin) {
                "conversation_summaries.json" ->
                    keep(
                        cid ?: keyId ?: values["id"],
                        "summary",
                        first("summary", "short_summary", "conversation_summary"),
                    )
                "sectioned_conversations.json" ->
                    keep(cid ?: values["id"], "section", parentLabel ?: label)
                "shared_conversations.json" ->
                    keep(
                        cid,
                        "shared",
                        first("share_url", "url", "shared_conversation_id", "share_id", "id"),
                    )
                "group_chats.json" -> keep(cid, "group", label)
                "message_feedback.json" ->
                    keep(mid ?: keyId, "feedback", first("rating", "feedback"))
                "export_manifest.json" ->
                    if (depth == 0)
                        keep("@package", "manifest", first("export_time", "export_date", "version"))
            }
            j.children(s) { k, v ->
                if (k != "mapping") {
                    if (v.container) walk(v, k, label, explicit, depth + 1)
                    else if (v.kind == '"' && v.size < 16384) {
                        if (fileRecords) walk(v, k, label, explicit, depth + 1)
                        if (
                            origin == "conversation_summaries.json" &&
                                depth <= 1 &&
                                k.length >= 16 &&
                                k !in ids &&
                                k !in setOf("conversation_id", "conversation_summary") &&
                                '-' in k
                        ) {
                            keep(k, "summary", j.scalar(v))
                        }
                        if (
                            origin == "sectioned_conversations.json" &&
                                key in setOf("conversation_ids", "conversations") &&
                                s.kind == '['
                        )
                            keep(j.scalar(v), "section", parentLabel)
                    }
                }
                true
            }
        }
        walk(j.root(), "", null, null, 0)
        return matches
    }

    fun message(n: Entry): MessageInfo {
        val m = j.fields(j.field(n.raw, "message"), "id", "content", "metadata")
        val c = j.fields(m["content"], "parts", "asset_pointer", "file_id", "image_url", "url")
        val md =
            j.fields(
                m["metadata"],
                "attachments",
                "content_references",
                "citations",
                "search_result_groups",
                "image_results",
                "files",
                "generated_files",
                "assets",
                "tool_response",
            )
        val refs = linkedMapOf<String, Citation>()
        val conflicts = mutableSetOf<String>()
        val sources = linkedSetOf<Citation>()
        val files = mutableListOf<AssetRequest>()
        val parts = mutableListOf<MediaPart>()
        fun asset(v: Span, allowId: Boolean): AssetRequest? {
            if (v.kind == '"' && allowId) {
                val token = j.scalar(v, 1024) ?: return null
                return if (idToken.matches(cleanId(token))) AssetRequest(listOf(token)) else null
            }
            if (v.kind != '{') return null
            val f =
                j.fields(
                    v,
                    "id",
                    "file_id",
                    "asset_pointer",
                    "library_file_id",
                    "name",
                    "filename",
                    "file_name",
                    "mime_type",
                    "size",
                    "size_bytes",
                    "image_url",
                    "url",
                    "content_type",
                )
            fun get(k: String) = j.scalar(f[k], 1024)
            val keys =
                listOfNotNull(
                        get("asset_pointer"),
                        get("file_id"),
                        get("library_file_id"),
                        if (allowId) get("id") else null,
                        (get("image_url") ?: get("url"))?.takeIf {
                            it.startsWith("file-service://") || it.startsWith("sediment://")
                        },
                    )
                    .distinct()
            val name = get("name") ?: get("filename") ?: get("file_name")
            if (keys.isEmpty() && !(allowId && name != null)) return null
            return AssetRequest(
                keys,
                name,
                get("mime_type"),
                (get("size") ?: get("size_bytes"))?.toLongOrNull(),
            )
        }
        j.children(c["parts"]) { _, p ->
            if (p.kind == '"') {
                if (n.chars <= 15000) parts += MediaPart(text = j.scalar(p, 32000))
            } else if (p.kind == '{') {
                val text = if (n.chars <= 15000) j.scalar(j.field(p, "text"), 32000) else null
                val a = asset(p, false)
                if (a != null) parts += MediaPart(request = a)
                if (text != null) parts += MediaPart(text = text)
            }
            true
        }
        m["content"]?.let { asset(it, false)?.let(files::add) }
        for (k in listOf("attachments", "files", "generated_files", "assets")) j.children(md[k]) {
            _,
            v ->
            asset(v, true)?.let(files::add)
            true
        }
        fun visit(v: Span, key: String, depth: Int) {
            if (depth > 14 || !v.container || sources.size >= 2000) return
            if (v.kind == '{') {
                val f =
                    j.fields(
                        v,
                        "url",
                        "title",
                        "ref_id",
                        "reference_id",
                        "ref",
                        "refs",
                        "id",
                        "type",
                        "matched_text",
                        "source_url",
                        "name",
                        "turn_index",
                        "ref_type",
                        "ref_index",
                    )
                fun str(k: String) = j.scalar(f[k], 4096)
                if (str("type") == "file") asset(v, true)?.let(files::add)
                else if (
                    key == "tool_response" ||
                        f.containsKey("type") ||
                        key == "assets" ||
                        key == "result"
                )
                    asset(v, false)?.let(files::add)
                val url = webUrl(str("url") ?: str("source_url"))
                val ids = mutableSetOf<String>()
                for (field in listOf("ref_id", "reference_id", "ref", "id")) str(field)?.let {
                    ids += it
                }
                j.children(f["refs"]) { _, x ->
                    j.scalar(x, 256)?.let { ids += it }
                    true
                }
                if (key.startsWith("turn")) ids += key
                str("matched_text")?.let {
                    Regex("turn[0-9]+[A-Za-z]+[0-9]+").findAll(it).forEach { match ->
                        ids += match.value
                    }
                }
                val rid =
                    f["ref_id"]
                        ?.takeIf { it.container }
                        ?.let { j.fields(it, "turn_index", "ref_type", "ref_index") } ?: f
                val turn = j.scalar(rid["turn_index"])?.toIntOrNull()
                val type = j.scalar(rid["ref_type"])
                val num = j.scalar(rid["ref_index"])?.toIntOrNull()
                if (turn != null && type != null && num != null) ids += "turn$turn$type$num"
                if (url != null) {
                    val record = Citation(str("title") ?: str("name"), url)
                    sources += record
                    ids.forEach {
                        if (it in refs && refs[it]?.url != url) conflicts += it
                        else refs[it] = record
                    }
                }
            }
            j.children(v) { k, x ->
                if (x.container) visit(x, k, depth + 1)
                true
            }
        }
        for (k in
            listOf(
                "content_references",
                "citations",
                "search_result_groups",
                "image_results",
                "tool_response",
            )) md[k]?.let { visit(it, k, 0) }
        return MessageInfo(
            parts,
            files.distinct(),
            refs - conflicts,
            j.scalar(m["id"]),
            sources.toList(),
        )
    }
}
