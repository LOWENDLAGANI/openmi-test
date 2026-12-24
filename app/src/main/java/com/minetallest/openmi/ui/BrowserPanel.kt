package com.minetallest.openmi.ui

import android.widget.FrameLayout
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.minetallest.openmi.browser.BrowserController
import com.minetallest.openmi.browser.BrowserUiState
import java.io.File

/**
 * In-app live browser sheet showing the AI's managed Android WebView with URL bar,
 * status chip, Take over / Hand back toggle, Stop AI button, and fullscreen switch.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserPanelSheet(
    controller: BrowserController,
    workspaceDir: File,
    isAgentRunning: Boolean,
    onCloseSession: () -> Unit,
    onDismiss: () -> Unit,
) {
    val state by controller.state.collectAsState()
    val cs = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    var fullHeight by remember { mutableStateOf(false) }
    var urlInput by remember(state.url) { mutableStateOf(state.url) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = cs.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(if (fullHeight) 0.95f else 0.72f)
                .navigationBarsPadding(),
        ) {
            // ==================== Header ====================
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(cs.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Sym.Public,
                        contentDescription = null,
                        tint = cs.onPrimaryContainer,
                        modifier = Modifier.size(17.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = state.title.ifBlank { "AI Browser" },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (state.actionCount > 0) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = cs.surfaceContainerHigh,
                            ) {
                                Text(
                                    text = "${state.actionCount}/${state.maxActions}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                        if (state.consoleErrorCount > 0) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = cs.errorContainer,
                            ) {
                                Text(
                                    text = "${state.consoleErrorCount} err",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onErrorContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    if (state.statusText.isNotBlank()) {
                        Text(
                            text = state.statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.userTakeOver) cs.primary else cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                IconButton(
                    onClick = { fullHeight = !fullHeight },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        if (fullHeight) Sym.ExpandMore else Sym.ExpandLess,
                        contentDescription = if (fullHeight) "Shrink" else "Expand",
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        Sym.Close,
                        contentDescription = "Hide browser",
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // ==================== URL & Nav Bar ====================
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(
                    onClick = { controller.userGoBack() },
                    enabled = state.canGoBack,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Sym.ArrowBack, contentDescription = "Back", modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = { controller.userGoForward() },
                    enabled = state.canGoForward,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Sym.ArrowForward, contentDescription = "Forward", modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = { controller.userReload() },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Sym.Refresh, contentDescription = "Reload", modifier = Modifier.size(18.dp))
                }

                Surface(
                    modifier = Modifier.weight(1f).height(36.dp),
                    shape = RoundedCornerShape(18.dp),
                    color = cs.surfaceContainerHigh,
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (urlInput.isBlank()) {
                            Text(
                                text = "http://127.0.0.1:3000 or https://…",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = cs.onSurfaceVariant.copy(alpha = 0.6f),
                                maxLines = 1,
                            )
                        }
                        BasicTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = cs.onSurface,
                            ),
                            cursorBrush = SolidColor(cs.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(
                                onGo = {
                                    focusManager.clearFocus()
                                    if (urlInput.isNotBlank()) {
                                        controller.userNavigate(urlInput, workspaceDir)
                                    }
                                },
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            if (state.isLoading) {
                LinearProgressIndicator(
                    progress = { (state.progress / 100f).coerceIn(0.05f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                )
            } else {
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
            }

            // ==================== Live WebView ====================
            var hostContainer by remember { mutableStateOf<FrameLayout?>(null) }
            DisposableEffect(controller, hostContainer) {
                val container = hostContainer
                if (container != null) {
                    controller.attachToContainer(container)
                }
                onDispose {
                    if (container != null) {
                        controller.detachFromContainer(container)
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(cs.surfaceContainerLowest),
            ) {
                AndroidView(
                    factory = { ctx ->
                        FrameLayout(ctx).also { frame ->
                            hostContainer = frame
                            controller.attachToContainer(frame)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                if (!state.isActive && state.url.isBlank()) {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Sym.Public,
                            contentDescription = null,
                            tint = cs.onSurfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.size(40.dp),
                        )
                        Text(
                            text = "No page open yet",
                            style = MaterialTheme.typography.titleSmall,
                            color = cs.onSurfaceVariant,
                        )
                        Text(
                            text = "Ask the AI to check your dev server or browse a site, or enter a URL above.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant.copy(alpha = 0.75f),
                        )
                    }
                }
            }

            // ==================== Action Controls ====================
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.4f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.userTakeOver) {
                    Button(
                        onClick = { controller.setUserTakeOver(false) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(Sym.TouchApp, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Hand back to AI")
                    }
                } else {
                    FilledTonalButton(
                        onClick = { controller.setUserTakeOver(true) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(Sym.TouchApp, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Take over")
                    }
                }

                if (isAgentRunning) {
                    FilledTonalButton(
                        onClick = { controller.requestStopAgent() },
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = cs.errorContainer,
                            contentColor = cs.onErrorContainer,
                        ),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text("Stop AI")
                    }
                }

                OutlinedIconButton(
                    onClick = onCloseSession,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        Sym.DeleteOutline,
                        contentDescription = "Close browser session",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

/**
 * Compact live status pill shown in ChatScreen while a browser session is active.
 */
@Composable
fun BrowserLiveBanner(
    state: BrowserUiState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.isActive && state.url.isBlank()) return
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (state.userTakeOver) cs.primaryContainer else cs.surfaceContainerHigh,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                Sym.Public,
                contentDescription = null,
                tint = if (state.userTakeOver) cs.onPrimaryContainer else cs.primary,
                modifier = Modifier.size(16.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.statusText.ifBlank { state.title.ifBlank { state.url } },
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = if (state.userTakeOver) cs.onPrimaryContainer else cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (state.url.isNotBlank()) {
                    Text(
                        text = state.url,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = (if (state.userTakeOver) cs.onPrimaryContainer else cs.onSurfaceVariant).copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = if (state.userTakeOver) "In control" else "Watch",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = cs.primary,
            )
        }
    }
}
