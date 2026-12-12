package dev.cain.archive

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoreTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var isolated: Context
    private lateinit var store: Store

    @Before
    fun start() {
        isolated =
            object : ContextWrapper(target) {
                override fun getDatabasePath(name: String) =
                    File(super.getFilesDir(), "qa-db/" + name)

                override fun getFilesDir() = File(super.getFilesDir(), "qa-data").apply { mkdirs() }
            }
        isolated.getDatabasePath("archive.db").parentFile!!.deleteRecursively()
        isolated.getDatabasePath("archive.db").parentFile!!.mkdirs()
        isolated.filesDir.deleteRecursively()
        store = Store(isolated)
    }

    @After
    fun stop() {
        store.close()
    }

    private val data =
        """[{"id":"test","title":"Fixture","create_time":2,"update_time":3,"current_node":"a2","mapping":{"a1":{"parent":"u","message":{"id":"m1","author":{"role":"assistant"},"content":{"content_type":"text","parts":["alternative branch"]}}},"a2":{"parent":"u","message":{"id":"m2","author":{"role":"assistant"},"metadata":{"model_slug":"synthetic-model"},"content":{"content_type":"text","parts":["${"x".repeat(4095)}中文needle"]}}},"u":{"parent":null,"message":{"id":"m3","author":{"role":"user"},"content":{"content_type":"text","parts":["\u4f60\u597d"]}}}}}]"""

    @Test
    fun sourceLifecyclesBranchesSearchAndExport() {
        fun add(uri: String, input: String = data, replace: Long? = null) {
            store.import("conversations-$uri.json", uri, 0, input.byteInputStream(), replace)
        }
        add("first")
        add("second")
        assertEquals(2, store.sources().size)
        assertEquals(1, store.search(Filter()).size)
        val v = store.search(Filter()).single().version
        assertEquals(2, store.versions(v.id).size)
        assertEquals(listOf("u", "a2"), store.tree(v).path(v.current).map { it.id })
        assertEquals("a1", store.search(Filter(query = "alternative")).single().node)
        assertEquals(
            "a2",
            store
                .search(Filter(query = "x中文needle", model = "synthetic-model", role = "assistant"))
                .single()
                .node,
        )
        assertEquals("你好", store.bodyPage(v.key, "u", 0))
        store.favorite(v.id, true)
        store.position(v.id, "a1", "u", 42)
        store.close()
        store = Store(isolated)
        assertTrue(store.search(Filter(favorites = true)).single().version.favorite)
        assertEquals(42, store.reading(v.id).third)
        for (ext in listOf("md", "txt", "json")) {
            val b = ByteArrayOutputStream()
            store.export(v, ext, b)
            val result = b.toString("UTF-8")
            assertTrue(result.contains("alternative branch"))
            if (ext == "json") assertEquals(data.drop(1).dropLast(1), result)
            else assertTrue(result.contains("你好"))
        }
        try {
            add("bad", "[", v.source)
            fail()
        } catch (_: IOException) {}
        assertEquals(2, store.sources().size)
        var checks = 0
        try {
            store.import(
                "cancel.json",
                "new",
                0,
                // A byte-identical source returns at the digest check, before index cancellation.
                data.replace("Fixture", "Canceled update").byteInputStream(),
                v.source,
                { if (++checks == 5) throw InterruptedIOException() },
            )
            fail()
        } catch (_: InterruptedIOException) {}
        assertEquals(5, checks)
        assertEquals(2, store.sources().size)
        assertEquals("Fixture",store.one(v.key)?.title)
        add("new", data.replace("Fixture", "Updated"), v.source)
        assertEquals("Updated", store.search(Filter()).single().version.title)
        store.remove(store.search(Filter()).single().version.source)
        assertEquals("Fixture", store.search(Filter()).single().version.title)
        assertTrue(store.search(Filter(favorites = true)).isNotEmpty())
        store.remove(null)
        assertTrue(store.sources().isEmpty())
        assertTrue(store.dir.list().isNullOrEmpty())
    }

    /** Optional local compatibility run. No export fixture is packaged in either APK. */
    @Test
    fun suppliedExportIfPresent() {
        val f = File(target.filesDir, "qa-import.json")
        Assume.assumeTrue(f.exists())
        f.inputStream().use { store.import("sample.json", "sample", f.length(), it, null) }
        val source = store.sources().single()
        assertTrue(source.count > 0)
        assertTrue(source.messages > 0)
        val vs = store.search(Filter(), 100000)
        val expected = InstrumentationRegistry.getArguments()
        expected.getString("expectedConversations")?.let { assertEquals(it.toInt(), source.count) }
        expected.getString("expectedMessages")?.let { assertEquals(it.toInt(), source.messages) }
        for (hit in vs) {
            val v = hit.version
            val t = store.tree(v)
            assertEquals(v.current, t.path(v.current).last().id)
            assertEquals(v.count, t.nodes.count { it.role != null })
            var bytes = 0L
            val out =
                object : OutputStream() {
                    override fun write(b: Int) {
                        bytes++
                    }

                    override fun write(b: ByteArray, off: Int, len: Int) {
                        bytes += len
                    }
                }
            store.export(v, "json", out)
            assertEquals(v.raw.size, bytes)
        }
    }

    /**
     * Run explicitly with instrumentation argument stress=true. All generated text is synthetic.
     */
    @Test
    fun deviceScaleTest() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("stress") == "true")
        val started = android.os.SystemClock.elapsedRealtime()
        val temp = File(isolated.filesDir, "generated-stress.json")
        val opaque = "z".repeat(20 * 1024)
        var bytes = 0L
        try {
            repeat(4) { source ->
                temp.bufferedWriter().use { writer ->
                    writer.append("[")
                    repeat(50) { c ->
                        if (c > 0) writer.append(",")
                        writer.append(
                            """{"id":"synthetic-$source-$c","current_node":"n49","mapping":{"""
                        )
                        repeat(50) { n ->
                            if (n > 0) writer.append(",")
                            val parent = if (n == 0) "null" else "\"n${n - 1}\""
                            writer.append(
                                """"n$n":{"parent":$parent,"message":{"author":{"role":"user"},"content":{"content_type":"text","parts":["generated synthetic index $source $c $n"]},"metadata":{"opaque":"$opaque"}}}"""
                            )
                        }
                        writer.append("}}")
                    }
                    writer.append("]")
                }
                bytes += temp.length()
                temp.inputStream().use {
                    store.import(
                        "conversations-$source.json",
                        "generated:$source",
                        temp.length(),
                        it,
                        null,
                    )
                }
                val status =
                    android.os.Bundle().apply {
                        putString("stressProgress", "source ${source+1}/4")
                    }
                InstrumentationRegistry.getInstrumentation().sendStatus(1, status)
            }
            assertEquals(4, store.sources().size)
            assertEquals(10000, store.sources().sumOf { it.messages })
            val match = store.search(Filter(query = "index 3 49 49")).single()
            assertEquals("n49", match.node)
            assertEquals(50, store.tree(match.version).path(match.version.current).size)
            val elapsed = android.os.SystemClock.elapsedRealtime() - started
            val result =
                android.os.Bundle().apply {
                    putString("stressResult", "$bytes bytes / 10000 messages / $elapsed ms")
                }
            InstrumentationRegistry.getInstrumentation().sendStatus(1, result)
        } finally {
            temp.delete()
        }
    }

    @Test
    fun packagesAndUpdates() {
        fun fixture(second: String): ByteArray {
            val bytes = ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(bytes).use { z ->
                fun write(key: String, value: String) {
                    z.putNextEntry(java.util.zip.ZipEntry("root/$key"))
                    z.write(value.toByteArray())
                    z.closeEntry()
                }
                write("conversations-1717.json", data)
                write(
                    "deep/conversations-xx.json",
                    """[{"id":"demo","title":"$second","update_time":2,"mapping":{"u":{"message":{"id":"msg","author":{"role":"user"},"content":{"parts":[{"asset_pointer":"sediment://file_example"}]}}}}},{"id":"test","update_time":1,"mapping":{}}]""",
                )
                write("assets/file_example.dat", "%PDF-1.7 test")
                write("conversation_asset_file_names.json", """{"file_example":"original.pdf"}""")
                write(
                    "conversation_summaries.json",
                    """[{"conversation_id":"demo","summary":"Known"}]""",
                )
                write(
                    "sectioned_conversations.json",
                    """[{"section_name":"Example","conversation_ids":["demo"]}]""",
                )
                write(
                    "shared_conversations.json",
                    """[{"conversation_id":"demo","share_id":"share"}]""",
                )
                write("group_chats.json", """[{"id":"group","title":"Group","mapping":{}}]""")
                write("message_feedback.json", """[{"message_id":"msg","rating":"positive"}]""")
                write(
                    "library_files.json",
                    """[{"file_id":"file_example","library_file_id":"libfile_A","name":"original.pdf"}]""",
                )
                write("export_manifest.json", """{"version":"v2"}""")
                write("index.html", "<title>Archive</title>")
                write("sites/conversations-y.json", "invalid")
            }
            return bytes.toByteArray()
        }
        val orig = fixture("Initial")
        assertTrue(store.ingest("test.zip", "one", 0, orig.inputStream(), null))
        assertFalse(store.ingest("again.zip", "two", 0, orig.inputStream(), null))
        val s = store.sources().single()
        assertEquals(2, s.parts)
        assertEquals(1, s.files)
        assertEquals(1, s.skipped)
        assertEquals("original.pdf",store.mediaPage(s.key,"original",0).single().name)
        assertEquals(1,store.mediaPage(s.key,"file_example",0).size)
        assertTrue(store.mediaPage(s.key,"missing",0).isEmpty())
        assertEquals(3, s.count)
        val v = store.versions("test").single()
        assertEquals("Fixture", v.title)
        assertEquals(
            "original.pdf",
            store.resource(s.key, AssetRequest(listOf("file_example"))).name,
        )
        val file = store.resource(s.key, AssetRequest(listOf("libfile_A")))
        assertEquals("%PDF-1.7 test", file.file!!.readText())
        assertEquals("application/pdf", file.mime)
        assertEquals(null, store.resource(s.key, AssetRequest(listOf("file_missing"))).file)
        assertEquals(
            setOf("summary", "section", "shared"),
            store.extras(s.key, "demo").map { it.field }.toSet(),
        )
        assertEquals(
            setOf("html", "manifest"),
            store.extras(s.key, "@package").map { it.field }.toSet(),
        )
        assertEquals("positive", store.extras(s.key, "msg").single().label)
        store.favorite("test", true)
        store.position("test", "a2", "u", 55)
        val next = fixture("Second")
        var interrupted = false
        try {
            store.ingest("test.zip", "one", 0, next.inputStream(), null) {
                if (it.stage == Stage.INDEX) throw InterruptedIOException()
            }
        } catch (_: InterruptedIOException) {
            interrupted = true
        }
        assertTrue(interrupted)
        assertEquals("Initial", store.versions("demo").single().title)
        assertTrue(store.ingest("test.zip", "one", 0, next.inputStream(), null))
        assertEquals("Second", store.versions("demo").single().title)
        assertEquals(v.key, store.versions("test").single().key)
        assertEquals(55, store.reading("test").third)
        val current = store.versions("test").single()
        assertTrue(current.favorite)
        val exported = ByteArrayOutputStream()
        store.export(current, "json", exported)
        assertEquals(data.drop(1).dropLast(1), exported.toString("UTF-8"))
        assertEquals(1, store.dir.list()!!.size)
        store.remove(null)
        assertTrue(store.dir.list().isNullOrEmpty())
    }

    /** Opt-in test of a locally staged ZIP. Only aggregate counts are reported. */
    @Test
    fun stagedArchive() {
        val args = InstrumentationRegistry.getArguments()
        Assume.assumeTrue(args.getString("archive") == "true")
        val fd =
            InstrumentationRegistry.getInstrumentation()
                .uiAutomation
                .executeShellCommand("cat /sdcard/Download/qa-replica.zip")
        android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).use {
            assertTrue(store.ingest("test.zip", "fixture", 0, it, null))
        }
        val src = store.sources().single()
        assertEquals(args.getString("shards")!!.toInt(), src.parts)
        assertEquals(args.getString("files")!!.toInt(), src.files)
        assertEquals(args.getString("chats")!!.toInt(), src.count)
        assertEquals(args.getString("messages")!!.toInt(), src.messages)
        var assets = 0
        var decoded = 0
        for (hit in store.search(Filter(), 100000)) {
            val v = hit.version
            JsonFile(store.original(v)).use { j ->
                for (n in store.tree(v).nodes) {
                    val info = Relations(j).message(n)
                    info.attachments.forEach { a ->
                        val r = store.resource(v.source, a)
                        if (r.file != null) assets++
                    }
                    info.parts.forEach { p ->
                        p.request?.let {
                            val r = store.resource(v.source, it)
                            if (
                                r.file != null &&
                                    r.mime.startsWith("image/") &&
                                    decodeImage(r.file, false) != null
                            )
                                decoded++
                        }
                    }
                }
            }
        }
        assertEquals(args.getString("assets")!!.toInt(), assets)
        assertEquals(args.getString("images")!!.toInt(), decoded)
        store.remove(null)
    }
}
