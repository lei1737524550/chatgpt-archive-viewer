package dev.cain.archive

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class FormatTest {
    @Test
    fun branchesIgnoreMappingOrder() {
        fun n(id: String, p: String?) =
            Entry(id, p, "user", "text", null, null, false, Span(0, 2, '{'))
        val shuffled =
            listOf(n("retry", "u"), n("a", "u"), n("u", "root"), n("root", null), n("edit", "root"))
        val tree = Tree(shuffled, "retry")
        assertEquals(listOf("root", "u", "retry"), tree.path(tree.defaultEnd).map { it.id })
        assertEquals("a", tree.endThrough("a"))
        assertEquals(3, tree.leaves.size)
        assertEquals(2, Tree(listOf(n("a", "b"), n("b", "a")), "b").path("a").size)
    }

    @Test
    fun escapesAndOffsets() {
        val f = File.createTempFile("json", ".tmp")
        try {
            f.writeText(
                """[{"k":"\u4e2d\u6587 \ud83d\ude00","literal":"\\u4e2d","other":[null,1.3e-4,false]}]"""
            )
            JsonFile(f).use { j ->
                j.children(j.root()) { _, item ->
                    val m = j.fields(item, "k", "literal", "other")
                    assertEquals("中文 😀", j.scalar(m["k"]))
                    assertEquals("\\u4e2d", j.scalar(m["literal"]))
                    assertEquals(
                        "[null,1.3e-4,false]",
                        j.input(m["other"]!!).bufferedReader().use { it.readText() },
                    )
                    true
                }
            }
        } finally {
            f.delete()
        }
    }

    @Test
    fun generatedLargeArchive() {
        val f = File.createTempFile("archive-stress", ".json")
        val part = "中文archive ".repeat(175)
        val conversations = 40
        val nodes = 550
        try {
            f.bufferedWriter().use { w ->
                w.append("[")
                repeat(conversations) { c ->
                    if (c > 0) w.append(",")
                    w.append("""{"id":"c$c","current_node":"n${nodes-1}","mapping":{""")
                    repeat(nodes) { i ->
                        if (i > 0) w.append(",")
                        val parent = if (i == 0) "null" else "\"n${i-1}\""
                        w.append(
                            """"n$i":{"id":"n$i","parent":$parent,"message":{"author":{"role":"user"},"content":{"content_type":"text","parts":["$part"]},"metadata":{"opaque":"$part"}}}"""
                        )
                    }
                    w.append("}}")
                }
                w.append("]")
            }
            var count = 0
            var messages = 0
            JsonFile(f).use { j ->
                val format = ArchiveFormat(j)
                format.conversations {
                    val (v, map) = format.header(it)
                    val ns = ArrayList<Entry>()
                    j.children(map) { id, raw ->
                        ns += format.entry(id, raw) {}
                        messages++
                        true
                    }
                    assertEquals(nodes, Tree(ns, v.current).path(v.current).size)
                    count++
                }
            }
            assertEquals(conversations, count)
            assertEquals(22000, messages)
            assertTrue(f.length() > 100L * 1024 * 1024)
            println("Generated archive: ${f.length()} bytes; $messages messages.")
        } finally {
            f.delete()
        }
    }
}
