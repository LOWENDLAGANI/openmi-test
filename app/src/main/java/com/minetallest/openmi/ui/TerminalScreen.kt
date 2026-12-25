package com.minetallest.openmi.ui

import android.content.Context
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.minetallest.openmi.termux.BootstrapState
import com.minetallest.openmi.termux.DevPackState
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient

@Composable
fun TerminalScreen(
    vm: MainViewModel,
    bottomPadding: Dp = 0.dp,
) {
    val cs = MaterialTheme.colorScheme
    val s by vm.settings.collectAsState()
    val bootstrapState by vm.bootstrapState.collectAsState()
    val devPackState by vm.devPackState.collectAsState()
    val svc by vm.terminalService.collectAsState()
    val sessions by (svc?.sessions ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyList()) }).collectAsState()
    val activeIdx by (svc?.activeSessionIndex ?: remember { kotlinx.coroutines.flow.MutableStateFlow(0) }).collectAsState()

    var ctrlSticky by remember { mutableStateOf(false) }
    var altSticky by remember { mutableStateOf(false) }
    var terminalViewRef by remember { mutableStateOf<TerminalView?>(null) }

    val activeSession = sessions.getOrNull(activeIdx.coerceIn(0, (sessions.size - 1).coerceAtLeast(0)))

    // Wire service output refresh to TerminalView
    DisposableEffect(svc, terminalViewRef) {
        svc?.onSessionChangedCallback = {
            terminalViewRef?.post { terminalViewRef?.onScreenUpdated() }
        }
        onDispose {
            svc?.onSessionChangedCallback = null
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0B0F))
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(bottom = bottomPadding),
    ) {
        // Expressive Session & Toolbar Header
        Surface(color = cs.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val fxColor = MaterialTheme.motionScheme.defaultEffectsSpec<Color>()
                    sessions.forEachIndexed { idx, sess ->
                        val selected = idx == activeIdx
                        val pillBg by animateColorAsState(if (selected) cs.primaryContainer else cs.surfaceContainerHigh, fxColor, label = "tab_bg")
                        val pillFg by animateColorAsState(if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant, fxColor, label = "tab_fg")
                        Row(
                            Modifier
                                .springClick(Pill) { svc?.selectSession(idx) }
                                .background(pillBg)
                                .padding(start = 12.dp, end = if (sessions.size > 1) 6.dp else 12.dp, top = 7.dp, bottom = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Sym.Terminal, null, tint = pillFg, modifier = Modifier.size(14.dp))
                            Text(
                                sess.mSessionName ?: "Shell ${idx + 1}",
                                style = MaterialTheme.typography.labelMediumEmphasized,
                                color = pillFg,
                            )
                            if (sessions.size > 1) {
                                IconButton(
                                    onClick = { vm.haptic(H.LIGHT); svc?.closeSession(idx) },
                                    modifier = Modifier.size(18.dp),
                                ) {
                                    Icon(Sym.Close, "Close", tint = pillFg, modifier = Modifier.size(13.dp))
                                }
                            }
                        }
                    }

                    FilledTonalIconButton(
                        onClick = {
                            vm.haptic(H.LIGHT)
                            svc?.createSession(cwd = vm.activeWorkspaceDir().absolutePath)
                        },
                        shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(Sym.Add, "New Shell", modifier = Modifier.size(17.dp))
                    }
                }

                // Font zoom controls
                IconButton(
                    onClick = {
                        vm.haptic(H.SELECTION)
                        vm.updateSettings { it.copy(terminalFontSizeSp = (it.terminalFontSizeSp - 1).coerceAtLeast(9)) }
                    },
                    modifier = Modifier.size(32.dp),
                ) {
                    Text("A-", style = MaterialTheme.typography.labelMediumEmphasized, color = cs.onSurface)
                }
                IconButton(
                    onClick = {
                        vm.haptic(H.SELECTION)
                        vm.updateSettings { it.copy(terminalFontSizeSp = (it.terminalFontSizeSp + 1).coerceAtMost(24)) }
                    },
                    modifier = Modifier.size(32.dp),
                ) {
                    Text("A+", style = MaterialTheme.typography.labelMediumEmphasized, color = cs.onSurface)
                }
            }
        }

        // On-Device Linux Setup Banner
        when (val st = bootstrapState) {
            is BootstrapState.NotInstalled, is BootstrapState.Downloading, is BootstrapState.Extracting, is BootstrapState.Configuring, is BootstrapState.Error -> {
                BootstrapInstallerCard(
                    state = st,
                    arch = vm.paths.termuxArch,
                    onInstall = { vm.haptic(H.MEDIUM); vm.openLinuxSetup() },
                )
            }
            is BootstrapState.ReadyWithWarning -> {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Sym.Warning, null, Modifier.size(18.dp), tint = cs.onTertiaryContainer)
                        Text(
                            st.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onTertiaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { vm.dismissBootstrapWarning() }) {
                            Text("Dismiss")
                        }
                    }
                }
            }
            is BootstrapState.Ready -> {
                val devPack = devPackState
                if (devPack is DevPackState.Installing) {
                    val progress = if (devPack.totalCount > 0) {
                        devPack.completedCount.toFloat() / devPack.totalCount.toFloat()
                    } else {
                        0f
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = cs.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Sym.Build, null, Modifier.size(16.dp), tint = cs.primary)
                                Text(
                                    "AI Dev Pack (background): ${devPack.statusMessage}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "${devPack.completedCount}/${devPack.totalCount}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = cs.primary,
                                )
                            }
                            LinearWavyProgressIndicator(
                                progress = { progress.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            else -> Unit
        }

        // Live Termux TerminalView
        Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF0A0B0F))) {
            val ctx = LocalContext.current
            if (activeSession != null) {
                AndroidView(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 2.dp),
                    factory = { viewCtx ->
                        TerminalView(viewCtx, null).apply {
                            setTextSize(dpToPx(viewCtx, s.terminalFontSizeSp))
                            setTypeface(Typeface.MONOSPACE)
                            keepScreenOn = s.terminalKeepAwake
                            isFocusable = true
                            isFocusableInTouchMode = true
                            setTerminalViewClient(
                                OpenmiTerminalViewClient(
                                    context = viewCtx,
                                    view = this,
                                    isCtrl = { ctrlSticky },
                                    isAlt = { altSticky },
                                    clearModifiers = {
                                        ctrlSticky = false
                                        altSticky = false
                                    },
                                    onFontScale = { scale ->
                                        val next = (s.terminalFontSizeSp * scale).toInt().coerceIn(9, 24)
                                        vm.updateSettings { it.copy(terminalFontSizeSp = next) }
                                    },
                                ),
                            )
                            attachSession(activeSession)
                            terminalViewRef = this
                        }
                    },
                    update = { view ->
                        terminalViewRef = view
                        view.setTextSize(dpToPx(ctx, s.terminalFontSizeSp))
                        view.keepScreenOn = s.terminalKeepAwake
                        if (view.currentSession !== activeSession) {
                            view.attachSession(activeSession)
                        }
                        view.onScreenUpdated()
                    },
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        LoadingIndicator()
                        Spacer(Modifier.height(10.dp))
                        Text("Starting Termux session…", color = Color.White.copy(alpha = 0.7f))
                    }
                }
            }
        }

        // Tactile Expressive Extra Keys Bar
        Surface(color = cs.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ExtraKeyButton("ESC") { activeSession?.write("\u001b") }
                ExtraKeyButton("TAB") { activeSession?.write("\t") }
                ExtraKeyButton("CTRL", active = ctrlSticky) { ctrlSticky = !ctrlSticky }
                ExtraKeyButton("ALT", active = altSticky) { altSticky = !altSticky }
                ExtraKeyButton("CTRL+C") { activeSession?.write("\u0003") }
                ExtraKeyButton("/") { activeSession?.write("/") }
                ExtraKeyButton("-") { activeSession?.write("-") }
                ExtraKeyButton("|") { activeSession?.write("|") }
                ExtraKeyButton("~") { activeSession?.write("~") }
                ExtraKeyButton("←") { activeSession?.write("\u001b[D") }
                ExtraKeyButton("↓") { activeSession?.write("\u001b[B") }
                ExtraKeyButton("↑") { activeSession?.write("\u001b[A") }
                ExtraKeyButton("→") { activeSession?.write("\u001b[C") }
            }
        }
    }
}

@Composable
private fun ExtraKeyButton(label: String, active: Boolean = false, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val fxColor = MaterialTheme.motionScheme.fastEffectsSpec<Color>()
    val bg by animateColorAsState(if (active) cs.primary else cs.surfaceContainerHigh, fxColor, label = "key_bg")
    val fg by animateColorAsState(if (active) cs.onPrimary else cs.onSurface, fxColor, label = "key_fg")
    Box(
        Modifier
            .springClick(RoundedCornerShape(12.dp), onClick = onClick)
            .background(bg)
            .padding(horizontal = 11.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
            color = fg,
        )
    }
}

@Composable
private fun BootstrapInstallerCard(
    state: BootstrapState,
    arch: String,
    onInstall: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(12.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.size(44.dp).background(cs.primaryContainer, MaterialShapes.Cookie6Sided.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Sym.Terminal, null, tint = cs.onPrimaryContainer)
                }
                Column(Modifier.weight(1f)) {
                    Text("On-Device Linux ($arch)", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
                    Text(
                        when (state) {
                            is BootstrapState.Downloading -> "${state.message} (${(state.progress.coerceIn(0f, 1f) * 100).toInt()}%)"
                            is BootstrapState.Extracting -> "${state.message} (${(state.progress.coerceIn(0f, 1f) * 100).toInt()}%)"
                            is BootstrapState.Configuring -> state.message
                            is BootstrapState.Error -> "${state.message} — Check your internet connection and tap Retry."
                            else -> "One-time download of native Termux Linux ($arch) to run bash, git, python, and node at native speed."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state is BootstrapState.Error) cs.error else cs.onSurfaceVariant,
                    )
                }
            }

            if (state is BootstrapState.Error) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    ErrorReportAction((state as BootstrapState.Error).message, "Linux terminal setup")
                }
            }

            when (state) {
                is BootstrapState.Downloading -> {
                    LinearWavyProgressIndicator(
                        progress = { state.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                is BootstrapState.Extracting -> {
                    LinearWavyProgressIndicator(
                        progress = { state.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                is BootstrapState.Configuring -> {
                    LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                else -> {
                    Button(onClick = onInstall, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
                        Icon(if (state is BootstrapState.Error) Sym.Refresh else Sym.Download, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (state is BootstrapState.Error) "Retry Setup" else "Set Up Termux Core")
                    }
                }
            }
        }
    }
}

private fun dpToPx(context: Context, sp: Int): Int {
    return (sp * context.resources.displayMetrics.scaledDensity).toInt().coerceAtLeast(18)
}

private class OpenmiTerminalViewClient(
    private val context: Context,
    private val view: TerminalView,
    private val isCtrl: () -> Boolean,
    private val isAlt: () -> Boolean,
    private val clearModifiers: () -> Unit,
    private val onFontScale: (Float) -> Unit,
) : TerminalViewClient {

    override fun onScale(scale: Float): Float {
        if (scale < 0.9f || scale > 1.1f) {
            onFontScale(scale)
            return 1.0f
        }
        return scale
    }

    override fun onSingleTapUp(e: MotionEvent) {
        view.requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun shouldBackButtonBeMappedToEscape(): Boolean = false
    override fun shouldEnforceCharBasedInput(): Boolean = true
    override fun shouldUseCtrlSpaceWorkaround(): Boolean = false
    override fun isTerminalViewSelected(): Boolean = true
    override fun copyModeChanged(copyMode: Boolean) = Unit

    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ENTER && !session.isRunning) {
            return true
        }
        return false
    }

    override fun onKeyUp(keyCode: Int, e: KeyEvent): Boolean = false
    override fun onLongPress(event: MotionEvent): Boolean = false
    override fun readControlKey(): Boolean = isCtrl()
    override fun readAltKey(): Boolean = isAlt()
    override fun readShiftKey(): Boolean = false
    override fun readFnKey(): Boolean = false

    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession): Boolean {
        if (isCtrl() || isAlt()) clearModifiers()
        return false
    }

    override fun onEmulatorSet() = Unit
    override fun logError(tag: String?, message: String?) = Unit
    override fun logWarn(tag: String?, message: String?) = Unit
    override fun logInfo(tag: String?, message: String?) = Unit
    override fun logDebug(tag: String?, message: String?) = Unit
    override fun logVerbose(tag: String?, message: String?) = Unit
    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) = Unit
    override fun logStackTrace(tag: String?, e: Exception?) = Unit
}
