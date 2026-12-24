package com.minetallest.openmi.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.data.*
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

private enum class AdminSection(val label: String) {
    OVERVIEW("Dashboard"),
    USERS("Users"),
    NOTIFY("Notify"),
    PLANS("Plans"),
    AI("AI & Models"),
    SYSTEM("System"),
}

@Composable
fun AdminScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
    onLaunchCustomTab: (String) -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    var section by rememberSaveable { mutableStateOf(AdminSection.OVERVIEW) }

    LaunchedEffect(Unit) { vm.loadAdminAll() }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Expressive Header
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalIconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                Icon(Sym.ArrowBack, "Back")
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Admin Panel", style = MaterialTheme.typography.headlineSmallEmphasized)
                Text("Supabase live control · Openmi Cloud", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
            }
            FilledTonalIconButton(
                onClick = { vm.haptic(H.LIGHT); vm.loadAdminAll() },
                shapes = IconButtonDefaults.shapes(),
            ) {
                if (vm.adminBusy) LoadingIndicator(Modifier.size(22.dp))
                else Icon(Sym.Refresh, "Refresh")
            }
        }

        // Deploy guidance card if `mobile-admin` Edge Function isn't deployed yet
        if (vm.adminBackendMissing) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = cs.errorContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Deploy mobile-admin Edge Function", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), color = cs.onErrorContainer)
                    Text(
                        "Run `supabase db push` and `supabase functions deploy mobile-admin` from the Openmi-cli repository against your Openmi Supabase project to enable live admin controls.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                    )
                }
            }
        }

        // Expressive Choice Pills
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AdminSection.entries.forEach { tab ->
                Choice(on = section == tab, label = tab.label) { section = tab }
            }
        }

        val fx = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        val fast = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
        AnimatedContent(
            targetState = section,
            modifier = Modifier.weight(1f).readableWidth(),
            transitionSpec = { (fadeIn(fx) + scaleIn(fx, 0.98f)) togetherWith fadeOut(fast) },
            label = "admin_section",
        ) { activeSection ->
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (activeSection) {
                    AdminSection.OVERVIEW -> AdminOverviewTab(vm, onLaunchCustomTab)
                    AdminSection.USERS -> AdminUsersTab(vm)
                    AdminSection.NOTIFY -> AdminNotificationsTab(vm)
                    AdminSection.PLANS -> AdminPlansTab(vm)
                    AdminSection.AI -> AdminAiTab(vm)
                    AdminSection.SYSTEM -> AdminSystemTab(vm)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun AdminOverviewTab(
    vm: MainViewModel,
    onLaunchCustomTab: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val stats = vm.adminDashboard ?: AdminDashboardStats()
    val cfg = vm.adminAppSettings ?: AdminAppSettings()
    var reviewingPayment by remember { mutableStateOf<AdminPaymentRow?>(null) }
    var showWebhookSim by rememberSaveable { mutableStateOf(false) }

    // Live Service Quick Controls
    SectionTitle("Live Kill Switches", subtitle = "Instant global controls synced to Supabase")
    Column {
        SettingRow(
            i = 0, n = 3,
            icon = Sym.AutoAwesome,
            iconColor = if (cfg.aiEnabled) Safe else cs.error,
            title = "AI Service",
            subtitle = if (cfg.aiEnabled) "Live for all users" else "Paused globally",
            trailing = {
                Switch(
                    checked = cfg.aiEnabled,
                    enabled = !vm.adminBusy,
                    onCheckedChange = { on ->
                        vm.adminPatchAppSettings(
                            buildJsonObject { put("ai_enabled", on) },
                            toastMessage = if (on) "AI Service enabled" else "AI Service paused",
                        )
                    },
                )
            },
        )
        SettingRow(
            i = 1, n = 3,
            icon = Sym.Build,
            iconColor = if (cfg.maintenanceMode) Caution else cs.onSurfaceVariant,
            title = "Maintenance Mode",
            subtitle = if (cfg.maintenanceMode) "App locked for maintenance" else "Normal operation",
            trailing = {
                Switch(
                    checked = cfg.maintenanceMode,
                    enabled = !vm.adminBusy,
                    onCheckedChange = { on ->
                        vm.adminPatchAppSettings(
                            buildJsonObject { put("maintenance_mode", on) },
                            toastMessage = if (on) "Maintenance mode enabled" else "Maintenance mode disabled",
                        )
                    },
                )
            },
        )
        SettingRow(
            i = 2, n = 3,
            icon = Sym.Payments,
            iconColor = if (cfg.topupPaused) Caution else Safe,
            title = "Checkout / Top-Ups",
            subtitle = if (cfg.topupPaused) "Checkout paused" else "Accepting payments",
            trailing = {
                Switch(
                    checked = !cfg.topupPaused,
                    enabled = !vm.adminBusy,
                    onCheckedChange = { active ->
                        vm.adminPatchAppSettings(
                            buildJsonObject { put("topup_paused", !active) },
                            toastMessage = if (active) "Checkout enabled" else "Checkout paused",
                        )
                    },
                )
            },
        )
    }

    // 2x2 Expressive Metric Grid
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AdminMetricCard(
            "Total Users (${stats.bannedUsers} banned)",
            "${stats.totalUsers}",
            Sym.Group,
            cs.primary,
            Modifier.weight(1f),
        )
        AdminMetricCard(
            "Active Subs (${stats.activeUltraUsers} Ultra)",
            "${stats.activePaidUsers + stats.activeUltraUsers}",
            Sym.Diamond,
            Safe,
            Modifier.weight(1f),
        )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AdminMetricCard("Tokens Used", formatTokens(stats.totalTokensUsed), Sym.Bolt, cs.tertiary, Modifier.weight(1f))
        AdminMetricCard("Revenue (MYR)", "RM ${"%.2f".format(stats.totalRevenueMyr)}", Sym.Payments, Caution, Modifier.weight(1f))
    }

    // 30-Day Financial KPIs (Revenue, Est. COGS, Gross Margin)
    stats.financialKpis?.let { kpi ->
        val marginColor = when {
            kpi.estGrossMarginPct >= 50.0 -> Safe
            kpi.estGrossMarginPct >= 0.0 -> Caution
            else -> cs.error
        }
        SectionTitle(
            "${kpi.windowDays}-Day Financial KPIs",
            subtitle = "COGS @ \$${"%.2f".format(kpi.cogsUsdPerMillionUnits)}/1M units · ${"%.2f".format(kpi.myrPerUsd)} MYR/USD",
        )
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = cs.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("30d Revenue", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                        Text("RM ${"%.2f".format(kpi.grossRevenueMyr)}", style = MaterialTheme.typography.titleMediumEmphasized)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Est. COGS", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                        Text("RM ${"%.2f".format(kpi.estCogsMyr)}", style = MaterialTheme.typography.titleMediumEmphasized)
                        Text("\$${"%.2f".format(kpi.estCogsUsd)} USD", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("Gross Margin", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                        Surface(shape = CircleShape, color = marginColor.copy(alpha = 0.16f)) {
                            Text(
                                "${"%.1f".format(kpi.estGrossMarginPct)}%",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = marginColor,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                Text(
                    "30d billed token volume: ${formatTokens(kpi.totalUnits30d)} units",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }
    }

    SectionTitle(
        "Recent SociaBuzz & Manual Payments",
        subtitle = "${stats.pendingPayments} pending review · notifies via app + email",
    )
    if (stats.recentPayments.isEmpty()) {
        EmptyState(Sym.Payments, "No recent payments")
    } else {
        Column {
            stats.recentPayments.forEachIndexed { idx, p ->
                GroupItem(idx, stats.recentPayments.size) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${p.userEmail.ifBlank { p.userId.take(8) }} · ${p.planId}",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val coinsInfo = if (p.creditGranted > 0) " · +${p.creditGranted} coins" else ""
                                Text(
                                    "RM ${"%.2f".format(p.amountMyr)} · ${p.source.ifBlank { "manual" }} · ${p.intentCode.ifBlank { p.reference }}$coinsInfo",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            val badge = when (p.status) {
                                "approved", "converted" -> Safe
                                "rejected" -> cs.error
                                else -> Caution
                            }
                            Surface(shape = CircleShape, color = badge.copy(alpha = 0.16f)) {
                                Text(p.status.uppercase(), style = MaterialTheme.typography.labelSmall, color = badge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                            }
                        }

                        if (p.note.isNotBlank()) {
                            Text(
                                "Note: ${p.note}",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (p.decisionNote.isNotBlank()) {
                            Text(
                                "Decision: ${p.decisionNote}",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            val safeReceiptUrl = p.receiptUrl?.trim()?.takeIf { OpenmiNotifications.isSafeActionUrl(it) }
                            if (safeReceiptUrl != null) {
                                OutlinedButton(
                                    onClick = { onLaunchCustomTab(safeReceiptUrl) },
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Icon(Sym.OpenInNew, null, Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Receipt")
                                }
                            }
                            if (p.status == "pending") {
                                Button(
                                    onClick = { reviewingPayment = p },
                                    enabled = !vm.adminBusy,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.weight(1f),
                                ) { Text("Review & Approve") }
                                OutlinedButton(
                                    onClick = { vm.adminDecidePayment(p.id, false) },
                                    enabled = !vm.adminBusy,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                                ) { Text("Reject") }
                            }
                        }
                    }
                }
            }
        }
    }

    // SociaBuzz Webhook Simulator
    SectionTitle(
        "SociaBuzz Webhook Simulator",
        subtitle = "Test automated MYR matching, underpayment flagging, and email triggers",
    )
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Simulate incoming webhook", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                TextButton(onClick = { showWebhookSim = !showWebhookSim }) {
                    Text(if (showWebhookSim) "Hide" else "Open")
                }
            }

            AnimatedVisibility(showWebhookSim) {
                var simEmail by rememberSaveable { mutableStateOf("") }
                var simAmount by rememberSaveable { mutableStateOf("29.00") }
                var simCurrency by rememberSaveable { mutableStateOf("MYR") }
                var simMessage by rememberSaveable { mutableStateOf("") }
                var simTxId by rememberSaveable { mutableStateOf("") }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = simEmail,
                        onValueChange = { simEmail = it },
                        label = { Text("Supporter Email") },
                        placeholder = { Text("user@example.com") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = simAmount,
                            onValueChange = { simAmount = it.filter { ch -> ch.isDigit() || ch == '.' } },
                            label = { Text("Amount") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = simCurrency,
                            onValueChange = { if (it.length <= 4) simCurrency = it.uppercase() },
                            label = { Text("Currency") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.width(104.dp),
                        )
                    }
                    OutlinedTextField(
                        value = simMessage,
                        onValueChange = { simMessage = it },
                        label = { Text("Message (include OM-XXXXXX code)") },
                        placeholder = { Text("OM-ABC123") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = simTxId,
                        onValueChange = { simTxId = it },
                        label = { Text("External TX ID (optional)") },
                        placeholder = { Text("Auto-generated SIM-...") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            val amt = simAmount.toDoubleOrNull() ?: 0.0
                            vm.adminSimulateWebhook(
                                supporterEmail = simEmail,
                                amount = amt,
                                currency = simCurrency,
                                message = simMessage,
                                externalId = simTxId,
                            )
                        },
                        enabled = !vm.adminSimWebhookBusy && (simAmount.toDoubleOrNull() ?: -1.0) >= 0.0,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (vm.adminSimWebhookBusy) {
                            LoadingIndicator(Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Simulating…")
                        } else {
                            Icon(Sym.PlayArrow, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Run Webhook Simulation")
                        }
                    }

                    vm.adminSimWebhookResult?.let { jsonOut ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = cs.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                jsonOut,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    reviewingPayment?.let { p ->
        AdminPaymentReviewSheet(
            payment = p,
            vm = vm,
            onOpenReceipt = onLaunchCustomTab,
            onDismiss = { reviewingPayment = null },
        )
    }
}

@Composable
private fun AdminPaymentReviewSheet(
    payment: AdminPaymentRow,
    vm: MainViewModel,
    onOpenReceipt: (String) -> Unit,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val close = LocalSheetClose.current
    val cs = MaterialTheme.colorScheme
    val isWalletTopup = payment.planId == "wallet-topup"
    val defaultCoins = when {
        isWalletTopup -> payment.amountMyr.toInt().coerceAtLeast(1)
        payment.planId == "ultra-30" -> 5
        payment.planId == "pass-30" -> 3
        else -> 2
    }
    var selectedOverridePlan by remember { mutableStateOf<String?>(null) }
    var bonusCoinsText by remember { mutableStateOf(defaultCoins.toString()) }
    var decisionNote by remember { mutableStateOf("") }

    SheetTitle(
        title = "Review Payment",
        icon = Sym.Payments,
        subtitle = "${payment.userEmail.ifBlank { payment.userId.take(12) }} · RM ${"%.2f".format(payment.amountMyr)}",
    )
    Spacer(Modifier.height(10.dp))

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cs.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Requested plan: ${payment.planId}", style = MaterialTheme.typography.labelLarge)
            Text("Reference: ${payment.reference}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
            if (payment.intentCode.isNotBlank()) {
                Text("Intent code: ${payment.intentCode}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
            }
            if (payment.note.isNotBlank()) {
                Text("Supporter / webhook note: ${payment.note}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }
    }

    val safeReceiptUrl = payment.receiptUrl?.trim()?.takeIf { OpenmiNotifications.isSafeActionUrl(it) }
    if (safeReceiptUrl != null) {
        Spacer(Modifier.height(10.dp))
        FilledTonalButton(
            onClick = { onOpenReceipt(safeReceiptUrl) },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Sym.OpenInNew, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Preview Signed Receipt")
        }
    }

    Spacer(Modifier.height(12.dp))
    Text("Plan Override (optional)", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChip(
            selected = selectedOverridePlan == null,
            onClick = { selectedOverridePlan = null },
            label = { Text("Keep ${payment.planId}") },
        )
        listOf("pass-15", "pass-30", "ultra-30", "wallet-topup").filter { it != payment.planId }.forEach { pid ->
            FilterChip(
                selected = selectedOverridePlan == pid,
                onClick = {
                    selectedOverridePlan = pid
                    if (pid == "pass-15") bonusCoinsText = "2"
                    else if (pid == "pass-30") bonusCoinsText = "3"
                    else if (pid == "ultra-30") bonusCoinsText = "5"
                },
                label = { Text(pid) },
            )
        }
    }

    Spacer(Modifier.height(10.dp))
    OutlinedTextField(
        value = bonusCoinsText,
        onValueChange = { bonusCoinsText = it.filter { ch -> ch.isDigit() } },
        label = { Text("Bonus Coins (or Coins to Convert)") },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = decisionNote,
        onValueChange = { if (it.length <= 500) decisionNote = it },
        label = { Text("Operator Note (emailed & shown to user)") },
        placeholder = { Text("Optional note…") },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )

    Spacer(Modifier.height(14.dp))
    val coinsVal = bonusCoinsText.toIntOrNull()?.coerceIn(0, 100000) ?: 0
    if (!isWalletTopup || selectedOverridePlan != null) {
        Button(
            onClick = {
                vm.adminReviewPayment(
                    paymentId = payment.id,
                    decision = "approved",
                    decisionNote = decisionNote,
                    creditGranted = coinsVal,
                    overridePlanId = selectedOverridePlan,
                )
                close()
            },
            enabled = !vm.adminBusy,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) {
            val eff = selectedOverridePlan ?: payment.planId
            Text("Approve as $eff (+$coinsVal coins)")
        }
        Spacer(Modifier.height(8.dp))
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(
            onClick = {
                if (coinsVal <= 0) {
                    vm.showToast("Enter positive coins to convert.")
                    return@FilledTonalButton
                }
                vm.adminReviewPayment(
                    paymentId = payment.id,
                    decision = "converted",
                    decisionNote = decisionNote,
                    creditGranted = coinsVal,
                    overridePlanId = null,
                )
                close()
            },
            enabled = !vm.adminBusy,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f),
        ) { Text(if (isWalletTopup) "Credit Coins" else "Convert to Coins") }

        OutlinedButton(
            onClick = {
                vm.adminReviewPayment(
                    paymentId = payment.id,
                    decision = "rejected",
                    decisionNote = decisionNote,
                    creditGranted = 0,
                    overridePlanId = null,
                )
                close()
            },
            enabled = !vm.adminBusy,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
            modifier = Modifier.weight(1f),
        ) { Text("Reject") }
    }
}

@Composable
private fun AdminMetricCard(
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TonalIcon(icon, tint, size = 36.dp)
            Text(value, style = MaterialTheme.typography.headlineSmallEmphasized)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun AdminUsersTab(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    var search by rememberSaveable { mutableStateOf("") }
    var selectedUser by remember { mutableStateOf<AdminUserRow?>(null) }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("Search email or user ID…") },
            leadingIcon = { Icon(Sym.Search, null) },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.weight(1f),
        )
        FilledTonalButton(
            onClick = { vm.searchAdminUsers(search) },
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.height(52.dp),
        ) { Text("Find") }
    }

    if (vm.adminUsers.isEmpty()) {
        EmptyState(Sym.Group, "No users loaded", "Tap Find or Refresh to load users from Supabase.")
    } else {
        Column {
            vm.adminUsers.forEachIndexed { idx, u ->
                GroupItem(idx, vm.adminUsers.size, onClick = { selectedUser = u }) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TonalIcon(
                            when {
                                u.isBanned -> Sym.Block
                                u.isAdmin -> Sym.AdminPanelSettings
                                else -> Sym.Person
                            },
                            when {
                                u.isBanned -> cs.error
                                u.isAdmin -> Safe
                                else -> cs.primary
                            },
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    u.email.ifBlank { u.id.take(12) },
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (u.isAdmin) {
                                    Surface(shape = CircleShape, color = Safe.copy(alpha = 0.16f)) {
                                        Text("ADMIN", style = MaterialTheme.typography.labelSmall, color = Safe, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                                    }
                                }
                                if (u.isBanned) {
                                    Surface(shape = CircleShape, color = cs.errorContainer) {
                                        Text("BANNED", style = MaterialTheme.typography.labelSmall, color = cs.onErrorContainer, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                                    }
                                }
                            }
                            Text(
                                "${u.plan.uppercase()} · Pass ${formatTokens(u.passQuotaRemaining)} · Wallet ${formatTokens(u.quotaWallet)} · ${u.walletCredit} coins",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(Sym.ChevronRight, null, tint = cs.onSurfaceVariant)
                    }
                }
            }
        }
    }

    selectedUser?.let { u ->
        AdminUserManageSheet(
            user = u,
            vm = vm,
            onDismiss = { selectedUser = null },
        )
    }
}

@Composable
private fun AdminUserManageSheet(
    user: AdminUserRow,
    vm: MainViewModel,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val close = LocalSheetClose.current
    val cs = MaterialTheme.colorScheme
    var customUnits by remember { mutableStateOf("50000000") }
    var customDays by remember { mutableStateOf("30") }
    var note by remember { mutableStateOf("Manual admin grant") }
    var showNotifyBox by remember { mutableStateOf(false) }
    var notifTitle by remember { mutableStateOf("") }
    var notifBody by remember { mutableStateOf("") }
    var notifSeverity by remember { mutableStateOf("info") }
    var showLedger by remember { mutableStateOf(false) }

    LaunchedEffect(user.id) { vm.loadAdminUserLedger(user.id) }

    SheetTitle(
        user.email.ifBlank { user.id },
        if (user.isAdmin) Sym.AdminPanelSettings else Sym.Person,
        "Plan: ${user.plan.uppercase()} · Coins: ${user.walletCredit} · Used: ${formatTokens(user.totalTokensUsed)} · Debt: ${formatTokens(user.debtUnits)}",
    )
    Spacer(Modifier.height(10.dp))

    // Direct Notification Composer for this specific user
    FilledTonalButton(
        onClick = { showNotifyBox = !showNotifyBox },
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Sym.Notifications, null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(if (showNotifyBox) "Hide Direct Notification" else "Send Notification to This User")
    }

    AnimatedVisibility(showNotifyBox) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = cs.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = notifTitle,
                    onValueChange = { notifTitle = it },
                    label = { Text("Notification Title") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = notifBody,
                    onValueChange = { notifBody = it },
                    label = { Text("Message") },
                    minLines = 2,
                    maxLines = 4,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("info" to "Info", "success" to "Success", "warning" to "Warn", "critical" to "Alert").forEach { (id, lbl) ->
                        FilterChip(selected = notifSeverity == id, onClick = { notifSeverity = id }, label = { Text(lbl) })
                    }
                }
                Button(
                    onClick = {
                        vm.adminSendNotification(
                            targetUserId = user.id,
                            targetEmail = user.email,
                            title = notifTitle.trim(),
                            body = notifBody.trim(),
                            severity = notifSeverity,
                        )
                        notifTitle = ""
                        notifBody = ""
                        showNotifyBox = false
                    },
                    enabled = notifTitle.isNotBlank(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Send Direct Notification") }
            }
        }
    }

    Spacer(Modifier.height(14.dp))

    // Quick Manual Token Wallet Adjustments
    Text("Grant / Remove Non-Expiring Tokens", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("+1M" to 1_000_000L, "+5M" to 5_000_000L, "+10M" to 10_000_000L, "-1M" to -1_000_000L).forEach { (label, delta) ->
            FilledTonalButton(
                onClick = {
                    vm.adminGrantTokens(user.id, delta, note)
                    close()
                },
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.weight(1f),
            ) { Text(label, maxLines = 1) }
        }
    }

    Spacer(Modifier.height(12.dp))

    // Quick Wallet Coin Adjustments
    Text("Adjust Wallet Coins (Current: ${user.walletCredit})", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("+10" to 10L, "+50" to 50L, "+100" to 100L, "-10" to -10L).forEach { (label, delta) ->
            FilledTonalButton(
                onClick = {
                    vm.adminAdjustUserCoins(user.id, delta, note)
                    close()
                },
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.weight(1f),
            ) { Text(label, maxLines = 1) }
        }
    }

    Spacer(Modifier.height(14.dp))
    Text("Grant / Revoke Subscription Bundle", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = customUnits,
            onValueChange = { customUnits = it.filter { c -> c.isDigit() } },
            label = { Text("Bundle Tokens") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = customDays,
            onValueChange = { customDays = it.filter { c -> c.isDigit() } },
            label = { Text("Days") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.width(96.dp),
        )
    }
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = note,
        onValueChange = { note = it },
        label = { Text("Audit Note") },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {
                vm.adminGrantSubscriptionPass(
                    user.id,
                    "paid",
                    customDays.toIntOrNull() ?: 30,
                    customUnits.toLongOrNull() ?: 50_000_000L,
                    note,
                )
                close()
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f),
        ) { Text("Grant Paid") }
        FilledTonalButton(
            onClick = {
                vm.adminGrantSubscriptionPass(
                    user.id,
                    "ultra",
                    customDays.toIntOrNull() ?: 30,
                    customUnits.toLongOrNull() ?: 200_000_000L,
                    note,
                )
                close()
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f),
        ) { Text("Grant Ultra") }
    }

    Spacer(Modifier.height(10.dp))
    Text("Account & Role Controls", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = {
                vm.adminResetUsage(user.id, clearDebt = true, note = note)
                close()
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f),
        ) { Text("Reset Usage", maxLines = 1) }
        OutlinedButton(
            onClick = {
                vm.adminToggleAdminRole(user)
                close()
            },
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = if (user.isAdmin) Caution else Safe),
            modifier = Modifier.weight(1f),
        ) { Text(if (user.isAdmin) "Remove Admin" else "Make Admin", maxLines = 1) }
    }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = {
                vm.adminGrantSubscriptionPass(user.id, "revoke", 0, 0, "Revoked by admin")
                close()
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f),
        ) { Text("Revoke Pass") }
        OutlinedButton(
            onClick = {
                vm.adminToggleBan(user)
                close()
            },
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = if (user.isBanned) Safe else cs.error),
            modifier = Modifier.weight(1f),
        ) { Text(if (user.isBanned) "Unban User" else "Ban User") }
    }

    // Recent Credit Ledger
    Spacer(Modifier.height(12.dp))
    TextButton(
        onClick = { showLedger = !showLedger },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Sym.History, null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(if (showLedger) "Hide Recent Ledger (${vm.selectedUserLedger.size})" else "Show Recent Ledger (${vm.selectedUserLedger.size})")
    }
    AnimatedVisibility(showLedger) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (vm.selectedUserLedger.isEmpty()) {
                Text("No ledger records found.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            } else {
                vm.selectedUserLedger.take(12).forEach { e ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = cs.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(e.kind.ifBlank { "entry" }, style = MaterialTheme.typography.labelMediumEmphasized, modifier = Modifier.weight(1f))
                                val deltaText = buildString {
                                    if (e.unitDelta != 0L) append("${if (e.unitDelta > 0) "+" else ""}${formatTokens(e.unitDelta)} tok ")
                                    if (e.coinDelta != 0L) append("${if (e.coinDelta > 0) "+" else ""}${e.coinDelta} coins")
                                }.trim()
                                if (deltaText.isNotBlank()) {
                                    Text(deltaText, style = MaterialTheme.typography.labelSmall, color = if (e.unitDelta >= 0 && e.coinDelta >= 0) Safe else cs.error)
                                }
                            }
                            if (e.note.isNotBlank()) {
                                Text(e.note, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminNotificationsTab(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    var isGlobal by rememberSaveable { mutableStateOf(true) }
    var targetEmail by rememberSaveable { mutableStateOf("") }
    var selectedUserId by rememberSaveable { mutableStateOf<String?>(null) }
    var notifTitle by rememberSaveable { mutableStateOf("") }
    var notifBody by rememberSaveable { mutableStateOf("") }
    var notifSeverity by rememberSaveable { mutableStateOf("info") }
    var actionUrl by rememberSaveable { mutableStateOf("") }
    var expiresHours by rememberSaveable { mutableIntStateOf(0) }

    SectionTitle(
        "Send Push & In-App Notification",
        subtitle = "Broadcast globally to every user or target a specific account (delivers to Android tray + inbox)",
    )

    // Scope selector: Global vs Specific User
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Choice(on = isGlobal, label = "Global (All Users)", icon = Sym.Public) {
            isGlobal = true
            selectedUserId = null
        }
        Choice(on = !isGlobal, label = "Specific User", icon = Sym.Person) {
            isGlobal = false
        }
    }

    AnimatedVisibility(!isGlobal) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = targetEmail,
                onValueChange = {
                    targetEmail = it
                    selectedUserId = null
                },
                label = { Text("Recipient Email") },
                placeholder = { Text("user@example.com") },
                leadingIcon = { Icon(Sym.Person, null) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            // Quick-pick suggestions from loaded users
            val matches = remember(targetEmail, vm.adminUsers) {
                val q = targetEmail.trim().lowercase()
                vm.adminUsers.filter { u ->
                    u.email.isNotBlank() && (q.isEmpty() || u.email.lowercase().contains(q))
                }.take(5)
            }
            if (matches.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    matches.forEach { u ->
                        FilterChip(
                            selected = selectedUserId == u.id,
                            onClick = {
                                targetEmail = u.email
                                selectedUserId = u.id
                            },
                            label = { Text(u.email, maxLines = 1) },
                        )
                    }
                }
            }
        }
    }

    // Quick Templates
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        listOf(
            Triple("Maintenance", "Scheduled Maintenance", "Openmi services will briefly undergo maintenance. Your local Linux files are safe."),
            Triple("New Model", "New AI Model Available", "We just added a new model to Openmi! Tap the model picker in Chat to try it."),
            Triple("Bonus Tokens", "Bonus Tokens Added!", "We've credited bonus tokens to your Openmi account. Enjoy building!"),
        ).forEach { (chip, presetTitle, presetBody) ->
            AssistChip(
                onClick = {
                    notifTitle = presetTitle
                    notifBody = presetBody
                },
                label = { Text(chip) },
            )
        }
    }

    OutlinedTextField(
        value = notifTitle,
        onValueChange = { notifTitle = it },
        label = { Text("Notification Title") },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = notifBody,
        onValueChange = { notifBody = it },
        label = { Text("Message Body") },
        minLines = 2,
        maxLines = 5,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = actionUrl,
        onValueChange = { actionUrl = it },
        label = { Text("Action URL (optional, e.g. https://openmi.space)") },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )

    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        listOf("info" to "Info", "success" to "Success", "warning" to "Warning", "critical" to "Critical").forEach { (id, lbl) ->
            FilterChip(selected = notifSeverity == id, onClick = { notifSeverity = id }, label = { Text(lbl) })
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Expires:", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
        listOf(0 to "Never", 24 to "24h", 72 to "3d", 168 to "7d").forEach { (hrs, lbl) ->
            FilterChip(selected = expiresHours == hrs, onClick = { expiresHours = hrs }, label = { Text(lbl) })
        }
    }

    CtaButton(
        text = if (isGlobal) "Send Global Notification" else "Send User Notification",
        icon = Sym.Notifications,
        loading = vm.adminBusy,
        enabled = notifTitle.isNotBlank() && (isGlobal || targetEmail.isNotBlank()),
        onClick = {
            vm.adminSendNotification(
                targetUserId = if (isGlobal) null else selectedUserId,
                targetEmail = if (isGlobal) null else targetEmail.trim(),
                title = notifTitle.trim(),
                body = notifBody.trim(),
                severity = notifSeverity,
                actionUrl = actionUrl.trim(),
                expiresInHours = expiresHours,
            )
            notifTitle = ""
            notifBody = ""
            actionUrl = ""
        },
    )

    if (vm.adminNotifications.isNotEmpty()) {
        SectionTitle("Sent Notifications (${vm.adminNotifications.size})")
        Column {
            vm.adminNotifications.forEachIndexed { idx, n ->
                val accent = when (n.severity) {
                    "critical" -> cs.error
                    "warning" -> Caution
                    "success" -> Safe
                    else -> cs.primary
                }
                GroupItem(idx, vm.adminNotifications.size) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Surface(shape = CircleShape, color = accent.copy(alpha = 0.16f)) {
                                    Text(
                                        if (n.isGlobal) "GLOBAL" else n.targetEmail.ifBlank { "USER" },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                    )
                                }
                                Text(
                                    n.title,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (n.body.isNotBlank()) {
                                Text(n.body, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        IconButton(onClick = { vm.adminDeleteNotification(n.id) }) {
                            Icon(Sym.DeleteOutline, "Delete", tint = cs.error)
                        }
                    }
                }
            }
        }
    }

    // Chat Banner Announcements (existing feature preserved)
    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = cs.outlineVariant.copy(alpha = 0.4f))
    AdminBannersSection(vm)
}

@Composable
private fun AdminBannersSection(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var severity by remember { mutableStateOf("info") }

    SectionTitle("Pinned Chat Banner", subtitle = "Shown as a persistent dismissible banner at the top of Chat")

    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Banner Headline") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Banner Body") }, minLines = 2, maxLines = 3, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("info" to "Info", "warning" to "Warning", "critical" to "Critical").forEach { (id, lbl) ->
            FilterChip(selected = severity == id, onClick = { severity = id }, label = { Text(lbl) })
        }
    }

    FilledTonalButton(
        onClick = {
            vm.adminPublishAnnouncement(null, title.trim(), body.trim(), severity, true)
            title = ""
            body = ""
        },
        enabled = title.isNotBlank(),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Sym.Campaign, null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text("Publish Chat Banner")
    }

    if (vm.adminAnnouncements.isNotEmpty()) {
        Column {
            vm.adminAnnouncements.forEachIndexed { idx, a ->
                GroupItem(idx, vm.adminAnnouncements.size) {
                    Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(a.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                            if (a.body.isNotBlank()) {
                                Text(a.body, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Switch(
                            checked = a.isActive,
                            onCheckedChange = { on -> vm.adminPublishAnnouncement(a.id, a.title, a.body, a.severity, on) },
                        )
                        IconButton(onClick = { vm.adminDeleteAnnouncement(a.id) }) {
                            Icon(Sym.DeleteOutline, "Delete", tint = cs.error)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminPlansTab(vm: MainViewModel) {
    val base = vm.adminAppSettings ?: AdminAppSettings()
    var starterQuota by remember(base) { mutableStateOf(base.freeStarterQuota.toString()) }
    var pass15Quota by remember(base) { mutableStateOf(base.pass15Quota.toString()) }
    var pass30Quota by remember(base) { mutableStateOf(base.pass30Quota.toString()) }
    var ultra30Quota by remember(base) { mutableStateOf(base.ultra30Quota.toString()) }
    var coinQuota by remember(base) { mutableStateOf(base.coinQuotaUnits.toString()) }
    var pass15Cost by remember(base) { mutableStateOf(base.pass15CoinCost.toString()) }
    var pass30Cost by remember(base) { mutableStateOf(base.pass30CoinCost.toString()) }
    var ultra30Cost by remember(base) { mutableStateOf(base.ultra30CoinCost.toString()) }
    var paymentLink by remember(base) { mutableStateOf(base.paymentLink) }
    var payUrl by remember(base) { mutableStateOf(base.payUrl) }
    var topupPaused by remember(base) { mutableStateOf(base.topupPaused) }
    var freeSteps by remember(base) { mutableStateOf(base.freeMaxSteps.toString()) }
    var paidSteps by remember(base) { mutableStateOf(base.paidMaxSteps.toString()) }

    SectionTitle("Token Quotas & SociaBuzz Plans", subtitle = "Edit starter quota, bundle tokens, coin conversion, prices & checkout URLs")

    OutlinedTextField(value = starterQuota, onValueChange = { starterQuota = it.filter(Char::isDigit) }, label = { Text("One-Time Free Starter Tokens") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = coinQuota, onValueChange = { coinQuota = it.filter(Char::isDigit) }, label = { Text("Tokens per Coin (coin_quota_units)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = pass30Quota, onValueChange = { pass30Quota = it.filter(Char::isDigit) }, label = { Text("30d Pass Tokens") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
        OutlinedTextField(value = pass30Cost, onValueChange = { pass30Cost = it.filter(Char::isDigit) }, label = { Text("Price (RM)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.width(108.dp))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = ultra30Quota, onValueChange = { ultra30Quota = it.filter(Char::isDigit) }, label = { Text("Ultra 30d Tokens") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
        OutlinedTextField(value = ultra30Cost, onValueChange = { ultra30Cost = it.filter(Char::isDigit) }, label = { Text("Price (RM)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.width(108.dp))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = pass15Quota, onValueChange = { pass15Quota = it.filter(Char::isDigit) }, label = { Text("15d Pass Tokens") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
        OutlinedTextField(value = pass15Cost, onValueChange = { pass15Cost = it.filter(Char::isDigit) }, label = { Text("Price (RM)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.width(108.dp))
    }
    OutlinedTextField(value = paymentLink, onValueChange = { paymentLink = it }, label = { Text("SociaBuzz Checkout URL") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = payUrl, onValueChange = { payUrl = it }, label = { Text("Web Pay Portal URL") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = freeSteps, onValueChange = { freeSteps = it.filter(Char::isDigit) }, label = { Text("Free Max Tool Steps") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
        OutlinedTextField(value = paidSteps, onValueChange = { paidSteps = it.filter(Char::isDigit) }, label = { Text("Paid Max Tool Steps") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
    }
    SettingRow(
        i = 0, n = 1,
        icon = Sym.Warning, iconColor = Caution,
        title = "Pause Checkout / Top-Ups",
        subtitle = "Temporarily disable SociaBuzz checkout in the app",
        trailing = { Switch(checked = topupPaused, onCheckedChange = { topupPaused = it }) },
    )

    CtaButton(
        text = "Save Plans & Limits",
        icon = Sym.Save,
        loading = vm.adminBusy,
        onClick = {
            val nextFreeSteps = freeSteps.toIntOrNull() ?: base.freeMaxSteps
            val nextPaidSteps = paidSteps.toIntOrNull() ?: base.paidMaxSteps
            vm.adminPatchAppSettings(
                buildJsonObject {
                    put("free_starter_quota", starterQuota.toLongOrNull() ?: base.freeStarterQuota)
                    put("coin_quota_units", coinQuota.toLongOrNull() ?: base.coinQuotaUnits)
                    put("pass_15_quota", pass15Quota.toLongOrNull() ?: base.pass15Quota)
                    put("pass_30_quota", pass30Quota.toLongOrNull() ?: base.pass30Quota)
                    put("ultra_30_quota", ultra30Quota.toLongOrNull() ?: base.ultra30Quota)
                    put("pass_15_coin_cost", pass15Cost.toIntOrNull() ?: base.pass15CoinCost)
                    put("pass_30_coin_cost", pass30Cost.toIntOrNull() ?: base.pass30CoinCost)
                    put("ultra_30_coin_cost", ultra30Cost.toIntOrNull() ?: base.ultra30CoinCost)
                    put("payment_link", paymentLink.trim())
                    put("pay_url", payUrl.trim())
                    put("topup_paused", topupPaused)
                    if (nextFreeSteps != base.freeMaxSteps) put("free_max_steps", nextFreeSteps)
                    if (nextPaidSteps != base.paidMaxSteps) put("paid_max_steps", nextPaidSteps)
                },
                toastMessage = "Plans & limits saved",
            )
        },
    )
}

@Composable
private fun AdminAiTab(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val base = vm.adminAppSettings ?: AdminAppSettings()
    var aiEnabled by remember(base) { mutableStateOf(base.aiEnabled) }
    var baseUrl by remember(base) { mutableStateOf(base.llmBaseUrl) }
    var newApiKey by remember(base) { mutableStateOf("") }
    var defaultModel by remember(base) { mutableStateOf(base.llmDefaultModel) }
    var systemPrompt by remember(base) { mutableStateOf(base.systemPrompt) }
    var modelsList by remember(base) { mutableStateOf(base.models) }
    var editingModelIndex by remember { mutableStateOf<Int?>(null) }
    var showModelEditor by remember { mutableStateOf(false) }

    SectionTitle("Global AI Provider & System Prompt", subtitle = "Supports OpenRouter, OpenAI, Gemini, Anthropic & Custom OpenAI-compatible endpoints")

    SettingRow(
        i = 0, n = 1,
        icon = Sym.AutoAwesome, iconColor = if (aiEnabled) Safe else cs.error,
        title = "AI Service Enabled",
        subtitle = if (aiEnabled) "Users can chat and run commands" else "AI paused globally (maintenance)",
        trailing = { Switch(checked = aiEnabled, onCheckedChange = { aiEnabled = it }) },
    )

    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AI_PROVIDER_PRESETS.forEach { (label, url) ->
            FilterChip(
                selected = url.isNotBlank() && baseUrl == url,
                onClick = { if (url.isNotBlank()) baseUrl = url },
                label = { Text(label.substringBefore(" (")) },
            )
        }
    }

    OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Global LLM Base URL") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(
        value = newApiKey,
        onValueChange = { newApiKey = it },
        label = { Text("Global API Key (current: ${base.llmApiKeyHint.ifBlank { "not set" }})") },
        placeholder = { Text("Leave blank to keep existing key") },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(value = defaultModel, onValueChange = { defaultModel = it }, label = { Text("Default Model ID") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
    OutlinedTextField(
        value = systemPrompt,
        onValueChange = { systemPrompt = it },
        label = { Text("Custom System Prompt Override (optional)") },
        minLines = 3,
        maxLines = 6,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )

    SectionTitle(
        "Model Catalog (${modelsList.size})",
        subtitle = "Tap any model to edit its multiplier, routing URL, key, or paid tier",
        action = {
            FilledTonalButton(
                onClick = {
                    editingModelIndex = null
                    showModelEditor = true
                },
                shape = CircleShape,
            ) {
                Icon(Sym.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add Model")
            }
        },
    )

    Column {
        modelsList.forEachIndexed { idx, m ->
            GroupItem(
                i = idx,
                n = modelsList.size,
                onClick = {
                    editingModelIndex = idx
                    showModelEditor = true
                },
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.displayName.ifBlank { m.label.ifBlank { m.id } }, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                        Text(
                            "${m.id} · ${m.tokenMultiplier}x · ${if (m.ultraOnly) "Ultra Only" else if (m.paidOnly) "Paid+" else "Free"}${if (m.isVisionCapable) " · Vision" else ""}${if (m.baseUrl.isNotBlank()) " · Custom URL" else ""}",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(Sym.Edit, "Edit", tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    IconButton(onClick = { modelsList = modelsList.filterIndexed { i, _ -> i != idx } }) {
                        Icon(Sym.DeleteOutline, "Remove", tint = cs.error)
                    }
                }
            }
        }
    }

    CtaButton(
        text = "Save AI & Provider Config",
        icon = Sym.Save,
        loading = vm.adminBusy,
        onClick = {
            val cleanKey = newApiKey.trim()
            vm.adminPatchAppSettings(
                buildJsonObject {
                    put("ai_enabled", aiEnabled)
                    put("llm_base_url", baseUrl.trim())
                    if (cleanKey.isNotBlank()) put("llm_api_key", cleanKey)
                    put("llm_default_model", defaultModel.trim())
                    put("system_prompt", systemPrompt.trim())
                    putJsonArray("models") {
                        modelsList.forEach { m ->
                            addJsonObject {
                                put("id", m.id)
                                put("label", m.label.ifBlank { m.id })
                                put("display_name", m.displayName)
                                put("description", m.description)
                                put("base_url", m.baseUrl)
                                if (m.apiKey.isNotBlank()) put("api_key", m.apiKey)
                                put("context_window", m.contextWindow)
                                put("token_multiplier", m.tokenMultiplier)
                                put("credit_cost", m.creditCost)
                                put("paid_only", m.paidOnly || m.ultraOnly)
                                put("ultra_only", m.ultraOnly)
                                m.supportsVision?.let { put("supports_vision", it) }
                            }
                        }
                    }
                },
                toastMessage = "AI & provider config saved",
            )
            newApiKey = ""
        },
    )

    if (showModelEditor) {
        val existing = editingModelIndex?.let { modelsList.getOrNull(it) }
        OpenmiSheet(onDismiss = { showModelEditor = false }) {
            val close = LocalSheetClose.current
            var id by remember(existing) { mutableStateOf(existing?.id.orEmpty()) }
            var label by remember(existing) { mutableStateOf(existing?.label.orEmpty()) }
            var displayName by remember(existing) { mutableStateOf(existing?.displayName.orEmpty()) }
            var description by remember(existing) { mutableStateOf(existing?.description.orEmpty()) }
            var modelBaseUrl by remember(existing) { mutableStateOf(existing?.baseUrl.orEmpty()) }
            var modelKey by remember(existing) { mutableStateOf("") }
            var multiplier by remember(existing) { mutableStateOf((existing?.tokenMultiplier ?: 1.0).toString()) }
            var ctxWin by remember(existing) { mutableStateOf((existing?.contextWindow ?: 128_000).toString()) }
            var minPlan by remember(existing) {
                mutableStateOf(
                    when {
                        existing?.ultraOnly == true -> "ultra"
                        existing?.paidOnly == true -> "paid"
                        else -> "free"
                    }
                )
            }
            var supportsVision by remember(existing) {
                mutableStateOf(existing?.isVisionCapable ?: false)
            }

            SheetTitle(
                if (existing == null) "Add Model / Custom Provider" else "Edit Model",
                Sym.Psychology,
                "Route a model to OpenRouter, Gemini, OpenAI, Anthropic, or any custom endpoint",
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(value = id, onValueChange = { id = it }, label = { Text("Model ID (e.g. google/gemini-2.5-pro)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = displayName, onValueChange = { displayName = it }, label = { Text("Display Name") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("Short Label (optional)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("Description (optional)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = modelBaseUrl, onValueChange = { modelBaseUrl = it }, label = { Text("Custom Base URL (blank = global)") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = modelKey,
                onValueChange = { modelKey = it },
                label = { Text("Custom API Key (current: ${existing?.apiKeyHint?.ifBlank { "global" } ?: "global"})") },
                placeholder = { Text("Leave blank to keep existing") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = multiplier, onValueChange = { multiplier = it }, label = { Text("Token Multiplier") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
                OutlinedTextField(value = ctxWin, onValueChange = { ctxWin = it.filter(Char::isDigit) }, label = { Text("Context Window") }, singleLine = true, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            Text("Minimum Plan", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice(on = minPlan == "free", label = "Free") { minPlan = "free" }
                Choice(on = minPlan == "paid", label = "Paid+") { minPlan = "paid" }
                Choice(on = minPlan == "ultra", label = "Ultra Only") { minPlan = "ultra" }
            }
            Spacer(Modifier.height(10.dp))
            SettingRow(
                i = 0, n = 1,
                icon = Sym.Image,
                iconColor = if (supportsVision) cs.primary else cs.onSurfaceVariant,
                title = "Supports Vision (Pictures)",
                subtitle = if (supportsVision) "Users can attach photos & screenshots" else "Text & code files only",
                trailing = { Switch(checked = supportsVision, onCheckedChange = { supportsVision = it }) },
            )
            Spacer(Modifier.height(12.dp))
            CtaButton(
                text = if (existing == null) "Add to Catalog" else "Update Model",
                icon = if (existing == null) Sym.Add else Sym.Save,
                enabled = id.isNotBlank(),
                onClick = {
                    val entry = AdminModelEntry(
                        id = id.trim(),
                        label = label.trim().ifBlank { displayName.trim().ifBlank { id.trim() } },
                        displayName = displayName.trim(),
                        description = description.trim(),
                        baseUrl = modelBaseUrl.trim(),
                        apiKey = modelKey.trim(),
                        apiKeyHint = existing?.apiKeyHint.orEmpty(),
                        contextWindow = ctxWin.toIntOrNull() ?: 128_000,
                        tokenMultiplier = multiplier.toDoubleOrNull() ?: 1.0,
                        paidOnly = minPlan == "paid" || minPlan == "ultra",
                        ultraOnly = minPlan == "ultra",
                        supportsVision = supportsVision,
                    )
                    val editIdx = editingModelIndex
                    modelsList = if (editIdx != null && editIdx in modelsList.indices) {
                        modelsList.mapIndexed { idx, old -> if (idx == editIdx) entry else old }
                    } else {
                        modelsList + entry
                    }
                    close()
                },
            )
        }
    }
}

@Composable
private fun AdminSystemTab(vm: MainViewModel) {
    val cs = MaterialTheme.colorScheme
    val base = vm.adminAppSettings ?: AdminAppSettings()
    var maintenanceMode by remember(base) { mutableStateOf(base.maintenanceMode) }
    var maintenanceMessage by remember(base) { mutableStateOf(base.maintenanceMessage) }
    var minAppVersion by remember(base) { mutableStateOf(base.minAppVersion) }
    var forceUpdate by remember(base) { mutableStateOf(base.forceUpdate) }
    var signupsEnabled by remember(base) { mutableStateOf(base.signupsEnabled) }
    var byokEnabled by remember(base) { mutableStateOf(base.byokEnabled) }
    var linuxTerminalEnabled by remember(base) { mutableStateOf(base.linuxTerminalEnabled) }
    var adminEmails by remember(base) { mutableStateOf(base.adminEmails) }
    var newAdminEmail by remember { mutableStateOf("") }

    SectionTitle("Maintenance & Version Control", subtitle = "Gate outdated clients or pause the app during upgrades")

    SettingRow(
        i = 0, n = 2,
        icon = Sym.Build,
        iconColor = if (maintenanceMode) Caution else cs.onSurfaceVariant,
        title = "Maintenance Mode",
        subtitle = if (maintenanceMode) "Active — users see maintenance notice" else "Disabled",
        trailing = { Switch(checked = maintenanceMode, onCheckedChange = { maintenanceMode = it }) },
    )
    SettingRow(
        i = 1, n = 2,
        icon = Sym.Warning,
        iconColor = if (forceUpdate) cs.error else cs.onSurfaceVariant,
        title = "Force App Update",
        subtitle = "Require users below minimum version to update",
        trailing = { Switch(checked = forceUpdate, onCheckedChange = { forceUpdate = it }) },
    )

    OutlinedTextField(
        value = maintenanceMessage,
        onValueChange = { maintenanceMessage = it },
        label = { Text("Maintenance Message (optional)") },
        minLines = 2,
        maxLines = 4,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = minAppVersion,
        onValueChange = { minAppVersion = it },
        label = { Text("Minimum App Version (e.g. 1.3.4)") },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    )

    SectionTitle("Feature Flags", subtitle = "Remotely toggle major platform capabilities")
    Column {
        SettingRow(
            i = 0, n = 3,
            icon = Sym.Group,
            iconColor = if (signupsEnabled) Safe else cs.error,
            title = "Allow New Signups",
            subtitle = if (signupsEnabled) "New accounts can register" else "Registration paused",
            trailing = { Switch(checked = signupsEnabled, onCheckedChange = { signupsEnabled = it }) },
        )
        SettingRow(
            i = 1, n = 3,
            icon = Sym.Key,
            iconColor = if (byokEnabled) Safe else cs.onSurfaceVariant,
            title = "Allow User BYOK Providers",
            subtitle = "Let users attach their own LLM API keys",
            trailing = { Switch(checked = byokEnabled, onCheckedChange = { byokEnabled = it }) },
        )
        SettingRow(
            i = 2, n = 3,
            icon = Sym.Terminal,
            iconColor = if (linuxTerminalEnabled) Safe else cs.onSurfaceVariant,
            title = "Embedded Linux & Terminal Tools",
            subtitle = "Allow on-device shell execution",
            trailing = { Switch(checked = linuxTerminalEnabled, onCheckedChange = { linuxTerminalEnabled = it }) },
        )
    }

    SectionTitle("Admin Email Allowlist (${adminEmails.size})", subtitle = "Emails granted live Admin Panel access in Supabase")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = newAdminEmail,
            onValueChange = { newAdminEmail = it },
            placeholder = { Text("admin@example.com") },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.weight(1f),
        )
        FilledTonalButton(
            onClick = {
                val clean = newAdminEmail.trim().lowercase()
                if (clean.contains("@") && clean !in adminEmails) {
                    adminEmails = adminEmails + clean
                    newAdminEmail = ""
                }
            },
            enabled = newAdminEmail.trim().contains("@"),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.height(52.dp),
        ) { Text("Add") }
    }
    if (adminEmails.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            adminEmails.forEach { email ->
                InputChip(
                    selected = false,
                    onClick = { adminEmails = adminEmails.filterNot { it == email } },
                    label = { Text(email) },
                    trailingIcon = { Icon(Sym.Close, "Remove", Modifier.size(16.dp)) },
                )
            }
        }
    }

    CtaButton(
        text = "Save System Controls",
        icon = Sym.Save,
        loading = vm.adminBusy,
        onClick = {
            vm.adminPatchAppSettings(
                buildJsonObject {
                    put("maintenance_mode", maintenanceMode)
                    put("maintenance_message", maintenanceMessage.trim())
                    put("min_app_version", minAppVersion.trim())
                    put("force_update", forceUpdate)
                    put("signups_enabled", signupsEnabled)
                    put("byok_enabled", byokEnabled)
                    put("linux_terminal_enabled", linuxTerminalEnabled)
                    putJsonArray("admin_emails") {
                        adminEmails.forEach { add(it.trim().lowercase()) }
                    }
                },
                toastMessage = "System controls saved",
            )
        },
    )

    SectionTitle("Admin Audit Log (${vm.adminAuditLogs.size})", subtitle = "Recent administrative actions recorded in Supabase")
    if (vm.adminAuditLogs.isEmpty()) {
        EmptyState(Sym.History, "No audit logs yet", "Actions like bans, token grants, notifications, and config updates appear here.")
    } else {
        Column {
            vm.adminAuditLogs.take(25).forEachIndexed { idx, log ->
                GroupItem(idx, minOf(25, vm.adminAuditLogs.size)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TonalIcon(Sym.Shield, cs.primary, size = 32.dp)
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${log.action} · ${log.target}",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${log.actorEmail.ifBlank { "admin" }} · ${log.createdAt.take(19).replace('T', ' ')}",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
