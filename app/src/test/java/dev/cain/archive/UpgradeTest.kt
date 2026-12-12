package dev.cain.archive

import java.io.*
import java.util.zip.*
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.node.*
import org.junit.Assert.*
import org.junit.Test

class UpgradeTest {
    private fun zip(vararg input: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z ->
            for ((name, content) in input) {
                z.putNextEntry(ZipEntry(name))
                z.write(content)
                z.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun read(bytes: ByteArray, action: (BundleIndex, File) -> Unit) {
        val dir = java.nio.file.Files.createTempDirectory("zip-test").toFile()
        try {
            val reader = PackageReader(dir, {}, {})
            val data =
                reader.read(bytes.inputStream(), bytes.size.toLong(), "fixture.zip") { _, _ ->
                    false
                }
            action(data!!, dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun nestedVolumesAndByteIdentity() {
        val content = "%PDF-1.4".toByteArray() + ByteArray(300000) { it.toByte() }
        read(
            zip(
                "a/b/conversations-7.json" to "[]".toByteArray(),
                "a/CONVERSATIONS-xyz.JSON" to "[]".toByteArray(),
                "a/media/file_doc.dat" to content,
                "sites/conversations-8.json" to byteArrayOf(3),
                "user.json" to byteArrayOf(1),
            )
        ) { pack, dir ->
            assertEquals(2, pack.parts.size)
            assertEquals(2, pack.skipped)
            val doc = pack.binaries.single()
            assertEquals("application/pdf", doc.mime)
            assertArrayEquals(content, File(dir, doc.local).readBytes())
        }
    }

    @Test
    fun unsafeAndDamagedPackagesFail() {
        val bad =
            listOf(
                zip("../file_x.dat" to byteArrayOf(0)),
                zip("a\\..\\file_x.dat" to byteArrayOf(0)),
                zip("file_y.dat" to ByteArray(5 * 1024 * 1024)),
                "PK123".toByteArray(),
            )
        for (bytes in bad) try {
            read(bytes) { _, _ -> fail("unexpected success") }
        } catch (e: PackageError) {
            assertTrue(
                e.reason in setOf(ImportIssue.UNSAFE, ImportIssue.DAMAGED, ImportIssue.LIMIT)
            )
        }
    }

    @Test
    fun componentsAndMarkdown() {
        val fence = 96.toChar().toString().repeat(3)
        val text =
            """<row><box><title>Head</title>
                **Bold** *italic* ~~struck~~
                <Cite refs={["turn0search7","turn4search2"]} />
                <AsyncImage query="sample" />
                <NovelContainer>Nested</NovelContainer>
                <Link href="https://example.org">Link</Link>
                </box></row>

> Quote

1. First
   - Second

| A | B |
|---|---|
| 1 | 2 |

${fence}xml
<box>verbatim</box>
$fence
<CodeBlock language="kt">a &lt; b</CodeBlock>"""
        val parser =
            ComponentText(mapOf("turn0search7" to Citation("Source", "https://example.org/doc")))
        val rendered = parser.render(text)
        assertFalse(rendered.contains("turn0search"))
        assertTrue(rendered.contains("[2]"))
        assertTrue(rendered.contains("Nested"))
        assertTrue(rendered.contains("<box>verbatim</box>"))
        assertFalse(rendered.contains("<row>"))
        val nodes = mutableListOf<Node>()
        fun walk(n: Node) {
            nodes += n
            generateSequence(n.firstChild) { it.next }.forEach(::walk)
        }
        walk(markdownParser.parse(rendered))
        assertEquals(2, nodes.filterIsInstance<FencedCodeBlock>().size)
        assertTrue(nodes.none { it is IndentedCodeBlock || it is HtmlBlock })
        assertTrue(nodes.any { it is TableBlock })
        assertTrue(nodes.any { it is BlockQuote })
        assertTrue(nodes.any { it is OrderedList } && nodes.any { it is BulletList })
        assertTrue(
            nodes.any { it is StrongEmphasis } &&
                nodes.any { it is Emphasis } &&
                nodes.any { it is Strikethrough }
        )
        assertTrue(
            nodes.filterIsInstance<Link>().any {
                it.title == "Source" && it.destination == "https://example.org/doc"
            }
        )
        assertTrue(nodes.filterIsInstance<Link>().any { it.destination == "https://example.org" })
    }

    @Test
    fun unresolvedMarkersAndInlineCode() {
        val tick = 96.toChar()
        val out =
            ComponentText()
                .render(
                    "${tick}<Cite ref=\"turn5news1\"/>$tick <ref>turn2search1</ref> \uE200cite\uE202turn2search1\uE201 <FileCite ref=\"file-x\"/>"
                )
        assertTrue(out.contains("turn5news1"))
        assertTrue(out.endsWith("[1] [1] [2]"))
        assertNull(webUrl("javascript:alert(1)"))
        assertNull(webUrl("file:///data/test"))
    }

    @Test
    fun imageOrderAndDedup() {
        val a = AssetRequest(listOf("sediment://file_X"))
        val b = AssetRequest(listOf("file_X"), "fixture.png")
        val data =
            MessageInfo(
                listOf(MediaPart(text = "first"), MediaPart(request = a), MediaPart(text = "last")),
                listOf(b),
                emptyMap(),
                "n",
                emptyList(),
            )
        val parts =
            displayPieces(data, "", true, true, "missing") {
                Resource(null, it.name!!, "", 0, "file_X")
            }
        assertEquals(3, parts.size)
        assertEquals(Piece.Body("first"), parts.first())
        assertEquals("fixture.png", (parts[1] as Piece.FilePart).data.name)
        assertEquals(Piece.Body("last"), parts.last())
    }

    @Test
    fun referenceIdIsRequired() {
        val file = File.createTempFile("metadata", "tmp")
        try {
            file.writeText(
                """{"message":{"id":"id","content":{},"metadata":{"search_result_groups":[{"entries":[{"url":"https://example.org/unbound","title":"No ID"},{"url":"https://example.org/linked","title":"Linked","ref_id":{"turn_index":1,"ref_type":"search","ref_index":7}}]}]}}}"""
            )
            JsonFile(file).use { j ->
                val info =
                    Relations(j)
                        .message(Entry("m", null, "assistant", null, null, null, false, j.root()))
                assertEquals(2, info.sources.size)
                assertEquals(setOf("turn1search7"), info.refs.keys)
                assertEquals("Linked", info.refs.values.single().title)
            }
        } finally {
            file.delete()
        }
    }
}
