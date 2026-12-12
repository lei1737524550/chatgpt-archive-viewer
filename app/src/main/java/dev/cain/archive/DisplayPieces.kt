package dev.cain.archive
private val generatedLine = Regex("""(?m)^\[(?:attachment|附件|[a-z_]+_pointer) · [^\n]*\]$""")

fun preview(text: String, t: Words): String {
    val cleaned = generatedLine.replace(text, t(R.string.attachment))
    return ComponentText(missing = t(R.string.missing)).render(cleaned).trim().ifBlank {
        t(R.string.unknown)
    }
}

sealed interface Piece {
    data class Body(val text: String) : Piece

    data class FilePart(val data: Resource) : Piece
}

/** Merge explicit content pointers with metadata while retaining the exported order of parts. */
internal fun displayPieces(
    info: MessageInfo,
    txt: String,
    first: Boolean,
    whole: Boolean,
    missing: String,
    resolve: (AssetRequest) -> Resource,
): List<Piece> {
    val pieces = mutableListOf<Piece>()
    val parser = ComponentText(info.refs, missing)
    val seen = hashSetOf<String>()
    val used = mutableSetOf<AssetRequest>()
    val lookups = mutableMapOf<String, AssetRequest>()
    fun keys(a: AssetRequest) = a.ids.flatMap(::assetKeys)
    for (a in info.attachments) for (k in keys(a)) lookups[k] = a
    fun show(req: AssetRequest) {
        val detail = keys(req).firstNotNullOfOrNull { lookups[it] }
        if (detail != null) used += detail
        used += req
        val merged =
            if (detail != null)
                detail.copy(ids = (req.ids + detail.ids).distinct(), name = detail.name ?: req.name)
            else req
        val r = resolve(merged)
        val id = r.file?.absolutePath ?: r.id.ifBlank { r.name }
        if (id.isEmpty() || seen.add(id)) pieces += Piece.FilePart(r)
    }
    fun body(s: String) {
        val embedded = mutableListOf<AssetRequest>()
        val rendered =
            parser.render(s) { request ->
                embedded += request
                "\uE120${embedded.lastIndex}\uE121"
            }
        fun part(x: String) {
            if (x.isNotBlank()) pieces += Piece.Body(x)
        }
        if (embedded.isEmpty()) part(rendered)
        else {
            var pos = 0
            for (m in Regex("\uE120(\\d+)\uE121").findAll(rendered)) {
                val file = embedded.getOrNull(m.groupValues[1].toIntOrNull() ?: -1) ?: continue
                part(rendered.substring(pos, m.range.first))
                show(file)
                pos = m.range.last + 1
            }
            part(rendered.substring(pos))
        }
    }
    if (whole && info.parts.any { it.request != null }) {
        for (p in info.parts) {
            p.request?.let(::show)
            p.text?.let(::body)
        }
    } else {
        val text =
            if (info.attachments.isEmpty() && info.parts.none { it.request != null }) txt
            else generatedLine.replace(txt, "")
        body(text)
        if (first) for (p in info.parts) p.request?.let(::show)
    }
    if (first) for (a in info.attachments) if (a !in used) show(a)
    return pieces
}
