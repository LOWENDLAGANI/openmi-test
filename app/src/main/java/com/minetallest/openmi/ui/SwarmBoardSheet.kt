package com.minetallest.openmi.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.minetallest.openmi.agent.SwarmBoardPost
import com.minetallest.openmi.agent.SwarmMember
import com.minetallest.openmi.agent.SwarmMemberStatus
import com.minetallest.openmi.agent.SwarmPostKind
import com.minetallest.openmi.agent.SwarmSession

@Composable
fun SwarmBoardSheet(
    session: SwarmSession,
    onPostNote: (String) -> Unit,
    onWatchAgent: (String?) -> Unit,
    onStopSwarm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var tab by remember { mutableIntStateOf(0) } // 0 = Board, 1 = Roster
    var noteInput by remember { mutableStateOf("") }
    val boardListState = rememberLazyListState()

    LaunchedEffect(session.board.size) {
        if (session.board.isNotEmpty() && tab == 0) {
            boardListState.animateScrollToItem(session.board.lastIndex)
        }
    }

    val pulse = rememberInfiniteTransition(label = "swarm_pulse")
    val pulseAlpha by pulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "pulse_alpha",
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            // Header
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(cs.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Sym.Hive, contentDescription = null, tint = cs.onPrimaryContainer, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = session.title.ifBlank { "Agent Swarm" },
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .alpha(if (session.isActive) pulseAlpha else 1f)
                                .clip(CircleShape)
                                .background(if (session.isActive) Color(0xFF34D399) else cs.outline),
                        )
                        Text(
                            text = if (session.isActive) {
                                "${session.workingCount} working · ${session.members.size} agents"
                            } else if (session.hasContent) {
                                "Finished · ${session.members.size} agents · ${session.board.size} posts"
                            } else {
                                "Type /swarm <task> in chat"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
                FilledTonalButton(
                    onClick = { onWatchAgent(null) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Icon(Sym.Visibility, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Live View", style = MaterialTheme.typography.labelMedium)
                }
                if (session.isActive) {
                    FilledTonalIconButton(
                        onClick = onStopSwarm,
                        modifier = Modifier.size(34.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = cs.errorContainer,
                            contentColor = cs.onErrorContainer,
                        ),
                    ) {
                        Icon(Sym.Close, "Stop Swarm", modifier = Modifier.size(18.dp))
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Segmented tabs: Board / Roster
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(cs.surfaceContainerHigh)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SwarmTabChip(
                    selected = tab == 0,
                    label = "Board (${session.board.size})",
                    icon = Sym.Forum,
                    modifier = Modifier.weight(1f),
                    onClick = { tab = 0 },
                )
                SwarmTabChip(
                    selected = tab == 1,
                    label = "Roster (${session.members.size})",
                    icon = Sym.Group,
                    modifier = Modifier.weight(1f),
                    onClick = { tab = 1 },
                )
            }

            Spacer(Modifier.height(12.dp))

            if (!session.hasContent) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(24.dp),
                    ) {
                        Icon(Sym.Hive, null, tint = cs.primary.copy(alpha = 0.6f), modifier = Modifier.size(44.dp))
                        Text(
                            "No active Swarm yet",
                            style = MaterialTheme.typography.titleMedium,
                            color = cs.onSurface,
                        )
                        Text(
                            "Start a message with /swarm <task> to coordinate parallel Workers, Researchers, and a Verifier on a shared board.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            } else if (tab == 0) {
                LazyColumn(
                    state = boardListState,
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    items(session.board, key = { it.id }) { post ->
                        SwarmBoardPostCard(post = post)
                    }
                }

                // Steering note input
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = cs.surfaceContainerHigh,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BasicTextField(
                            value = noteInput,
                            onValueChange = { noteInput = it },
                            modifier = Modifier.weight(1f),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                            cursorBrush = SolidColor(cs.primary),
                            maxLines = 3,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = {
                                val clean = noteInput.trim()
                                if (clean.isNotEmpty()) {
                                    onPostNote(clean)
                                    noteInput = ""
                                }
                            }),
                            decorationBox = { inner ->
                                Box {
                                    if (noteInput.isEmpty()) {
                                        Text(
                                            "Post a note to the Swarm Board (@worker…)",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = cs.onSurfaceVariant.copy(alpha = 0.7f),
                                        )
                                    }
                                    inner()
                                }
                            },
                        )
                        FilledIconButton(
                            onClick = {
                                val clean = noteInput.trim()
                                if (clean.isNotEmpty()) {
                                    onPostNote(clean)
                                    noteInput = ""
                                }
                            },
                            enabled = noteInput.isNotBlank(),
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(Sym.ArrowUpward, "Post", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(session.members, key = { it.name }) { member ->
                        SwarmMemberCard(
                            member = member,
                            pulseAlpha = pulseAlpha,
                            onWatch = { onWatchAgent(member.name) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SwarmTabChip(
    selected: Boolean,
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) cs.primaryContainer else Color.Transparent,
        modifier = modifier.height(36.dp),
    ) {
        Row(
            Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SwarmBoardPostCard(post: SwarmBoardPost) {
    val cs = MaterialTheme.colorScheme
    val accent = Color(post.authorColorArgb)
    val kindTint = when (post.kind) {
        SwarmPostKind.VERDICT -> Color(0xFF34D399)
        SwarmPostKind.BRIEF -> Color(0xFF38BDF8)
        SwarmPostKind.FINDING -> Color(0xFFFACC15)
        SwarmPostKind.USER -> cs.primary
        else -> cs.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(accent),
                )
                Text(
                    "@${post.author}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = kindTint.copy(alpha = 0.14f),
                ) {
                    Text(
                        post.kind.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = kindTint,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (post.mentions.isNotEmpty()) {
                    Text(
                        post.mentions.joinToString(" ") { "@$it" },
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                post.content,
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                color = cs.onSurface,
            )
        }
    }
}

@Composable
private fun SwarmMemberCard(
    member: SwarmMember,
    pulseAlpha: Float,
    onWatch: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val accent = Color(member.colorArgb)
    val isWorking = member.status == SwarmMemberStatus.WORKING || member.status == SwarmMemberStatus.SPAWNING

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, if (isWorking) accent.copy(alpha = 0.55f) else cs.outlineVariant.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(11.dp)
                            .alpha(if (isWorking) pulseAlpha else 1f)
                            .clip(CircleShape)
                            .background(accent),
                    )
                }
                Column(Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "@${member.name}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = accent.copy(alpha = 0.16f),
                        ) {
                            Text(
                                member.role.displayLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    Text(
                        member.currentAction.ifBlank { member.status.label },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FilledTonalButton(
                    onClick = onWatch,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(30.dp),
                ) {
                    Icon(Sym.Visibility, null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Watch", style = MaterialTheme.typography.labelSmall)
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    member.status.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = when (member.status) {
                        SwarmMemberStatus.WORKING, SwarmMemberStatus.SPAWNING -> Color(0xFF34D399)
                        SwarmMemberStatus.ERROR -> cs.error
                        else -> cs.onSurfaceVariant
                    },
                )
                Text("·", color = cs.outline)
                Text(
                    "${member.toolCalls} tool calls",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
                if (member.activeFile.isNotBlank()) {
                    Text("·", color = cs.outline)
                    Text(
                        member.activeFile.substringAfterLast('/'),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
