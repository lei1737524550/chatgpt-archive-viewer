package dev.cain.archive

data class Entry(
    val id: String,
    val parent: String?,
    val role: String?,
    val type: String?,
    val model: String?,
    val time: Double?,
    val auxiliary: Boolean,
    val raw: Span,
    val preview: String = "",
    val chars: Int = 0,
)

data class Version(
    val key: Long,
    val source: Long,
    val id: String,
    val title: String,
    val created: Double?,
    val updated: Double?,
    val current: String?,
    val count: Int,
    val raw: Span,
    val favorite: Boolean = false,
    val origins: String = "",
    val local: String = "",
)

data class Source(
    val key: Long,
    val name: String,
    val bytes: Long,
    val count: Int,
    val messages: Int,
    val isZip: Boolean = false,
    val parts: Int = 0,
    val files: Int = 0,
    val skipped: Int = 0,
)

data class Hit(val version: Version, val node: String?, val snippet: String, val page: Int = 0)

data class Filter(
    val query: String = "",
    val titleOnly: Boolean = false,
    val model: String = "",
    val role: String = "",
    val source: Long = 0,
    val since: Long? = null,
    val until: Long? = null,
    val favorites: Boolean = false,
    val created: Boolean = false,
)

class Tree(val nodes: List<Entry>, val current: String?) {
    val byId = nodes.associateBy { it.id }
    val children = nodes.groupBy { it.parent }
    val leaves = nodes.filter { children[it.id].isNullOrEmpty() }
    val defaultEnd =
        current?.takeIf(byId::containsKey) ?: leaves.lastOrNull()?.id ?: nodes.lastOrNull()?.id

    fun path(end: String?): List<Entry> {
        val seen = HashSet<String>()
        val items = ArrayList<Entry>()
        var node = byId[end]
        while (node != null && seen.add(node.id)) {
            items += node
            node = byId[node.parent]
        }
        return items.asReversed()
    }

    fun endThrough(id: String): String {
        if (path(defaultEnd).any { it.id == id }) return defaultEnd!!
        var tip = id
        val seen = HashSet<String>()
        while (seen.add(tip)) tip = children[tip]?.lastOrNull()?.id ?: break
        return tip
    }
}

/**
 * Common indexer for Android and host compatibility tests. The mapping key identifies a tree node.
 */
class ArchiveFormat(val json: JsonFile) {
    fun conversations(visit: (Span) -> Unit) {
        val root = json.root()
        when (root.kind) {
            '[' ->
                json.children(root) { _, v ->
                    require(v.kind == '{') { "Expected object" }
                    visit(v)
                    true
                }
            '{' -> visit(root)
            else -> throw IllegalArgumentException("Expected array")
        }
    }

    fun header(s: Span): Pair<Version, Span> {
        val f =
            json.fields(
                s,
                "conversation_id",
                "id",
                "title",
                "create_time",
                "update_time",
                "current_node",
                "mapping",
            )
        fun str(k: String) = json.scalar(f[k])
        val id = str("conversation_id") ?: str("id") ?: error("Missing ID")
        val mapping = f["mapping"]?.takeIf { it.kind == '{' } ?: error("Missing mapping")
        return Version(
            0,
            0,
            id,
            str("title") ?: "",
            str("create_time")?.toDoubleOrNull(),
            str("update_time")?.toDoubleOrNull(),
            str("current_node"),
            0,
            s,
        ) to mapping
    }

    fun entry(id: String, s: Span, emit: (String) -> Unit): Entry {
        val node = json.fields(s, "parent", "message")
        val message =
            json.fields(
                node["message"],
                "author",
                "content",
                "create_time",
                "metadata",
                "recipient",
            )
        val author = json.fields(message["author"], "role", "name")
        val meta =
            json.fields(
                message["metadata"],
                "model_slug",
                "is_visually_hidden_from_conversation",
                "attachments",
            )
        val content =
            json.fields(
                message["content"],
                "content_type",
                "parts",
                "text",
                "content",
                "thoughts",
                "result",
                "summary",
            )
        val type = json.scalar(content["content_type"])
        val role = json.scalar(author["role"])
        val recipient = json.scalar(message["recipient"])
        val auxiliary =
            role !in setOf("user", "assistant") ||
                type in
                    setOf(
                        "thoughts",
                        "reasoning_recap",
                        "reasoning_summary",
                        "code",
                        "execution_output",
                        "tool_call",
                        "tool_result",
                    ) ||
                json.scalar(meta["is_visually_hidden_from_conversation"]) == "true" ||
                (recipient != null && recipient != "all")
        val preview = StringBuilder()
        var length = 0
        fun write(text: String) {
            if (text.isEmpty()) return
            length += text.codePointCount(0, text.length)
            if (preview.length < 180) preview.append(text.take(180 - preview.length))
            emit(text)
        }
        fun section(v: Span?) {
            if (v == null || v.kind == 'n') return
            if (length > 0) write("\n")
            json.chunks(v) {
                write(it)
                true
            }
        }
        var hasImage = false
        json.children(content["parts"]) { _, part ->
            if (part.kind == '"') section(part)
            else {
                val p = json.fields(part, "text", "content_type", "asset_pointer", "name")
                if (
                    p["asset_pointer"] != null &&
                        json.scalar(p["content_type"]) == "image_asset_pointer"
                )
                    hasImage = true
                if (p.containsKey("text")) section(p["text"])
                else
                    write(
                        "\n[${json.scalar(p["content_type"]) ?: "attachment"} · ${json.scalar(p["name"] ?: p["asset_pointer"],200) ?: "…"}]"
                    )
            }
            true
        }
        for (k in listOf("text", "content", "result", "summary")) section(content[k])
        json.children(content["thoughts"]) { _, v ->
            if (v.kind == '"') section(v)
            else {
                val p = json.fields(v, "summary", "content")
                section(p["summary"])
                section(p["content"])
            }
            true
        }
        json.children(meta["attachments"]) { _, v ->
            val a = json.fields(v, "name", "mime_type", "size")
            write(
                "\n[attachment · ${listOfNotNull(json.scalar(a["name"]),json.scalar(a["mime_type"]),json.scalar(a["size"])?.plus(" B")).joinToString(" · ")}]"
            )
            true
        }
        if (length == 0 && role != null) write("[${type ?: "content"} · JSON]")
        return Entry(
            id,
            json.scalar(node["parent"]),
            role,
            type,
            json.scalar(meta["model_slug"]),
            json.scalar(message["create_time"])?.toDoubleOrNull(),
            auxiliary &&
                !(hasImage &&
                    role == "tool" &&
                    json.scalar(meta["is_visually_hidden_from_conversation"]) != "true"),
            s,
            preview.toString(),
            length,
        )
    }
}
