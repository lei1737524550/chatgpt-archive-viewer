package dev.cain.archive

import java.io.*
import java.nio.charset.StandardCharsets

/** Half-open UTF-8 byte offsets in the unchanged private copy of a SAF document. */
data class Span(val start: Long, val end: Long, val kind: Char) {
    val size
        get() = end - start

    val container
        get() = kind == '{' || kind == '['
}

class JsonFile(val file: File, private val checkpoint: () -> Unit = {}) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    private val buffer = ByteArray(65536)
    private var base = -1L
    private var used = 0
    private var pos = 0L
    private val length = raf.length()

    override fun close() = raf.close()

    private fun invalid(): Nothing = throw IOException("JSON@$pos")

    private fun peek(): Int {
        if (pos >= length) return -1
        if (pos < base || pos >= base + used) {
            checkpoint()
            base = pos
            raf.seek(pos)
            used = raf.read(buffer)
            if (used <= 0) invalid()
        }
        return buffer[(pos - base).toInt()].toInt() and 255
    }

    private fun take(): Int = peek().also { if (it < 0) invalid() else pos++ }

    private fun ws() {
        while (true) when (peek()) {
            32,
            9,
            10,
            13 -> pos++
            else -> return
        }
    }

    private fun expect(c: Char) {
        if (take() != c.code) invalid()
    }

    private fun stringEnd() {
        expect('"')
        while (true) {
            if (peek() < 0) invalid()
            var i = (pos - base).toInt()
            while (i < used) {
                val b = buffer[i].toInt()
                if (b == 34 || b == 92 || b in 0..31) break
                i++
            }
            pos = base + i
            if (i == used) continue
            when (take()) {
                34 -> return
                92 ->
                    when (val e = take().toChar()) {
                        'u' -> repeat(4) { if (Character.digit(take().toChar(), 16) < 0) invalid() }
                        else -> if (e !in "\"\\/bfnrt") invalid()
                    }
                in 0..31 -> invalid()
            }
        }
    }

    private val spans =
        object : LinkedHashMap<Long, Span>(2048, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Span>?) =
                size > 2048
        }

    private fun value(depth: Int): Span {
        if (depth > 256) throw IOException("JSON depth")
        ws()
        val start = pos
        spans[start]?.let {
            pos = it.end
            return it
        }
        val c = peek().toChar()
        when (c) {
            '"' -> stringEnd()
            '{',
            '[' -> {
                pos++
                val close = if (c == '{') '}' else ']'
                ws()
                if (peek() != close.code)
                    while (true) {
                        if (c == '{') {
                            stringEnd()
                            ws()
                            expect(':')
                        }
                        value(depth + 1)
                        ws()
                        if (peek() == close.code) break
                        expect(',')
                        ws()
                    }
                expect(close)
            }
            'n',
            'f',
            't' ->
                (when (c) {
                        'n' -> "null"
                        'f' -> "false"
                        else -> "true"
                    })
                    .forEach(::expect)
            '-',
            in '0'..'9' -> {
                if (c == '-') pos++
                if (peek() == 48) pos++ else digits()
                if (peek() == 46) {
                    pos++
                    digits()
                }
                if (peek() == 69 || peek() == 101) {
                    pos++
                    if (peek() == 43 || peek() == 45) pos++
                    digits()
                }
            }
            else -> invalid()
        }
        return Span(start, pos, c).also { if (it.size >= 1024) spans[start] = it }
    }

    private fun digits() {
        if (peek() !in 48..57) invalid()
        while (peek() in 48..57) pos++
    }

    fun root(): Span {
        pos = 0
        if (peek() == 239) {
            pos++
            if (take() != 187 || take() != 191) invalid()
        }
        val result = value(0)
        ws()
        if (pos != length) invalid()
        return result
    }

    /** Callback may itself seek/read a subtree. Restore the cursor after each callback. */
    fun children(s: Span?, visit: (String, Span) -> Boolean) {
        if (s == null || !s.container) return
        pos = s.start + 1
        var index = 0
        ws()
        while (pos < s.end - 1) {
            val key =
                if (s.kind == '{') {
                    val k = value(0)
                    if (k.kind != '"' || k.size > 65536) invalid()
                    val name = scalar(k, 65536)!!
                    pos = k.end
                    ws()
                    expect(':')
                    name
                } else (index++).toString()
            val child = value(0)
            if (!visit(key, child)) return
            pos = child.end
            ws()
            if (pos < s.end - 1) {
                expect(',')
                ws()
            }
        }
    }

    fun fields(s: Span?, vararg names: String): Map<String, Span> {
        val allowed = names.toSet()
        val map = linkedMapOf<String, Span>()
        children(s) { k, v ->
            if (k in allowed) map[k] = v
            true
        }
        return map
    }

    fun input(s: Span): InputStream {
        val stream = FileInputStream(file)
        stream.channel.position(s.start)
        return object : FilterInputStream(stream) {
            var left = s.size

            override fun read(): Int =
                if (left <= 0) -1 else super.read().also { if (it >= 0) left-- }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                if (left <= 0) return -1
                val n = super.read(b, off, minOf(left, len.toLong()).toInt())
                if (n > 0) left -= n
                return n
            }
        }
    }

    fun scalar(s: Span?, max: Int = 8192): String? {
        if (s == null || s.kind == 'n' || s.container) return null
        if (s.size <= 16384) {
            pos = s.start
            val bytes = ByteArray(s.size.toInt()) { take().toByte() }
            val raw = String(bytes, Charsets.UTF_8)
            if (s.kind != '"') return raw.take(max)
            val out = StringBuilder()
            var i = 1
            while (i < raw.lastIndex && out.length < max) {
                val c = raw[i++]
                if (c.code != 92) out.append(c)
                else
                    when (val e = raw[i++]) {
                        'n' -> out.append(10.toChar())
                        'r' -> out.append(13.toChar())
                        't' -> out.append(9.toChar())
                        'b' -> out.append(8.toChar())
                        'f' -> out.append(12.toChar())
                        'u' -> {
                            out.append(raw.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        }
                        else -> out.append(e)
                    }
            }
            return out.toString()
        }
        val b = StringBuilder()
        chunks(s) { str ->
            b.append(str.take(max - b.length))
            b.length < max
        }
        return b.toString()
    }

    /** Decodes exactly one string layer. Stream UTF-16 chunks without splitting surrogate pairs. */
    fun chunks(s: Span, deliver: (String) -> Boolean) {
        val string = s.kind == '"'
        val inner = if (string) Span(s.start + 1, s.end - 1, ' ') else s
        input(inner).bufferedReader(StandardCharsets.UTF_8).use { r ->
            val b = StringBuilder(4098)
            while (true) {
                val n = r.read()
                if (n < 0) break
                val c =
                    if (string && n == 92)
                        when (val e = r.read().toChar()) {
                            '"',
                            '\\',
                            '/' -> e
                            'b' -> '\b'
                            'f' -> '\u000c'
                            'n' -> '\n'
                            'r' -> '\r'
                            't' -> '\t'
                            'u' -> {
                                var cp = 0
                                repeat(4) { cp = cp * 16 + Character.digit(r.read().toChar(), 16) }
                                cp.toChar()
                            }
                            else -> invalid()
                        }
                    else n.toChar()
                b.append(c)
                if (b.length >= 4096 && !c.isHighSurrogate()) {
                    checkpoint()
                    if (!deliver(b.toString())) return
                    b.setLength(0)
                }
            }
            if (b.isNotEmpty()) deliver(b.toString())
        }
    }
}
