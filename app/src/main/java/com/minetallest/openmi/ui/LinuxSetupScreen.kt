package com.minetallest.openmi.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.termux.BootstrapState
import com.minetallest.openmi.termux.DevPackState
import com.minetallest.openmi.termux.OpenmiBootstrapManager

/**
 * First-time onboarding screen asking the user to download and set up Openmi's
 * native Termux Linux core (`app.openmi`, zero PRoot overhead). The AI Dev Pack
 * installs automatically in the background once core is ready.
 */
@Composable
fun LinuxSetupScreen(
    vm: MainViewModel,
    canDismiss: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val state by vm.bootstrapState.collectAsState()
    val devPackState by vm.devPackState.collectAsState()
    var showCustomUrl by remember { mutableStateOf(false) }
    var customUrl by remember { mutableStateOf("") }
    var showMigrationGuide by rememberSaveable { mutableStateOf(false) }

    val isBusy = state is BootstrapState.Downloading ||
        state is BootstrapState.Extracting ||
        state is BootstrapState.Configuring
    val coreInstalled = remember(state, devPackState) { vm.paths.isNativeTermuxInstalled }
    val hasCustomUrl = showCustomUrl && customUrl.isNotBlank()
    val totalDevPackages = OpenmiBootstrapManager.AI_DEV_PACK_PACKAGES.size

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = cs.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (canDismiss && !isBusy) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    IconButton(onClick = { vm.showLinuxSetup = false }) {
                        Icon(Sym.Close, contentDescription = "Close")
                    }
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }

            // Hero header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .background(cs.primaryContainer, MaterialShapes.Cookie6Sided.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Sym.Terminal,
                        contentDescription = null,
                        tint = cs.onPrimaryContainer,
                        modifier = Modifier.size(28.dp),
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Set Up Native Termux Linux",
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = cs.onSurface,
                    )
                    Text(
                        "Native Android Bionic Linux (${vm.paths.termuxArch}) · zero PRoot overhead",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            OptionalMigrationGuideCard(
                expanded = showMigrationGuide,
                onToggle = { showMigrationGuide = !showMigrationGuide },
            )

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = cs.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(OpenmiLogoVector, null, tint = cs.primary, modifier = Modifier.size(18.dp))
                        Text(
                            "Step 1: Termux Core (Fast Setup)",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                    Text(
                        "Installs Openmi's native Termux Linux core for ${vm.paths.termuxArch} first so you can enter the app right away. Once core is ready, AI dev packages install automatically in the background while you use Openmi.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            // Background AI Dev Pack Card
            val devPackBadge = when (val ds = devPackState) {
                is DevPackState.Installing -> "${ds.completedCount}/${ds.totalCount}"
                is DevPackState.Complete -> if (ds.ignoredPackages.isEmpty()) "Ready" else "${ds.installedPackages.size}/$totalDevPackages"
                is DevPackState.Paused -> "Paused"
                DevPackState.Idle -> if (coreInstalled) "Queued" else "Background"
            }
            val devPackSubtitle = when (val ds = devPackState) {
                is DevPackState.Installing -> ds.statusMessage
                is DevPackState.Complete -> if (ds.ignoredPackages.isEmpty()) {
                    "All $totalDevPackages tools installed and ready."
                } else {
                    "${ds.installedPackages.size}/$totalDevPackages installed · skipped failing: ${ds.ignoredPackages.joinToString(", ")}"
                }
                is DevPackState.Paused -> "${ds.reason} (${ds.installedPackages.size}/$totalDevPackages installed)"
                DevPackState.Idle -> "git, curl, jq, python, nodejs, ripgrep, zip, unzip, openssh, nano — installs in background after core and resumes automatically if closed early."
            }
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = cs.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(Sym.Build, null, tint = cs.primary, modifier = Modifier.size(20.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "Step 2: AI Dev Pack (Background)",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                devPackSubtitle,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = if (devPackState is DevPackState.Idle) FontFamily.Monospace else FontFamily.Default,
                                ),
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Surface(
                            shape = Pill,
                            color = cs.primaryContainer,
                        ) {
                            Text(
                                devPackBadge,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = cs.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    if (devPackState is DevPackState.Installing) {
                        val ds = devPackState as DevPackState.Installing
                        val frac = if (ds.totalCount > 0) ds.completedCount.toFloat() / ds.totalCount.toFloat() else 0f
                        LinearWavyProgressIndicator(
                            progress = { frac.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            // Optional Custom Bootstrap URL
            TextButton(
                onClick = { if (!isBusy) showCustomUrl = !showCustomUrl },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
            ) {
                Text(if (showCustomUrl) "Hide custom bootstrap URL" else "Advanced: Use custom Termux bootstrap .zip URL")
            }

            AnimatedVisibility(visible = showCustomUrl) {
                OutlinedTextField(
                    value = customUrl,
                    onValueChange = { customUrl = it },
                    enabled = !isBusy,
                    singleLine = true,
                    label = { Text("Custom Termux bootstrap .zip URL") },
                    placeholder = { Text("https://github.com/.../bootstrap-${vm.paths.termuxArch}.zip") },
                    supportingText = {
                        Text("HTTPS only from trusted hosts (GitHub, Termux), max 250 MB.")
                    },
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Live Progress / Error Card (Core Bootstrap)
            when (val st = state) {
                is BootstrapState.Downloading -> {
                    SetupProgressCard(
                        title = "Downloading Termux Core…",
                        subtitle = st.message,
                        progress = st.progress,
                    )
                }
                is BootstrapState.Extracting -> {
                    SetupProgressCard(
                        title = "Unpacking Termux Core…",
                        subtitle = st.message,
                        progress = st.progress,
                    )
                }
                is BootstrapState.Configuring -> {
                    SetupProgressCard(
                        title = "Configuring Termux Core…",
                        subtitle = st.message,
                        progress = null,
                    )
                }
                is BootstrapState.Error -> {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = cs.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                st.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onErrorContainer,
                                modifier = Modifier.weight(1f).padding(vertical = 14.dp),
                            )
                            ErrorReportAction(st.message, "Termux setup")
                        }
                    }
                }
                else -> Unit
            }

            Spacer(Modifier.height(4.dp))

            val devPackCanRetry = coreInstalled && !hasCustomUrl && (
                devPackState is DevPackState.Paused ||
                    (devPackState is DevPackState.Complete && (devPackState as DevPackState.Complete).ignoredPackages.isNotEmpty())
                )
            val devPackInstalling = coreInstalled && !hasCustomUrl && devPackState is DevPackState.Installing

            // Primary CTA: installs core first, then kicks off AI Dev Pack in background
            Button(
                onClick = {
                    vm.haptic(H.MEDIUM)
                    when {
                        devPackCanRetry -> {
                            vm.retryAiDevPack(includeIgnored = true)
                            if (canDismiss) vm.showLinuxSetup = false
                        }
                        else -> {
                            vm.installBootstrap(
                                customUrl = customUrl.takeIf { hasCustomUrl },
                                installDevPack = true,
                            )
                        }
                    }
                },
                enabled = !isBusy && !devPackInstalling,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Icon(if (devPackCanRetry) Sym.Refresh else Sym.Download, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        isBusy -> "Installing Termux Core…"
                        devPackInstalling -> "AI Dev Pack Installing in Background…"
                        devPackCanRetry -> "Retry AI Dev Pack in Background"
                        coreInstalled && hasCustomUrl -> "Reinstall Termux Core from URL"
                        coreInstalled -> "Repair Termux Core"
                        else -> "Install Termux Core (${vm.paths.termuxArch})"
                    },
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                )
            }

            if (canDismiss && !isBusy && devPackInstalling) {
                FilledTonalButton(
                    onClick = { vm.haptic(H.LIGHT); vm.showLinuxSetup = false },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Text(
                        "Continue Using Openmi",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun OptionalMigrationGuideCard(
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainerLow,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .springClick(RoundedCornerShape(20.dp), onClick = onToggle)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Sym.HelpOutline, null, tint = cs.primary, modifier = Modifier.size(18.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Upgrading from Openmi 1.x? (Optional)",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        "Tap for backup and switch-over steps. Skip if this is a fresh install.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                Icon(
                    if (expanded) Sym.ExpandLess else Sym.ExpandMore,
                    contentDescription = if (expanded) "Hide migration steps" else "Show migration steps",
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            AnimatedVisibility(expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    MigrationStep(
                        number = "1",
                        title = "Back up first",
                        detail = "In the old Openmi app, export workspaces as ZIP and save any chats you want to keep. Account, credits, and provider keys stay in the cloud; chats, settings, and workspace files are local to the old app.",
                    )
                    MigrationStep(
                        number = "2",
                        title = "Install Openmi 2.0.0 alongside it",
                        detail = "The new app uses the app.openmi package ID, so you can keep the old app installed until you confirm everything works.",
                    )
                    MigrationStep(
                        number = "3",
                        title = "Sign in and set up Termux here",
                        detail = "Use the same account, then install the Termux core above and let the AI Dev Pack finish.",
                    )
                    MigrationStep(
                        number = "4",
                        title = "Uninstall the old app",
                        detail = "Once your files and sign-in are confirmed, remove the old Openmi (com.minetallest.openmi) so openmi:// links don't open the wrong app.",
                    )
                }
            }
        }
    }
}

@Composable
private fun MigrationStep(
    number: String,
    title: String,
    detail: String,
) {
    val cs = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(shape = Pill, color = cs.primaryContainer) {
            Text(
                number,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = cs.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = cs.onSurface,
            )
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SetupProgressCard(
    title: String,
    subtitle: String,
    progress: Float?,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = cs.onSurfaceVariant,
                maxLines = 2,
            )
            if (progress != null) {
                LinearWavyProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
