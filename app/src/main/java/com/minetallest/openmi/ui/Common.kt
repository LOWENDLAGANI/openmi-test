// Openmi Material 3 Expressive design system components
package com.minetallest.openmi.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.composed
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath
import com.minetallest.openmi.data.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.hypot

val LocalVm = staticCompositionLocalOf<MainViewModel?> { null }

@Composable
fun ErrorReportAction(message: String, context: String) {
    val vm = LocalVm.current ?: return
    TextButton(onClick = { vm.reportError(message, context) }) {
        Text("Report")
    }
}
val LocalSettings = compositionLocalOf { AppSettings() }
val LocalSheetClose = staticCompositionLocalOf<() -> Unit> { {} }

enum class WidthClass { COMPACT, MEDIUM, EXPANDED; val wide get() = this != COMPACT }

val LocalWidthClass = compositionLocalOf { WidthClass.COMPACT }

fun widthClassOf(w: Dp) = when {
    w < 600.dp -> WidthClass.COMPACT
    w < 840.dp -> WidthClass.MEDIUM
    else -> WidthClass.EXPANDED
}

/** Centres a single column on medium/expanded windows so cards never stretch into a ribbon. */
fun Modifier.adaptiveContentWidth(max: Dp = 840.dp) =
    fillMaxWidth().wrapContentWidth().widthIn(max = max).fillMaxWidth()

fun Modifier.readableWidth() = adaptiveContentWidth()

val Pill = CircleShape

/** Expressive press-squash tactile click modifier with expressive spatial spring + haptic tick. */
@Composable
fun Modifier.springClick(
    shape: Shape = RoundedCornerShape(20.dp),
    onLongClick: (() -> Unit)? = null,
    src: MutableInteractionSource = remember { MutableInteractionSource() },
    onClick: () -> Unit,
): Modifier {
    val vm = LocalVm.current
    val calm = LocalSettings.current.disableAnimations
    val base = if (calm) {
        this
    } else {
        val pressed by src.collectIsPressedAsState()
        val scale by animateFloatAsState(
            targetValue = if (pressed) 0.94f else 1f,
            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "spring_click",
        )
        this.graphicsLayer { scaleX = scale; scaleY = scale }
    }
    return base
        .clip(shape)
        .combinedClickable(
            interactionSource = src,
            indication = ripple(),
            onClick = {
                vm?.haptic(H.SELECTION)
                onClick()
            },
            onLongClick = onLongClick,
        )
}

/** Expressive rise-and-fade staggered entrance (plays once per item, survives lazy recycling). */
@Composable
fun Modifier.reveal(index: Int = 0): Modifier {
    if (index > 8 || LocalSettings.current.disableAnimations) return this
    var done by rememberSaveable { mutableStateOf(false) }
    if (done) return this
    val p = remember { Animatable(0f) }
    val spec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(Unit) {
        delay(index.coerceIn(0, 8) * 45L)
        p.animateTo(1f, spec)
        done = true
    }
    return graphicsLayer {
        alpha = p.value.coerceIn(0f, 1f)
        translationY = (1f - p.value) * 28.dp.toPx()
    }
}

/** Segmented vertical list corners: 20dp outer, 4dp inner. */
fun colShape(i: Int, n: Int) = RoundedCornerShape(
    topStart = if (i == 0) 20.dp else 4.dp,
    topEnd = if (i == 0) 20.dp else 4.dp,
    bottomEnd = if (i == n - 1) 20.dp else 4.dp,
    bottomStart = if (i == n - 1) 20.dp else 4.dp,
)

/** Side-by-side segmented corners: 20dp outer ends, 4dp inner ends. */
fun rowShape(i: Int, n: Int) = RoundedCornerShape(
    topStart = if (i == 0) 20.dp else 4.dp,
    topEnd = if (i == n - 1) 20.dp else 4.dp,
    bottomEnd = if (i == n - 1) 20.dp else 4.dp,
    bottomStart = if (i == 0) 20.dp else 4.dp,
)

/** Segmented list item: 20dp outer corners, 4dp inner corners, 2dp gap; selected row morphs fully round. */
@Composable
fun GroupItem(
    i: Int,
    n: Int,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val vm = LocalVm.current
    val spec = MaterialTheme.motionScheme.fastSpatialSpec<Dp>()
    val top by animateDpAsState(if (i == 0 || selected) 20.dp else 4.dp, spec, label = "gt")
    val bottom by animateDpAsState(if (i == n - 1 || selected) 20.dp else 4.dp, spec, label = "gb")
    val shape = RoundedCornerShape(top, top, bottom, bottom)
    val color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val m = modifier.fillMaxWidth().padding(bottom = 2.dp)
    if (onClick != null) {
        Surface(
            onClick = {
                vm?.haptic(H.SELECTION)
                onClick()
            },
            modifier = m,
            shape = shape,
            color = color,
        ) { content() }
    } else {
        Surface(modifier = m, shape = shape, color = color) { content() }
    }
}

/** M3 Expressive toggle button used for filter choices: tonal at rest, filled & squarer when checked. */
@Composable
fun Choice(
    on: Boolean,
    label: String,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    val vm = LocalVm.current
    val wide = LocalWidthClass.current.wide
    val ic: (@Composable () -> Unit)? = icon?.let {
        { Icon(it, null, Modifier.size(if (wide) 20.dp else ToggleButtonDefaults.IconSize)) }
    }
    if (!wide) {
        ToggleButton(
            checked = on,
            onCheckedChange = { vm?.haptic(H.SELECTION); onClick() },
            shapes = ToggleButtonDefaults.shapesFor(ToggleButtonDefaults.size),
            icon = ic,
        ) { Text(label, maxLines = 1) }
    } else {
        ToggleButton(
            checked = on,
            onCheckedChange = { vm?.haptic(H.SELECTION); onClick() },
            modifier = Modifier.heightIn(min = 48.dp),
            shapes = ToggleButtonDefaults.shapesFor(48.dp),
            contentPadding = PaddingValues(horizontal = 20.dp),
            icon = ic,
        ) { Text(label, maxLines = 1, style = MaterialTheme.typography.titleSmall) }
    }
}

/** Google Pixel / M3E Switch with Check/Close thumb icon and tactile haptic feedback. */
@Composable
fun PixelSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val vm = LocalVm.current
    Switch(
        checked = checked,
        onCheckedChange = {
            vm?.haptic(H.SELECTION)
            onCheckedChange(it)
        },
        modifier = modifier,
        thumbContent = {
            Icon(
                if (checked) Sym.Check else Sym.Close,
                contentDescription = null,
                modifier = Modifier.size(SwitchDefaults.IconSize),
            )
        },
    )
}

@Composable
fun SectionTitle(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleLargeEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        action?.invoke()
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String? = null,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(96.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialShapes.Cookie9Sided.toShape()),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMediumEmphasized, color = MaterialTheme.colorScheme.onSurface)
        if (!body.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) {
            Spacer(Modifier.height(18.dp))
            action()
        }
    }
}

@Composable
fun SheetTitle(title: String, icon: ImageVector? = null, subtitle: String? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Box(
                Modifier
                    .size(44.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, MaterialShapes.Cookie6Sided.toShape()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmallEmphasized, color = MaterialTheme.colorScheme.onSurface)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun OpenmiSheet(
    onDismiss: () -> Unit,
    dismissible: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val canHide by rememberUpdatedState(dismissible)
    val state = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || canHide },
    )
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = remember {
        {
            scope.launch { runCatching { state.hide() } }.invokeOnCompletion { dismiss() }
        }
    }
    ModalBottomSheet(
        onDismissRequest = { if (dismissible) onDismiss() },
        sheetState = state,
        sheetMaxWidth = 640.dp,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        CompositionLocalProvider(LocalSheetClose provides close) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
                    .navigationBarsPadding(),
                content = content,
            )
        }
    }
}

/** Medium (56dp) Material 3 Expressive CTA button with press-morphing shapes. */
@Composable
fun CtaButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    tonal: Boolean = false,
    loading: Boolean = false,
) {
    val vm = LocalVm.current
    val h = ButtonDefaults.MediumContainerHeight
    val content: @Composable RowScope.() -> Unit = {
        if (loading) {
            LoadingIndicator(Modifier.size(ButtonDefaults.iconSizeFor(h) + 8.dp), color = LocalContentColor.current)
        } else {
            icon?.let { Icon(it, null, Modifier.size(ButtonDefaults.iconSizeFor(h))) }
        }
        if (loading || icon != null) Spacer(Modifier.width(ButtonDefaults.iconSpacingFor(h)))
        Text(text, style = ButtonDefaults.textStyleFor(h), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    val m = modifier.fillMaxWidth().heightIn(min = h)
    val fire = { vm?.haptic(H.MEDIUM); onClick() }
    if (tonal) {
        FilledTonalButton(
            onClick = fire,
            modifier = m,
            enabled = enabled && !loading,
            shapes = ButtonDefaults.shapesFor(h),
            contentPadding = ButtonDefaults.contentPaddingFor(h),
            content = content,
        )
    } else {
        Button(
            onClick = fire,
            modifier = m,
            enabled = enabled && !loading,
            shapes = ButtonDefaults.shapesFor(h),
            contentPadding = ButtonDefaults.contentPaddingFor(h),
            content = content,
        )
    }
}

class MorphShape(private val morph: Morph, private val progress: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val p = morph.toPath(progress)
        p.transform(android.graphics.Matrix().apply { setScale(size.width, size.height) })
        return Outline.Generic(p.asComposePath())
    }
}

/** Hero blob: morphs to shapes[index] with the expressive slow spatial spring and a quarter turn. */
@Composable
fun MorphBlob(
    shapes: List<RoundedPolygon>,
    index: Int,
    size: Dp,
    color: Color,
    modifier: Modifier = Modifier,
    surfaceModifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    var from by remember { mutableIntStateOf(index) }
    var to by remember { mutableIntStateOf(index) }
    val prog = remember { Animatable(1f) }
    val spec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(index) {
        if (index != to) {
            from = to
            to = index
            prog.snapTo(0f)
            prog.animateTo(1f, spec)
        }
    }
    val morph = remember(from, to) { Morph(shapes[from % shapes.size], shapes[to % shapes.size]) }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        val mShape = MorphShape(morph, prog.value)
        Box(
            Modifier
                .matchParentSize()
                .graphicsLayer {
                    rotationZ = (to + prog.value - 1) * 90f
                    clip = surfaceModifier !== Modifier
                    shape = mShape
                }
                .background(color, mShape)
                .then(surfaceModifier),
        )
        content()
    }
}

val AI_ORB_SHAPES = listOf(
    MaterialShapes.Cookie9Sided,
    MaterialShapes.Sunny,
    MaterialShapes.Clover4Leaf,
    MaterialShapes.Gem,
    MaterialShapes.Flower,
    MaterialShapes.SoftBurst,
)

/** Continuously morphing expressive AI orb; speeds up while the agent is thinking or running tools. */
@Composable
fun AiOrb(
    size: Dp,
    fast: Boolean,
    modifier: Modifier = Modifier,
    icon: ImageVector = OpenmiLogoVector,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    val still = LocalSettings.current.disableAnimations
    var i by remember { mutableIntStateOf(0) }
    LaunchedEffect(fast, still) {
        if (!still) {
            while (true) {
                delay(if (fast) 650L else 2400L)
                i++
            }
        }
    }
    MorphBlob(AI_ORB_SHAPES, i, size, containerColor, modifier) {
        Icon(icon, null, Modifier.size(size * 0.5f), tint = contentColor)
    }
}

@Composable
fun tonal(c: Color): Pair<Color, Color> {
    val hsl = FloatArray(3).also { androidx.core.graphics.ColorUtils.colorToHSL(c.toArgb(), it) }
    val light = MaterialTheme.colorScheme.isLight
    return Color.hsl(hsl[0], (hsl[1] * .7f).coerceAtMost(.75f), if (light) .88f else .26f) to
        Color.hsl(hsl[0], hsl[1].coerceAtMost(.8f), if (light) .3f else .82f)
}

@Composable
fun TonalIcon(icon: ImageVector, c: Color, size: Dp = 40.dp) {
    val (bg, fg) = tonal(c)
    Box(Modifier.size(size).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * 0.55f), tint = fg)
    }
}

@Composable
fun SettingRow(
    i: Int,
    n: Int,
    icon: ImageVector,
    iconColor: Color,
    title: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    GroupItem(i, n, onClick = onClick) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TonalIcon(icon, iconColor)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(10.dp))
                trailing()
            } else if (onClick != null) {
                Icon(Sym.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Expressive snackbar card with MorphBlob icon badge. */
@Composable
fun OpenmiSnackbar(data: SnackbarData) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = cs.primaryContainer,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MorphBlob(listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Sunny), 0, 40.dp, cs.primary) {
                Icon(Sym.Info, null, Modifier.size(20.dp), tint = cs.onPrimary)
            }
            Text(
                data.visuals.message,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onPrimaryContainer,
                maxLines = 4,
            )
            data.visuals.actionLabel?.let { label ->
                FilledTonalButton(
                    onClick = { data.performAction() },
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = ButtonDefaults.ContentPadding,
                ) { Text(label, maxLines = 1) }
            }
            IconButton(onClick = { data.dismiss() }) {
                Icon(Sym.Close, "Dismiss", tint = cs.onPrimaryContainer)
            }
        }
    }
}

// region ThemeReveal circular sweep

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private suspend fun captureViewBitmap(view: View): ImageBitmap? {
    val w = view.width
    val h = view.height
    if (w <= 0 || h <= 0) return null
    val bmp = runCatching {
        android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    }.getOrNull() ?: return null
    if (Build.VERSION.SDK_INT >= 26) {
        val window = view.context.findActivity()?.window
        if (window != null) {
            val loc = IntArray(2).also(view::getLocationInWindow)
            val rect = android.graphics.Rect(loc[0], loc[1], loc[0] + w, loc[1] + h)
            val ok = suspendCancellableCoroutine<Boolean> { cont ->
                val handler = Handler(Looper.getMainLooper())
                runCatching {
                    PixelCopy.request(window, rect, bmp, { result ->
                        if (cont.isActive) cont.resumeWith(Result.success(result == PixelCopy.SUCCESS))
                    }, handler)
                }.onFailure { if (cont.isActive) cont.resumeWith(Result.success(false)) }
            }
            if (ok) return bmp.asImageBitmap()
            bmp.recycle()
            return null
        }
    }
    return runCatching {
        view.draw(android.graphics.Canvas(bmp))
        bmp.asImageBitmap()
    }.getOrElse { bmp.recycle(); null }
}

/** Theme switches as a circular reveal sweeping outward from the tap center. */
class ThemeReveal(
    private val view: View,
    private val scope: CoroutineScope,
    private val spec: AnimationSpec<Float>,
    private val instant: Boolean,
) {
    internal var snap by mutableStateOf<ImageBitmap?>(null)
    internal var origin by mutableStateOf(Offset.Zero)
    internal val progress = Animatable(0f)

    fun run(at: Offset, change: () -> Unit) {
        if (instant || snap != null || view.width <= 0 || view.height <= 0) return change()
        scope.launch {
            snap = runCatching { withTimeoutOrNull(120) { captureViewBitmap(view) } }.getOrNull()
            origin = at
            change()
            progress.snapTo(0f)
            if (snap != null) progress.animateTo(1f, spec)
            snap = null
        }
    }
}

val LocalThemeReveal = staticCompositionLocalOf<ThemeReveal?> { null }

@Composable
fun ThemeRevealHost(content: @Composable () -> Unit) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val spec = MaterialTheme.motionScheme.slowEffectsSpec<Float>()
    val instant = LocalSettings.current.disableAnimations
    val reveal = remember(view, instant) { ThemeReveal(view, scope, spec, instant) }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalThemeReveal provides reveal, content = content)
        reveal.snap?.let { img ->
            Canvas(Modifier.fillMaxSize()) {
                val r = reveal.progress.value * hypot(size.width, size.height) * 1.05f
                val hole = Path().apply { addOval(Rect(reveal.origin, r)) }
                clipPath(hole, ClipOp.Difference) { drawImage(img) }
            }
        }
    }
}

/** Center of this element in root coordinates, for circular reveal origins. */
fun Modifier.trackCenter(into: MutableState<Offset>) =
    onGloballyPositioned { into.value = it.boundsInRoot().center }

// endregion

// region Shared Element & Rolling Number Primitives

val LocalSharedTransitionScope = staticCompositionLocalOf<SharedTransitionScope?> { null }
val LocalAnimatedVisibilityScope = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }

/**
 * Safe shared-bounds transition modifier that connects matching keys across
 * AnimatedContent / AnimatedVisibility transitions while respecting disableAnimations.
 */
fun Modifier.openmiSharedBounds(key: String): Modifier = composed {
    if (LocalSettings.current.disableAnimations) return@composed this
    val shared = LocalSharedTransitionScope.current ?: return@composed this
    val vis = LocalAnimatedVisibilityScope.current ?: return@composed this
    with(shared) {
        this@composed.sharedBounds(
            sharedContentState = rememberSharedContentState(key = key),
            animatedVisibilityScope = vis,
        )
    }
}

/**
 * Safe shared-element transition modifier that connects matching keys across
 * AnimatedContent / AnimatedVisibility transitions while respecting disableAnimations.
 */
fun Modifier.openmiSharedElement(key: String): Modifier = composed {
    if (LocalSettings.current.disableAnimations) return@composed this
    val shared = LocalSharedTransitionScope.current ?: return@composed this
    val vis = LocalAnimatedVisibilityScope.current ?: return@composed this
    with(shared) {
        this@composed.sharedElement(
            sharedContentState = rememberSharedContentState(key = key),
            animatedVisibilityScope = vis,
        )
    }
}

/**
 * Odometer-style rolling number text for balances, prices, percentages, and live counters.
 * Animates each numeric digit vertically with M3 Expressive spring physics and tabular figures.
 */
@Composable
fun RollingNumberText(
    text: String,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
) {
    val instant = LocalSettings.current.disableAnimations
    val tabularStyle = remember(style) { style.copy(fontFeatureSettings = "tnum") }

    if (instant || text.none { it.isDigit() }) {
        Text(
            text = text,
            style = tabularStyle,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }

    val spatial = MaterialTheme.motionScheme.fastSpatialSpec<IntOffset>()
    val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        text.forEachIndexed { idx, ch ->
            if (ch.isDigit()) {
                val keyIdx = text.length - 1 - idx
                key(keyIdx) {
                    AnimatedContent(
                        targetState = ch,
                        transitionSpec = {
                            val up = targetState >= initialState
                            val enterSlide = slideInVertically(spatial) { h -> if (up) h else -h }
                            val exitSlide = slideOutVertically(spatial) { h -> if (up) -h else h }
                            (enterSlide + fadeIn(effects)) togetherWith (exitSlide + fadeOut(effects))
                        },
                        label = "roll_digit_$keyIdx",
                    ) { digit ->
                        Text(
                            text = digit.toString(),
                            style = tabularStyle,
                            color = color,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            } else {
                Text(
                    text = ch.toString(),
                    style = tabularStyle,
                    color = color,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

// endregion

