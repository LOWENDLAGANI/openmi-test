// Openmi Material 3 Expressive theme system
package com.minetallest.openmi.ui

import android.app.Activity
import android.content.Context
import android.os.Build
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.core.view.WindowCompat
import com.minetallest.openmi.data.AppSettings
import com.minetallest.openmi.data.CustomPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

val Safe = Color(0xFF10B981)
val Caution = Color(0xFFF59E0B)

val OPENMI_FONTS: List<Pair<String, String>> = listOf(
    "spaceGrotesk" to "Space Grotesk",
    "outfit" to "Outfit",
    "plusJakarta" to "Plus Jakarta Sans",
    "inter" to "Inter",
    "dmSans" to "DM Sans",
    "manrope" to "Manrope",
    "poppins" to "Poppins",
    "rubik" to "Rubik",
    "nunitoSans" to "Nunito Sans",
    "jetbrains" to "JetBrains Mono",
    "systemDefault" to "System Default",
)

fun previewScheme(theme: String, paletteId: String, custom: List<CustomPalette> = emptyList()): ColorScheme =
    palette(paletteId, custom).scheme(theme)

private fun ColorScheme.dusk(): ColorScheme {
    fun l(c: Color, k: Float) = lerp(c, onSurface, k)
    return copy(
        background = l(surface, .07f),
        surface = l(surface, .07f),
        surfaceDim = l(surface, .07f),
        surfaceContainerLowest = l(surfaceContainerLowest, .05f),
        surfaceContainerLow = l(surfaceContainerLow, .08f),
        surfaceContainer = l(surfaceContainer, .08f),
        surfaceContainerHigh = l(surfaceContainerHigh, .09f),
        surfaceContainerHighest = l(surfaceContainerHighest, .1f),
        surfaceVariant = l(surfaceVariant, .1f),
        surfaceBright = l(surfaceBright, .1f),
    )
}

object Fonts {
    private val http by lazy { OkHttpClient() }
    private val weights = listOf(400, 500, 600, 700)

    @OptIn(ExperimentalTextApi::class)
    private fun family(files: List<Pair<Int, File>>) = FontFamily(
        files.map { (w, f) ->
            if (Build.VERSION.SDK_INT >= 26) {
                Font(f, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
            } else {
                Font(f, FontWeight(w))
            }
        },
    )

    fun cached(ctx: Context, id: String): FontFamily? = when (id) {
        "systemDefault" -> FontFamily.Default
        else -> weights.map { it to File(ctx.filesDir, "fonts/${id}_$it.ttf") }
            .takeIf { l -> l.all { it.second.length() > 0 } }
            ?.let(::family)
    }

    suspend fun load(ctx: Context, id: String): FontFamily? = withContext(Dispatchers.IO) {
        runCatching {
            if (id == "systemDefault") return@runCatching FontFamily.Default
            val name = OPENMI_FONTS.firstOrNull { it.first == id }?.second ?: return@runCatching null
            val dir = File(ctx.filesDir, "fonts").apply { mkdirs() }
            val cached = weights.map { it to File(dir, "${id}_$it.ttf") }
            if (cached.all { it.second.length() > 0 }) return@runCatching family(cached)
            val css = http.newCall(
                Request.Builder()
                    .url("https://fonts.googleapis.com/css2?family=${name.replace(' ', '+')}:wght@${weights.joinToString(";")}")
                    .build(),
            ).execute().use { it.body.string() }
            val urls = Regex("""font-weight:\s*(\d+);[\s\S]*?url\((https://[^)]+\.ttf)\)""")
                .findAll(css)
                .associate { it.groupValues[1].toInt() to it.groupValues[2] }
            val got = weights.mapNotNull { w ->
                val u = urls[w] ?: urls.values.firstOrNull() ?: return@mapNotNull null
                val f = File(dir, "${id}_$w.ttf")
                if (f.length() == 0L) {
                    http.newCall(Request.Builder().url(u).build()).execute().use { r ->
                        r.body.byteStream().use { i -> f.outputStream().use { i.copyTo(it) } }
                    }
                }
                w to f
            }
            got.takeIf { it.isNotEmpty() }?.let(::family)
        }.getOrNull()
    }
}

val LocalFontScale = compositionLocalOf { 1f }

private fun TextStyle.f(ff: FontFamily?, scale: Float = 1f): TextStyle {
    var out = if (ff == null) this else copy(fontFamily = ff)
    if (scale != 1f) {
        out = out.copy(
            fontSize = if (out.fontSize.isSp) out.fontSize * scale else out.fontSize,
            lineHeight = if (out.lineHeight.isSp) out.lineHeight * scale else out.lineHeight,
        )
    }
    return out
}

private fun buildTypography(ff: FontFamily?, scale: Float = 1f) = Typography().run {
    Typography(
        displayLarge.f(ff, scale), displayMedium.f(ff, scale), displaySmall.f(ff, scale),
        headlineLarge.f(ff, scale), headlineMedium.f(ff, scale), headlineSmall.f(ff, scale),
        titleLarge.f(ff, scale), titleMedium.f(ff, scale), titleSmall.f(ff, scale),
        bodyLarge.f(ff, scale), bodyMedium.f(ff, scale), bodySmall.f(ff, scale),
        labelLarge.f(ff, scale), labelMedium.f(ff, scale), labelSmall.f(ff, scale),
        displayLargeEmphasized.f(ff, scale), displayMediumEmphasized.f(ff, scale), displaySmallEmphasized.f(ff, scale),
        headlineLargeEmphasized.f(ff, scale), headlineMediumEmphasized.f(ff, scale), headlineSmallEmphasized.f(ff, scale),
        titleLargeEmphasized.f(ff, scale), titleMediumEmphasized.f(ff, scale), titleSmallEmphasized.f(ff, scale),
        bodyLargeEmphasized.f(ff, scale), bodyMediumEmphasized.f(ff, scale), bodySmallEmphasized.f(ff, scale),
        labelLargeEmphasized.f(ff, scale), labelMediumEmphasized.f(ff, scale), labelSmallEmphasized.f(ff, scale),
    )
}

private object InstantMotion : MotionScheme {
    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = snap()
    override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = snap()
}

@Composable
fun OpenmiTheme(s: AppSettings, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val follow = s.theme == "system" && !s.isOled
    val theme = when {
        follow -> if (isSystemInDarkTheme()) "dark" else "light"
        s.isOled -> "oled"
        else -> s.theme
    }
    val dyn = s.materialYouEnabled && Build.VERSION.SDK_INT >= 31
    val colors = remember(theme, dyn, s.palette, s.customPalettes) {
        if (!dyn) {
            palette(s.palette, s.customPalettes).scheme(theme)
        } else {
            val base = if (theme == "light") dynamicLightColorScheme(ctx) else dynamicDarkColorScheme(ctx)
            when (theme) {
                "oled" -> base.copy(
                    background = Color.Black,
                    surface = Color.Black,
                    surfaceDim = Color.Black,
                    surfaceContainerLowest = Color.Black,
                    surfaceContainerLow = lerp(Color.Black, base.surfaceContainerLow, .5f),
                )
                "dusk" -> base.dusk()
                else -> base
            }
        }
    }
    val first = remember(s.appFont) { Fonts.cached(ctx, s.appFont) }
    val ff by produceState(first, s.appFont) { value = Fonts.load(ctx, s.appFont) }
    val fontScale = (s.fontScale.takeIf { it.isFinite() } ?: 1f).coerceIn(0.80f, 1.35f)
    val type = remember(ff, fontScale) { buildTypography(ff, fontScale) }
    val motion = remember(s.disableAnimations) {
        if (s.disableAnimations) InstantMotion else MotionScheme.expressive()
    }

    val view = LocalView.current
    val light = colors.isLight
    if (!view.isInEditMode) {
        SideEffect {
            (view.context as? Activity)?.window?.let { w ->
                WindowCompat.getInsetsController(w, view).run {
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
            }
        }
    }
    CompositionLocalProvider(LocalFontScale provides fontScale) {
        MaterialExpressiveTheme(
            colorScheme = colors,
            motionScheme = motion,
            typography = type,
            content = content,
        )
    }
}

val ColorScheme.isLight: Boolean get() = background.luminanceApprox() > .5f
private fun Color.luminanceApprox() = .299f * red + .587f * green + .114f * blue
