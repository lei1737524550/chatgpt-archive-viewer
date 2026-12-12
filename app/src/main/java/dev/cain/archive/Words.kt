package dev.cain.archive

import android.content.Context
import android.content.res.Configuration
import android.text.format.Formatter
import androidx.compose.runtime.compositionLocalOf
import java.text.*
import java.util.*

val LocalWords = compositionLocalOf<Words> { error("Locale missing") }

class Words(val context: Context) {
    private val res = context.resources
    private val locale = res.configuration.locales[0]

    operator fun invoke(id: Int, vararg args: Any): String = res.getString(id, *args)

    fun num(value: Number): String = NumberFormat.getIntegerInstance(locale).format(value)

    fun plural(id: Int, value: Number): String =
        res.getQuantityString(
            id,
            value.toLong().coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            num(value),
        )

    fun bytes(n: Long) = Formatter.formatFileSize(context, n)

    fun stamp(s: Double?, time: Boolean = false): String {
        if (s == null) return invoke(R.string.absent)
        val format =
            if (time) DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM, locale)
            else DateFormat.getDateInstance(DateFormat.MEDIUM, locale)
        return format.format(Date((s * 1000).toLong()))
    }

    fun role(n: Entry) =
        when {
            n.type in setOf("thoughts", "reasoning_recap", "reasoning_summary") ->
                invoke(R.string.reasoning)
            n.role == "tool" ||
                n.type in setOf("code", "execution_output", "tool_result", "tool_call") ->
                invoke(R.string.tools)
            else -> role(n.role)
        }

    fun role(name: String?) =
        when (name) {
            "user" -> invoke(R.string.you)
            "assistant" -> invoke(R.string.gpt)
            "system" -> invoke(R.string.system)
            "tool" -> invoke(R.string.tools)
            null -> invoke(R.string.structural)
            else -> name
        }

    fun stage(s: Stage) =
        invoke(
            when (s) {
                Stage.DISCOVER -> R.string.discover
                Stage.COPY -> R.string.copy_file
                Stage.VERIFY -> R.string.verify
                Stage.UNPACK -> R.string.unpack
                Stage.RELATIONS -> R.string.relate
                Stage.INDEX -> R.string.indexing
                Stage.DUPLICATE -> R.string.duplicate
                Stage.FINISHED -> R.string.finished
            }
        )

    fun issue(i: ImportIssue) =
        invoke(
            when (i) {
                ImportIssue.DAMAGED -> R.string.damaged
                ImportIssue.UNSAFE -> R.string.unsafe
                ImportIssue.LIMIT -> R.string.limit
                ImportIssue.NO_DATA -> R.string.no_data
                ImportIssue.FORMAT -> R.string.bad_data
                ImportIssue.SPACE -> R.string.no_space
            }
        )

    companion object {
        fun localized(base: Context, language: String): Words {
            val config = Configuration(base.resources.configuration)
            when (language) {
                "zh" -> config.setLocale(Locale.SIMPLIFIED_CHINESE)
                "en" -> config.setLocale(Locale.US)
            }
            return Words(base.createConfigurationContext(config))
        }

        fun saved(context: Context) =
            localized(
                context,
                context.getSharedPreferences("display", 0).getString("language", "").orEmpty(),
            )
    }
}
