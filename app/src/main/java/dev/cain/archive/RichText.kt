package dev.cain.archive

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import org.commonmark.ext.gfm.strikethrough.*
import org.commonmark.ext.gfm.tables.*
import org.commonmark.node.*
import org.commonmark.parser.Parser
import ru.noties.jlatexmath.JLatexMathDrawable

@Composable
fun highlight(text: String, q: String): AnnotatedString {
    val base = AnnotatedString(text)
    return tintMatches(
        base,
        q,
        MaterialTheme.colorScheme.tertiaryContainer,
        MaterialTheme.colorScheme.onTertiaryContainer,
    )
}

private fun tintMatches(base: AnnotatedString, q: String, bg: Color, fg: Color): AnnotatedString {
    if (q.isBlank()) return base
    return buildAnnotatedString {
        append(base)
        var i = 0
        while (i < base.length) {
            val at = base.text.indexOf(q, i, ignoreCase = true)
            if (at < 0) break
            addStyle(
                SpanStyle(background = bg, color = fg, fontWeight = FontWeight.Bold),
                at,
                at + q.length,
            )
            i = at + q.length
        }
    }
}

internal val markdownParser =
    Parser.builder()
        .enabledBlockTypes(
            linkedSetOf(
                BlockQuote::class.java,
                Heading::class.java,
                FencedCodeBlock::class.java,
                ThematicBreak::class.java,
                ListBlock::class.java,
            )
        )
        .extensions(listOf(TablesExtension.create(), StrikethroughExtension.create()))
        .build()

private data class Doc(val root: Node, val math: List<String>)

private val mathOrCode =
    Regex(
        """(?ms)(^\s{0,3}(\x60{3,}|~{3,})[^\n]*\n.*?^\s{0,3}\2[ \t]*$)|(\x60+)[^\n]*?\3|\\\[(.+?)\\\]|\\\((.+?)\\\)|\$\$(.+?)\$\$|(?<!\\)\$([^$\n]+?)(?<!\\)\$"""
    )

private fun parse(text: String): Doc {
    val math = ArrayList<String>()
    val input =
        mathOrCode.replace(text) { m ->
            val expr = (4..7).firstNotNullOfOrNull { m.groups[it]?.value }
            if (expr == null) m.value
            else {
                val id = math.size
                math.add(expr)
                "\uE100$id\uE101"
            }
        }
    return Doc(markdownParser.parse(input), math)
}

private fun kids(node: Node) = generateSequence(node.firstChild) { it.next }.toList()

@Composable
fun RichText(text: String, q: String, threshold: Int) {
    val doc by
        produceState<Doc?>(null, text) {
            value =
                withContext(Dispatchers.Default) {
                    runCatching { parse(text) }
                        .getOrElse { Doc(org.commonmark.node.Text(text), emptyList()) }
                }
        }
    val d = doc
    if (d == null) Text(highlight(text.take(160), q), maxLines = 3)
    else
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            if (d.root is org.commonmark.node.Text) Text(highlight(text, q))
            else kids(d.root).forEach { Block(it, d, q, threshold, 0) }
        }
}

private fun flatten(n: Node, level: Int = 0): String =
    if (level > 50) "…"
    else
        when (n) {
            is org.commonmark.node.Text -> n.literal
            is Code -> n.literal
            is HtmlInline -> n.literal
            is SoftLineBreak,
            is HardLineBreak -> "\n"
            else -> kids(n).joinToString("") { flatten(it, level + 1) }
        }

private val marker = Regex("\uE100(\\d+)\uE101")
private val latexCommands = Regex("""\\([A-Za-z]+)""")
private val safeCommands =
    ("frac dfrac tfrac sqrt sum prod int iint iiint lim infty sin cos tan cot sec csc arcsin arccos arctan sinh cosh tanh log ln exp max min sup inf det gcd binom left right cdot times div pm mp le leq ge geq ne neq approx sim simeq equiv propto subset subseteq supset supseteq in notin ni cap cup emptyset forall exists partial nabla ell hbar wp Re Im to mapsto rightarrow leftarrow leftrightarrow Rightarrow Leftarrow Leftrightarrow implies iff vec hat bar overline underline dot ddot tilde widehat widetilde mathrm mathbf mathit mathsf mathbb mathcal operatorname text quad qquad ldots cdots vdots ddots langle rangle lceil rceil lfloor rfloor mid vert Vert alpha beta gamma delta epsilon varepsilon zeta eta theta vartheta iota kappa lambda mu nu xi pi varpi rho varrho sigma varsigma tau upsilon phi varphi chi psi omega Gamma Delta Theta Lambda Xi Pi Sigma Upsilon Phi Psi Omega begin end big Big bigg Bigg underbrace overbrace")
        .split(' ')
        .toSet()

private fun safeMath(s: String): Boolean {
    if (s.length > 700 || latexCommands.findAll(s).any { it.groupValues[1] !in safeCommands })
        return false
    if (
        s.contains("\\begin") &&
            Regex("""\\(?:begin|end)\{(?!([pbvVB]?matrix|cases|aligned|array)\})""")
                .containsMatchIn(s)
    )
        return false
    var depth = 0
    for (c in s) {
        if (c == '{' && ++depth > 24) return false
        if (c == '}' && --depth < 0) return false
    }
    return depth == 0
}

@Composable
private fun Inline(
    n: Node,
    d: Doc,
    q: String,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
) {
    val t = LocalWords.current
    var link by remember(n) { mutableStateOf<Citation?>(null) }
    link?.let { LinkDialog(it) { link = null } }
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val font = with(density) { style.fontSize.toPx() }
    val exprs =
        remember(n) {
            marker
                .findAll(flatten(n))
                .mapNotNull { it.groupValues[1].toIntOrNull() }
                .distinct()
                .toList()
        }
    val drawables by
        produceState<Map<Int, JLatexMathDrawable>>(emptyMap(), n, colors.onSurface, font) {
            value =
                withContext(Dispatchers.Default) {
                    exprs
                        .mapNotNull { idx ->
                            d.math.getOrNull(idx)?.takeIf(::safeMath)?.let { expr ->
                                runCatching {
                                        synchronized(JLatexMathDrawable::class.java) {
                                            JLatexMathDrawable.builder(expr)
                                                .textSize(font)
                                                .color(colors.onSurface.toArgb())
                                                .build()
                                        }
                                    }
                                    .getOrNull()
                                    ?.takeIf {
                                        it.intrinsicWidth in 1..1800 && it.intrinsicHeight in 1..600
                                    }
                                    ?.let { idx to it }
                            }
                        }
                        .toMap()
                }
        }
    val placeholders =
        drawables
            .map { (id, dr) ->
                val width = with(density) { dr.intrinsicWidth.toSp() }
                val height = with(density) { dr.intrinsicHeight.toSp() }
                val scale = minOf(1f, 245f / width.value, 72f / height.value)
                id.toString() to
                    InlineTextContent(
                        Placeholder(
                            width * scale,
                            height * scale,
                            PlaceholderVerticalAlign.TextCenter,
                        )
                    ) {
                        Canvas(
                            Modifier.fillMaxSize().semantics { contentDescription = d.math[id] }
                        ) {
                            drawIntoCanvas {
                                dr.setBounds(0, 0, size.width.toInt(), size.height.toInt())
                                dr.draw(it.nativeCanvas)
                            }
                        }
                    }
            }
            .toMap()
    val a = buildAnnotatedString {
        fun add(s: String) {
            var last = 0
            for (m in marker.findAll(s)) {
                append(s.substring(last, m.range.first))
                val id = m.groupValues[1]
                val expr = d.math.getOrNull(id.toIntOrNull() ?: -1).orEmpty()
                if (id in placeholders) appendInlineContent(id, expr.ifBlank { " " })
                else append(expr.ifEmpty { m.value })
                last = m.range.last + 1
            }
            append(s.substring(last))
        }
        fun visit(node: Node, depth: Int) {
            if (depth > 40) {
                append("…")
                return
            }
            val st =
                when (node) {
                    is Strikethrough -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                    is StrongEmphasis -> SpanStyle(fontWeight = FontWeight.Bold)
                    is Emphasis -> SpanStyle(fontStyle = FontStyle.Italic)
                    is Code ->
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = colors.surfaceContainerHigh,
                        )
                    is Link ->
                        SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)
                    else -> SpanStyle()
                }
            withStyle(st) {
                when (node) {
                    is org.commonmark.node.Text -> add(node.literal)
                    is Link -> {
                        val url = webUrl(node.destination)
                        if (url != null)
                            withLink(
                                LinkAnnotation.Clickable(url) {
                                    link = Citation(node.title ?: flatten(node), url)
                                }
                            ) {
                                kids(node).forEach { visit(it, depth + 1) }
                            }
                        else kids(node).forEach { visit(it, depth + 1) }
                    }
                    is Code -> append(node.literal)
                    is HtmlInline -> append(node.literal)
                    is SoftLineBreak,
                    is HardLineBreak -> append("\n")
                    is Image -> {
                        append("[" + t(R.string.image) + " · ")
                        append(flatten(node))
                        append("]")
                    }
                    else -> kids(node).forEach { visit(it, depth + 1) }
                }
            }
        }
        visit(n, 0)
    }
    Text(
        tintMatches(a, q, colors.tertiaryContainer, colors.onTertiaryContainer),
        style = style,
        inlineContent = placeholders,
    )
}

@Composable
private fun Block(n: Node, d: Doc, q: String, threshold: Int, depth: Int) {
    val t = LocalWords.current
    if (depth > 16) {
        Text(flatten(n).take(1200))
        return
    }
    when (n) {
        is Heading ->
            Inline(
                n,
                d,
                q,
                if (n.level <= 2) MaterialTheme.typography.titleLarge
                else MaterialTheme.typography.titleMedium,
            )
        is org.commonmark.node.Paragraph -> Inline(n, d, q)
        is FencedCodeBlock -> CodeBox(n.info.orEmpty().ifBlank { t(R.string.code) }, n.literal, q)
        is IndentedCodeBlock -> Text(highlight(n.literal, q))
        is HtmlBlock -> Text(highlight(n.literal, q))
        is ThematicBreak -> HorizontalDivider()
        is BlockQuote ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                Box(
                    Modifier.width(3.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.primary)
                )
                Column(Modifier.padding(start = 12.dp)) {
                    kids(n).forEach { Block(it, d, q, threshold, depth + 1) }
                }
            }
        is BulletList,
        is OrderedList ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                kids(n).forEachIndexed { i, child ->
                    Row {
                        Text(
                            if (n is OrderedList) "${n.markerStartNumber+i}. " else "• ",
                            fontWeight = FontWeight.Bold,
                        )
                        Column { kids(child).forEach { Block(it, d, q, threshold, depth + 1) } }
                    }
                }
            }
        is TableBlock -> {
            val rows = kids(n).flatMap { kids(it) }
            val count = rows.maxOfOrNull { kids(it).size } ?: 1
            Column(
                Modifier.horizontalScroll(rememberScrollState())
                    .background(
                        MaterialTheme.colorScheme.surfaceContainerLow,
                        RoundedCornerShape(10.dp),
                    )
            ) {
                rows.forEachIndexed { index, r ->
                    Row(
                        Modifier.background(
                            if (index == 0) MaterialTheme.colorScheme.secondaryContainer
                            else Color.Transparent
                        )
                    ) {
                        kids(r).forEach {
                            Box(Modifier.width(if (count <= 2) 150.dp else 128.dp).padding(8.dp)) {
                                Inline(
                                    it,
                                    d,
                                    q,
                                    if (index == 0) MaterialTheme.typography.labelLarge
                                    else MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
        else -> Inline(n, d, q)
    }
}

@Composable
private fun CodeBox(label: String, code: String, q: String) {
    var open by remember(code, q) { mutableStateOf(q.isNotBlank() && code.contains(q, true)) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { open = !open },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Sym(R.drawable.sym_code, null, 18)
                Text("  $label", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                Tag(
                    LocalWords.current.plural(
                        R.plurals.characters,
                        code.codePointCount(0, code.length),
                    )
                )
                Sym(if (open) R.drawable.sym_unfold_less else R.drawable.sym_expand_more, null, 18)
            }
            Text(
                highlight(if (open) code.trimEnd() else code.trim().take(100), q),
                Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = if (open) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
