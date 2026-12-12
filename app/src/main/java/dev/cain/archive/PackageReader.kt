package dev.cain.archive

import java.io.*
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipException
import java.util.zip.ZipFile

enum class Stage {
    DISCOVER,
    COPY,
    VERIFY,
    UNPACK,
    RELATIONS,
    INDEX,
    DUPLICATE,
    FINISHED,
}

data class Step(
    val stage: Stage,
    val done: Long = 0,
    val size: Long = 0,
    val item: Int = 0,
    val items: Int = 0,
    val conversations: Int = 0,
    val member: String = "",
)

enum class ImportIssue {
    DAMAGED,
    UNSAFE,
    LIMIT,
    NO_DATA,
    FORMAT,
    SPACE,
}

class PackageError(val reason: ImportIssue) : IOException(reason.name)

data class Member(
    val path: String,
    val local: String,
    val bytes: Long,
    val hash: String,
    val mime: String,
) {
    val base
        get() = path.substringAfterLast('/')
}

data class BundleIndex(
    val digest: String,
    val bytes: Long,
    val zip: Boolean,
    val parts: List<Member>,
    val sidecars: List<Member>,
    val binaries: List<Member>,
    val skipped: Int,
)

private val hexDigits = "0123456789abcdef"

private fun MessageDigest.finish() = buildString {
    for (b in digest()) {
        val v = b.toInt() and 255
        append(hexDigits[v shr 4])
        append(hexDigits[v and 15])
    }
}

private const val MiB = 1024L * 1024L

/**
 * SAF streams may be pipes. Stage one random-access copy and emit only private, generated
 * basenames.
 */
class PackageReader(
    private val folder: File,
    private val check: () -> Unit,
    private val notify: (Step) -> Unit,
) {
    private val buffer = ByteArray(65536)
    private val sideNames =
        setOf(
            "conversation_asset_file_names.json",
            "conversation_summaries.json",
            "sectioned_conversations.json",
            "shared_conversations.json",
            "group_chats.json",
            "message_feedback.json",
            "library_files.json",
            "export_manifest.json",
            "index.html",
        )
    private val shards = Regex("""conversations(?:[-_].+)?\.json""", RegexOption.IGNORE_CASE)

    private fun guard(ok: Boolean, issue: ImportIssue = ImportIssue.LIMIT) {
        if (!ok) throw PackageError(issue)
    }

    private fun transfer(
        input: InputStream,
        dest: File,
        expected: Long?,
        crc: Long?,
        tick: (Long) -> Unit,
    ): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val crc32 = CRC32()
        var size = 0L
        dest.outputStream().buffered().use { out ->
            while (true) {
                check()
                val n = input.read(buffer)
                if (n < 0) break
                size += n
                if (expected != null) guard(size <= expected, ImportIssue.DAMAGED)
                if (size % (8 * MiB) < n) guard(folder.usableSpace > 16 * MiB, ImportIssue.SPACE)
                out.write(buffer, 0, n)
                hash.update(buffer, 0, n)
                if (crc != null) crc32.update(buffer, 0, n)
                tick(size)
            }
        }
        if (expected != null) guard(size == expected && crc32.value == crc, ImportIssue.DAMAGED)
        return hash.finish()
    }

    fun read(
        input: InputStream,
        declared: Long,
        name: String,
        duplicate: (String, Boolean) -> Boolean,
    ): BundleIndex? {
        val staged = File(folder, "incoming")
        val digest = transfer(input, staged, null, null) { notify(Step(Stage.COPY, it, declared)) }
        val size = staged.length()
        val zip = staged.inputStream().buffered().use { it.read() == 80 && it.read() == 75 }
        if (duplicate(digest, zip)) {
            notify(Step(Stage.DUPLICATE))
            return null
        }
        if (!zip) {
            if (name.endsWith(".zip", true)) throw PackageError(ImportIssue.DAMAGED)
            val file = File(folder, "p0")
            if (!staged.renameTo(file)) throw IOException()
            return BundleIndex(
                digest,
                size,
                false,
                listOf(Member(name, file.name, size, digest, "application/json")),
                emptyList(),
                emptyList(),
                0,
            )
        }
        notify(Step(Stage.VERIFY))
        return try {
            validateDirectorySize(staged)
            val parts = mutableListOf<Member>()
            val aux = mutableListOf<Member>()
            val media = mutableListOf<Member>()
            var skipped = 0
            ZipFile(staged).use { archive ->
                val names = HashSet<String>()
                val supported = ArrayList<Pair<java.util.zip.ZipEntry, Char>>()
                var budget = 0L
                val entries = archive.entries()
                while (entries.hasMoreElements()) {
                    check()
                    guard(names.size < 150000)
                    val e = entries.nextElement()
                    val path = e.name.replace('\\', '/')
                    guard(
                        path.length <= 4096 &&
                            path.isNotBlank() &&
                            !path.startsWith('/') &&
                            !Regex("""^[a-zA-Z]:""").containsMatchIn(path) &&
                            path.split('/').none { it == ".." || it == "." } &&
                            '\u0000' !in path &&
                            names.add(path),
                        ImportIssue.UNSAFE,
                    )
                    if (e.isDirectory) continue
                    val leaf = path.substringAfterLast('/').lowercase(Locale.ROOT)
                    val kind =
                        when {
                            path.split('/').any { it.equals("sites", true) || it == "__MACOSX" } ->
                                null
                            shards.matches(leaf) -> 'p'
                            leaf in sideNames -> 's'
                            leaf.startsWith("file-") ||
                                leaf.startsWith("file_") ||
                                leaf.startsWith("libfile_") ||
                                leaf.substringAfterLast('.') in mediaExtensions -> 'b'
                            else -> null
                        }
                    if (kind == null || leaf == "third_party_notices.txt") {
                        skipped++
                        continue
                    }
                    guard(e.size >= 0 && e.compressedSize >= 0 && e.crc >= 0, ImportIssue.DAMAGED)
                    guard(
                        e.size <= 65536 * MiB &&
                            (e.size <= 4 * MiB || e.size / maxOf(1L, e.compressedSize) <= 250)
                    )
                    budget += e.size
                    guard(budget <= 262144 * MiB)
                    supported += e to kind
                }
                guard(budget + 32 * MiB < folder.usableSpace, ImportIssue.SPACE)
                var done = 0L
                supported.forEachIndexed { i, (e, kind) ->
                    check()
                    val f = File(folder, "$kind$i")
                    val path = e.name.replace('\\', '/')
                    val hash =
                        archive.getInputStream(e).use { stream ->
                            transfer(stream, f, e.size, e.crc) { n ->
                                notify(
                                    Step(
                                        Stage.UNPACK,
                                        done + n,
                                        budget,
                                        i + 1,
                                        supported.size,
                                        member = path,
                                    )
                                )
                            }
                        }
                    done += e.size
                    val type =
                        when (kind) {
                            'b' -> detectFile(f)
                            's' ->
                                if (path.endsWith(".html", true)) "text/html"
                                else "application/json"
                            else -> "application/json"
                        }
                    val m = Member(path, f.name, e.size, hash, type)
                    when (kind) {
                        'b' -> media += m
                        's' -> aux += m
                        else -> parts += m
                    }
                }
            }
            staged.delete()
            BundleIndex(digest, size, true, parts, aux, media, skipped)
        } catch (e: ZipException) {
            throw PackageError(ImportIssue.DAMAGED)
        } catch (e: EOFException) {
            throw PackageError(ImportIssue.DAMAGED)
        }
    }

    // Bound the central directory before ZipFile can allocate per-entry objects. ZIP64 offsets stay
    // Long.
    private fun validateDirectorySize(f: File) =
        RandomAccessFile(f, "r").use { r ->
            val tail = ByteArray(minOf(f.length(), 65557L).toInt())
            val start = f.length() - tail.size
            r.seek(start)
            r.readFully(tail)
            fun little(b: ByteArray, i: Int, n: Int): Long {
                var v = 0L
                for (k in n - 1 downTo 0) v = (v shl 8) or (b[i + k].toLong() and 255L)
                return v
            }
            val at =
                (tail.size - 22 downTo 0).firstOrNull {
                    little(tail, it, 4) == 0x06054b50L &&
                        it + 22 + little(tail, it + 20, 2) == tail.size.toLong()
                } ?: throw PackageError(ImportIssue.DAMAGED)
            var count = little(tail, at + 10, 2)
            var bytes = little(tail, at + 12, 4)
            var off = little(tail, at + 16, 4)
            if (count == 65535L || bytes == 0xffffffffL || off == 0xffffffffL) {
                guard(start + at >= 20, ImportIssue.DAMAGED)
                val locator = ByteArray(20)
                r.seek(start + at - 20)
                r.readFully(locator)
                guard(little(locator, 0, 4) == 0x07064b50L, ImportIssue.DAMAGED)
                val zpos = little(locator, 8, 8)
                guard(zpos in 0..f.length() - 56, ImportIssue.DAMAGED)
                val header = ByteArray(56)
                r.seek(zpos)
                r.readFully(header)
                guard(little(header, 0, 4) == 0x06064b50L, ImportIssue.DAMAGED)
                count = little(header, 32, 8)
                bytes = little(header, 40, 8)
                off = little(header, 48, 8)
            }
            guard(count in 0..150000L && bytes in 0..64 * MiB)
            guard(off in 0..f.length() - bytes, ImportIssue.DAMAGED)
        }
}

private val mediaExtensions =
    setOf(
        "dat",
        "png",
        "gif",
        "jpeg",
        "jpg",
        "webp",
        "heic",
        "avif",
        "pdf",
        "mp3",
        "aac",
        "m4a",
        "ogg",
        "wav",
        "mp4",
        "mov",
        "webm",
        "docx",
        "xlsx",
        "pptx",
        "flac",
        "zip",
        "7z",
        "txt",
    )

fun detectFile(file: File): String {
    val b = ByteArray(8192)
    val n = file.inputStream().use { it.read(b) }
    if (n <= 0) return "application/octet-stream"
    val text = String(b, 0, n, Charsets.ISO_8859_1)
    fun isAt(tag: String, at: Int = 0) = text.startsWith(tag, at)
    fun sig(vararg bytes: Int) =
        n >= bytes.size && bytes.indices.all { (b[it].toInt() and 255) == bytes[it] }
    return when {
        sig(137, 80, 78, 71, 13, 10, 26, 10) -> "image/png"
        sig(255, 216, 255) -> "image/jpeg"
        isAt("GIF89a") || isAt("GIF87a") -> "image/gif"
        isAt("RIFF") && isAt("WEBP", 8) -> "image/webp"
        isAt("BM") -> "image/bmp"
        isAt("%PDF-") -> "application/pdf"
        isAt("RIFF") && isAt("WAVE", 8) -> "audio/wav"
        isAt("RIFF") && isAt("AVI ", 8) -> "video/x-msvideo"
        isAt("fLaC") -> "audio/flac"
        isAt("OggS") -> if (text.contains("theora")) "video/ogg" else "audio/ogg"
        isAt("ID3") || sig(255, 251) || sig(255, 243) || sig(255, 242) -> "audio/mpeg"
        sig(255, 241) || sig(255, 249) -> "audio/aac"
        isAt("ftyp", 4) ->
            when (text.drop(8).take(4)) {
                "avif",
                "avis" -> "image/avif"
                "heic",
                "heix",
                "mif1" -> "image/heif"
                "M4A ",
                "M4B " -> "audio/mp4"
                "qt  " -> "video/quicktime"
                else -> "video/mp4"
            }
        sig(26, 69, 223, 163) -> if ("webm" in text) "video/webm" else "video/x-matroska"
        sig(80, 75, 3, 4) || sig(80, 75, 5, 6) ->
            when {
                "word/" in text ->
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "xl/" in text -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                "ppt/" in text ->
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                else -> "application/zip"
            }
        sig(55, 122, 188, 175, 39, 28) -> "application/x-7z-compressed"
        isAt("Rar!") -> "application/vnd.rar"
        sig(31, 139) -> "application/gzip"
        sig(208, 207, 17, 224, 161, 177, 26, 225) -> "application/x-ole-storage"
        text.none { it.code < 9 || it.code in 14..31 } &&
            '\uFFFD' !in String(b, 0, n, Charsets.UTF_8) -> "text/plain"
        else -> "application/octet-stream"
    }
}
