package com.minetallest.openmi.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.termux.BootstrapState

/**
 * First-time onboarding screen asking the user to download and set up Openmi's
 * native Termux Linux bootstrap (`app.openmi`, zero PRoot overhead).
 */
@Composable
fun LinuxSetupScreen(
    vm: MainViewModel,
    canDismiss: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val state by vm.bootstrapState.collectAsState()
    var showCustomUrl by remember { mutableStateOf(false) }
    var customUrl by remember { mutableStateOf("") }

    val isBusy = state is BootstrapState.Downloading ||
        state is BootstrapState.Extracting ||
        state is BootstrapState.Configuring
    val baseAlreadyInstalled = vm.paths.isNativeTermuxInstalled && !vm.paths.isAiDevPackInstalled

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

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = cs.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(OpenmiLogoVector, null, tint = cs.primary, modifier = Modifier.size(18.dp))
                        Text(
                            "Full Native AI Coding Environment",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                    Text(
                        "Downloads Openmi's native Termux bootstrap for ${vm.paths.termuxArch} directly to your phone. Runs at full native speed with pkg/apt so you and the AI can install Python, Node.js, Git, Ripgrep, or any package anytime.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            // Required AI Dev Pack Card (always installed)
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = cs.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Sym.Build, null, tint = cs.primary, modifier = Modifier.size(20.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "AI Dev Pack (Required)",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            "git, curl, jq, python, nodejs, ripgrep, zip, unzip, openssh, nano",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Surface(
                        shape = Pill,
                        color = cs.primaryContainer,
                    ) {
                        Text(
                            "Required",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = cs.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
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

            // Live Progress / Error Card
            when (val st = state) {
                is BootstrapState.Downloading -> {
                    SetupProgressCard(
                        title = "Downloading Termux Bootstrap…",
                        subtitle = st.message,
                        progress = st.progress,
                    )
                }
                is BootstrapState.Extracting -> {
                    SetupProgressCard(
                        title = "Unpacking Termux Prefix…",
                        subtitle = st.message,
                        progress = st.progress,
                    )
                }
                is BootstrapState.Configuring -> {
                    SetupProgressCard(
                        title = "Patching & Installing Packages…",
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

            // Primary CTA (Termux + AI Dev Pack are required)
            Button(
                onClick = {
                    vm.haptic(H.MEDIUM)
                    vm.installBootstrap(
                        customUrl = customUrl.takeIf { showCustomUrl && it.isNotBlank() },
                        installDevPack = true,
                    )
                },
                enabled = !isBusy,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Icon(Sym.Download, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        isBusy -> "Setting up Termux & AI Dev Pack…"
                        baseAlreadyInstalled -> "Install Required AI Dev Pack"
                        else -> "Download & Set Up Termux + AI Dev Pack (${vm.paths.termuxArch})"
                    },
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                )
            }

            Spacer(Modifier.height(12.dp))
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
