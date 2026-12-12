package dev.cain.archive

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily

/** The 29+ fallback chain keeps Latin and simplified Chinese consistent across OEM themes. */
@RequiresApi(29)
private fun bilingualTypeface(context: Context): Typeface {
    fun family(id: Int): android.graphics.fonts.FontFamily {
        val regular =
            android.graphics.fonts.Font.Builder(context.resources, id)
                .setFontVariationSettings("'wght' 400")
                .setWeight(400)
                .build()
        val bold =
            android.graphics.fonts.Font.Builder(context.resources, id)
                .setFontVariationSettings("'wght' 700")
                .setWeight(700)
                .build()
        return android.graphics.fonts.FontFamily.Builder(regular).addFont(bold).build()
    }
    return Typeface.CustomFallbackBuilder(family(R.font.archive_roboto))
        .addCustomFallback(family(R.font.archive_noto_sc))
        .setSystemFallback("sans-serif")
        .build()
}

@Composable
fun archiveTypography(): Typography {
    val context = LocalContext.current
    return remember(context) {
        val family =
            if (Build.VERSION.SDK_INT >= 29) FontFamily(bilingualTypeface(context))
            else FontFamily.SansSerif
        val base = Typography()
        base.copy(
            displayLarge = base.displayLarge.copy(fontFamily = family),
            displayMedium = base.displayMedium.copy(fontFamily = family),
            displaySmall = base.displaySmall.copy(fontFamily = family),
            headlineLarge = base.headlineLarge.copy(fontFamily = family),
            headlineMedium = base.headlineMedium.copy(fontFamily = family),
            headlineSmall = base.headlineSmall.copy(fontFamily = family),
            titleLarge = base.titleLarge.copy(fontFamily = family),
            titleMedium = base.titleMedium.copy(fontFamily = family),
            titleSmall = base.titleSmall.copy(fontFamily = family),
            bodyLarge = base.bodyLarge.copy(fontFamily = family),
            bodyMedium = base.bodyMedium.copy(fontFamily = family),
            bodySmall = base.bodySmall.copy(fontFamily = family),
            labelLarge = base.labelLarge.copy(fontFamily = family),
            labelMedium = base.labelMedium.copy(fontFamily = family),
            labelSmall = base.labelSmall.copy(fontFamily = family),
        )
    }
}
