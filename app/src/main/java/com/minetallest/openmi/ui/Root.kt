package com.minetallest.openmi.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.BuildConfig
import com.minetallest.openmi.agent.PendingCommandApproval
import com.minetallest.openmi.agent.PendingUserQuestion
import com.minetallest.openmi.data.AI_PROVIDER_PRESETS
import com.minetallest.openmi.data.DEFAULT_FREE_API_PRESETS
import com.minetallest.openmi.data.FreeApiPreset
import com.minetallest.openmi.data.LinkedIdentity
import com.minetallest.openmi.data.ModelInfo
import com.minetallest.openmi.data.OpenmiNotifications
import com.minetallest.openmi.data.REASONING_EFFORT_OPTIONS
import com.minetallest.openmi.data.ReceiptFileDraft
import com.minetallest.openmi.data.formatTokenBalance
import com.minetallest.openmi.data.formatTokens
import com.minetallest.openmi.data.normalizeReasoningEffort
import com.minetallest.openmi.update.UpdateState
import kotlinx.coroutines.CancellationException
import java.io.File

/** Native Android OS bridge callbacks provided by OpenmiActivity. */
data class AndroidBridge(
    val openUrl: (String) -> Unit,
    val installApk: (File) -> Unit,
    val pickFilesToImport: (File) -> Unit,
    val pickZipToExport: (File) -> Unit,
    val pickZipToRestore: (File) -> Unit,
    val shareFile: (File) -> Unit,
    val pickDirectory: ((File?) -> Unit) -> Unit,
    val hasStorageAccess: () -> Boolean,
    val requestStorageAccess: () -> Unit,
    val pickReceiptFile: ((ReceiptFileDraft?) -> Unit) -> Unit,
    val pickChatImages: () -> Unit = {},
    val captureChatPhoto: () -> Unit = {},
    val pickChatFiles: () -> Unit = {},
)

private data class NavDest(
    val tab: MainTab,
    val label: String,
    val icon: ImageVector,
    val activeIcon: ImageVector,
)

private val MAIN_DESTS = listOf(
    NavDest(MainTab.CHAT, "Chat", OpenmiLogoVector, OpenmiLogoVector),
    NavDest(MainTab.TERMINAL, "Shell", Sym.Terminal, Sym.Terminal),
    NavDest(MainTab.WORKSPACE, "Files", Sym.Folder, Sym.FolderFilled),
    NavDest(MainTab.SETTINGS, "Settings", Sym.Settings, Sym.SettingsFilled),
)

private val DOCK_SHAPES = listOf(
    MaterialShapes.Sunny,
    MaterialShapes.Clover4Leaf,
    MaterialShapes.Flower,
    MaterialShapes.Gem,
)

@Composable
fun OpenmiRoot(
    vm: MainViewModel,
    android: AndroidBridge,
) {
    val s by vm.settings.collectAsState()
    val session by vm.session.collectAsState()
    val activity = LocalActivity.current
    val winWidthDp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }

    CompositionLocalProvider(
        LocalVm provides vm,
        LocalSettings provides s,
        LocalWidthClass provides widthClassOf(winWidthDp),
    ) {
        OpenmiTheme(s) {
            ThemeRevealHost {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    SharedTransitionLayout {
                        CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                            Box(Modifier.fillMaxSize()) {
                            BackHandler {
                                if (!vm.back()) {
                                    if (activity?.moveTaskToBack(true) != true) {
                                        activity?.finish()
                                    }
                                }
                            }

                            val fx = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
                            val fast = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                            val bootstrapState by vm.bootstrapState.collectAsState()
                            val linuxReady = remember(bootstrapState, s.linuxSetupCompleted) {
                                vm.paths.isFullLinuxSetupReady
                            }
                            val needsLinuxSetup = session.isSignedIn && (!linuxReady || vm.showLinuxSetup)
                            val rootStage = when {
                                !session.isSignedIn -> 0
                                needsLinuxSetup -> 1
                                else -> 2
                            }
                            AnimatedContent(
                                targetState = rootStage,
                                transitionSpec = { (fadeIn(fx) + scaleIn(fx, 0.96f)) togetherWith fadeOut(fast) },
                                label = "auth_gate",
                            ) { stage ->
                                when (stage) {
                                    0 -> AuthScreen(vm = vm, onLaunchCustomTab = android.openUrl)
                                    1 -> LinuxSetupScreen(
                                        vm = vm,
                                        canDismiss = linuxReady,
                                    )
                                    else -> MainShell(vm = vm, android = android)
                                }
                            }

                            // Expressive Modal Bottom Sheets
                            if (vm.showSearchSheet) {
                                GlobalSearchSheet(vm = vm, onDismiss = { vm.showSearchSheet = false })
                            }
                            if (vm.showUpdateSheet) {
                                UpdateDetailsSheet(vm = vm, android = android, onDismiss = { vm.showUpdateSheet = false })
                            }
                            if (vm.showAccountSheet) {
                                AccountQuickSheet(vm = vm, android = android, onDismiss = { vm.showAccountSheet = false })
                            }
                            if (vm.showNotificationsSheet) {
                                NotificationsInboxSheet(vm = vm, android = android, onDismiss = { vm.showNotificationsSheet = false })
                            }
                            if (vm.showPaletteMaker) {
                                PaletteMakerSheet(
                                    onSave = { vm.saveCustomPalette(it); vm.haptic(H.SUCCESS) },
                                    onDismiss = { vm.showPaletteMaker = false },
                                )
                            }
                            if (vm.showHistorySheet) {
                                HistorySheet(vm = vm, onDismiss = { vm.showHistorySheet = false })
                            }
                            if (vm.showModelSheet) {
                                ModelPickerSheet(vm = vm, onDismiss = { vm.showModelSheet = false })
                            }
                            if (vm.showEffortSheet) {
                                EffortPickerSheet(vm = vm, onDismiss = { vm.showEffortSheet = false })
                            }
                            if (vm.showByokSheet) {
                                ByokProvidersSheet(vm = vm, onDismiss = { vm.showByokSheet = false })
                            }
                            if (vm.showBindAccountSheet) {
                                BindAccountSheet(vm = vm, android = android, onDismiss = { vm.showBindAccountSheet = false })
                            }
                            if (vm.showAdminUnlockDialog) {
                                AdminUnlockDialog(
                                    vm = vm,
                                    onDismiss = { vm.showAdminUnlockDialog = false },
                                )
                            }
                            if (vm.showSwarmSheet) {
                                val swarmSession by vm.agentController.swarmController.session.collectAsState()
                                SwarmBoardSheet(
                                    session = swarmSession,
                                    onPostNote = { vm.postSwarmUserNote(it) },
                                    onWatchAgent = { agent ->
                                        vm.haptic(H.LIGHT)
                                        vm.openLiveView(agent)
                                    },
                                    onStopSwarm = {
                                        vm.haptic(H.WARNING)
                                        vm.stopAgent()
                                    },
                                    onDismiss = { vm.showSwarmSheet = false },
                                )
                            }
                            if (vm.showBrowserSheet) {
                                val isRunning by vm.agentController.isRunning.collectAsState()
                                BrowserPanelSheet(
                                    controller = vm.browserController,
                                    workspaceDir = vm.activeWorkspaceDir(),
                                    isAgentRunning = isRunning,
                                    onCloseSession = { vm.closeBrowserSession() },
                                    onDismiss = { vm.showBrowserSheet = false },
                                )
                            }
                            vm.pendingCommandApproval?.let { pending ->
                                CommandApprovalDialog(
                                    pending = pending,
                                    onApprove = { vm.resolveCommandApproval(true) },
                                    onApproveAlways = { vm.resolveCommandApproval(approved = true, alwaysApprove = true) },
                                    onDeny = { vm.resolveCommandApproval(false) },
                                )
                            }
                            vm.pendingUserQuestion?.let { pending ->
                                AskUserDialog(
                                    pending = pending,
                                    onAnswer = { answer -> vm.resolveUserQuestion(answer) },
                                    onDismiss = { vm.resolveUserQuestion(null) },
                                )
                            }
                            vm.pendingDataConsentModel?.let { pendingModel ->
                                ModelDataConsentDialog(
                                    model = pendingModel,
                                    saving = vm.dataConsentSaving,
                                    error = vm.dataConsentError,
                                    onAccept = { vm.acceptPendingDataConsent() },
                                    onDismiss = { vm.dismissPendingDataConsent() },
                                )
                            }

                            SnackbarHost(
                                hostState = vm.snackbar,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .navigationBarsPadding()
                                    .padding(horizontal = 16.dp, vertical = 92.dp),
                            ) { data -> OpenmiSnackbar(data) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MainShell(
    vm: MainViewModel,
    android: AndroidBridge,
) {
    val wide = LocalWidthClass.current.wide
    val s = LocalSettings.current
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    val updateState by vm.updateState.collectAsState()
    val svc by vm.terminalService.collectAsState()
    val sessions by (svc?.sessions ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyList()) }).collectAsState()

    val hasUpdateBadge = updateState is UpdateState.Available ||
        updateState is UpdateState.ReadyToInstall ||
        updateState is UpdateState.Downloading

    LaunchedEffect(vm.currentTab) { vm.navShown = true }

    val hideOnScroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (vm.currentTab != MainTab.CHAT && vm.currentTab != MainTab.TERMINAL) {
                    if (available.y < -12f) vm.navShown = false
                    else if (available.y > 12f) vm.navShown = true
                }
                return Offset.Zero
            }
        }
    }

    // Predictive Back gesture scale for overlays (Android 14+)
    var overlayBackProgress by remember { mutableFloatStateOf(0f) }
    PredictiveBackHandler(enabled = vm.overlay != OverlayScreen.NONE) { progress ->
        try {
            progress.collect { event -> overlayBackProgress = event.progress }
            vm.overlay = OverlayScreen.NONE
        } catch (_: CancellationException) {
            // Cancelled gesture
        } finally {
            overlayBackProgress = 0f
        }
    }

    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            if (wide) {
                NavigationRail(
                    containerColor = if (s.isOled) Color.Black else MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxHeight(),
                ) {
                    Spacer(Modifier.height(16.dp))
                    MAIN_DESTS.forEach { d ->
                        val selected = vm.currentTab == d.tab
                        NavigationRailItem(
                            selected = selected,
                            onClick = { vm.haptic(H.SELECTION); vm.currentTab = d.tab },
                            icon = {
                                BadgedNavIcon(
                                    dest = d,
                                    on = selected,
                                    badge = when {
                                        d.tab == MainTab.SETTINGS && hasUpdateBadge -> "1"
                                        d.tab == MainTab.TERMINAL && sessions.size > 1 -> sessions.size.toString()
                                        else -> null
                                    },
                                )
                            },
                            label = { Text(d.label, maxLines = 1) },
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    NavigationRailItem(
                        selected = false,
                        onClick = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.PLANS },
                        icon = { Icon(Sym.AccountBalanceWallet, "Plans") },
                        label = { Text("Tokens") },
                    )
                    Spacer(Modifier.height(12.dp))
                }
            }

            Box(Modifier.weight(1f).fillMaxHeight().nestedScroll(hideOnScroll)) {
                val showFloatingDock = !wide && !imeVisible
                val bottomDockReserve = if (showFloatingDock) 88.dp else 0.dp
                val saved = rememberSaveableStateHolder()
                val fx = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
                val fast = MaterialTheme.motionScheme.fastEffectsSpec<Float>()

                AnimatedContent(
                    targetState = vm.currentTab,
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = { (fadeIn(fx) + scaleIn(fx, 0.985f)) togetherWith fadeOut(fast) },
                    label = "tab_content",
                ) { tab ->
                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
                        saved.SaveableStateProvider(tab.name) {
                            when (tab) {
                                MainTab.CHAT -> ChatScreen(
                                    vm = vm,
                                    android = android,
                                    bottomPadding = bottomDockReserve,
                                )
                                MainTab.TERMINAL -> TerminalScreen(
                                    vm = vm,
                                    bottomPadding = bottomDockReserve,
                                )
                                MainTab.WORKSPACE -> WorkspaceScreen(
                                    vm = vm,
                                    android = android,
                                    bottomPadding = bottomDockReserve,
                                )
                                MainTab.SETTINGS -> SettingsScreen(
                                    vm = vm,
                                    android = android,
                                    bottomPadding = bottomDockReserve,
                                )
                            }
                        }
                    }
                }

                // Consistent Persistent Google Floating Pill Dock across all 4 tabs
                if (!wide) {
                    OpenmiFloatingDock(
                        current = vm.currentTab,
                        shown = vm.navShown && !imeVisible,
                        dockStyle = s.navDock,
                        isOled = s.isOled,
                        hasUpdateBadge = hasUpdateBadge,
                        terminalCount = sessions.size,
                        onSelect = {
                            vm.haptic(H.SELECTION)
                            vm.currentTab = it
                            vm.navShown = true
                        },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }

        // Directional Overlay Screens with Predictive Back scaling
        val spOffset = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
        val fx = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        val backScale = 1f - (overlayBackProgress * 0.08f)

        AnimatedVisibility(
            visible = vm.overlay == OverlayScreen.PLANS,
            enter = slideInVertically(spOffset) { it / 5 } + fadeIn(fx),
            exit = slideOutVertically(spOffset) { it / 5 } + fadeOut(fx),
        ) {
            CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
                Surface(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { scaleX = backScale; scaleY = backScale },
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    PlansScreen(
                        vm = vm,
                        onBack = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.NONE },
                        onLaunchCustomTab = android.openUrl,
                        onOpenReceipt = { planId ->
                            vm.haptic(H.LIGHT)
                            vm.openReceiptDeepLink(planId)
                        },
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = vm.overlay == OverlayScreen.RECEIPT,
            enter = slideInVertically(spOffset) { it / 5 } + fadeIn(fx),
            exit = slideOutVertically(spOffset) { it / 5 } + fadeOut(fx),
        ) {
            CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
                Surface(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { scaleX = backScale; scaleY = backScale },
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    ReceiptScreen(
                        vm = vm,
                        android = android,
                        onBack = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.PLANS },
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = vm.overlay == OverlayScreen.ADMIN,
            enter = slideInVertically(spOffset) { it / 5 } + fadeIn(fx),
            exit = slideOutVertically(spOffset) { it / 5 } + fadeOut(fx),
        ) {
            CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
                Surface(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { scaleX = backScale; scaleY = backScale },
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    AdminScreen(
                        vm = vm,
                        onBack = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.NONE },
                        onLaunchCustomTab = android.openUrl,
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = vm.overlay == OverlayScreen.ABOUT,
            enter = slideInHorizontally(spOffset) { it / 3 } + fadeIn(fx),
            exit = slideOutHorizontally(spOffset) { it / 3 } + fadeOut(fx),
        ) {
            CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
                Surface(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { scaleX = backScale; scaleY = backScale },
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Column(Modifier.fillMaxSize().statusBarsPadding()) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilledTonalIconButton(
                                onClick = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.NONE },
                                shapes = IconButtonDefaults.shapes(),
                            ) {
                                Icon(Sym.ArrowBack, "Back")
                            }
                            Spacer(Modifier.width(12.dp))
                            Text("About Openmi", style = MaterialTheme.typography.headlineSmallEmphasized)
                        }
                        Box(Modifier.weight(1f)) {
                            AboutScreen(
                                vm = vm,
                                bottomPadding = 24.dp,
                                onLaunchCustomTab = android.openUrl,
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = vm.overlay == OverlayScreen.SKILLS,
            enter = slideInHorizontally(spOffset) { it / 3 } + fadeIn(fx),
            exit = slideOutHorizontally(spOffset) { it / 3 } + fadeOut(fx),
        ) {
            val skillsList by vm.skills.collectAsState()
            Surface(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { scaleX = backScale; scaleY = backScale },
                color = MaterialTheme.colorScheme.surface,
            ) {
                SkillsScreen(
                    skills = skillsList,
                    discoveredProjectSkills = vm.discoveredProjectSkills,
                    onBack = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.NONE },
                    onToggleEnabled = { id, enabled -> vm.skillsStore.setEnabled(id, enabled) },
                    onSaveSkill = { saved ->
                        vm.skillsStore.upsertSkill(saved)
                        vm.refreshWorkspaceExtras()
                    },
                    onDeleteSkill = { id ->
                        vm.skillsStore.deleteSkill(id)
                        vm.refreshWorkspaceExtras()
                    },
                    onFetchFromHttps = { url -> vm.skillsStore.fetchFromHttps(url) },
                    onImportDiscovered = { items ->
                        vm.skillsStore.importDiscovered(items)
                        vm.refreshWorkspaceExtras()
                    },
                    onRefreshProjectSkills = { vm.refreshWorkspaceExtras() },
                )
            }
        }

        AnimatedVisibility(
            visible = vm.overlay == OverlayScreen.MCP,
            enter = slideInHorizontally(spOffset) { it / 3 } + fadeIn(fx),
            exit = slideOutHorizontally(spOffset) { it / 3 } + fadeOut(fx),
        ) {
            val mcpList by vm.mcpStatuses.collectAsState()
            Surface(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { scaleX = backScale; scaleY = backScale },
                color = MaterialTheme.colorScheme.surface,
            ) {
                McpScreen(
                    statuses = mcpList,
                    customAgents = vm.customHelperAgents,
                    onBack = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.NONE },
                    onRestartAll = { vm.refreshWorkspaceExtras(reconnectMcp = true) },
                    onRestartOne = { name -> vm.restartMcpServer(name) },
                    onAddServer = { name, entry ->
                        vm.mcpManager.saveAppServer(name, entry)
                        vm.refreshWorkspaceExtras(reconnectMcp = true)
                    },
                    onRemoveAppServer = { name ->
                        vm.mcpManager.removeAppServer(name)
                        vm.refreshWorkspaceExtras(reconnectMcp = true)
                    },
                )
            }
        }

        AnimatedVisibility(
            visible = vm.overlay == OverlayScreen.LIVE_VIEW,
            enter = slideInVertically(spOffset) { it / 6 } + fadeIn(fx),
            exit = slideOutVertically(spOffset) { it / 6 } + fadeOut(fx),
        ) {
            CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
                Surface(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { scaleX = backScale; scaleY = backScale },
                    color = Color(0xFF0B0F17),
                ) {
                    LiveViewScreen(
                        vm = vm,
                        initialFocusAgent = vm.liveViewFocusAgent,
                        onBack = { vm.haptic(H.LIGHT); vm.overlay = OverlayScreen.NONE },
                    )
                }
            }
        }
    }
}

@Composable
private fun BadgedNavIcon(dest: NavDest, on: Boolean, badge: String? = null) {
    val cs = MaterialTheme.colorScheme
    Box {
        NavIcon(dest, on)
        if (!badge.isNullOrBlank()) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 6.dp, y = (-4).dp)
                    .clip(Pill)
                    .background(cs.error)
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    badge,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = cs.onError,
                )
            }
        }
    }
}

/** Spring-popping nav icon (0.7 -> 1.0 fastSpatialSpec on select). */
@Composable
private fun NavIcon(dest: NavDest, on: Boolean) {
    val calm = LocalSettings.current.disableAnimations
    val k = remember { Animatable(1f) }
    val spec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    LaunchedEffect(on, calm) {
        if (on && !calm) {
            k.snapTo(0.7f)
            k.animateTo(1f, spec)
        }
    }
    Icon(
        if (on) dest.activeIcon else dest.icon,
        contentDescription = dest.label,
        modifier = Modifier.graphicsLayer { scaleX = k.value; scaleY = k.value },
    )
}

/**
 * Persistent Google / M3 Expressive Floating Pill Dock across all 4 tabs.
 */
@Composable
private fun OpenmiFloatingDock(
    current: MainTab,
    shown: Boolean,
    dockStyle: String,
    isOled: Boolean,
    hasUpdateBadge: Boolean,
    terminalCount: Int,
    onSelect: (MainTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val drop by animateFloatAsState(
        targetValue = if (shown) 0f else 1f,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "dock_drop",
    )
    val density = LocalDensity.current
    val navBottomPx = WindowInsets.navigationBars.getBottom(density)
    val slideModifier = Modifier.graphicsLayer {
        translationY = drop * (size.height + navBottomPx + 36.dp.toPx())
        alpha = (1f - drop).coerceIn(0f, 1f)
    }

    fun badgeFor(tab: MainTab): String? = when {
        tab == MainTab.SETTINGS && hasUpdateBadge -> "!"
        tab == MainTab.TERMINAL && terminalCount > 1 -> terminalCount.toString()
        else -> null
    }

    if (dockStyle == "bar") {
        NavigationBar(
            modifier = modifier.then(slideModifier),
            containerColor = if (isOled) Color.Black else cs.surfaceContainer,
        ) {
            MAIN_DESTS.forEach { d ->
                val selected = current == d.tab
                NavigationBarItem(
                    selected = selected,
                    onClick = { onSelect(d.tab) },
                    icon = { BadgedNavIcon(d, selected, badgeFor(d.tab)) },
                    label = { Text(d.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
        return
    }

    val edgePad = Modifier
        .navigationBarsPadding()
        .padding(bottom = 12.dp, start = 12.dp, end = 12.dp)

    if (dockStyle == "vibrant") {
        Box(modifier.then(edgePad).then(slideModifier)) {
            HorizontalFloatingToolbar(
                expanded = true,
                colors = if (isOled) {
                    FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = Color.Black)
                } else {
                    FloatingToolbarDefaults.standardFloatingToolbarColors()
                },
            ) {
                MAIN_DESTS.forEach { d ->
                    val on = current == d.tab
                    FilledIconToggleButton(
                        checked = on,
                        onCheckedChange = { onSelect(d.tab) },
                        modifier = Modifier.size(48.dp),
                        shapes = IconButtonDefaults.toggleableShapes(),
                        colors = IconButtonDefaults.filledIconToggleButtonColors(containerColor = Color.Transparent),
                    ) {
                        BadgedNavIcon(d, on, badgeFor(d.tab))
                    }
                }
            }
        }
        return
    }

    val shape = if (dockStyle == "labels") RoundedCornerShape(28.dp) else Pill
    val bg = if (isOled) Color.Black else cs.surfaceContainerHigh.copy(alpha = 0.97f)
    val border = if (isOled) BorderStroke(1.dp, cs.outline.copy(alpha = 0.5f)) else null
    val fxColor = MaterialTheme.motionScheme.defaultEffectsSpec<Color>()
    val spSize = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()

    Surface(
        modifier = modifier
            .then(edgePad)
            .then(slideModifier)
            .shadow(if (isOled) 0.dp else 10.dp, shape),
        shape = shape,
        color = bg,
        border = border,
    ) {
        Row(
            Modifier.padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(if (dockStyle == "pill") 2.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MAIN_DESTS.forEachIndexed { idx, d ->
                val on = current == d.tab
                val pillBg by animateColorAsState(if (on) cs.secondaryContainer else Color.Transparent, fxColor, label = "dock_bg")
                val fg by animateColorAsState(if (on) cs.onSecondaryContainer else cs.onSurfaceVariant, fxColor, label = "dock_fg")
                val src = remember(d.tab) { MutableInteractionSource() }
                val ind = ripple()
                val tap = Modifier.selectable(
                    selected = on,
                    interactionSource = src,
                    indication = null,
                    role = Role.Tab,
                    onClick = { onSelect(d.tab) },
                )

                when (dockStyle) {
                    "labels" -> Column(
                        Modifier.then(tap).padding(horizontal = 6.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.size(48.dp, 30.dp), contentAlignment = Alignment.Center) {
                            Box(Modifier.matchParentSize().clip(Pill).background(pillBg).indication(src, ind))
                            CompositionLocalProvider(LocalContentColor provides fg) { BadgedNavIcon(d, on, badgeFor(d.tab)) }
                        }
                        Text(
                            d.label,
                            Modifier.padding(top = 3.dp),
                            style = if (on) MaterialTheme.typography.labelSmallEmphasized else MaterialTheme.typography.labelSmall,
                            color = if (on) cs.onSurface else cs.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }

                    "shapes" -> MorphBlob(
                        shapes = listOf(MaterialShapes.Circle, DOCK_SHAPES[idx % DOCK_SHAPES.size]),
                        index = if (on) 1 else 0,
                        size = 48.dp,
                        color = pillBg,
                        modifier = Modifier.then(tap),
                        surfaceModifier = Modifier.indication(src, ind),
                    ) {
                        CompositionLocalProvider(LocalContentColor provides fg) { BadgedNavIcon(d, on, badgeFor(d.tab)) }
                    }

                    else -> Box(Modifier.height(50.dp).then(tap), contentAlignment = Alignment.Center) {
                        Box(Modifier.matchParentSize().clip(Pill).background(pillBg).indication(src, ind))
                        Row(
                            Modifier.padding(horizontal = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CompositionLocalProvider(LocalContentColor provides fg) { BadgedNavIcon(d, on, badgeFor(d.tab)) }
                            AnimatedVisibility(
                                visible = on,
                                enter = expandHorizontally(spSize) + fadeIn(),
                                exit = shrinkHorizontally(spSize) + fadeOut(),
                            ) {
                                Text(
                                    d.label,
                                    Modifier.padding(start = 7.dp),
                                    style = MaterialTheme.typography.labelLargeEmphasized,
                                    color = fg,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlobalSearchSheet(vm: MainViewModel, onDismiss: () -> Unit) = OpenmiSheet(onDismiss) {
    val cs = MaterialTheme.colorScheme
    val close = LocalSheetClose.current
    val convs by vm.conversations.collectAsState()
    var query by remember { mutableStateOf("") }

    SheetTitle("Search Openmi", Sym.Search, "Jump to any chat, workspace file, model, or setting")
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text("Search chats, files, models…") },
        leadingIcon = { Icon(Sym.Search, null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { query = "" }) { Icon(Sym.Close, "Clear") }
            }
        },
        singleLine = true,
        shape = Pill,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(14.dp))

    val q = query.trim().lowercase()
    val matchedChats = remember(convs, q) {
        if (q.isBlank()) convs.take(4) else convs.filter { it.title.lowercase().contains(q) }.take(6)
    }
    val matchedModels = remember(vm.models, q) {
        if (q.isBlank()) vm.models.take(3) else vm.models.filter { it.shownName.lowercase().contains(q) || it.id.lowercase().contains(q) }.take(5)
    }
    val matchedFiles = remember(q, vm.workspaceRefreshTick) {
        val list = vm.activeWorkspaceDir().listFiles().orEmpty().toList()
        if (q.isBlank()) list.take(4) else list.filter { it.name.lowercase().contains(q) }.take(6)
    }

    if (matchedChats.isNotEmpty()) {
        Text("Chats", style = MaterialTheme.typography.labelLargeEmphasized, color = cs.primary, modifier = Modifier.padding(vertical = 4.dp))
        matchedChats.forEachIndexed { i, conv ->
            GroupItem(i, matchedChats.size, onClick = {
                vm.selectConversation(conv.id)
                vm.currentTab = MainTab.CHAT
                close()
            }) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Sym.Chat, null, tint = cs.primary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(conv.title.ifBlank { "New Chat" }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Icon(Sym.ChevronRight, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }

    if (matchedFiles.isNotEmpty()) {
        Text("Workspace Files", style = MaterialTheme.typography.labelLargeEmphasized, color = cs.primary, modifier = Modifier.padding(vertical = 4.dp))
        matchedFiles.forEachIndexed { i, f ->
            GroupItem(i, matchedFiles.size, onClick = {
                if (f.isDirectory) vm.setWorkspaceDir(f)
                vm.currentTab = MainTab.WORKSPACE
                close()
            }) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (f.isDirectory) Sym.FolderFilled else Sym.Code, null, tint = cs.tertiary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Icon(Sym.ChevronRight, null, tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }

    if (matchedModels.isNotEmpty()) {
        val isUltra = vm.credits.isUltra
        val isPaid = isUltra || vm.credits.isPaid
        Text("AI Models", style = MaterialTheme.typography.labelLargeEmphasized, color = cs.primary, modifier = Modifier.padding(vertical = 4.dp))
        matchedModels.forEachIndexed { i, m ->
            val lockedUltra = !m.isByok && m.ultraOnly && !isUltra
            val lockedPaid = !m.isByok && !m.ultraOnly && m.paidOnly && !isPaid
            GroupItem(i, matchedModels.size, onClick = {
                if (lockedUltra) {
                    vm.showToast("${m.shownName} requires an active Ultra Pass")
                } else if (lockedPaid) {
                    vm.showToast("${m.shownName} requires an active Paid or Ultra Pass")
                } else {
                    if (vm.selectModel(m)) {
                        vm.showToast("Model: ${m.shownName}")
                    }
                    close()
                }
            }) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (m.ultraOnly || m.paidOnly) Sym.Diamond else Sym.AutoAwesome, null, tint = if (m.ultraOnly) cs.primary else cs.secondary, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(m.shownName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    val tierLabel = when {
                        lockedUltra -> "ULTRA · LOCKED"
                        m.ultraOnly -> "ULTRA"
                        lockedPaid -> "PRO · LOCKED"
                        m.paidOnly -> "PRO"
                        else -> ""
                    }
                    if (tierLabel.isNotEmpty()) {
                        Text(
                            tierLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (lockedUltra || lockedPaid) cs.error else cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateDetailsSheet(
    vm: MainViewModel,
    android: AndroidBridge,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val cs = MaterialTheme.colorScheme
    val close = LocalSheetClose.current
    val st by vm.updateState.collectAsState()

    val release = when (st) {
        is UpdateState.Available -> (st as UpdateState.Available).release
        is UpdateState.Downloading -> (st as UpdateState.Downloading).release
        is UpdateState.ReadyToInstall -> (st as UpdateState.ReadyToInstall).release
        else -> null
    }

    SheetTitle(
        title = release?.title ?: "App Updates",
        icon = Sym.SystemUpdate,
        subtitle = "Installed: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
    )
    Spacer(Modifier.height(14.dp))

    when (val cur = st) {
        is UpdateState.Checking -> {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LoadingIndicator(Modifier.size(28.dp))
                Text("Checking GitHub Releases…", style = MaterialTheme.typography.bodyMedium)
            }
        }
        is UpdateState.UpToDate -> {
            Text("You are running the latest version of Openmi (v${cur.checkedVersion}).", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(14.dp))
            CtaButton("Check Again", icon = Sym.Refresh, tonal = true, onClick = { vm.checkForUpdates(manual = true) })
        }
        is UpdateState.Error -> {
            Surface(shape = RoundedCornerShape(18.dp), color = cs.errorContainer, modifier = Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        cur.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                        modifier = Modifier.weight(1f).padding(vertical = 14.dp),
                    )
                    ErrorReportAction(cur.message, "update check")
                }
            }
            Spacer(Modifier.height(14.dp))
            CtaButton("Retry Check", icon = Sym.Refresh, onClick = { vm.checkForUpdates(manual = true) })
        }
        is UpdateState.Available -> {
            if (cur.release.notes.isNotBlank()) {
                Surface(shape = RoundedCornerShape(20.dp), color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                    Text(cur.release.notes.take(1200), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(14.dp))
                }
                Spacer(Modifier.height(14.dp))
            }
            CtaButton(
                text = "Download ${cur.release.versionTag}",
                icon = Sym.Download,
                onClick = { vm.downloadUpdate(cur.release) },
            )
            Spacer(Modifier.height(8.dp))
            CtaButton(
                text = "View Release on GitHub",
                icon = Sym.OpenInNew,
                tonal = true,
                onClick = { android.openUrl(cur.release.htmlUrl); close() },
            )
        }
        is UpdateState.Downloading -> {
            Text(
                "Downloading ${cur.release.apkName}… ${(cur.progress * 100).toInt()}%",
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(Modifier.height(10.dp))
            LinearWavyProgressIndicator(progress = { cur.progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }
        is UpdateState.ReadyToInstall -> {
            Surface(shape = RoundedCornerShape(20.dp), color = tonal(Safe).first, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Sym.VerifiedFilled, null, tint = tonal(Safe).second)
                    Text(
                        "Verified ${cur.release.versionTag} APK ready for in-place install.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tonal(Safe).second,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            CtaButton(
                text = "Install ${cur.release.versionTag}",
                icon = Sym.InstallMobile,
                onClick = { android.installApk(cur.apkFile); close() },
            )
        }
        else -> {
            CtaButton("Check for Updates", icon = Sym.Refresh, onClick = { vm.checkForUpdates(manual = true) })
        }
    }
}

@Composable
private fun AccountQuickSheet(
    vm: MainViewModel,
    android: AndroidBridge,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val cs = MaterialTheme.colorScheme
    val close = LocalSheetClose.current
    val session by vm.session.collectAsState()

    SheetTitle(
        title = session.displayName.ifBlank { "Account" },
        icon = Sym.Person,
        subtitle = session.email.ifBlank { session.userId },
    )
    Spacer(Modifier.height(14.dp))

    val boundProvidersSummary = remember(session.identities) {
        val providers = session.identities
            .map { it.provider.replaceFirstChar { c -> c.uppercase() } }
            .distinct()
        if (providers.isNotEmpty()) providers.joinToString(" · ") else "Google · GitHub · Email"
    }

    SettingRow(
        i = 0, n = 5,
        icon = Sym.AccountBalanceWallet, iconColor = Safe,
        title = "Tokens & Plans",
        subtitle = "${formatTokenBalance(vm.credits.totalAvailableUnits)} · ${vm.credits.plan.uppercase()}",
        onClick = { close(); vm.overlay = OverlayScreen.PLANS },
    )
    SettingRow(
        i = 1, n = 5,
        icon = Sym.Link, iconColor = cs.primary,
        title = "Bind Account",
        subtitle = boundProvidersSummary,
        onClick = { close(); vm.openBindAccountSheet() },
    )
    SettingRow(
        i = 2, n = 5,
        icon = Sym.Key, iconColor = cs.tertiary,
        title = "BYOK Providers",
        subtitle = "${vm.userProviders.size} saved",
        onClick = { close(); vm.showByokSheet = true },
    )
    SettingRow(
        i = 3, n = 5,
        icon = Sym.Backup, iconColor = cs.secondary,
        title = "Backup Workspace",
        subtitle = vm.activeWorkspaceDir().name,
        onClick = { close(); android.pickZipToExport(vm.activeWorkspaceDir()) },
    )
    SettingRow(
        i = 4, n = 5,
        icon = Sym.Info, iconColor = cs.primary,
        title = "About",
        subtitle = "v${BuildConfig.VERSION_NAME}",
        onClick = { close(); vm.overlay = OverlayScreen.ABOUT },
    )

    Spacer(Modifier.height(12.dp))
    CtaButton(
        text = "Sign Out",
        icon = Sym.Close,
        tonal = true,
        onClick = { close(); vm.signOut() },
    )
}

@Composable
private fun AdminUnlockDialog(
    vm: MainViewModel,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var pass by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            MorphBlob(listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Sunny), 0, 52.dp, cs.tertiaryContainer) {
                Icon(Sym.AdminPanelSettings, null, Modifier.size(24.dp), tint = cs.onTertiaryContainer)
            }
        },
        title = { Text("Admin", style = MaterialTheme.typography.headlineSmallEmphasized) },
        text = {
            OutlinedTextField(
                value = pass,
                onValueChange = { pass = it },
                label = { Text("Passphrase") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    vm.haptic(H.SUCCESS)
                    onDismiss()
                    vm.unlockAdminWithPassphrase(pass)
                },
                enabled = pass.isNotBlank(),
                shapes = ButtonDefaults.shapes(),
            ) { Text("Unlock") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun HistorySheet(vm: MainViewModel, onDismiss: () -> Unit) = OpenmiSheet(onDismiss) {
    val convs by vm.conversations.collectAsState()
    val close = LocalSheetClose.current
    SheetTitle("Chats", Sym.History)
    Spacer(Modifier.height(12.dp))
    CtaButton(
        text = "New Chat",
        icon = Sym.Add,
        tonal = true,
        onClick = {
            vm.createNewConversation()
            vm.currentTab = MainTab.CHAT
            close()
        },
    )
    Spacer(Modifier.height(12.dp))
    if (convs.isEmpty()) {
        EmptyState(Sym.Chat, "No chats yet")
    } else {
        convs.forEachIndexed { idx, conv ->
            val selected = conv.id == vm.activeConversationId
            GroupItem(idx, convs.size, selected = selected, onClick = {
                vm.selectConversation(conv.id)
                vm.currentTab = MainTab.CHAT
                close()
            }) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            conv.title.ifBlank { "New Chat" },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${conv.messages.size} msgs",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { vm.haptic(H.LIGHT); vm.deleteConversation(conv.id) }) {
                        Icon(Sym.DeleteOutline, "Delete", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelPickerSheet(vm: MainViewModel, onDismiss: () -> Unit) = OpenmiSheet(onDismiss) {
    val cs = MaterialTheme.colorScheme
    val s = LocalSettings.current
    val close = LocalSheetClose.current
    val currentEffort = normalizeReasoningEffort(s.reasoningEffort)
    SheetTitle("Models", Sym.AutoAwesome)
    Spacer(Modifier.height(12.dp))

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(vertical = 10.dp)) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Sym.Psychology, null, tint = cs.primary, modifier = Modifier.size(16.dp))
                Text(
                    "Reasoning Effort",
                    style = MaterialTheme.typography.labelLargeEmphasized,
                    color = cs.onSurface,
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                REASONING_EFFORT_OPTIONS.forEach { opt ->
                    Choice(
                        on = currentEffort == opt.id,
                        label = opt.label,
                    ) {
                        vm.setReasoningEffort(opt.id)
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    val isUltra = vm.credits.isUltra
    val isPaid = isUltra || vm.credits.isPaid
    val activeModelIdx = vm.activeModelIndex(vm.models, s.selectedModel, s.selectedModelKey)
    vm.models.forEachIndexed { idx, m ->
        val selected = idx == activeModelIdx
        val lockedUltra = !m.isByok && m.ultraOnly && !isUltra
        val lockedPaid = !m.isByok && !m.ultraOnly && m.paidOnly && !isPaid
        GroupItem(idx, vm.models.size, selected = selected, onClick = {
            if (lockedUltra) {
                vm.haptic(H.WARNING)
                vm.showToast("${m.shownName} requires an active Ultra Pass")
            } else if (lockedPaid) {
                vm.haptic(H.WARNING)
                vm.showToast("${m.shownName} requires an active Paid or Ultra Pass")
            } else {
                if (vm.selectModel(m)) {
                    vm.haptic(H.SUCCESS)
                }
                close()
            }
        }) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TonalIcon(
                    if (m.isByok) Sym.Key else if (m.ultraOnly || m.paidOnly) Sym.Diamond else Sym.AutoAwesome,
                    if (m.ultraOnly) cs.primary else if (m.paidOnly) cs.tertiary else cs.primary,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(m.shownName, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (m.ultraOnly) {
                            Surface(
                                shape = CircleShape,
                                color = if (lockedUltra) cs.errorContainer else cs.primaryContainer,
                            ) {
                                Text(
                                    if (lockedUltra) "ULTRA · LOCKED" else "ULTRA",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (lockedUltra) cs.onErrorContainer else cs.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        } else if (m.paidOnly) {
                            Surface(
                                shape = CircleShape,
                                color = if (lockedPaid) cs.errorContainer else cs.tertiaryContainer,
                            ) {
                                Text(
                                    if (lockedPaid) "PRO · LOCKED" else "PRO",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (lockedPaid) cs.onErrorContainer else cs.onTertiaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                        if (m.isByok) {
                            Surface(shape = CircleShape, color = cs.secondaryContainer) {
                                Text("BYOK", style = MaterialTheme.typography.labelSmall, color = cs.onSecondaryContainer, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                        if (m.isVisionCapable) {
                            Surface(shape = CircleShape, color = cs.surfaceContainerHighest) {
                                Row(
                                    Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Icon(Sym.Image, null, tint = cs.primary, modifier = Modifier.size(11.dp))
                                    Text("VISION", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    Text(
                        formatTokens(m.contextWindow.toLong()),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (selected) Icon(Sym.CheckCircle, null, tint = cs.primary)
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    CtaButton(
        text = "BYOK Providers",
        icon = Sym.Key,
        tonal = true,
        onClick = {
            close()
            vm.showByokSheet = true
        },
    )
}

@Composable
private fun EffortPickerSheet(vm: MainViewModel, onDismiss: () -> Unit) = OpenmiSheet(onDismiss) {
    val cs = MaterialTheme.colorScheme
    val s = LocalSettings.current
    val close = LocalSheetClose.current
    val current = normalizeReasoningEffort(s.reasoningEffort)

    SheetTitle(
        title = "Reasoning Effort",
        icon = Sym.Psychology,
        subtitle = "Control how deeply the AI thinks before responding",
    )
    Spacer(Modifier.height(12.dp))

    REASONING_EFFORT_OPTIONS.forEachIndexed { idx, opt ->
        val selected = current == opt.id
        val icon = when (opt.id) {
            "low" -> Sym.Bolt
            "medium" -> Sym.Tune
            "high" -> Sym.Psychology
            else -> Sym.AutoAwesome
        }
        val tint = when (opt.id) {
            "low" -> Safe
            "medium" -> cs.secondary
            "high" -> cs.tertiary
            else -> cs.primary
        }
        GroupItem(idx, REASONING_EFFORT_OPTIONS.size, selected = selected, onClick = {
            vm.setReasoningEffort(opt.id)
            close()
        }) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TonalIcon(icon, tint)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        opt.label,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = cs.onSurface,
                    )
                    Text(
                        opt.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                if (selected) {
                    Icon(Sym.CheckCircle, null, tint = cs.primary)
                }
            }
        }
    }
}

@Composable
private fun BindAccountSheet(
    vm: MainViewModel,
    android: AndroidBridge,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val cs = MaterialTheme.colorScheme
    val session by vm.session.collectAsState()
    val identities = session.identities
    val canUnlink = identities.size > 1

    var emailInput by remember(session.email) { mutableStateOf(session.email) }
    var passwordInput by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var pendingUnlink by remember { mutableStateOf<LinkedIdentity?>(null) }

    pendingUnlink?.let { target ->
        val label = target.provider.replaceFirstChar { it.uppercase() }
        AlertDialog(
            onDismissRequest = { pendingUnlink = null },
            icon = { Icon(Sym.LinkOff, null, tint = cs.error) },
            title = { Text("Unbind $label?", style = MaterialTheme.typography.headlineSmallEmphasized) },
            text = {
                Text(
                    "You will no longer be able to sign in with $label unless you bind it again later.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingUnlink = null
                        vm.unlinkIdentity(target)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError),
                    shapes = ButtonDefaults.shapes(),
                ) { Text("Unbind") }
            },
            dismissButton = {
                TextButton(onClick = { pendingUnlink = null }) { Text("Cancel") }
            },
        )
    }

    SheetTitle(
        title = "Bind Account",
        icon = Sym.Link,
        subtitle = "Link Google, GitHub, or Email to sign in with any method",
    )
    Spacer(Modifier.height(12.dp))

    AnimatedVisibility(vm.bindAccountError != null) {
        vm.bindAccountError?.let { err ->
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cs.errorContainer,
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        err,
                        color = cs.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                    )
                    ErrorReportAction(err, "account binding")
                }
            }
        }
    }
    AnimatedVisibility(vm.bindAccountNotice != null) {
        vm.bindAccountNotice?.let { note ->
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = cs.secondaryContainer,
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            ) {
                Text(
                    note,
                    color = cs.onSecondaryContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }

    Text(
        "Social Accounts",
        style = MaterialTheme.typography.labelLargeEmphasized,
        color = cs.primary,
        modifier = Modifier.padding(bottom = 6.dp),
    )

    val oauthProviders = listOf(
        Triple("google", "Google", Sym.Public),
        Triple("github", "GitHub", Sym.BrandGitHub),
    )
    oauthProviders.forEachIndexed { idx, (providerId, label, icon) ->
        val linked = identities.firstOrNull { it.provider.equals(providerId, ignoreCase = true) }
        GroupItem(idx, oauthProviders.size, selected = linked != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TonalIcon(icon, if (linked != null) Safe else cs.primary)
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(label, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                        if (linked != null) {
                            Surface(shape = Pill, color = tonal(Safe).first) {
                                Text(
                                    "Bound",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tonal(Safe).second,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Text(
                        when {
                            linked == null -> "Not linked"
                            linked.email.isNotBlank() -> linked.email
                            linked.displayName.isNotBlank() -> linked.displayName
                            else -> "Connected"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (linked == null) {
                    FilledTonalButton(
                        onClick = {
                            vm.haptic(H.LIGHT)
                            vm.linkOAuthProvider(providerId, android.openUrl)
                        },
                        enabled = !vm.bindAccountBusy,
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text("Bind")
                    }
                } else if (canUnlink) {
                    TextButton(
                        onClick = {
                            vm.haptic(H.LIGHT)
                            pendingUnlink = linked
                        },
                        enabled = !vm.bindAccountBusy,
                    ) {
                        Text("Unbind", color = cs.error)
                    }
                } else {
                    Icon(Sym.CheckCircle, "Primary", tint = Safe, modifier = Modifier.size(20.dp))
                }
            }
        }
    }

    Spacer(Modifier.height(14.dp))

    val emailIdentity = identities.firstOrNull { it.provider.equals("email", ignoreCase = true) }
    Row(
        Modifier.fillMaxWidth().padding(bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            "Email & Password",
            style = MaterialTheme.typography.labelLargeEmphasized,
            color = cs.primary,
        )
        if (emailIdentity != null) {
            Surface(shape = Pill, color = tonal(Safe).first) {
                Text(
                    "Bound",
                    style = MaterialTheme.typography.labelSmall,
                    color = tonal(Safe).second,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = emailInput,
                onValueChange = { emailInput = it },
                label = { Text("Email") },
                leadingIcon = { Icon(Sym.Mail, null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = passwordInput,
                onValueChange = { passwordInput = it },
                label = { Text(if (emailIdentity != null) "New Password (optional)" else "Set Password (min 6 chars)") },
                leadingIcon = { Icon(Sym.Lock, null) },
                trailingIcon = {
                    IconButton(onClick = { vm.haptic(H.SELECTION); showPassword = !showPassword }) {
                        Icon(if (showPassword) Sym.VisibilityOff else Sym.Visibility, "Toggle password")
                    }
                },
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            CtaButton(
                text = if (emailIdentity != null) "Update Email & Password" else "Bind Email & Password",
                icon = Sym.AddLink,
                loading = vm.bindAccountBusy,
                enabled = !vm.bindAccountBusy && (emailInput.isNotBlank() || passwordInput.isNotBlank()),
                onClick = {
                    vm.bindEmailPassword(emailInput, passwordInput)
                    passwordInput = ""
                },
            )
        }
    }

    Spacer(Modifier.height(10.dp))
    Text(
        "All linked methods share the same Openmi account, credits, and plans across Android, Desktop, CLI, and Web.",
        style = MaterialTheme.typography.labelSmall,
        color = cs.onSurfaceVariant,
    )
}

@Composable
private fun ByokProvidersSheet(vm: MainViewModel, onDismiss: () -> Unit) = OpenmiSheet(onDismiss) {
    val close = LocalSheetClose.current
    val cs = MaterialTheme.colorScheme
    var showFreeApi by remember { mutableStateOf(false) }

    // Standard BYOK form state
    var name by remember { mutableStateOf("") }
    var preset by remember { mutableStateOf("openrouter") }
    var baseUrl by remember { mutableStateOf("https://openrouter.ai/api/v1") }
    var apiKey by remember { mutableStateOf("") }
    var modelsCsv by remember { mutableStateOf("openai/gpt-4o-mini") }

    // Free API quick-add form state
    var selectedFreePreset by remember { mutableStateOf<FreeApiPreset?>(null) }
    var freeName by remember { mutableStateOf("") }
    var freeBaseUrl by remember { mutableStateOf("") }
    var freeModel by remember { mutableStateOf("") }
    var freeCtx by remember { mutableStateOf("32768") }
    var freeKey by remember { mutableStateOf("") }

    val freeChain = remember(vm.userProviders) {
        vm.userProviders
            .filter { it.isFreeApi }
            .sortedBy { it.freeApiPriority }
    }
    val enabledFreeCount = remember(freeChain) { freeChain.count { it.freeApiEnabled } }
    val nonFreeProviders = remember(vm.userProviders) { vm.userProviders.filter { !it.isFreeApi } }

    SheetTitle("Providers (BYOK)", Sym.Key)
    Spacer(Modifier.height(10.dp))

    // BYOK / Free API switcher inside BYOK
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Choice(on = !showFreeApi, label = "BYOK (${vm.userProviders.size})") {
            showFreeApi = false
        }
        Choice(on = showFreeApi, label = "⚡ Free API ($enabledFreeCount)") {
            showFreeApi = true
        }
    }
    Spacer(Modifier.height(12.dp))

    if (showFreeApi) {
        Text(
            "Plug in free API keys in priority order. If #1 hits a rate limit or crashes, Openmi puts it on a 1-minute timeout, trims older middle messages if a backup has a smaller context window, swaps instantly to #2, and switches back to #1 once the timeout ends. Select \"Free API (Auto)\" in Models.",
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))

        if (freeChain.isNotEmpty()) {
            Text(
                "Priority Order",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = cs.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            freeChain.forEachIndexed { idx, p ->
                GroupItem(idx, freeChain.size) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = cs.primaryContainer,
                            ) {
                                Text(
                                    "#${idx + 1}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = cs.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                val statusText = when {
                                    !p.freeApiEnabled -> "Paused"
                                    p.cooldownRemainingSecs > 0 -> "Cooldown · ${p.cooldownRemainingSecs}s"
                                    else -> "Ready"
                                }
                                Text(
                                    "${p.name} · $statusText",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (p.freeApiEnabled) cs.onSurface else cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val modelLabel = p.freeApiModel ?: p.models.firstOrNull() ?: "default"
                                Text(
                                    "$modelLabel · ${p.freeApiContextWindow / 1000}k ctx",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Switch(
                                checked = p.freeApiEnabled,
                                onCheckedChange = { vm.toggleFreeApiProvider(p.id, it) },
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (idx > 0) {
                                        val ids = freeChain.map { it.id }.toMutableList()
                                        val tmp = ids[idx - 1]
                                        ids[idx - 1] = ids[idx]
                                        ids[idx] = tmp
                                        vm.moveFreeApiProvider(ids)
                                    }
                                },
                                enabled = idx > 0,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) { Text("↑ Up", style = MaterialTheme.typography.labelSmall) }
                            OutlinedButton(
                                onClick = {
                                    if (idx < freeChain.lastIndex) {
                                        val ids = freeChain.map { it.id }.toMutableList()
                                        val tmp = ids[idx + 1]
                                        ids[idx + 1] = ids[idx]
                                        ids[idx] = tmp
                                        vm.moveFreeApiProvider(ids)
                                    }
                                },
                                enabled = idx < freeChain.lastIndex,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) { Text("↓ Down", style = MaterialTheme.typography.labelSmall) }
                            if (p.cooldownRemainingSecs > 0) {
                                OutlinedButton(
                                    onClick = { vm.clearFreeApiCooldown(p.id) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                ) { Text("Reset", style = MaterialTheme.typography.labelSmall) }
                            }
                            TextButton(
                                onClick = { vm.removeProviderFromFreeApi(p.id) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) { Text("Remove", color = cs.error, style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        Text(
            "Quick-Add Free API Presets",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = cs.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DEFAULT_FREE_API_PRESETS.forEach { fp ->
                val inChain = freeChain.any { it.preset == fp.id }
                Choice(
                    on = selectedFreePreset?.id == fp.id,
                    label = if (inChain) "${fp.label} ✓" else fp.label,
                ) {
                    selectedFreePreset = fp
                    freeName = fp.label
                    freeBaseUrl = fp.baseUrl
                    freeModel = fp.defaultModel
                    freeCtx = fp.contextWindow.toString()
                    freeKey = ""
                }
            }
        }

        val activePreset = selectedFreePreset
        if (activePreset != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                activePreset.hint,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = freeName,
                onValueChange = { freeName = it },
                label = { Text("Display Name") },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = freeModel,
                onValueChange = { freeModel = it },
                label = { Text("Free Model ID") },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = freeCtx,
                onValueChange = { freeCtx = it.filter { ch -> ch.isDigit() } },
                label = { Text("Context Window (for auto-trim)") },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = freeKey,
                onValueChange = { freeKey = it },
                label = { Text("API Key") },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            CtaButton(
                text = "Add to Free API Chain",
                icon = Sym.Save,
                enabled = freeName.isNotBlank() && freeBaseUrl.isNotBlank() && freeModel.isNotBlank() && freeKey.isNotBlank(),
                onClick = {
                    vm.addFreeApiProvider(
                        name = freeName,
                        preset = selectedFreePreset?.id ?: "custom",
                        baseUrl = freeBaseUrl,
                        key = freeKey,
                        modelId = freeModel,
                        contextWindow = freeCtx.toIntOrNull() ?: 32768,
                    )
                    selectedFreePreset = null
                    freeKey = ""
                },
            )
        }

        if (nonFreeProviders.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Text(
                "Include Saved BYOK Providers",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = cs.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            nonFreeProviders.forEachIndexed { idx, p ->
                GroupItem(idx, nonFreeProviders.size) {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                            Text(
                                p.models.firstOrNull() ?: p.baseUrl,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { vm.includeProviderInFreeApi(p) }) {
                            Text("+ Free API")
                        }
                    }
                }
            }
        }
    } else {
        if (vm.userProviders.isNotEmpty()) {
            vm.userProviders.forEachIndexed { idx, p ->
                GroupItem(idx, vm.userProviders.size) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (p.isFreeApi) "${p.name} · ⚡ Free API" else p.name,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                "${p.baseUrl} · ${p.models.joinToString()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { vm.removeUserByokProvider(p.id) }) {
                            Icon(Sym.DeleteOutline, "Remove", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AI_PROVIDER_PRESETS.forEach { (label, url) ->
                val id = label.lowercase().substringBefore(' ')
                Choice(on = preset == id, label = label) {
                    preset = id
                    if (url.isNotBlank()) baseUrl = url
                    if (name.isBlank()) name = label
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL") }, singleLine = true, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("API Key") }, singleLine = true, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = modelsCsv, onValueChange = { modelsCsv = it }, label = { Text("Models") }, singleLine = true, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(14.dp))
        CtaButton(
            text = "Save Provider",
            icon = Sym.Save,
            enabled = name.isNotBlank() && baseUrl.isNotBlank() && apiKey.isNotBlank(),
            onClick = {
                vm.addUserByokProvider(name, preset, baseUrl, apiKey, modelsCsv)
                close()
            },
        )
    }
}

@Composable
private fun NotificationsInboxSheet(
    vm: MainViewModel,
    android: AndroidBridge,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val cs = MaterialTheme.colorScheme
    val items = vm.userNotifications

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            SheetTitle(
                "Notifications",
                Sym.Notifications,
                if (vm.unreadNotificationsCount > 0) "${vm.unreadNotificationsCount} unread" else "All caught up",
            )
        }
        if (vm.unreadNotificationsCount > 0) {
            TextButton(onClick = { vm.haptic(H.SELECTION); vm.markAllNotificationsRead() }) {
                Text("Mark all read")
            }
        }
    }
    Spacer(Modifier.height(10.dp))

    if (items.isEmpty()) {
        EmptyState(Sym.Notifications, "No notifications yet", "Global broadcasts and direct messages from Openmi appear here.")
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items.forEachIndexed { idx, n ->
                val accent = when (n.severity) {
                    "critical" -> cs.error
                    "warning" -> Caution
                    "success" -> Safe
                    else -> cs.primary
                }
                GroupItem(
                    i = idx,
                    n = items.size,
                    selected = !n.isRead,
                    onClick = {
                        vm.markNotificationRead(n.id)
                        if (OpenmiNotifications.isSafeActionUrl(n.actionUrl)) {
                            android.openUrl(n.actionUrl.trim())
                        }
                    },
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        TonalIcon(
                            if (n.isGlobal) Sym.Campaign else Sym.Notifications,
                            accent,
                            size = 36.dp,
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    n.title,
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = if (n.isRead) FontWeight.Medium else FontWeight.Bold,
                                    ),
                                    color = cs.onSurface,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Surface(
                                    shape = CircleShape,
                                    color = accent.copy(alpha = 0.15f),
                                ) {
                                    Text(
                                        if (n.isGlobal) "GLOBAL" else "DIRECT",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = accent,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    )
                                }
                            }
                            if (n.body.isNotBlank()) {
                                Text(
                                    n.body,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            if (n.actionUrl.isNotBlank()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(top = 2.dp),
                                ) {
                                    Icon(Sym.OpenInNew, null, tint = cs.primary, modifier = Modifier.size(13.dp))
                                    Text(
                                        n.actionUrl,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        if (!n.isRead) {
                            Box(
                                Modifier
                                    .padding(top = 6.dp)
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(cs.primary),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommandApprovalDialog(
    pending: PendingCommandApproval,
    onApprove: () -> Unit,
    onApproveAlways: () -> Unit,
    onDeny: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDeny,
        icon = { Icon(Sym.Warning, contentDescription = null, tint = cs.error) },
        title = { Text("Confirm Shell Command") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "The AI agent requested a command that ${pending.reason}.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = cs.surfaceContainerHighest,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        pending.command,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        ),
                        color = cs.onSurface,
                        modifier = Modifier
                            .padding(12.dp)
                            .horizontalScroll(rememberScrollState()),
                    )
                }
                Text(
                    "Review carefully before allowing execution.",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
                FilledTonalButton(
                    onClick = onApproveAlways,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Sym.DoneAll, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Approve without asking again")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDeny) {
                Text("Deny")
            }
        },
        confirmButton = {
            Button(
                onClick = onApprove,
                colors = ButtonDefaults.buttonColors(
                    containerColor = cs.error,
                    contentColor = cs.onError,
                ),
            ) {
                Text("Run Command")
            }
        },
    )
}

@Composable
private fun AskUserDialog(
    pending: PendingUserQuestion,
    onAnswer: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var customAnswer by remember(pending) { mutableStateOf("") }
    val showCustomInput = pending.allowCustom || pending.options.isEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Sym.HelpOutline, contentDescription = null, tint = cs.primary) },
        title = { Text("Openmi asks") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = pending.question,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurface,
                )
                if (pending.options.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        pending.options.forEach { option ->
                            Surface(
                                onClick = { onAnswer(option) },
                                shape = RoundedCornerShape(14.dp),
                                color = cs.surfaceContainerHigh,
                                border = BorderStroke(1.dp, cs.outlineVariant),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                ) {
                                    Text(
                                        text = option,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = cs.onSurface,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Icon(
                                        Sym.ChevronRight,
                                        contentDescription = null,
                                        tint = cs.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                if (showCustomInput) {
                    OutlinedTextField(
                        value = customAnswer,
                        onValueChange = { customAnswer = it },
                        placeholder = { Text("Type a custom answer…") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                val trimmed = customAnswer.trim()
                                if (trimmed.isNotEmpty()) onAnswer(trimmed)
                            },
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Skip")
            }
        },
        confirmButton = {
            if (showCustomInput) {
                Button(
                    onClick = { onAnswer(customAnswer.trim()) },
                    enabled = customAnswer.isNotBlank(),
                ) {
                    Text("Send")
                }
            }
        },
    )
}

@Composable
private fun ModelDataConsentDialog(
    model: ModelInfo,
    saving: Boolean,
    error: String?,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var checked by remember(model.id) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = {
            Text(
                text = "Data usage notice · ${model.shownName}",
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Providers of this model MAY keep or train on your inputs. Do not enter personal data of others or sensitive data. If you object, this model is not available to you.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .selectable(
                            selected = checked,
                            enabled = !saving,
                            role = Role.Checkbox,
                            onClick = { checked = !checked },
                        )
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = null,
                        enabled = !saving,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "I understand my prompts and code may be used by providers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurface,
                    )
                }
                if (!error.isNullOrBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                            modifier = Modifier.weight(1f),
                        )
                        ErrorReportAction(error, "model consent")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) {
                Text("Cancel")
            }
        },
        confirmButton = {
            Button(
                onClick = onAccept,
                enabled = checked && !saving,
            ) {
                Text(if (saving) "Saving..." else "Continue")
            }
        },
    )
}



