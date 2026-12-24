// Openmi OKLCH Palette Maker
package com.minetallest.openmi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.data.CustomPalette
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

private object Tone {
    private fun linear(c: Double) = if (c <= .04045) c / 12.92 else ((c + .055) / 1.055).pow(2.4)
    private fun gamma(c: Double) = if (c <= .0031308) 12.92 * c else 1.055 * c.pow(1 / 2.4) - .055

    fun lch(argb: Int): Pair<Double, Double> {
        val r = linear(((argb shr 16) and 255) / 255.0)
        val g = linear(((argb shr 8) and 255) / 255.0)
        val b = linear((argb and 255) / 255.0)
        val l = cbrt(.4122214708 * r + .5363325363 * g + .0514459929 * b)
        val m = cbrt(.2119034982 * r + .6806995451 * g + .1073969566 * b)
        val s = cbrt(.0883024619 * r + .2817188376 * g + .6299787005 * b)
        val a = 1.9779984951 * l - 2.4285922050 * m + .4505937099 * s
        val bb = .0259040371 * l + .7827717662 * m - .8086757660 * s
        return hypot(a, bb) to (Math.toDegrees(atan2(bb, a)) + 360) % 360
    }

    private fun rgb(lightness: Double, a: Double, b: Double): DoubleArray {
        val l = (lightness + .3963377774 * a + .2158037573 * b).let { it * it * it }
        val m = (lightness - .1055613458 * a - .0638541728 * b).let { it * it * it }
        val s = (lightness - .0894841775 * a - 1.2914855480 * b).let { it * it * it }
        return doubleArrayOf(
            4.0767416621 * l - 3.3077115913 * m + .2309699292 * s,
            -1.2684380046 * l + 2.6097574011 * m - .3413193965 * s,
            -.0041960863 * l - .7034186147 * m + 1.7076147010 * s,
        )
    }

    fun at(hue: Double, chroma: Double, tone: Double): Int {
        if (tone <= 0) return 0xFF000000.toInt()
        if (tone >= 100) return 0xFFFFFFFF.toInt()
        val y = if (tone > 8) ((tone + 16) / 116).pow(3) else tone / 903.2962962
        val ca = cos(Math.toRadians(hue))
        val sa = sin(Math.toRadians(hue))
        fun solve(c: Double): DoubleArray {
            var lo = 0.0
            var hi = 1.0
            var out = rgb(.5, c * ca, c * sa)
            repeat(22) {
                val mid = (lo + hi) / 2
                out = rgb(mid, c * ca, c * sa)
                if (.2126 * out[0] + .7152 * out[1] + .0722 * out[2] < y) lo = mid else hi = mid
            }
            return out
        }
        fun fits(p: DoubleArray) = p.all { it in -1e-4..1.0001 }
        var best = solve(chroma)
        if (!fits(best)) {
            best = solve(0.0)
            var lo = 0.0
            var hi = chroma
            repeat(14) {
                val mid = (lo + hi) / 2
                val p = solve(mid)
                if (fits(p)) {
                    best = p
                    lo = mid
                } else {
                    hi = mid
                }
            }
        }
        fun ch(v: Double) = (gamma(v.coerceIn(0.0, 1.0)) * 255).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(best[0]) shl 16) or (ch(best[1]) shl 8) or ch(best[2])
    }
}

private class Tonal(val hue: Double, val chroma: Double) {
    private val memo = HashMap<Int, Color>()
    fun t(n: Int) = memo.getOrPut(n) { Color(Tone.at(hue, chroma, n.toDouble())) }
}

private fun styled(c: Double, style: String) = when (style) {
    "soft" -> c * .55
    "vivid" -> if (c > .03) maxOf(c * 1.3, .15) else c
    else -> if (c > .03) maxOf(c, .1) else c
}.coerceAtMost(.32)

private val ErrorTones = Tonal(27.0, .18)

private fun build(cp: CustomPalette): Palette {
    val (c0, h) = Tone.lch(cp.primary)
    val pc = styled(c0, cp.style)
    val p = Tonal(h, pc)
    val s = cp.secondary?.let(Tone::lch)?.let { (c, hh) -> Tonal(hh, styled(c, cp.style) * .8) }
        ?: Tonal(h, (pc * .35).coerceAtMost(.06))
    val t = cp.tertiary?.let(Tone::lch)?.let { (c, hh) -> Tonal(hh, styled(c, cp.style)) }
        ?: Tonal((h + 60) % 360, pc * .8)
    val nk = when (cp.style) { "soft" -> .006; "vivid" -> .02; else -> .012 }.coerceAtMost(pc)
    val n = Tonal(h, nk)
    val nv = Tonal(h, nk * 2)
    val e = ErrorTones
    val light = lightColorScheme(
        primary = p.t(40), onPrimary = p.t(100), primaryContainer = p.t(90), onPrimaryContainer = p.t(10), inversePrimary = p.t(80),
        secondary = s.t(40), onSecondary = s.t(100), secondaryContainer = s.t(90), onSecondaryContainer = s.t(10),
        tertiary = t.t(40), onTertiary = t.t(100), tertiaryContainer = t.t(90), onTertiaryContainer = t.t(10),
        background = n.t(98), onBackground = n.t(10), surface = n.t(98), onSurface = n.t(10), surfaceVariant = nv.t(90), onSurfaceVariant = nv.t(30),
        surfaceTint = p.t(40), inverseSurface = n.t(20), inverseOnSurface = n.t(95), error = e.t(40), onError = e.t(100), errorContainer = e.t(90),
        onErrorContainer = e.t(10), outline = nv.t(50), outlineVariant = nv.t(80), scrim = Color.Black, surfaceBright = n.t(98), surfaceContainer = n.t(94),
        surfaceContainerHigh = n.t(92), surfaceContainerHighest = n.t(90), surfaceContainerLow = n.t(96), surfaceContainerLowest = n.t(100), surfaceDim = n.t(87),
        primaryFixed = p.t(90), primaryFixedDim = p.t(80), onPrimaryFixed = p.t(10), onPrimaryFixedVariant = p.t(30),
        secondaryFixed = s.t(90), secondaryFixedDim = s.t(80), onSecondaryFixed = s.t(10), onSecondaryFixedVariant = s.t(30),
        tertiaryFixed = t.t(90), tertiaryFixedDim = t.t(80), onTertiaryFixed = t.t(10), onTertiaryFixedVariant = t.t(30),
    )
    val dark = darkColorScheme(
        primary = p.t(80), onPrimary = p.t(20), primaryContainer = p.t(30), onPrimaryContainer = p.t(90), inversePrimary = p.t(40),
        secondary = s.t(80), onSecondary = s.t(20), secondaryContainer = s.t(30), onSecondaryContainer = s.t(90),
        tertiary = t.t(80), onTertiary = t.t(20), tertiaryContainer = t.t(30), onTertiaryContainer = t.t(90),
        background = n.t(6), onBackground = n.t(90), surface = n.t(6), onSurface = n.t(90), surfaceVariant = nv.t(30), onSurfaceVariant = nv.t(80),
        surfaceTint = p.t(80), inverseSurface = n.t(90), inverseOnSurface = n.t(20), error = e.t(80), onError = e.t(20), errorContainer = e.t(30),
        onErrorContainer = e.t(90), outline = nv.t(60), outlineVariant = nv.t(30), scrim = Color.Black, surfaceBright = n.t(24), surfaceContainer = n.t(12),
        surfaceContainerHigh = n.t(17), surfaceContainerHighest = n.t(22), surfaceContainerLow = n.t(10), surfaceContainerLowest = n.t(4), surfaceDim = n.t(6),
        primaryFixed = p.t(90), primaryFixedDim = p.t(80), onPrimaryFixed = p.t(10), onPrimaryFixedVariant = p.t(30),
        secondaryFixed = s.t(90), secondaryFixedDim = s.t(80), onSecondaryFixed = s.t(10), onSecondaryFixedVariant = s.t(30),
        tertiaryFixed = t.t(90), tertiaryFixedDim = t.t(80), onTertiaryFixed = t.t(10), onTertiaryFixedVariant = t.t(30),
    )
    val d = Tonal(h, (nk * 3).coerceAtMost(.04))
    val dv = Tonal(h, (nk * 4).coerceAtMost(.05))
    val dusk = dark.copy(
        background = d.t(12), surface = d.t(12), surfaceDim = d.t(12), surfaceBright = d.t(32),
        surfaceContainerLowest = d.t(8), surfaceContainerLow = d.t(15), surfaceContainer = d.t(18),
        surfaceContainerHigh = d.t(22), surfaceContainerHighest = d.t(26), surfaceVariant = d.t(26),
        onSurfaceVariant = dv.t(76), outlineVariant = dv.t(34),
    )
    val oled = dark.copy(
        background = Color.Black, surface = Color.Black, surfaceDim = Color.Black,
        surfaceContainerLowest = Color.Black, surfaceContainerLow = n.t(4), surfaceContainer = n.t(7),
        surfaceContainerHigh = n.t(10), surfaceContainerHighest = n.t(14), surfaceVariant = n.t(14), surfaceBright = n.t(20),
    )
    return Palette(cp.id, cp.name, light, dark, dusk, oled)
}

private val built = HashMap<CustomPalette, Palette>()

fun palette(id: String, custom: List<CustomPalette> = emptyList()): Palette =
    PALETTES.firstOrNull { it.id == id } ?: custom.firstOrNull { it.id == id }?.let(::customScheme) ?: PALETTES[0]

fun customScheme(cp: CustomPalette): Palette = synchronized(built) {
    if (built.size > 24) built.clear()
    built.getOrPut(cp) { build(cp) }
}

private val SEEDS = listOf(
    0xFF6366F1, 0xFF0EA5E9, 0xFF14B8A6, 0xFF22C55E, 0xFF84CC16, 0xFFEAB308,
    0xFFF97316, 0xFFEF4444, 0xFFEC4899, 0xFFA855F7, 0xFF92400E, 0xFF64748B,
).map { it.toInt() }

@Composable
fun PaletteMakerSheet(
    onSave: (CustomPalette) -> Unit,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val close = LocalSheetClose.current
    var name by rememberSaveable { mutableStateOf("My Palette") }
    var primary by rememberSaveable { mutableIntStateOf(SEEDS[0]) }
    var style by rememberSaveable { mutableStateOf("balanced") }
    var previewMode by rememberSaveable { mutableStateOf("dark") }

    val draft = remember(name, primary, style) {
        CustomPalette(
            id = "custom_${System.currentTimeMillis()}",
            name = name.trim().ifBlank { "Custom" },
            primary = primary,
            style = style,
        )
    }
    val previewPalette = remember(draft) { customScheme(draft) }
    val previewColors = remember(previewPalette, previewMode) { previewPalette.scheme(previewMode) }

    SheetTitle("Palette Maker", Sym.Palette, "Pick a seed color & style, preview in all 4 modes")
    Spacer(Modifier.height(12.dp))

    OutlinedTextField(
        value = name,
        onValueChange = { name = it.take(24) },
        label = { Text("Palette name") },
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(14.dp))

    Text("Seed Color", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(8.dp))
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SEEDS.forEach { argb ->
            val selected = primary == argb
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(argb))
                    .then(
                        if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                        else Modifier,
                    )
                    .springClick(CircleShape) { primary = argb },
                contentAlignment = Alignment.Center,
            ) {
                if (selected) Icon(Sym.Check, null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
    Spacer(Modifier.height(14.dp))

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("soft" to "Soft", "balanced" to "Balanced", "vivid" to "Vivid").forEach { (id, label) ->
            FilterChip(
                selected = style == id,
                onClick = { style = id },
                label = { Text(label) },
            )
        }
    }
    Spacer(Modifier.height(10.dp))

    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("light" to "Light", "dusk" to "Dusk", "dark" to "Dark", "oled" to "OLED").forEach { (id, label) ->
            FilterChip(
                selected = previewMode == id,
                onClick = { previewMode = id },
                label = { Text(label) },
            )
        }
    }
    Spacer(Modifier.height(12.dp))

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = previewColors.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, previewColors.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(previewColors.primary))
                Box(Modifier.size(28.dp).clip(CircleShape).background(previewColors.secondary))
                Box(Modifier.size(28.dp).clip(CircleShape).background(previewColors.tertiary))
                Spacer(Modifier.weight(1f))
                Surface(shape = CircleShape, color = previewColors.primaryContainer) {
                    Text(
                        "Openmi",
                        color = previewColors.onPrimaryContainer,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            Surface(shape = RoundedCornerShape(14.dp), color = previewColors.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "$ echo \"Expressive Material 3\"",
                    color = previewColors.onSurface,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
    }
    Spacer(Modifier.height(16.dp))

    CtaButton(
        text = "Save & Apply Palette",
        icon = Sym.Check,
        onClick = {
            onSave(draft)
            close()
        },
    )
}
