package dev.cain.archive

/**
 * Presentation-only conversion. Parse a tag boundary before considering Markdown. Never evaluate
 * expressions.
 */
class ComponentText(
    private val refs: Map<String, Citation> = emptyMap(),
    private val missing: String = "…",
) {
    private val numbers = linkedMapOf<String, Int>()
    private var anon = 0

    private fun marker(id: String): String {
        val label = "[${numbers.getOrPut(id){numbers.size+1}}]"
        val c = refs[id] ?: return label
        val u = webUrl(c.url) ?: return label
        val title = c.title.orEmpty().replace('"', '\'').replace('\n', ' ').replace('\\', ' ')
        return "[\\${label.dropLast(1)}\\]](<$u> \"$title\")"
    }

    private fun cite(ids: String): String {
        val keys =
            token
                .findAll(ids)
                .map { it.value }
                .filter { it !in setOf("ref", "refs", "id", "null", "undefined") }
                .distinct()
                .toList()
        return keys.ifEmpty { listOf("@${anon++}") }.joinToString(" ") { marker(it) }
    }

    private fun boundary(input: String, at: Int): Int {
        var quote = ' '
        var escape = false
        var braces = 0
        for (i in at until minOf(input.length, at + 8192)) {
            val ch = input[i]
            if (escape) {
                escape = false
                continue
            }
            if (quote != ' ') {
                if (ch == '\\') escape = true else if (ch == quote) quote = ' '
                continue
            }
            when (ch) {
                '"',
                '\'' -> quote = ch
                '{' -> braces++
                '}' -> if (braces > 0) braces--
                '>' -> if (braces == 0) return i
                '<' -> if (braces == 0) return -1
            }
        }
        return -1
    }

    fun render(input: String, media: ((AssetRequest) -> String)? = null): String {
        if ('<' !in input && '\uE200' !in input && '\uE203' !in input) return input
        val out = StringBuilder()
        val links = ArrayDeque<String>()
        var i = 0
        fun newline() {
            while (out.lastOrNull() == ' ' || out.lastOrNull() == '\t') out.setLength(
                out.length - 1
            )
            if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
        }
        while (i < input.length) {
            val ch = input[i]
            if (
                ch == '\\' && i + 1 < input.length && input[i + 1] in listOf('<', '\\', 96.toChar())
            ) {
                out.append(input, i, i + 2)
                i += 2
                continue
            }
            if (ch.code == 96 || ch == '~') {
                val at = i
                while (i < input.length && input[i] == ch) i++
                val tick = input.substring(at, i)
                val block =
                    tick.length >= 3 &&
                        input.substring(input.lastIndexOf('\n', at - 1) + 1, at).trim().all {
                            it == '>'
                        }
                if (block || ch.code == 96) {
                    val end = input.indexOf(tick, i)
                    if (end >= 0 || block) i = if (end < 0) input.length else end + tick.length
                }
                out.append(input, at, i)
                continue
            }
            if (ch == '\uE200' || ch == '\uE203') {
                val end = input.indexOf(if (ch == '\uE200') '\uE201' else '\uE204', i + 1)
                if (end > 0) {
                    val parts = input.substring(i + 1, end).split('\uE202', '\uE205')
                    val payload = parts.drop(1).joinToString(" ")
                    when (parts.first().lowercase()) {
                        "cite",
                        "filecite",
                        "navlist",
                        "ref",
                        "refs",
                        "filelist",
                        "filenavlist" -> out.append(cite(payload))
                        "entity" ->
                            out.append(
                                quoted.findAll(payload).map { it.groupValues[1] }.elementAtOrNull(1)
                                    ?: payload
                            )
                        "image_group",
                        "image",
                        "asyncimage" -> out.append("[").append(missing).append("]")
                        else -> out.append(payload.take(750))
                    }
                    i = end + 1
                    continue
                }
            }
            if (ch != '<') {
                out.append(ch)
                i++
                continue
            }
            val head = start.matchAt(input, i)
            if (head == null) {
                out.append(ch)
                i++
                continue
            }
            val name = head.groupValues[2].lowercase()
            val end = boundary(input, head.range.last + 1)
            if (end < 0) {
                if (name in known && input.indexOf('<', i + 1) < 0) break
                out.append(ch)
                i++
                continue
            }
            val close = head.groupValues[1].isNotEmpty()
            val raw = input.substring(head.range.last + 1, end).trim()
            val self = raw.endsWith('/')
            if (
                name !in known &&
                    raw.isBlank() &&
                    !close &&
                    input.indexOf("</$name>", end + 1, true) < 0
            ) {
                out.append(input, i, end + 1)
                i = end + 1
                continue
            }
            val attrs =
                attribute.findAll(raw).associate {
                    it.groupValues[1].lowercase() to
                        it.groupValues[2]
                            .trim()
                            .removeSurrounding("{", "}")
                            .trim()
                            .removeSurrounding("\"")
                            .removeSurrounding("'")
                }
            i = end + 1
            fun attr(vararg names: String) = names.firstNotNullOfOrNull { attrs[it] }
            val desc =
                attr("alt", "label", "title", "text", "value", "caption", "query", "description")
            when (name) {
                "cite",
                "ref",
                "refs",
                "memorycite",
                "filecite",
                "filenavlist" ->
                    if (!close) {
                        var ids = attr("refs", "ref", "id", "fileid", "file_id", "ids").orEmpty()
                        if (!self) {
                            val stop = input.indexOf("</$name>", i, true)
                            if (stop >= i && '<' !in input.substring(i, stop)) {
                                if (ids.isEmpty()) ids = input.substring(i, stop)
                                i = stop + name.length + 3
                            }
                        }
                        val url = webUrl(attr("href", "url"))
                        val linkId = attr("fileid", "file_id", "ref", "id")
                        if (
                            name.startsWith("file") &&
                                linkId != null &&
                                media != null &&
                                cleanId(linkId).startsWith("file")
                        )
                            out.append(media(AssetRequest(listOf(linkId), desc)))
                        else if (url != null) out.append("[${desc?:url}](<$url>)")
                        else out.append(cite(ids))
                    }
                "asyncimage",
                "img",
                "image" ->
                    if (!close) {
                        val id =
                            attr(
                                "asset_pointer",
                                "assetpointer",
                                "file_id",
                                "fileid",
                                "src",
                                "id",
                                "url",
                            )
                        if (media != null && id != null && webUrl(id) == null)
                            out.append(media(AssetRequest(listOf(id), attr("filename", "name"))))
                        else
                            out.append("[")
                                .append(missing)
                                .apply { if (desc != null) append(" · ").append(desc) }
                                .append("]")
                    }
                "link",
                "a",
                "entity" ->
                    if (close) {
                        links
                            .removeLastOrNull()
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { out.append("](<$it>)") }
                    } else {
                        val target = webUrl(attr("url", "href")).orEmpty()
                        if (target.isNotEmpty()) out.append('[')
                        if (self) {
                            out.append(desc ?: attr("name") ?: target)
                            if (target.isNotEmpty()) out.append("](<$target>)")
                        } else links.addLast(target)
                    }
                "codeblock",
                "pre" ->
                    if (!close) {
                        val stop =
                            if (self) i
                            else
                                input.indexOf("</$name>", i, true).let {
                                    if (it < 0) input.length else it
                                }
                        val literal =
                            if (self) attr("code", "value", "text").orEmpty()
                            else input.substring(i, stop)
                        val fence =
                            96.toChar()
                                .toString()
                                .repeat(
                                    maxOf(
                                        3,
                                        (ticks.findAll(literal).maxOfOrNull { it.value.length }
                                            ?: 0) + 1,
                                    )
                                )
                        newline()
                        out.append(fence)
                            .append(
                                attr("language", "lang").orEmpty().filter { it.isLetterOrDigit() }
                            )
                            .append('\n')
                            .append(literal)
                            .append('\n')
                            .append(fence)
                            .append('\n')
                        i = if (self) i else stop + name.length + 3
                    }
                "title" -> {
                    newline()
                    if (!close) out.append("### ").append(desc.orEmpty())
                }
                "li",
                "item" -> {
                    newline()
                    if (!close) out.append("- ").append(desc.orEmpty())
                }
                "td",
                "th" -> if (close) out.append("  •  ")
                "divider",
                "hr" -> {
                    newline()
                    out.append("\n---\n\n")
                }
                "b",
                "strong" -> out.append("**")
                "em",
                "i" -> out.append('*')
                "s",
                "del" -> out.append("~~")
                "rect",
                "path",
                "circle",
                "spacer",
                "line",
                "polygon",
                "icon" -> Unit
                "text",
                "caption" -> {
                    if (close) newline() else if (self) out.append(desc.orEmpty())
                }
                else -> {
                    if (name in blocks) newline()
                    if (self) out.append(desc ?: attr("name", "content").orEmpty())
                }
            }
        }
        return out.toString()
    }

    companion object {
        private val start = Regex("""<(/?)([a-zA-Z][a-zA-Z0-9_.-]*)(?=[\s/>]|$)""")
        private val attribute =
            Regex("""([A-Za-z][\w.-]*)\s*=\s*(\{[^}]*\}|"[^"]*"|'[^']*'|[^\s/>]+)""")
        private val token = Regex("""[A-Za-z0-9_.:-]+""")
        private val quoted = Regex(""""([^"]*)"""")
        private val ticks = Regex("""\x60+""")
        private val blocks =
            "row box grid col card table list tr ul ol writingblock asyncimagegroup translationentry svg p br section div header footer"
                .split(" ")
                .toSet()
        private val known =
            blocks +
                "cite ref refs memorycite filecite filenavlist asyncimage image img link entity title text caption codeblock pre path rect circle icon spacer li item divider"
                    .split(" ")
    }
}
