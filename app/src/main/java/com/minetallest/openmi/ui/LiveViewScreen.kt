package com.minetallest.openmi.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.minetallest.openmi.agent.DiffLineKind
import com.minetallest.openmi.agent.LiveAgentCursor
import com.minetallest.openmi.agent.LiveCursorAction
import com.minetallest.openmi.agent.LiveDiffLine
import com.minetallest.openmi.agent.LiveFileSnapshot
import com.minetallest.openmi.agent.LiveFileStatus
import com.minetallest.openmi.agent.LiveTerminalEntry
import com.minetallest.openmi.agent.LiveViewState
import com.minetallest.openmi.agent.SwarmSession
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.roundToInt

/**
 * Full-screen Android Live View theater mode.
 * Displays real-time syntax-highlighted code & inline +/- diffs, animated multi-agent AI cursors
 * clicking/typing across files, a live workspace file tree highlighting modified files, and a
 * collapsible terminal & tool activity dock.
 */
@Composable
fun LiveViewScreen(
    vm: MainViewModel,
    initialFocusAgent: String? = null,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val liveState by vm.agentController.liveViewController.state.collectAsState()
    val swarmSession by vm.agentController.swarmController.session.collectAsState()
    val activeWsDir = vm.activeWorkspaceDir()
    val workspaceDir = remember(liveState.workspaceRoot, liveState.isLive, activeWsDir.absolutePath) {
        if (liveState.isLive && liveState.workspaceRoot.isNotBlank()) File(liveState.workspaceRoot)
        else activeWsDir
    }

    var followAi by remember { mutableStateOf(true) }
    var diffMode by remember { mutableStateOf(true) }
    var showFileTree by remember { mutableStateOf(false) }
    var selectedAgent by remember(initialFocusAgent) { mutableStateOf(initialFocusAgent) }
    var pinnedFilePath by remember { mutableStateOf<String?>(null) }
    var dockTab by remember { mutableIntStateOf(0) } // 0 = Activity, 1 = Terminal, 2 = Thoughts
    var dockExpanded by remember { mutableStateOf(false) }

    // Resolve which file is displayed on the Live View stage
    val displayedFile: LiveFileSnapshot? = remember(liveState, followAi, selectedAgent, pinnedFilePath) {
        when {
            !followAi && pinnedFilePath != null -> liveState.files[pinnedFilePath] ?: liveState.activeFile
            selectedAgent != null -> {
                val cursorFile = liveState.cursors[selectedAgent]?.targetFile
                if (!cursorFile.isNullOrBlank()) liveState.files[cursorFile] ?: liveState.activeFile
                else liveState.activeFile
            }
            else -> liveState.activeFile
        }
    }

    // Automatically open files the AI already edited (or most recently modified workspace file)
    // so Live View doesn't show an empty stage when opened after edits or across sessions.
    LaunchedEffect(workspaceDir.absolutePath, vm.activeConversationId, displayedFile == null) {
        vm.syncLiveViewForActiveWorkspace()
    }

    val codeListState = rememberLazyListState()
    val terminalListState = rememberLazyListState()

    // Remember which (filePath -> editSequence) have already finished their line-by-line reveal
    // so switching tabs/files doesn't replay old edits.
    val completedRevealSeqs = remember { mutableStateMapOf<String, Long>() }
    var revealProgressCount by remember { mutableIntStateOf(Int.MAX_VALUE) }
    var activeWritingIndex by remember { mutableStateOf<Int?>(null) }
    var activeWritingLineNo by remember { mutableStateOf<Int?>(null) }
    var activeWritingCol by remember { mutableIntStateOf(0) }

    val showDiffForFile = diffMode && displayedFile != null && displayedFile.diffLines.isNotEmpty()

    // Auto-scroll code canvas to the AI cursor's target line when Follow AI is enabled
    val activeCursorForFile = remember(liveState.cursors, displayedFile?.path, selectedAgent) {
        val list = liveState.cursors.values.toList()
        when {
            selectedAgent != null -> list.firstOrNull { it.agentName == selectedAgent }
            displayedFile != null -> list
                .filter { it.targetFile == displayedFile.path }
                .maxByOrNull { it.updatedAtMs }
                ?: list.maxByOrNull { it.updatedAtMs }
            else -> list.maxByOrNull { it.updatedAtMs }
        }
    }

    // Progressive line-by-line writer: smoothly reveals newly created or edited lines instead of snapping
    LaunchedEffect(displayedFile?.path, displayedFile?.editSequence, showDiffForFile) {
        val file = displayedFile
        if (file == null) {
            revealProgressCount = Int.MAX_VALUE
            activeWritingIndex = null
            activeWritingLineNo = null
            return@LaunchedEffect
        }
        val isWriteOrEdit = (file.status == LiveFileStatus.CREATED || file.status == LiveFileStatus.EDITING) &&
            file.lastModifiedBy != "you"
        val alreadyRevealed = completedRevealSeqs[file.path] == file.editSequence
        val isFreshEdit = liveState.isLive || (System.currentTimeMillis() - file.lastUpdatedMs) < 12_000L

        if (!isWriteOrEdit || alreadyRevealed || !isFreshEdit) {
            revealProgressCount = Int.MAX_VALUE
            activeWritingIndex = null
            activeWritingLineNo = null
            return@LaunchedEffect
        }

        if (showDiffForFile) {
            val diffLines = file.diffLines
            val firstChangedIdx = diffLines.indexOfFirst { it.kind != DiffLineKind.UNCHANGED }
            val lastChangedIdx = diffLines.indexOfLast { it.kind != DiffLineKind.UNCHANGED }
            if (firstChangedIdx < 0 || lastChangedIdx < firstChangedIdx) {
                revealProgressCount = diffLines.size
                activeWritingIndex = null
                activeWritingLineNo = null
                completedRevealSeqs[file.path] = file.editSequence
                return@LaunchedEffect
            }
            val spanCount = (lastChangedIdx - firstChangedIdx + 1).coerceAtLeast(1)
            // Keep per-line cadence smooth (~42ms) while capping total reveal at ~3.2s on large files
            val baseStepMs = (3_200L / spanCount).coerceIn(14L, 52L)
            revealProgressCount = firstChangedIdx
            if (followAi) {
                codeListState.animateScrollToItem((firstChangedIdx - 4).coerceAtLeast(0))
            }
            for (idx in firstChangedIdx..lastChangedIdx) {
                val line = diffLines[idx]
                revealProgressCount = idx + 1
                activeWritingIndex = idx
                activeWritingLineNo = line.newLineNumber ?: line.oldLineNumber ?: (idx + 1)
                activeWritingCol = line.text.length.coerceIn(2, 42)
                if (followAi) {
                    val vis = codeListState.layoutInfo.visibleItemsInfo
                    val lastVis = vis.lastOrNull()?.index ?: 0
                    val firstVis = vis.firstOrNull()?.index ?: 0
                    if (vis.isEmpty() || idx >= lastVis - 3 || idx < firstVis + 1) {
                        codeListState.animateScrollToItem((idx - 5).coerceAtLeast(0))
                    }
                }
                val stepDelay = when (line.kind) {
                    DiffLineKind.ADDED -> baseStepMs
                    DiffLineKind.REMOVED -> (baseStepMs / 2L).coerceAtLeast(10L)
                    DiffLineKind.UNCHANGED -> (baseStepMs / 3L).coerceAtLeast(8L)
                }
                delay(stepDelay)
            }
            revealProgressCount = diffLines.size
            activeWritingIndex = null
            activeWritingLineNo = null
            completedRevealSeqs[file.path] = file.editSequence
        } else {
            val lines = file.lines
            if (lines.isEmpty()) {
                revealProgressCount = 0
                activeWritingIndex = null
                activeWritingLineNo = null
                completedRevealSeqs[file.path] = file.editSequence
                return@LaunchedEffect
            }
            val startIdx = if (file.status == LiveFileStatus.CREATED) {
                0
            } else {
                ((file.changedLineRange?.first ?: file.focusLine) - 1).coerceIn(0, lines.lastIndex)
            }
            val endIdx = if (file.status == LiveFileStatus.CREATED) {
                lines.lastIndex
            } else {
                ((file.changedLineRange?.last ?: file.focusLine) - 1).coerceIn(startIdx, lines.lastIndex)
            }
            val spanCount = (endIdx - startIdx + 1).coerceAtLeast(1)
            val stepMs = (3_200L / spanCount).coerceIn(14L, 52L)
            revealProgressCount = startIdx
            if (followAi) {
                codeListState.animateScrollToItem((startIdx - 4).coerceAtLeast(0))
            }
            for (idx in startIdx..endIdx) {
                revealProgressCount = idx + 1
                activeWritingIndex = idx
                activeWritingLineNo = idx + 1
                activeWritingCol = lines[idx].length.coerceIn(2, 42)
                if (followAi) {
                    val vis = codeListState.layoutInfo.visibleItemsInfo
                    val lastVis = vis.lastOrNull()?.index ?: 0
                    val firstVis = vis.firstOrNull()?.index ?: 0
                    if (vis.isEmpty() || idx >= lastVis - 3 || idx < firstVis + 1) {
                        codeListState.animateScrollToItem((idx - 5).coerceAtLeast(0))
                    }
                }
                delay(stepMs)
            }
            revealProgressCount = lines.size
            activeWritingIndex = null
            activeWritingLineNo = null
            completedRevealSeqs[file.path] = file.editSequence
        }
    }

    // Gentle scroll when reading/navigating files (not mid-write reveal)
    LaunchedEffect(
        displayedFile?.path,
        displayedFile?.editSequence,
        activeCursorForFile?.targetLine,
        followAi,
        diffMode,
    ) {
        if (!followAi || displayedFile == null || activeWritingIndex != null) return@LaunchedEffect
        val targetLine = activeCursorForFile?.takeIf { it.targetFile == displayedFile.path }?.targetLine
            ?: displayedFile.focusLine
        val idx = if (diffMode && displayedFile.diffLines.isNotEmpty()) {
            displayedFile.diffLines.indexOfFirst { it.newLineNumber == targetLine || it.kind != DiffLineKind.UNCHANGED }
                .coerceAtLeast(0)
        } else {
            (targetLine - 1).coerceIn(0, (displayedFile.lines.size - 1).coerceAtLeast(0))
        }
        codeListState.animateScrollToItem((idx - 4).coerceAtLeast(0))
    }

    LaunchedEffect(liveState.entries.size, dockTab) {
        if (liveState.entries.isNotEmpty()) {
            terminalListState.animateScrollToItem(liveState.entries.lastIndex)
        }
    }

    val pulse = rememberInfiniteTransition(label = "live_pulse")
    val liveDotAlpha by pulse.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(750), RepeatMode.Reverse),
        label = "live_dot",
    )

    // Deep slate IDE surface for crisp syntax + diff contrast
    val ideBg = Color(0xFF0B0F17)
    val ideSurface = Color(0xFF111827)
    val ideSurfaceHigh = Color(0xFF1A2234)
    val ideBorder = Color(0xFF26324A)

    Column(
        Modifier
            .fillMaxSize()
            .background(ideBg)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 1. Top Cinema Control Bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(ideSurface)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                Icon(Sym.ArrowBack, "Back", tint = Color(0xFFE2E8F0), modifier = Modifier.size(20.dp))
            }

            // LIVE / IDLE status badge
            Surface(
                shape = CircleShape,
                color = if (liveState.isLive) Color(0xFF064E3B) else Color(0xFF1E293B),
                border = BorderStroke(1.dp, if (liveState.isLive) Color(0xFF34D399) else ideBorder),
            ) {
                Row(
                    Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .size(7.dp)
                            .alpha(if (liveState.isLive) liveDotAlpha else 0.7f)
                            .clip(CircleShape)
                            .background(if (liveState.isLive) Color(0xFF34D399) else Color(0xFF94A3B8)),
                    )
                    Text(
                        if (liveState.isLive) "LIVE" else "IDLE",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (liveState.isLive) Color(0xFF6EE7B7) else Color(0xFFCBD5E1),
                    )
                }
            }

            Spacer(Modifier.weight(1f))

            // Follow AI toggle
            LiveTogglePill(
                label = if (followAi) "Follow" else "Free",
                icon = Sym.AdsClick,
                active = followAi,
                activeColor = Color(0xFF38BDF8),
                onClick = {
                    vm.haptic(H.SELECTION)
                    followAi = !followAi
                    if (followAi) pinnedFilePath = null
                },
            )

            // Diff / Code toggle
            LiveTogglePill(
                label = if (diffMode) "Diff" else "Code",
                icon = Sym.CodeBlocks,
                active = diffMode,
                activeColor = Color(0xFFA78BFA),
                onClick = {
                    vm.haptic(H.SELECTION)
                    diffMode = !diffMode
                },
            )

            // File Tree toggle
            IconButton(
                onClick = { vm.haptic(H.LIGHT); showFileTree = !showFileTree },
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(if (showFileTree) Color(0xFF1E3A5F) else Color.Transparent),
            ) {
                Icon(
                    Sym.FolderOpen,
                    "Files",
                    tint = if (showFileTree) Color(0xFF38BDF8) else Color(0xFFCBD5E1),
                    modifier = Modifier.size(19.dp),
                )
            }

            // Swarm Board shortcut (when swarm active or has history)
            if (swarmSession.hasContent) {
                Surface(
                    onClick = { vm.haptic(H.LIGHT); vm.showSwarmSheet = true },
                    shape = CircleShape,
                    color = Color(0xFF312E81),
                    border = BorderStroke(1.dp, Color(0xFF818CF8)),
                ) {
                    Row(
                        Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(Sym.Hive, "Swarm", tint = Color(0xFFC7D2FE), modifier = Modifier.size(15.dp))
                        Text(
                            "${swarmSession.members.size}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFE0E7FF),
                        )
                    }
                }
            }

            if (liveState.isLive) {
                IconButton(
                    onClick = { vm.haptic(H.WARNING); vm.stopAgent() },
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF7F1D1D)),
                ) {
                    Icon(Sym.Close, "Stop", tint = Color(0xFFFCA5A5), modifier = Modifier.size(17.dp))
                }
            }
        }

        // 2. Multi-Agent Cursor Strip
        if (liveState.cursors.isNotEmpty() || swarmSession.hasContent) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(ideSurface.copy(alpha = 0.9f))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AgentFilterPill(
                    label = "All",
                    sublabel = "${liveState.totalEdits} edits · ${liveState.totalReads} reads",
                    accent = Color(0xFF38BDF8),
                    selected = selectedAgent == null,
                    pulsing = false,
                    pulseAlpha = 1f,
                    onClick = { selectedAgent = null; followAi = true },
                )
                liveState.cursors.values.forEach { cursor ->
                    val isBusy = cursor.actionKind != LiveCursorAction.IDLE
                    AgentFilterPill(
                        label = "@${cursor.agentName}",
                        sublabel = cursor.actionLabel.ifBlank { cursor.actionKind.label },
                        accent = Color(cursor.colorArgb),
                        selected = selectedAgent == cursor.agentName,
                        pulsing = isBusy && liveState.isLive,
                        pulseAlpha = liveDotAlpha,
                        onClick = {
                            selectedAgent = if (selectedAgent == cursor.agentName) null else cursor.agentName
                            followAi = true
                        },
                    )
                }
            }
        }

        // 3. Active File Breadcrumb & Diff Stats Bar
        Row(
            Modifier
                .fillMaxWidth()
                .background(ideSurfaceHigh)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                Sym.Code,
                contentDescription = null,
                tint = displayedFile?.let { Color(it.lastModifiedColorArgb) } ?: Color(0xFF64748B),
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = displayedFile?.relativePath ?: "Waiting for agent file activity…",
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                color = Color(0xFFE2E8F0),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (displayedFile != null) {
                if (displayedFile.addedCount > 0) {
                    Text(
                        "+${displayedFile.addedCount}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                        color = Color(0xFF4ADE80),
                    )
                }
                if (displayedFile.removedCount > 0) {
                    Text(
                        "-${displayedFile.removedCount}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                        color = Color(0xFFF87171),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(displayedFile.lastModifiedColorArgb).copy(alpha = 0.16f),
                ) {
                    Text(
                        "@${displayedFile.lastModifiedBy}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(displayedFile.lastModifiedColorArgb),
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }

        HorizontalDivider(color = ideBorder, thickness = 1.dp)

        // 4. Main Stage: Collapsible Workspace File Tree + Live Code/Diff Canvas + Animated AI Cursors
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            Row(Modifier.fillMaxSize()) {
                // Slide-in Live Workspace File Tree
                AnimatedVisibility(
                    visible = showFileTree,
                    enter = expandHorizontally() + fadeIn(),
                    exit = shrinkHorizontally() + fadeOut(),
                ) {
                    LiveWorkspaceTreePanel(
                        workspaceDir = workspaceDir,
                        liveState = liveState,
                        selectedPath = displayedFile?.path,
                        onSelectFile = { file ->
                            vm.haptic(H.SELECTION)
                            followAi = false
                            pinnedFilePath = file.absolutePath
                            vm.agentController.liveViewController.openFileManually(file, workspaceDir)
                        },
                    )
                }

                // Live Code & Diff Stage with Floating Multi-Agent Cursors
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .onSizeChanged { canvasSize = it },
                    ) {
                        if (displayedFile == null) {
                            LiveViewEmptyStage(
                                isLive = liveState.isLive,
                                latestThought = liveState.latestThought,
                                onOpenFiles = { showFileTree = true },
                            )
                        } else {
                            LiveCodeAndDiffCanvas(
                                file = displayedFile,
                                diffMode = diffMode,
                                listState = codeListState,
                                revealLimit = revealProgressCount,
                                activeWritingIndex = activeWritingIndex,
                            )
                        }

                        // Floating Animated AI Mouse Cursors Overlay
                        val visibleCursors = remember(liveState.cursors, displayedFile?.path, selectedAgent) {
                            liveState.cursors.values.filter { c ->
                                (selectedAgent == null || c.agentName == selectedAgent) &&
                                    (c.actionKind != LiveCursorAction.IDLE || liveState.isLive)
                            }
                        }
                        visibleCursors.forEachIndexed { idx, cursor ->
                            val writingLine = activeWritingLineNo
                            val syncedCursor = if (
                                writingLine != null &&
                                displayedFile != null &&
                                cursor.targetFile == displayedFile.path &&
                                cursor.agentName == displayedFile.lastModifiedBy
                            ) {
                                cursor.copy(
                                    targetLine = writingLine,
                                    targetColumn = activeWritingCol,
                                    actionKind = LiveCursorAction.TYPING,
                                )
                            } else {
                                cursor
                            }
                            AnimatedAiCursorOverlay(
                                cursor = syncedCursor,
                                canvasSize = canvasSize,
                                file = displayedFile,
                                firstVisibleLine = codeListState.firstVisibleItemIndex + 1,
                                fallbackSlot = idx,
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = ideBorder, thickness = 1.dp)

        // 5. Collapsible Live Terminal & Tool Activity Dock
        LiveActivityDock(
            liveState = liveState,
            dockTab = dockTab,
            expanded = dockExpanded,
            listState = terminalListState,
            onSelectTab = { dockTab = it },
            onToggleExpand = { dockExpanded = !dockExpanded },
        )
    }
}

@Composable
private fun LiveTogglePill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (active) activeColor.copy(alpha = 0.18f) else Color(0xFF1E293B),
        border = BorderStroke(1.dp, if (active) activeColor.copy(alpha = 0.65f) else Color(0xFF334155)),
    ) {
        Row(
            Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(icon, null, tint = if (active) activeColor else Color(0xFF94A3B8), modifier = Modifier.size(14.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (active) activeColor else Color(0xFFCBD5E1),
            )
        }
    }
}

@Composable
private fun AgentFilterPill(
    label: String,
    sublabel: String,
    accent: Color,
    selected: Boolean,
    pulsing: Boolean,
    pulseAlpha: Float,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) accent.copy(alpha = 0.18f) else Color(0xFF1E293B),
        border = BorderStroke(1.dp, if (selected) accent else Color(0xFF334155)),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .alpha(if (pulsing) pulseAlpha else 1f)
                    .clip(CircleShape)
                    .background(accent),
            )
            Column {
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFF1F5F9),
                    maxLines = 1,
                )
                Text(
                    sublabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = Color(0xFF94A3B8),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp),
                )
            }
        }
    }
}

@Composable
private fun LiveWorkspaceTreePanel(
    workspaceDir: File,
    liveState: LiveViewState,
    selectedPath: String?,
    onSelectFile: (File) -> Unit,
) {
    val workspaceFiles = remember(workspaceDir.absolutePath, liveState.lastEventMs) {
        runCatching {
            workspaceDir.listFiles().orEmpty()
                .filter { !it.name.startsWith(".") && it.name != "node_modules" && it.name != "build" }
                .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
                .take(40)
        }.getOrDefault(emptyList())
    }
    val touched = liveState.sortedFiles

    Column(
        Modifier
            .width(210.dp)
            .fillMaxHeight()
            .background(Color(0xFF0E1420)),
    ) {
        Text(
            "LIVE FILES",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF64748B),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            if (touched.isNotEmpty()) {
                item {
                    Text(
                        "Touched (${touched.size})",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF38BDF8),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                items(touched, key = { "touched:${it.path}" }) { snap ->
                    val isSelected = snap.path == selectedPath
                    val badgeColor = when (snap.status) {
                        LiveFileStatus.CREATED -> Color(0xFF4ADE80)
                        LiveFileStatus.EDITING -> Color(0xFFFBBF24)
                        LiveFileStatus.DELETED -> Color(0xFFF87171)
                        LiveFileStatus.READING -> Color(0xFF38BDF8)
                        LiveFileStatus.VIEWED -> Color(0xFF94A3B8)
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(if (isSelected) Color(0xFF1E293B) else Color.Transparent)
                            .clickable { onSelectFile(File(snap.path)) }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Box(
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(Color(snap.lastModifiedColorArgb)),
                        )
                        Text(
                            snap.fileName,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = if (isSelected) Color.White else Color(0xFFCBD5E1),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            snap.status.badge,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = badgeColor,
                        )
                    }
                }
            }

            if (workspaceFiles.isNotEmpty()) {
                item {
                    Text(
                        "Workspace",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF64748B),
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 4.dp),
                    )
                }
                items(workspaceFiles, key = { "ws:${it.absolutePath}" }) { file ->
                    val isSelected = file.absolutePath == selectedPath
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(if (isSelected) Color(0xFF1E293B) else Color.Transparent)
                            .clickable(enabled = file.isFile) { onSelectFile(file) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            if (file.isDirectory) Sym.Folder else Sym.Description,
                            contentDescription = null,
                            tint = if (file.isDirectory) Color(0xFF60A5FA) else Color(0xFF94A3B8),
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            file.name,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = if (file.isDirectory) Color(0xFF93C5FD) else Color(0xFFCBD5E1),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
    VerticalDivider(color = Color(0xFF26324A), thickness = 1.dp)
}

@Composable
private fun LiveCodeAndDiffCanvas(
    file: LiveFileSnapshot,
    diffMode: Boolean,
    listState: androidx.compose.foundation.lazy.LazyListState,
    revealLimit: Int,
    activeWritingIndex: Int?,
) {
    val showDiff = diffMode && file.diffLines.isNotEmpty()
    val hScroll = rememberScrollState()
    val accentColor = Color(file.lastModifiedColorArgb)

    val visibleDiffLines = remember(file.path, file.editSequence, file.diffLines, revealLimit, showDiff) {
        if (!showDiff) emptyList()
        else if (revealLimit >= file.diffLines.size) file.diffLines
        else file.diffLines.take(revealLimit.coerceAtLeast(0))
    }
    val visiblePlainLines = remember(file.path, file.editSequence, file.lines, revealLimit, showDiff) {
        if (showDiff) emptyList()
        else if (revealLimit >= file.lines.size) file.lines
        else file.lines.take(revealLimit.coerceAtLeast(0))
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0F17)),
        contentPadding = PaddingValues(vertical = 10.dp),
    ) {
        if (showDiff) {
            itemsIndexed(
                items = visibleDiffLines,
                key = { idx, line -> "${file.path}:d:$idx:${line.kind}" },
            ) { idx, diffLine ->
                DiffCodeRow(
                    diffLine = diffLine,
                    language = file.language,
                    hScroll = hScroll,
                    isWritingNow = activeWritingIndex == idx,
                    animateEntrance = activeWritingIndex != null && idx >= (activeWritingIndex - 3),
                    accentColor = accentColor,
                )
            }
        } else {
            itemsIndexed(
                items = visiblePlainLines,
                key = { idx, _ -> "${file.path}:c:$idx" },
            ) { idx, lineText ->
                val lineNo = idx + 1
                val isChanged = file.changedLineRange?.contains(lineNo) == true
                PlainCodeRow(
                    lineNumber = lineNo,
                    text = lineText,
                    language = file.language,
                    highlighted = isChanged,
                    highlightColor = accentColor,
                    hScroll = hScroll,
                    isWritingNow = activeWritingIndex == idx,
                    animateEntrance = activeWritingIndex != null && idx >= (activeWritingIndex - 3),
                )
            }
        }
    }
}

@Composable
private fun DiffCodeRow(
    diffLine: LiveDiffLine,
    language: String,
    hScroll: androidx.compose.foundation.ScrollState,
    isWritingNow: Boolean,
    animateEntrance: Boolean,
    accentColor: Color,
) {
    val entranceAlpha = remember(animateEntrance) {
        androidx.compose.animation.core.Animatable(if (animateEntrance) 0f else 1f)
    }
    LaunchedEffect(animateEntrance) {
        if (animateEntrance) {
            entranceAlpha.animateTo(1f, tween(160, easing = FastOutSlowInEasing))
        }
    }
    val bg by animateColorAsState(
        targetValue = when {
            isWritingNow -> accentColor.copy(alpha = 0.24f)
            diffLine.kind == DiffLineKind.ADDED -> Color(0xFF14532D).copy(alpha = 0.45f)
            diffLine.kind == DiffLineKind.REMOVED -> Color(0xFF7F1D1D).copy(alpha = 0.42f)
            else -> Color.Transparent
        },
        animationSpec = tween(180),
        label = "diff_bg",
    )
    val gutterColor = when {
        isWritingNow -> accentColor
        diffLine.kind == DiffLineKind.ADDED -> Color(0xFF4ADE80)
        diffLine.kind == DiffLineKind.REMOVED -> Color(0xFFF87171)
        else -> Color(0xFF475569)
    }
    val prefix = when (diffLine.kind) {
        DiffLineKind.ADDED -> "+"
        DiffLineKind.REMOVED -> "-"
        DiffLineKind.UNCHANGED -> " "
    }
    val lineNumStr = (diffLine.newLineNumber ?: diffLine.oldLineNumber)?.toString()?.padStart(4, ' ') ?: "    "
    val styled = remember(diffLine.text, language) { highlightCodeLine(diffLine.text, language) }

    Row(
        Modifier
            .fillMaxWidth()
            .alpha(entranceAlpha.value)
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 1.5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = "$lineNumStr $prefix",
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
            ),
            color = gutterColor,
            modifier = Modifier.width(48.dp),
        )
        Row(
            Modifier
                .weight(1f)
                .horizontalScroll(hScroll),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = styled,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                ),
                softWrap = false,
            )
            if (isWritingNow) {
                Box(
                    Modifier
                        .padding(start = 2.dp)
                        .width(2.dp)
                        .height(14.dp)
                        .background(accentColor),
                )
            }
        }
    }
}

@Composable
private fun PlainCodeRow(
    lineNumber: Int,
    text: String,
    language: String,
    highlighted: Boolean,
    highlightColor: Color,
    hScroll: androidx.compose.foundation.ScrollState,
    isWritingNow: Boolean,
    animateEntrance: Boolean,
) {
    val entranceAlpha = remember(animateEntrance) {
        androidx.compose.animation.core.Animatable(if (animateEntrance) 0f else 1f)
    }
    LaunchedEffect(animateEntrance) {
        if (animateEntrance) {
            entranceAlpha.animateTo(1f, tween(160, easing = FastOutSlowInEasing))
        }
    }
    val bg by animateColorAsState(
        targetValue = when {
            isWritingNow -> highlightColor.copy(alpha = 0.24f)
            highlighted -> highlightColor.copy(alpha = 0.14f)
            else -> Color.Transparent
        },
        animationSpec = tween(180),
        label = "plain_bg",
    )
    val styled = remember(text, language) { highlightCodeLine(text, language) }
    Row(
        Modifier
            .fillMaxWidth()
            .alpha(entranceAlpha.value)
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 1.5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = lineNumber.toString().padStart(4, ' '),
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
            ),
            color = if (isWritingNow || highlighted) highlightColor else Color(0xFF475569),
            modifier = Modifier.width(40.dp),
        )
        Row(
            Modifier
                .weight(1f)
                .horizontalScroll(hScroll),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = styled,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                ),
                softWrap = false,
            )
            if (isWritingNow) {
                Box(
                    Modifier
                        .padding(start = 2.dp)
                        .width(2.dp)
                        .height(14.dp)
                        .background(highlightColor),
                )
            }
        }
    }
}

/**
 * Animated AI mouse pointer + click ripple + colored agent name badge that smoothly glides
 * to whichever line/column the agent is clicking, reading, or typing into.
 */
@Composable
private fun AnimatedAiCursorOverlay(
    cursor: LiveAgentCursor,
    canvasSize: IntSize,
    file: LiveFileSnapshot?,
    firstVisibleLine: Int,
    fallbackSlot: Int,
) {
    if (canvasSize.width <= 0 || canvasSize.height <= 0) return
    val density = LocalDensity.current
    val rowHeightPx = with(density) { 20.dp.toPx() }
    val charWidthPx = with(density) { 7.2.dp.toPx() }
    val gutterPx = with(density) { 54.dp.toPx() }

    val sameFile = file != null && cursor.targetFile == file.path
    val rawTargetY = if (sameFile) {
        val relRow = (cursor.targetLine - firstVisibleLine).coerceIn(1, 24)
        relRow * rowHeightPx
    } else {
        with(density) { (44 + fallbackSlot * 48).dp.toPx() }
    }
    val rawTargetX = if (sameFile) {
        (gutterPx + cursor.targetColumn.coerceIn(2, 34) * charWidthPx)
            .coerceIn(gutterPx, (canvasSize.width - with(density) { 120.dp.toPx() }).coerceAtLeast(gutterPx))
    } else {
        (canvasSize.width * (0.28f + (fallbackSlot % 3) * 0.18f))
            .coerceAtMost((canvasSize.width - with(density) { 130.dp.toPx() }).coerceAtLeast(40f))
    }

    val clampedY = rawTargetY.coerceIn(24f, (canvasSize.height - 64f).coerceAtLeast(24f))
    val animX by animateFloatAsState(
        targetValue = rawTargetX,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow),
        label = "cursor_x_${cursor.agentName}",
    )
    val animY by animateFloatAsState(
        targetValue = clampedY,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow),
        label = "cursor_y_${cursor.agentName}",
    )

    val ripple = remember(cursor.clickPulseId) { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(cursor.clickPulseId) {
        if (cursor.clickPulseId > 0L) {
            ripple.snapTo(0f)
            ripple.animateTo(1f, tween(520, easing = FastOutSlowInEasing))
        }
    }

    val accent = Color(cursor.colorArgb)
    Box(
        Modifier
            .offset { IntOffset(animX.roundToInt(), animY.roundToInt()) },
    ) {
        // Click ripple + sleek pointer arrow drawn on Canvas
        Canvas(Modifier.size(28.dp)) {
            if (ripple.value in 0.01f..0.99f) {
                drawCircle(
                    color = accent.copy(alpha = (1f - ripple.value) * 0.75f),
                    radius = 4.dp.toPx() + ripple.value * 16.dp.toPx(),
                    center = Offset(3.dp.toPx(), 3.dp.toPx()),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
            val pointer = Path().apply {
                moveTo(2f, 2f)
                lineTo(2f, 22f)
                lineTo(8f, 17f)
                lineTo(13f, 25f)
                lineTo(16f, 23f)
                lineTo(11f, 15f)
                lineTo(18f, 14f)
                close()
            }
            drawPath(pointer, color = accent)
            drawPath(pointer, color = Color(0xFF0B0F17), style = Stroke(width = 1.5f))
        }

        // Colored Agent Name + Action Pill attached to the cursor
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = accent,
            shadowElevation = 6.dp,
            modifier = Modifier.offset(x = 16.dp, y = 14.dp),
        ) {
            Row(
                Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "@${cursor.agentName}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                    color = Color(0xFF0B0F17),
                    maxLines = 1,
                )
                Text(
                    "· ${cursor.actionKind.label}",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = Color(0xFF0B0F17).copy(alpha = 0.8f),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun LiveViewEmptyStage(
    isLive: Boolean,
    latestThought: String,
    onOpenFiles: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                if (isLive) Sym.MonitorHeart else Sym.CodeBlocks,
                contentDescription = null,
                tint = Color(0xFF38BDF8),
                modifier = Modifier.size(48.dp),
            )
            Text(
                if (isLive) "Agent is preparing workspace actions…" else "Live View Theater Ready",
                style = MaterialTheme.typography.titleMedium,
                color = Color(0xFFE2E8F0),
            )
            Text(
                if (latestThought.isNotBlank()) latestThought.takeLast(180)
                else "When Openmi or your Swarm reads, edits, or writes files, you'll see live syntax-highlighted diffs and animated AI cursors right here.",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF94A3B8),
            )
            OutlinedButton(
                onClick = onOpenFiles,
                border = BorderStroke(1.dp, Color(0xFF334155)),
            ) {
                Icon(Sym.FolderOpen, null, tint = Color(0xFF38BDF8), modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Browse Workspace Files", color = Color(0xFFE2E8F0))
            }
        }
    }
}

@Composable
private fun LiveActivityDock(
    liveState: LiveViewState,
    dockTab: Int,
    expanded: Boolean,
    listState: androidx.compose.foundation.lazy.LazyListState,
    onSelectTab: (Int) -> Unit,
    onToggleExpand: () -> Unit,
) {
    val dockHeight = if (expanded) 240.dp else 132.dp
    val filteredEntries = remember(liveState.entries, dockTab) {
        when (dockTab) {
            1 -> liveState.entries.filter { it.kind == "command" }
            else -> liveState.entries
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .height(dockHeight)
            .background(Color(0xFF0E1420)),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF111827))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DockTabPill("Activity", dockTab == 0) { onSelectTab(0) }
            DockTabPill("Terminal (${liveState.totalCommands})", dockTab == 1) { onSelectTab(1) }
            DockTabPill("Thoughts", dockTab == 2) { onSelectTab(2) }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onToggleExpand, modifier = Modifier.size(28.dp)) {
                Icon(
                    if (expanded) Sym.ExpandMore else Sym.ExpandLess,
                    contentDescription = "Resize dock",
                    tint = Color(0xFF94A3B8),
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        if (dockTab == 2) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(12.dp),
            ) {
                Text(
                    text = liveState.latestThought.ifBlank { "No active reasoning stream yet." },
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                    ),
                    color = Color(0xFFCBD5E1),
                )
            }
        } else if (filteredEntries.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (dockTab == 1) "No shell commands run yet." else "Waiting for live tool activity…",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF64748B),
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(filteredEntries, key = { it.id }) { entry ->
                    LiveDockEntryRow(entry)
                }
            }
        }
    }
}

@Composable
private fun DockTabPill(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) Color(0xFF1E293B) else Color.Transparent,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Color(0xFF38BDF8) else Color(0xFF94A3B8),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun LiveDockEntryRow(entry: LiveTerminalEntry) {
    val accent = Color(entry.agentColorArgb)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF151E2E))
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "@${entry.agentName}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 10.sp),
                color = accent,
                fontWeight = FontWeight.Bold,
            )
            Text(
                if (entry.kind == "command") "$ ${entry.detail}" else "${entry.title} ${entry.detail}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                color = Color(0xFFE2E8F0),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val statusColor = when {
                entry.isRunning -> Color(0xFF38BDF8)
                entry.exitCode == 0 || entry.exitCode == null -> Color(0xFF4ADE80)
                else -> Color(0xFFF87171)
            }
            Text(
                if (entry.isRunning) "RUN" else if (entry.exitCode == 0 || entry.exitCode == null) "OK" else "ERR",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold),
                color = statusColor,
            )
        }
        if (entry.kind == "command" && entry.output.isNotBlank()) {
            Text(
                entry.output.trim().lines().takeLast(3).joinToString("\n"),
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                ),
                color = Color(0xFF94A3B8),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
    }
}

private val CODE_KEYWORDS = setOf(
    "fun", "val", "var", "class", "object", "interface", "data", "sealed", "enum", "override",
    "private", "public", "internal", "protected", "suspend", "return", "if", "else", "when",
    "for", "while", "try", "catch", "finally", "import", "package", "true", "false", "null",
    "const", "let", "function", "async", "await", "export", "default", "from", "type", "struct",
    "impl", "fn", "pub", "mut", "match", "def", "lambda", "with", "as", "in", "is", "new",
)

private val TOKEN_REGEX = Regex(
    """(//.*$|#.*$|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\b\d+(?:\.\d+)?\b|@[A-Za-z_]\w*|\b[A-Za-z_]\w*\b)""",
)

private fun highlightCodeLine(line: String, language: String): AnnotatedString = buildAnnotatedString {
    append(line)
    val base = SpanStyle(color = Color(0xFFE2E8F0))
    addStyle(base, 0, line.length)
    if (language == "text") return@buildAnnotatedString

    TOKEN_REGEX.findAll(line).forEach { m ->
        val token = m.value
        val style = when {
            token.startsWith("//") || (token.startsWith("#") && language in setOf("python", "bash", "yaml")) ->
                SpanStyle(color = Color(0xFF64748B))
            token.startsWith("\"") || token.startsWith("'") ->
                SpanStyle(color = Color(0xFF86EFAC))
            token.startsWith("@") ->
                SpanStyle(color = Color(0xFFFACC15))
            token.first().isDigit() ->
                SpanStyle(color = Color(0xFFFB923C))
            token in CODE_KEYWORDS ->
                SpanStyle(color = Color(0xFFC084FC), fontWeight = FontWeight.SemiBold)
            token.first().isUpperCase() ->
                SpanStyle(color = Color(0xFF38BDF8))
            else -> null
        }
        if (style != null) {
            addStyle(style, m.range.first, m.range.last + 1)
        }
    }
}
