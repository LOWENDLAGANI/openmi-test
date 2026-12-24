package com.minetallest.openmi.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.minetallest.openmi.data.CurrencyManager
import com.minetallest.openmi.data.PaymentIntentInfo
import com.minetallest.openmi.data.PlanInfo
import com.minetallest.openmi.data.formatExactTokens
import com.minetallest.openmi.data.formatTokenBalance
import com.minetallest.openmi.data.formatTokens
import kotlinx.coroutines.delay

private data class CheckoutSheetState(
    val planId: String,
    val payLink: String,
    val isMyr: Boolean,
    val intent: PaymentIntentInfo?,
)

@Composable
fun PlansScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
    onLaunchCustomTab: (String) -> Unit,
    onOpenReceipt: (String?) -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val c = vm.credits
    val ov = vm.paymentsOverview
    val s by vm.settings.collectAsState()
    val country = remember(s.selectedCountryCode) { vm.activeCountry() }
    val fxRates = vm.fxRates
    val clipboard = LocalClipboardManager.current

    var showCountryPicker by remember { mutableStateOf(false) }
    var selectedPassId by rememberSaveable {
        mutableStateOf(
            if (vm.selectedPlanDeepLink == "pass-15") "pass-15" else "pass-30",
        )
    }
    var checkoutSheet by remember { mutableStateOf<CheckoutSheetState?>(null) }

    LaunchedEffect(Unit) {
        vm.refreshAccountData()
        vm.refreshFxRates()
    }

    LaunchedEffect(vm.selectedPlanDeepLink) {
        if (vm.selectedPlanDeepLink == "pass-15" || vm.selectedPlanDeepLink == "pass-30") {
            selectedPassId = vm.selectedPlanDeepLink!!
        }
    }

    val planById = remember(ov.plans, c.pass15Quota, c.pass30Quota, c.ultra30Quota, c.pass15CoinCost, c.pass30CoinCost, c.ultra30CoinCost) {
        val defaults = linkedMapOf(
            "pass-30" to PlanInfo("pass-30", "30-day pass", 29.0, 30, c.pass30Quota, c.pass30CoinCost),
            "pass-15" to PlanInfo("pass-15", "15-day pass", 14.99, 15, c.pass15Quota, c.pass15CoinCost),
            "ultra-30" to PlanInfo("ultra-30", "Ultra", 89.0, 30, c.ultra30Quota, c.ultra30CoinCost),
        )
        ov.plans.forEach { p -> defaults[p.id] = p }
        defaults
    }

    val pass30 = planById["pass-30"]!!
    val pass15 = planById["pass-15"]!!
    val ultra30 = planById["ultra-30"]!!
    val is15Day = selectedPassId == "pass-15"
    val activePass = if (is15Day) pass15 else pass30

    val passPrice = CurrencyManager.formatFromMyr(activePass.priceMyr, country.currency, fxRates)
    val ultraPrice = CurrencyManager.formatFromMyr(ultra30.priceMyr, country.currency, fxRates)
    val freePriceRaw = CurrencyManager.formatFromMyr(0.0, country.currency, fxRates).text
    val freePriceText = freePriceRaw.replace(Regex("""([.,]00)(?=\s|$)"""), "")

    val savingsMyr = (pass15.priceMyr * 2.0 - pass30.priceMyr).coerceAtLeast(0.0)
    val savingsFormatted = if (savingsMyr > 0.0) {
        CurrencyManager.formatFromMyr(savingsMyr, country.currency, fxRates).text
    } else ""

    val isMyrCurrency = passPrice.isMyr

    fun startCheckout(plan: PlanInfo) {
        vm.haptic(H.MEDIUM)
        val payLink = ov.paymentLink.ifBlank { c.paymentLink }
        if (!isMyrCurrency) {
            checkoutSheet = CheckoutSheetState(
                planId = plan.id,
                payLink = payLink,
                isMyr = false,
                intent = null,
            )
        } else {
            vm.createSociaBuzzIntent(plan.id) { intent, resolvedPayLink ->
                checkoutSheet = CheckoutSheetState(
                    planId = plan.id,
                    payLink = resolvedPayLink,
                    isMyr = true,
                    intent = intent,
                )
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Expressive Header with Country/Currency Selector
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalIconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                Icon(Sym.ArrowBack, "Back")
            }
            Spacer(Modifier.width(8.dp))
            Text(
                "Plans & Billing",
                style = MaterialTheme.typography.titleMediumEmphasized,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            CountryCurrencyPill(
                country = country,
                onClick = { showCountryPicker = true },
            )
            Spacer(Modifier.width(4.dp))
            FilledTonalIconButton(
                onClick = { vm.haptic(H.LIGHT); vm.refreshAccountData(); vm.refreshFxRates(force = true) },
                shapes = IconButtonDefaults.shapes(),
            ) {
                if (vm.isRefreshingAccount) LoadingIndicator(Modifier.size(20.dp))
                else Icon(Sym.Refresh, "Refresh")
            }
        }

        Column(
            Modifier
                .weight(1f)
                .readableWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Paused checkout message
            if (ov.topupPaused) {
                PausedCheckoutBanner()
            }

            // Expressive Wallet Balance Hero Card
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = cs.primaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .openmiSharedBounds("token_wallet_hero")
                    .reveal(0),
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(40.dp).background(cs.surface.copy(alpha = 0.22f), MaterialShapes.Cookie9Sided.toShape()),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Sym.AccountBalanceWallet, null, tint = cs.onPrimaryContainer, modifier = Modifier.size(22.dp))
                        }
                        Spacer(Modifier.width(10.dp))
                        Text("Available Tokens", style = MaterialTheme.typography.titleMediumEmphasized, color = cs.onPrimaryContainer, modifier = Modifier.weight(1f))
                        Surface(shape = CircleShape, color = cs.surface.copy(alpha = 0.25f)) {
                            Text(
                                c.plan.uppercase(),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = cs.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        RollingNumberText(
                            text = formatTokenBalance(c.totalAvailableUnits),
                            style = MaterialTheme.typography.displayMediumEmphasized,
                            color = cs.onPrimaryContainer,
                        )
                        Text(
                            "${formatExactTokens(c.totalAvailableUnits)} tokens available",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onPrimaryContainer.copy(alpha = 0.8f),
                        )
                    }

                    if (c.passQuotaTotal > 0) {
                        var animReady by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) { animReady = true }
                        val frac by animateFloatAsState(
                            targetValue = if (!animReady) 0f else (c.passQuotaRemaining.toFloat() / c.passQuotaTotal.toFloat()).coerceIn(0f, 1f),
                            animationSpec = MaterialTheme.motionScheme.slowSpatialSpec(),
                            label = "pass_frac",
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    "Active Pass Bundle: ${formatTokenBalance(c.passQuotaRemaining)} / ${formatTokens(c.passQuotaTotal)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onPrimaryContainer.copy(alpha = 0.9f),
                                )
                                (c.ultraUntil ?: c.paidUntil)?.take(10)?.let { exp ->
                                    Text("Exp $exp", style = MaterialTheme.typography.labelSmall, color = cs.onPrimaryContainer.copy(alpha = 0.8f))
                                }
                            }
                            LinearWavyProgressIndicator(
                                progress = { frac },
                                color = cs.onPrimaryContainer,
                                trackColor = cs.onPrimaryContainer.copy(alpha = 0.25f),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    HorizontalDivider(color = cs.onPrimaryContainer.copy(alpha = 0.2f))

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            Text("Free / Non-Expiring Wallet", style = MaterialTheme.typography.labelSmall, color = cs.onPrimaryContainer.copy(alpha = 0.78f))
                            RollingNumberText(formatTokenBalance(c.quotaWallet), style = MaterialTheme.typography.titleMediumEmphasized, color = cs.onPrimaryContainer)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("Reward Coins", style = MaterialTheme.typography.labelSmall, color = cs.onPrimaryContainer.copy(alpha = 0.78f))
                            RollingNumberText("${c.walletCredit} Coins", style = MaterialTheme.typography.titleMediumEmphasized, color = cs.onPrimaryContainer)
                        }
                    }

                    Text(
                        "Expiring pass tokens are always spent first; your 2M free starter & non-expiring wallet tokens are saved for last.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onPrimaryContainer.copy(alpha = 0.85f),
                    )
                }
            }

            // Operator Review / Pending Receipt Banner
            PaymentReviewBanner(requests = ov.requests)

            // 15-day / 30-day Duration Switch with smooth morphing pill
            val tabColorSpec = MaterialTheme.motionScheme.fastEffectsSpec<Color>()
            val tab15Bg by animateColorAsState(if (is15Day) cs.surface else cs.surfaceContainerHigh, tabColorSpec, label = "tab15_bg")
            val tab30Bg by animateColorAsState(if (!is15Day) cs.surface else cs.surfaceContainerHigh, tabColorSpec, label = "tab30_bg")
            val tab15Corner by animateDpAsState(if (is15Day) 14.dp else 10.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "tab15_cr")
            val tab30Corner by animateDpAsState(if (!is15Day) 14.dp else 10.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "tab30_cr")
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.reveal(1)) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.surfaceContainerHigh,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(4.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Surface(
                            onClick = { vm.haptic(H.SELECTION); selectedPassId = "pass-15" },
                            shape = RoundedCornerShape(tab15Corner),
                            color = tab15Bg,
                            border = if (is15Day) BorderStroke(1.dp, cs.outlineVariant) else null,
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                Modifier.padding(vertical = 10.dp, horizontal = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "15-day pass",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (is15Day) FontWeight.Bold else FontWeight.Medium,
                                    ),
                                    color = if (is15Day) cs.onSurface else cs.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }

                        Surface(
                            onClick = { vm.haptic(H.SELECTION); selectedPassId = "pass-30" },
                            shape = RoundedCornerShape(tab30Corner),
                            color = tab30Bg,
                            border = if (!is15Day) BorderStroke(1.dp, cs.outlineVariant) else null,
                            modifier = Modifier.weight(1f),
                        ) {
                            Column(
                                Modifier.padding(vertical = 8.dp, horizontal = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    "30-day Pro",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (!is15Day) FontWeight.Bold else FontWeight.Medium,
                                    ),
                                    color = if (!is15Day) cs.onSurface else cs.onSurfaceVariant,
                                    maxLines = 1,
                                )
                                if (savingsFormatted.isNotBlank()) {
                                    RollingNumberText(
                                        text = "Save $savingsFormatted",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = Safe,
                                    )
                                }
                            }
                        }
                    }
                }
                Text(
                    if (savingsFormatted.isNotBlank()) {
                        "30-day Pro saves $savingsFormatted vs two 15-day passes. No auto-renewal."
                    } else {
                        "One-time payment. No auto-renewal."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            // 1. Free Plan Card with starter tokens
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = cs.surfaceContainer,
                border = BorderStroke(1.dp, cs.outlineVariant),
                modifier = Modifier.fillMaxWidth().reveal(2),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Free Plan", style = MaterialTheme.typography.titleMediumEmphasized)
                            Text(
                                "Free models & BYOK · no card required",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            RollingNumberText(freePriceText, style = MaterialTheme.typography.titleLargeEmphasized)
                            Text("forever", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    PlanFeatureRow("${formatTokens(ov.freeStarterQuota)} starter tokens (no card)")
                    PlanFeatureRow("Free coding models included")
                    PlanFeatureRow("Unlimited BYOK with your own API keys")
                }
            }

            // 2. Pro / Paid Pass Card (Recommended)
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = cs.surfaceContainerHigh,
                border = BorderStroke(2.dp, cs.primary),
                modifier = Modifier.fillMaxWidth().reveal(3),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(42.dp).background(cs.primaryContainer, MaterialShapes.Cookie6Sided.toShape()),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Sym.Bolt, null, tint = cs.onPrimaryContainer)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Pro Pass", style = MaterialTheme.typography.titleMediumEmphasized)
                                Surface(shape = CircleShape, color = cs.primary.copy(alpha = 0.16f)) {
                                    Text(
                                        "RECOMMENDED",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = cs.primary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            Text(
                                "Unlocks all frontier models · ${formatTokens(activePass.bundleUnits)} tokens",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            RollingNumberText(passPrice.text, style = MaterialTheme.typography.titleLargeEmphasized, color = cs.primary)
                            Text("/ ${activePass.days}d", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                        }
                    }

                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    PlanFeatureRow("${formatTokens(activePass.bundleUnits)} tokens (${activePass.days} days, stacks with balance)")
                    PlanFeatureRow("Unlocks Claude, GPT, Gemini Pro & DeepSeek R1")
                    PlanFeatureRow("Works across Android, Windows Desktop & Terminal CLI")

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { startCheckout(activePass) },
                            enabled = !ov.topupPaused,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Sym.Payments, null, Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (ov.topupPaused) "Paused" else "Buy ${activePass.days}d Pass")
                        }

                        if (c.walletCredit >= activePass.coinCost) {
                            FilledTonalButton(
                                onClick = {
                                    vm.haptic(H.MEDIUM)
                                    vm.convertCoinsToPass(activePass.id)
                                },
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text("${activePass.coinCost} Coins")
                            }
                        }
                    }
                }
            }

            // 3. Ultra Plan Card
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = cs.surfaceContainer,
                border = BorderStroke(1.dp, cs.outlineVariant),
                modifier = Modifier.fillMaxWidth().reveal(4),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(42.dp).background(cs.tertiaryContainer, MaterialShapes.Cookie6Sided.toShape()),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Sym.Diamond, null, tint = cs.onTertiaryContainer)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(ultra30.name, style = MaterialTheme.typography.titleMediumEmphasized)
                            Text(
                                "${formatTokens(ultra30.bundleUnits)} tokens · ${ultra30.days} days · priority",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            RollingNumberText(ultraPrice.text, style = MaterialTheme.typography.titleLargeEmphasized, color = cs.tertiary)
                            Text("/ ${ultra30.days}d", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                        }
                    }

                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                    PlanFeatureRow("${formatTokens(ultra30.bundleUnits)} tokens (${ultra30.days}d)")
                    PlanFeatureRow("Priority frontier models · Unlimited turns · One-time, stacks")

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = { startCheckout(ultra30) },
                            enabled = !ov.topupPaused,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Sym.Payments, null, Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (ov.topupPaused) "Paused" else "Buy Ultra")
                        }

                        if (c.walletCredit >= ultra30.coinCost) {
                            FilledTonalButton(
                                onClick = {
                                    vm.haptic(H.MEDIUM)
                                    vm.convertCoinsToPass(ultra30.id)
                                },
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text("${ultra30.coinCost} Coins")
                            }
                        }
                    }
                }
            }

            // "Already paid? Upload receipt" entry point
            Surface(
                onClick = { onOpenReceipt(activePass.id) },
                shape = RoundedCornerShape(20.dp),
                color = cs.secondaryContainer.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, cs.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .openmiSharedBounds("receipt_upload_card")
                    .reveal(5),
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TonalIcon(Sym.Upload, cs.secondary)
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Already paid? Upload receipt",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        )
                        Text(
                            "Paid in local currency or forgot the OM code? Submit proof of payment for review.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Icon(Sym.ChevronRight, null, tint = cs.onSurfaceVariant)
                }
            }

            // Payment History with receipt links & operator notes
            PaymentHistorySection(
                requests = ov.requests,
                country = country,
                fxRates = fxRates,
                onOpenReceiptUrl = onLaunchCustomTab,
            )

            Spacer(Modifier.height(16.dp))
        }
    }

    // Country & Currency Picker Sheet
    if (showCountryPicker) {
        CountryPickerSheet(
            currentCountry = country,
            isManual = vm.isCountryManual(),
            onSelect = { code ->
                vm.setCountryManual(code)
                showCountryPicker = false
            },
            onResetAuto = {
                vm.resetCountryToAuto()
                showCountryPicker = false
            },
            onDismiss = { showCountryPicker = false },
        )
    }

    // SociaBuzz Checkout Sheet (MYR intent code + 3s countdown, or non-MYR manual verification)
    checkoutSheet?.let { sheet ->
        OpenmiSheet(onDismiss = { checkoutSheet = null }) {
            val close = LocalSheetClose.current
            var countdown by remember(sheet.planId, sheet.intent?.code) { mutableIntStateOf(3) }
            LaunchedEffect(sheet.planId, sheet.intent?.code) {
                while (countdown > 0) {
                    delay(1000L)
                    countdown--
                }
            }

            SheetTitle(
                "SociaBuzz Checkout",
                Sym.Payments,
                if (sheet.isMyr) "Auto-credited instantly when MYR payment completes"
                else "Manual verification (${country.currency}) · 10 min to 24 h",
            )
            Spacer(Modifier.height(14.dp))

            if (sheet.isMyr && sheet.intent != null) {
                Text(
                    "Paste your unique payment code below into the SociaBuzz Message box so your MYR purchase activates automatically after payment. If you forget the code or it doesn't activate within a minute, upload your receipt for manual review.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = cs.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            sheet.intent.code.ifBlank { "OM-CODE" },
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                            ),
                            color = cs.onSecondaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalButton(
                            onClick = {
                                vm.haptic(H.SELECTION)
                                clipboard.setText(AnnotatedString(sheet.intent.code))
                                vm.showToast("Copied ${sheet.intent.code}")
                            },
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Icon(Sym.ContentCopy, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy")
                        }
                    }
                }
            } else {
                Text(
                    "Please enter the exact amount in ${country.currency}. Once the transaction is complete, submit your receipt or proof of payment for manual verification. This process typically takes between 10 minutes and 24 hours.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    sheet.intent?.code?.takeIf { it.isNotBlank() }?.let {
                        clipboard.setText(AnnotatedString(it))
                    }
                    vm.awaitingCheckoutReturn = true
                    onLaunchCustomTab(sheet.payLink)
                },
                enabled = countdown <= 0,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().height(50.dp),
            ) {
                Icon(Sym.OpenInNew, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (countdown > 0) "Open SociaBuzz Checkout (${countdown}s)"
                    else "Open SociaBuzz Checkout",
                )
            }
            Spacer(Modifier.height(8.dp))
            CtaButton(
                text = "I've Paid — Refresh Balance",
                icon = Sym.Refresh,
                tonal = true,
                onClick = {
                    vm.refreshAccountData()
                    close()
                },
            )
            Spacer(Modifier.height(6.dp))
            TextButton(
                onClick = {
                    close()
                    onOpenReceipt(sheet.planId)
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Sym.Upload, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Already paid? Upload receipt")
            }
        }
    }
}

@Composable
private fun PlanFeatureRow(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Sym.CheckSmall, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
