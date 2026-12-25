package com.minetallest.openmi.ui

import android.os.Build
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.graphics.shapes.Morph
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.BuildConfig
import com.minetallest.openmi.data.AppSettings
import com.minetallest.openmi.update.UpdateState
import java.io.File
import kotlin.math.roundToInt

private val DOCK_STYLES = listOf(
    "pill" to "Pill",
    "labels" to "Labels",
    "shapes" to "Shapes",
    "vibrant" to "Vibrant",
    "bar" to "Classic",
)

@Composable
fun SettingsScreen(
    vm: MainViewModel,
    android: AndroidBridge,
    bottomPadding: Dp = 0.dp,
) {
    val cs = MaterialTheme.colorScheme
    val s by vm.settings.collectAsState()
    val session by vm.session.collectAsState()
    val updateState by vm.updateState.collectAsState()
    val devPackState by vm.devPackState.collectAsState()

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        // Expressive Top Header
        Row(
            Modifier
                .fillMaxWidth()
                .readableWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .size(42.dp)
                    .springClick(MaterialShapes.Cookie9Sided.toShape()) { vm.onLogoTap() }
                    .background(cs.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(OpenmiLogoVector, "Openmi", tint = cs.onPrimaryContainer, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f)) {
                Text("Settings", style = MaterialTheme.typography.headlineSmallEmphasized)
                Text(
                    "v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                )
            }
            FilledTonalIconButton(
                onClick = { vm.haptic(H.SELECTION); vm.checkForUpdates(manual = true) },
                shapes = IconButtonDefaults.shapes(),
            ) {
                if (updateState is UpdateState.Checking) {
                    LoadingIndicator(Modifier.size(20.dp))
                } else {
                    Icon(Sym.SystemUpdate, "Updates")
                }
            }
        }

        Column(
            Modifier
                .weight(1f)
                .readableWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // ==================== Updates ====================
            Column(Modifier.reveal(0)) {
                SectionTitle("Updates")
                UpdateBannerCard(
                    state = updateState,
                    onDownload = { vm.downloadUpdate(it) },
                    onInstall = { android.installApk(it) },
                    onOpenDetails = { vm.showUpdateSheet = true },
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                SettingRow(
                    i = 0, n = 3,
                    icon = Sym.SystemUpdate, iconColor = Safe,
                    title = "Check for Updates",
                    subtitle = when (val st = updateState) {
                        is UpdateState.Checking -> "Checking…"
                        is UpdateState.UpToDate -> "Up to date (v${st.checkedVersion})"
                        is UpdateState.Available -> "${st.release.versionTag} available"
                        is UpdateState.Downloading -> "Downloading ${(st.progress * 100).toInt()}%"
                        is UpdateState.ReadyToInstall -> "${st.release.versionTag} ready"
                        is UpdateState.Error -> st.message
                        else -> "v${BuildConfig.VERSION_NAME}"
                    },
                    onClick = {
                        when (val st = updateState) {
                            is UpdateState.ReadyToInstall -> android.installApk(st.apkFile)
                            is UpdateState.Available -> vm.showUpdateSheet = true
                            else -> vm.checkForUpdates(manual = true)
                        }
                    },
                )
                SettingRow(
                    i = 1, n = 3,
                    icon = Sym.Autorenew, iconColor = cs.primary,
                    title = "Auto-check",
                    subtitle = "Check on launch",
                    trailing = {
                        PixelSwitch(
                            checked = s.autoCheckUpdates,
                            onCheckedChange = { on -> vm.updateSettings { it.copy(autoCheckUpdates = on) } },
                        )
                    },
                )
                SettingRow(
                    i = 2, n = 3,
                    icon = Sym.Wifi, iconColor = cs.secondary,
                    title = "Wi-Fi Auto-download",
                    subtitle = "Download in background",
                    trailing = {
                        PixelSwitch(
                            checked = s.autoDownloadOnWifi,
                            onCheckedChange = { on -> vm.updateSettings { it.copy(autoDownloadOnWifi = on) } },
                        )
                    },
                )
            }

            // ==================== Theme ====================
            Column(Modifier.reveal(1)) {
                SectionTitle("Theme")
                ThemePicker(vm, s)
            }

            // ==================== Palette ====================
            Column(Modifier.reveal(2)) {
                SectionTitle("Palette")
                PalettePicker(vm, s)
            }

            // ==================== Dock ====================
            Column(Modifier.reveal(3)) {
                SectionTitle("Dock")
                DockStylePicker(vm, s)
            }

            // ==================== Typography & Motion ====================
            Column(Modifier.reveal(4)) {
                SectionTitle("Typography & Motion")

                // Font family picker chips
                Surface(
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 4.dp, bottomEnd = 4.dp),
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                ) {
                    Column(Modifier.padding(vertical = 12.dp)) {
                        Text(
                            "Font · ${OPENMI_FONTS.firstOrNull { it.first == s.appFont }?.second ?: "Outfit"}",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 14.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            OPENMI_FONTS.forEach { (id, label) ->
                                Choice(on = s.appFont == id, label = label) {
                                    vm.updateSettings { it.copy(appFont = id) }
                                    vm.showToast("Font: $label")
                                }
                            }
                        }
                    }
                }

                // Font scale slider
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TonalIcon(Sym.FontDownload, cs.tertiary, size = 36.dp)
                            Spacer(Modifier.width(12.dp))
                            Text("Font Scale", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1f))
                            Surface(shape = Pill, color = cs.primaryContainer) {
                                RollingNumberText(
                                    text = "${(s.fontScale * 100).roundToInt()}%",
                                    style = MaterialTheme.typography.labelMediumEmphasized,
                                    color = cs.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                        Slider(
                            value = s.fontScale.coerceIn(0.85f, 1.25f),
                            onValueChange = { v ->
                                val snapped = (v * 20).roundToInt() / 20f
                                if (snapped != s.fontScale) {
                                    vm.haptic(H.SELECTION)
                                    vm.updateSettings { it.copy(fontScale = snapped) }
                                }
                            },
                            valueRange = 0.85f..1.25f,
                            steps = 7,
                        )
                    }
                }

                val hasDyn = Build.VERSION.SDK_INT >= 31
                val toggleCount = if (hasDyn) 3 else 2
                var idx = 0
                if (hasDyn) {
                    val reveal = LocalThemeReveal.current
                    val at = remember { mutableStateOf(Offset.Zero) }
                    SettingRow(
                        i = idx++, n = toggleCount,
                        icon = Sym.Palette, iconColor = cs.primary,
                        title = "Dynamic Color",
                        subtitle = "Match wallpaper",
                        trailing = {
                            PixelSwitch(
                                checked = s.materialYouEnabled,
                                onCheckedChange = { on ->
                                    val apply = { vm.updateSettings { it.copy(materialYouEnabled = on) } }
                                    if (reveal != null) reveal.run(at.value, apply) else apply()
                                },
                                modifier = Modifier.trackCenter(at),
                            )
                        },
                    )
                }
                SettingRow(
                    i = idx++, n = toggleCount,
                    icon = Sym.Bolt, iconColor = Safe,
                    title = "Haptics",
                    subtitle = "Tactile feedback",
                    trailing = {
                        PixelSwitch(
                            checked = s.hapticEnabled,
                            onCheckedChange = { on -> vm.updateSettings { it.copy(hapticEnabled = on) } },
                        )
                    },
                )
                SettingRow(
                    i = idx, n = toggleCount,
                    icon = Sym.MotionPhotosOff, iconColor = Caution,
                    title = "Reduce Motion",
                    subtitle = "Instant transitions",
                    trailing = {
                        PixelSwitch(
                            checked = s.disableAnimations,
                            onCheckedChange = { on -> vm.updateSettings { it.copy(disableAnimations = on) } },
                        )
                    },
                )
            }

            // ==================== AI Agent ====================
            var showBrowserDomainsDialog by remember { mutableStateOf(false) }
            var showSafetyModeDialog by remember { mutableStateOf(false) }
            var showFullAccessConfirmDialog by remember { mutableStateOf(false) }
            var fullAccessPhraseInput by remember { mutableStateOf("") }
            val currentSafetyMode = com.minetallest.openmi.agent.SafetyMode.fromWire(s.safetyMode, s.autoApproveCommands)
            LaunchedEffect(s.activeWorkspacePath) { vm.refreshWorkspaceExtras() }
            Column(Modifier.reveal(5)) {
                SectionTitle("AI Agent")
                SettingRow(
                    i = 0, n = 8,
                    icon = Sym.DoneAll, iconColor = Caution,
                    title = "Safety Mode: ${currentSafetyMode.label}",
                    subtitle = currentSafetyMode.description,
                    onClick = { showSafetyModeDialog = true },
                )
                SettingRow(
                    i = 1, n = 8,
                    icon = Sym.Code, iconColor = cs.primary,
                    title = "Skills",
                    subtitle = "Manage, install, and import slash-command skills",
                    onClick = {
                        vm.refreshWorkspaceExtras()
                        vm.overlay = OverlayScreen.SKILLS
                    },
                )
                SettingRow(
                    i = 2, n = 8,
                    icon = Sym.Terminal, iconColor = cs.secondary,
                    title = "MCP & Helper Agents",
                    subtitle = "Configure stdio/HTTP tool servers and custom agents",
                    onClick = {
                        vm.refreshWorkspaceExtras(reconnectMcp = vm.mcpStatuses.value.isEmpty())
                        vm.overlay = OverlayScreen.MCP
                    },
                )
                SettingRow(
                    i = 3, n = 8,
                    icon = Sym.Description, iconColor = cs.tertiary,
                    title = "Project Rules",
                    subtitle = vm.loadedProjectRuleFile?.let { "Loaded: $it" }
                        ?: "None loaded (add OPENMI.md, CLAUDE.md, or AGENTS.md)",
                    onClick = { vm.refreshWorkspaceExtras() },
                )
                SettingRow(
                    i = 4, n = 8,
                    icon = Sym.Public, iconColor = cs.primary,
                    title = "In-App AI Browser",
                    subtitle = "Let the AI open localhost or web pages to verify work & navigate",
                    trailing = {
                        PixelSwitch(
                            checked = s.browserEnabled,
                            onCheckedChange = { on ->
                                vm.updateSettings { it.copy(browserEnabled = on) }
                            },
                        )
                    },
                )
            }
            if (showSafetyModeDialog) {
                AlertDialog(
                    onDismissRequest = { showSafetyModeDialog = false },
                    title = { Text("Select Safety Mode") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            com.minetallest.openmi.agent.SafetyMode.entries.forEach { mode ->
                                Surface(
                                    onClick = {
                                        showSafetyModeDialog = false
                                        if (mode == com.minetallest.openmi.agent.SafetyMode.FULL_ACCESS &&
                                            currentSafetyMode != com.minetallest.openmi.agent.SafetyMode.FULL_ACCESS
                                        ) {
                                            fullAccessPhraseInput = ""
                                            showFullAccessConfirmDialog = true
                                        } else {
                                            vm.setSafetyMode(mode)
                                        }
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (mode == currentSafetyMode) cs.primaryContainer else cs.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.padding(12.dp)) {
                                        Text(mode.label, style = MaterialTheme.typography.titleSmall)
                                        Text(mode.description, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = { showSafetyModeDialog = false }) { Text("Close") } },
                )
            }
            if (showFullAccessConfirmDialog) {
                AlertDialog(
                    onDismissRequest = { showFullAccessConfirmDialog = false },
                    title = { Text("Confirm Full Access") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Full Access runs commands and edits files without asking. Type `${com.minetallest.openmi.agent.SafetyMode.FULL_ACCESS_CONFIRM_PHRASE}` to enable:",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            OutlinedTextField(
                                value = fullAccessPhraseInput,
                                onValueChange = { fullAccessPhraseInput = it },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    },
                    confirmButton = {
                        Button(
                            enabled = fullAccessPhraseInput.trim() == com.minetallest.openmi.agent.SafetyMode.FULL_ACCESS_CONFIRM_PHRASE,
                            onClick = {
                                vm.setSafetyMode(com.minetallest.openmi.agent.SafetyMode.FULL_ACCESS)
                                showFullAccessConfirmDialog = false
                            },
                        ) { Text("Enable") }
                    },
                    dismissButton = { TextButton(onClick = { showFullAccessConfirmDialog = false }) { Text("Cancel") } },
                )
            }
            Column(Modifier.reveal(5)) {
                SettingRow(
                    i = 2, n = 5,
                    icon = Sym.Speed, iconColor = cs.secondary,
                    title = "Browser Action Cap",
                    subtitle = "${s.browserMaxActionsPerRun} browser actions per AI run (tap to cycle)",
                    onClick = {
                        val steps = listOf(20, 40, 80, 120)
                        val next = steps.firstOrNull { it > s.browserMaxActionsPerRun } ?: steps.first()
                        vm.updateSettings { it.copy(browserMaxActionsPerRun = next) }
                        vm.haptic(H.LIGHT)
                    },
                )
                SettingRow(
                    i = 3, n = 5,
                    icon = Sym.VerifiedUser, iconColor = Safe,
                    title = "Always-Allowed Domains",
                    subtitle = if (s.browserAlwaysAllowedDomains.isEmpty()) {
                        "Localhost & workspace auto-allowed; ask per external domain"
                    } else {
                        s.browserAlwaysAllowedDomains.joinToString(", ").take(60)
                    },
                    onClick = { showBrowserDomainsDialog = true },
                )
                SettingRow(
                    i = 4, n = 5,
                    icon = Sym.DeleteSweep, iconColor = cs.error,
                    title = "Clear Browser Data",
                    subtitle = "Remove AI browser cookies, cache & history",
                    onClick = {
                        vm.haptic(H.WARNING)
                        vm.clearBrowserData()
                    },
                )
            }

            if (showBrowserDomainsDialog) {
                var domainDraft by remember { mutableStateOf("") }
                AlertDialog(
                    onDismissRequest = { showBrowserDomainsDialog = false },
                    title = { Text("Always-Allowed Domains") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Localhost (127.0.0.1) and workspace files are always allowed. Add external domains the AI can visit without asking:",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = domainDraft,
                                onValueChange = { domainDraft = it },
                                placeholder = { Text("example.com") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (s.browserAlwaysAllowedDomains.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    s.browserAlwaysAllowedDomains.forEach { d ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(d, style = MaterialTheme.typography.bodyMedium)
                                            TextButton(
                                                onClick = {
                                                    vm.updateSettings {
                                                        it.copy(browserAlwaysAllowedDomains = it.browserAlwaysAllowedDomains - d)
                                                    }
                                                },
                                            ) { Text("Remove") }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                val cleaned = domainDraft.trim().lowercase()
                                    .removePrefix("https://")
                                    .removePrefix("http://")
                                    .substringBefore('/')
                                    .trimEnd('.')
                                if (cleaned.isNotEmpty() && '.' in cleaned) {
                                    vm.updateSettings {
                                        it.copy(
                                            browserAlwaysAllowedDomains = (it.browserAlwaysAllowedDomains + cleaned).distinct(),
                                        )
                                    }
                                    domainDraft = ""
                                } else {
                                    showBrowserDomainsDialog = false
                                }
                            },
                        ) { Text(if (domainDraft.isBlank()) "Done" else "Add") }
                    },
                    dismissButton = {
                        TextButton(onClick = { showBrowserDomainsDialog = false }) { Text("Close") }
                    },
                )
            }

            // ==================== Linux & Storage ====================
            Column(Modifier.reveal(6)) {
                SectionTitle("Linux & Storage")
                SettingRow(
                    i = 0, n = 5,
                    icon = Sym.Bolt, iconColor = Safe,
                    title = "WakeLock",
                    subtitle = "Keep CPU awake during builds",
                    trailing = {
                        PixelSwitch(
                            checked = s.terminalKeepAwake,
                            onCheckedChange = { on -> vm.updateSettings { it.copy(terminalKeepAwake = on) } },
                        )
                    },
                )
                val linuxSubtitle = buildString {
                    append(vm.paths.termuxArch)
                    append(" · ")
                    if (!vm.paths.isBootstrapInstalled) {
                        append("not installed")
                    } else {
                        append(vm.paths.installedDistroId.ifBlank { "installed" })
                        when (val ds = devPackState) {
                            is com.minetallest.openmi.termux.DevPackState.Installing ->
                                append(" · AI Dev Pack ${ds.completedCount}/${ds.totalCount}")
                            is com.minetallest.openmi.termux.DevPackState.Complete ->
                                append(" · AI Dev Pack ready")
                            is com.minetallest.openmi.termux.DevPackState.Paused ->
                                append(" · AI Dev Pack paused")
                            else -> Unit
                        }
                    }
                }
                SettingRow(
                    i = 1, n = 5,
                    icon = Sym.Download, iconColor = cs.primary,
                    title = "Linux Environment",
                    subtitle = linuxSubtitle,
                    onClick = { vm.openLinuxSetup() },
                )
                SettingRow(
                    i = 2, n = 5,
                    icon = Sym.Backup, iconColor = cs.secondary,
                    title = "Backup Workspace",
                    subtitle = "Export ${vm.activeWorkspaceDir().name} as ZIP",
                    onClick = { android.pickZipToExport(vm.activeWorkspaceDir()) },
                )
                SettingRow(
                    i = 3, n = 5,
                    icon = Sym.Restore, iconColor = cs.tertiary,
                    title = "Restore Workspace",
                    subtitle = "Import ZIP into ${vm.activeWorkspaceDir().name}",
                    onClick = { android.pickZipToRestore(vm.activeWorkspaceDir()) },
                )
                SettingRow(
                    i = 4, n = 5,
                    icon = Sym.RestartAlt, iconColor = cs.error,
                    title = "Reset Linux",
                    subtitle = "Keeps workspace files",
                    onClick = { vm.resetBootstrap() },
                )
            }

            // ==================== Account ====================
            Column(Modifier.reveal(7)) {
                SectionTitle("Account")
                val boundSummary = remember(session.identities, session.email) {
                    val providers = session.identities
                        .map { it.provider.replaceFirstChar { c -> c.uppercase() } }
                        .distinct()
                    when {
                        providers.isNotEmpty() -> providers.joinToString(" · ")
                        session.email.isNotBlank() -> "Link Google, GitHub, or Password"
                        else -> "Link sign-in methods"
                    }
                }
                SettingRow(
                    i = 0, n = 5,
                    icon = Sym.Link, iconColor = cs.primary,
                    title = "Bind Account",
                    subtitle = boundSummary,
                    onClick = { vm.openBindAccountSheet() },
                )
                SettingRow(
                    i = 1, n = 5,
                    icon = Sym.Key, iconColor = cs.tertiary,
                    title = "BYOK Providers",
                    subtitle = "${vm.userProviders.size} saved",
                    onClick = { vm.showByokSheet = true },
                )
                SettingRow(
                    i = 2, n = 5,
                    icon = Sym.AccountBalanceWallet, iconColor = Safe,
                    title = "Tokens & Plans",
                    subtitle = vm.credits.plan.uppercase(),
                    onClick = { vm.overlay = OverlayScreen.PLANS },
                )
                SettingRow(
                    i = 3, n = 5,
                    icon = Sym.Info, iconColor = cs.secondary,
                    title = "About",
                    subtitle = "v${BuildConfig.VERSION_NAME}",
                    onClick = { vm.overlay = OverlayScreen.ABOUT },
                )
                SettingRow(
                    i = 4, n = 5,
                    icon = Sym.Person, iconColor = cs.error,
                    title = "Sign Out",
                    subtitle = session.email.ifBlank { session.userId },
                    onClick = { vm.signOut() },
                )
            }

            Spacer(Modifier.height(bottomPadding + 28.dp))
        }
    }
}

/** Openmi ThemePicker: 5 real-scheme mini phone previews that sweep a circular reveal across the screen. */
@Composable
private fun ThemePicker(vm: MainViewModel, s: AppSettings) {
    val cs = MaterialTheme.colorScheme
    val reveal = LocalThemeReveal.current
    val current = if (s.isOled) "oled" else s.theme
    val sysDark = isSystemInDarkTheme()

    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(cs.surfaceContainer)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(
            "system" to "Auto",
            "light" to "Light",
            "dusk" to "Dusk",
            "dark" to "Dark",
            "oled" to "OLED",
        ).forEach { (t, label) ->
            val p = previewScheme(
                if (t == "system") (if (sysDark) "dark" else "light") else t,
                s.palette,
                s.customPalettes,
            )
            val on = if (t == "system") s.theme == "system" && !s.isOled else current == t
            val at = remember { mutableStateOf(Offset.Zero) }
            val r by animateDpAsState(if (on) 22.dp else 14.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "theme_r")
            val ring by animateDpAsState(if (on) 3.dp else 0.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "theme_ring")

            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(0.62f)
                        .trackCenter(at)
                        .springClick(RoundedCornerShape(r)) {
                            val apply = {
                                vm.updateSettings {
                                    it.copy(theme = if (t == "oled") "dark" else t, isOled = t == "oled")
                                }
                            }
                            if (reveal != null) reveal.run(at.value, apply) else apply()
                        }
                        .border(ring, cs.primary, RoundedCornerShape(r))
                        .background(p.surface)
                        .padding(7.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.fillMaxWidth().height(9.dp).clip(Pill).background(p.surfaceContainerHigh))
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(5.dp)).background(p.primaryContainer))
                            Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(5.dp)).background(p.tertiaryContainer))
                        }
                        Box(Modifier.fillMaxWidth(0.7f).height(5.dp).clip(Pill).background(p.onSurface.copy(alpha = 0.5f)))
                        Box(Modifier.fillMaxWidth(0.5f).height(5.dp).clip(Pill).background(p.onSurface.copy(alpha = 0.3f)))
                    }
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(12.dp).clip(Pill).background(p.primary))
                    if (on) {
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(cs.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Sym.Check, null, Modifier.size(12.dp), tint = cs.onPrimary)
                        }
                    }
                }
                Text(
                    label,
                    Modifier.padding(top = 8.dp),
                    style = if (on) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelMedium,
                    color = if (on) cs.primary else cs.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Openmi PalettePicker: split-color swatches that morph into Cookie9Sided when active + circular reveal. */
@Composable
private fun PalettePicker(vm: MainViewModel, s: AppSettings) {
    val cs = MaterialTheme.colorScheme
    val reveal = LocalThemeReveal.current
    val theme = if (s.isOled) "oled" else if (s.theme == "system") (if (isSystemInDarkTheme()) "dark" else "light") else s.theme

    @Composable
    fun Swatch(p: Palette) {
        val sc = p.scheme(theme)
        val on = !s.materialYouEnabled && s.palette == p.id
        val at = remember { mutableStateOf(Offset.Zero) }
        val swatchMorph = remember { Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided) }
        val morphProgress by animateFloatAsState(
            targetValue = if (on) 1f else 0f,
            animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "swatch_morph",
        )
        Column(Modifier.width(64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .size(60.dp)
                    .trackCenter(at)
                    .springClick(MorphShape(swatchMorph, morphProgress)) {
                        val apply = { vm.updateSettings { it.copy(palette = p.id, materialYouEnabled = false) } }
                        if (reveal != null && !on) reveal.run(at.value, apply) else apply()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().weight(1f).background(sc.primary))
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        Box(Modifier.weight(1f).fillMaxHeight().background(sc.secondaryContainer))
                        Box(Modifier.weight(1f).fillMaxHeight().background(sc.tertiary))
                    }
                }
                if (on) {
                    Box(
                        Modifier.size(24.dp).clip(CircleShape).background(sc.surface),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Sym.Check, null, Modifier.size(16.dp), tint = sc.primary)
                    }
                }
            }
            Text(
                p.label,
                Modifier.padding(top = 8.dp),
                style = if (on) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelMedium,
                color = if (on) cs.primary else cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(cs.surfaceContainer)
            .horizontalScroll(rememberScrollState())
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PALETTES.forEach { Swatch(it) }
        s.customPalettes.forEach { cp -> Swatch(customScheme(cp)) }
        Column(Modifier.width(64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .size(60.dp)
                    .springClick(MaterialShapes.Cookie9Sided.toShape()) { vm.showPaletteMaker = true }
                    .background(cs.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Sym.Add, "Make palette", tint = cs.onPrimaryContainer)
            }
            Text(
                "Make",
                Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
            )
        }
    }
}

/** Visual live mini-preview picker for all 5 Openmi Expressive dock styles. */
@Composable
private fun DockStylePicker(vm: MainViewModel, s: AppSettings) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(cs.surfaceContainer)
            .horizontalScroll(rememberScrollState())
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DOCK_STYLES.forEach { (id, label) ->
            val on = s.navDock == id
            val r by animateDpAsState(if (on) 24.dp else 16.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "dock_r")
            val ring by animateDpAsState(if (on) 2.5.dp else 0.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "dock_ring")

            Column(
                Modifier
                    .width(106.dp)
                    .springClick(RoundedCornerShape(r)) { vm.updateSettings { it.copy(navDock = id) } }
                    .border(ring, cs.primary, RoundedCornerShape(r))
                    .background(if (on) cs.secondaryContainer else cs.surfaceContainerHigh)
                    .padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Mini dock visual mockup
                val dockBg = if (id == "vibrant") cs.primaryContainer else cs.surfaceContainerLowest
                val dockCorner = when (id) {
                    "bar" -> RoundedCornerShape(8.dp)
                    "labels" -> RoundedCornerShape(14.dp)
                    else -> Pill
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(34.dp)
                        .clip(dockCorner)
                        .background(dockBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when (id) {
                            "pill" -> {
                                Box(Modifier.size(28.dp, 16.dp).clip(Pill).background(cs.primary))
                                Box(Modifier.size(10.dp).clip(CircleShape).background(cs.onSurfaceVariant.copy(alpha = 0.4f)))
                                Box(Modifier.size(10.dp).clip(CircleShape).background(cs.onSurfaceVariant.copy(alpha = 0.4f)))
                            }
                            "shapes" -> {
                                Box(Modifier.size(18.dp).background(cs.primary, MaterialShapes.Cookie9Sided.toShape()))
                                Box(Modifier.size(10.dp).clip(CircleShape).background(cs.onSurfaceVariant.copy(alpha = 0.4f)))
                                Box(Modifier.size(10.dp).clip(CircleShape).background(cs.onSurfaceVariant.copy(alpha = 0.4f)))
                            }
                            "vibrant" -> {
                                Box(Modifier.size(18.dp).clip(RoundedCornerShape(6.dp)).background(cs.primary))
                                Box(Modifier.size(12.dp).clip(CircleShape).background(cs.onPrimaryContainer.copy(alpha = 0.45f)))
                                Box(Modifier.size(12.dp).clip(CircleShape).background(cs.onPrimaryContainer.copy(alpha = 0.45f)))
                            }
                            else -> {
                                repeat(3) { i ->
                                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Box(Modifier.size(14.dp, 8.dp).clip(Pill).background(if (i == 0) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.35f)))
                                        Box(Modifier.size(12.dp, 3.dp).clip(Pill).background(if (i == 0) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.3f)))
                                    }
                                }
                            }
                        }
                    }
                }
                Text(
                    label,
                    style = if (on) MaterialTheme.typography.labelLargeEmphasized else MaterialTheme.typography.labelMedium,
                    color = if (on) cs.onSecondaryContainer else cs.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun UpdateBannerCard(
    state: UpdateState,
    onDownload: (com.minetallest.openmi.update.AppReleaseInfo) -> Unit,
    onInstall: (File) -> Unit,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    when (state) {
        is UpdateState.Available -> {
            Surface(
                onClick = onOpenDetails,
                shape = RoundedCornerShape(28.dp),
                color = cs.primaryContainer,
                modifier = modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier.size(42.dp).background(cs.primary, MaterialShapes.Cookie9Sided.toShape()),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Sym.SystemUpdate, null, tint = cs.onPrimary, modifier = Modifier.size(22.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Update ${state.release.versionTag}",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = cs.onPrimaryContainer,
                        )
                        Text(
                            state.release.notes.lineSequence().firstOrNull()?.take(60) ?: "New Openmi release available",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onPrimaryContainer.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Button(
                        onClick = { onDownload(state.release) },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text("Update")
                    }
                }
            }
        }
        is UpdateState.Downloading -> {
            Surface(
                onClick = onOpenDetails,
                shape = RoundedCornerShape(28.dp),
                color = cs.surfaceContainerHigh,
                modifier = modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Sym.Downloading, null, tint = cs.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Downloading ${state.release.versionTag}… ${(state.progress * 100).toInt()}%",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    LinearWavyProgressIndicator(
                        progress = { state.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        is UpdateState.ReadyToInstall -> {
            Surface(
                onClick = { onInstall(state.apkFile) },
                shape = RoundedCornerShape(28.dp),
                color = tonal(Safe).first,
                modifier = modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier.size(42.dp).background(Safe, MaterialShapes.Cookie9Sided.toShape()),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Sym.DownloadDone, null, tint = Color.White, modifier = Modifier.size(22.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Openmi ${state.release.versionTag} ready",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = tonal(Safe).second,
                        )
                        Text(
                            "Downloaded & verified · Tap to install",
                            style = MaterialTheme.typography.bodySmall,
                            color = tonal(Safe).second.copy(alpha = 0.85f),
                        )
                    }
                    Button(
                        onClick = { onInstall(state.apkFile) },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text("Install")
                    }
                }
            }
        }
        else -> Unit
    }
}
