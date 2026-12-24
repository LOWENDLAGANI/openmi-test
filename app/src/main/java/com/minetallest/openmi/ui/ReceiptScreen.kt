package com.minetallest.openmi.ui

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.minetallest.openmi.data.CountryCurrency
import com.minetallest.openmi.data.CurrencyManager
import com.minetallest.openmi.data.OpenmiNotifications
import com.minetallest.openmi.data.PaymentRequestInfo
import com.minetallest.openmi.data.PlanInfo
import com.minetallest.openmi.data.ReceiptFileDraft
import com.minetallest.openmi.data.formatTokens
import java.util.Locale
import kotlin.math.roundToInt

private const val TURNSTILE_SITE_KEY = "0x4AAAAAAGYHL3ohFluM7wM3"

@Composable
fun ReceiptScreen(
    vm: MainViewModel,
    android: AndroidBridge,
    onBack: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val c = vm.credits
    val ov = vm.paymentsOverview
    val s by vm.settings.collectAsState()
    val country = remember(s.selectedCountryCode) { vm.activeCountry() }
    val fxRates = vm.fxRates

    val plans = ov.plans.ifEmpty {
        listOf(
            PlanInfo("pass-30", "30-day pass", 29.0, 30, c.pass30Quota, c.pass30CoinCost),
            PlanInfo("pass-15", "15-day pass", 14.99, 15, c.pass15Quota, c.pass15CoinCost),
            PlanInfo("ultra-30", "Ultra", 89.0, 30, c.ultra30Quota, c.ultra30CoinCost),
        )
    }

    var showCountryPicker by remember { mutableStateOf(false) }
    var selectedPlanId by rememberSaveable {
        mutableStateOf(
            vm.selectedPlanDeepLink?.takeIf { it in setOf("pass-30", "pass-15", "ultra-30", "wallet-topup") }
                ?: "pass-30",
        )
    }
    var amountText by rememberSaveable { mutableStateOf("") }
    var reference by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var pickedFile by remember { mutableStateOf<ReceiptFileDraft?>(null) }
    var turnstileToken by remember { mutableStateOf("") }
    var turnstileResetKey by remember { mutableIntStateOf(0) }

    val activeCurrency = remember(country.currency, fxRates) {
        CurrencyManager.convertFromMyr(1.0, country.currency, fxRates).currency
    }
    val isZeroDec = remember(activeCurrency) { CurrencyManager.isZeroDecimalCurrency(activeCurrency) }

    LaunchedEffect(Unit) {
        vm.refreshAccountData()
        vm.refreshCaptchaConfig()
        vm.refreshFxRates()
    }

    // Auto-sync amount when plan or currency changes (matching pay.js syncAmountWithPlan)
    LaunchedEffect(selectedPlanId, activeCurrency, fxRates, plans) {
        if (selectedPlanId == "wallet-topup") {
            amountText = ""
        } else {
            val plan = plans.firstOrNull { it.id == selectedPlanId }
            if (plan != null) {
                val conv = CurrencyManager.convertFromMyr(plan.priceMyr, country.currency, fxRates)
                amountText = if (isZeroDec) {
                    conv.amount.roundToInt().toString()
                } else {
                    String.format(Locale.US, "%.2f", conv.amount)
                }
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Header
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalIconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                Icon(Sym.ArrowBack, "Back")
            }
            Spacer(Modifier.width(10.dp))
            Text(
                "Proof of Payment",
                style = MaterialTheme.typography.headlineSmallEmphasized,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            CountryCurrencyPill(
                country = country,
                onClick = { showCountryPicker = true },
            )
            Spacer(Modifier.width(6.dp))
            FilledTonalIconButton(
                onClick = { vm.haptic(H.LIGHT); vm.refreshAccountData() },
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
            // Paused checkout banner
            if (ov.topupPaused) {
                PausedCheckoutBanner()
            }

            // Review status banner (webhook flagged or manual pending)
            PaymentReviewBanner(requests = ov.requests)

            // Upload Proof of Payment Form
            if (!ov.topupPaused) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .openmiSharedBounds("receipt_upload_card")
                        .reveal(0),
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "Upload Proof of Payment",
                            style = MaterialTheme.typography.titleMediumEmphasized,
                        )
                        Text(
                            "Already paid via SociaBuzz? Attach your receipt screenshot or PDF for operator verification (10 min to 24 h).",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )

                        // Plan selector chips
                        Text("Select Plan", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            plans.forEach { p ->
                                val priceStr = CurrencyManager.formatFromMyr(p.priceMyr, country.currency, fxRates).text
                                FilterChip(
                                    selected = selectedPlanId == p.id,
                                    onClick = { selectedPlanId = p.id },
                                    label = { Text("${p.name} ($priceStr)") },
                                )
                            }
                            FilterChip(
                                selected = selectedPlanId == "wallet-topup",
                                onClick = { selectedPlanId = "wallet-topup" },
                                label = { Text("Quota Top-Up (${formatTokens(ov.coinQuotaUnits)}/RM 1)") },
                            )
                        }

                        // Amount Paid in local currency
                        val parsedLocal = amountText.trim().toDoubleOrNull()
                        val myrPreview = if (parsedLocal != null && parsedLocal > 0.0 && activeCurrency != "MYR") {
                            val myr = CurrencyManager.convertToMyr(parsedLocal, activeCurrency, fxRates)
                            "≈ RM ${String.format(Locale.US, "%.2f", myr)}"
                        } else null

                        OutlinedTextField(
                            value = amountText,
                            onValueChange = { raw ->
                                amountText = if (isZeroDec) {
                                    raw.filter { it.isDigit() }
                                } else {
                                    raw.filter { it.isDigit() || it == '.' }
                                }
                            },
                            label = { Text("Amount Paid ($activeCurrency)") },
                            placeholder = { Text(if (isZeroDec) "0" else "0.00") },
                            supportingText = myrPreview?.let { { Text(it) } },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = if (isZeroDec) KeyboardType.Number else KeyboardType.Decimal,
                            ),
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        // SociaBuzz Transaction Reference
                        OutlinedTextField(
                            value = reference,
                            onValueChange = { if (it.length <= 120) reference = it },
                            label = { Text("SociaBuzz Transaction Reference") },
                            placeholder = { Text("e.g. SBZ-123456789") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        // Receipt File Picker (PNG/JPEG/WEBP/PDF, max 5 MB)
                        Text(
                            "Receipt File (PNG, JPEG, WEBP, or PDF · max 5 MB)",
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.onSurfaceVariant,
                        )
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = cs.surfaceContainer,
                            border = BorderStroke(
                                1.dp,
                                if (pickedFile != null) cs.primary.copy(alpha = 0.6f) else cs.outlineVariant,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    if (pickedFile != null) Sym.CheckCircleFilled else Sym.FileUpload,
                                    null,
                                    tint = if (pickedFile != null) Safe else cs.primary,
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        pickedFile?.displayName ?: "No file selected",
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val sizeLabel = pickedFile?.let {
                                        val kb = (it.sizeBytes / 1024.0)
                                        if (kb >= 1024.0) String.format(Locale.US, "%.2f MB · %s", kb / 1024.0, it.mimeType)
                                        else String.format(Locale.US, "%.0f KB · %s", kb, it.mimeType)
                                    } ?: "Tap Choose to pick an image or PDF"
                                    Text(sizeLabel, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                                }
                                FilledTonalButton(
                                    onClick = {
                                        android.pickReceiptFile { draft ->
                                            if (draft != null) pickedFile = draft
                                        }
                                    },
                                    shapes = ButtonDefaults.shapes(),
                                ) {
                                    Text(if (pickedFile != null) "Change" else "Choose")
                                }
                            }
                        }

                        // Optional Note
                        OutlinedTextField(
                            value = note,
                            onValueChange = { if (it.length <= 500) note = it },
                            label = { Text("Note (optional)") },
                            placeholder = { Text("SociaBuzz supporter name or extra details") },
                            minLines = 2,
                            maxLines = 4,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        // Cloudflare Turnstile Bot Check (when enabled remotely)
                        if (vm.receiptCaptchaEnabled) {
                            TurnstileBotCheck(
                                resetKey = turnstileResetKey,
                                token = turnstileToken,
                                onToken = { turnstileToken = it },
                            )
                        }

                        // Submit CTA
                        val canSubmit = !vm.receiptUploadBusy &&
                            pickedFile != null &&
                            reference.isNotBlank() &&
                            (amountText.toDoubleOrNull() ?: 0.0) > 0.0 &&
                            (!vm.receiptCaptchaEnabled || turnstileToken.isNotBlank())

                        Button(
                            onClick = {
                                val file = pickedFile ?: return@Button
                                val localAmt = amountText.trim().toDoubleOrNull() ?: return@Button
                                vm.haptic(H.MEDIUM)
                                vm.uploadReceipt(
                                    planId = selectedPlanId,
                                    localAmount = localAmt,
                                    reference = reference,
                                    rawNote = note,
                                    file = file,
                                    turnstileToken = turnstileToken,
                                ) {
                                    reference = ""
                                    note = ""
                                    pickedFile = null
                                    turnstileToken = ""
                                    turnstileResetKey++
                                }
                            },
                            enabled = canSubmit,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                        ) {
                            if (vm.receiptUploadBusy) {
                                LoadingIndicator(Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Uploading…")
                            } else {
                                Icon(Sym.Upload, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Submit Receipt for Approval")
                            }
                        }
                    }
                }
            }

            // Payment History with receipt link & operator notes
            PaymentHistorySection(
                requests = ov.requests,
                country = country,
                fxRates = fxRates,
                onOpenReceiptUrl = android.openUrl,
            )

            Spacer(Modifier.height(20.dp))
        }
    }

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
}

@Composable
fun PausedCheckoutBanner() {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = cs.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Sym.ErrorOutline, null, tint = cs.onErrorContainer)
            Text(
                "Checkout and receipt uploads are temporarily paused.",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = cs.onErrorContainer,
            )
        }
    }
}

@Composable
fun PaymentReviewBanner(requests: List<PaymentRequestInfo>) {
    val flagged = requests.firstOrNull { it.status == "pending" && it.source == "sociabuzz_webhook" }
    val manualPending = requests.firstOrNull { it.status == "pending" && it.source != "sociabuzz_webhook" }
    if (flagged == null && manualPending == null) return

    val cs = MaterialTheme.colorScheme
    val (bg, fg) = tonal(Caution)
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = bg,
        border = BorderStroke(1.dp, Caution.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (flagged != null) {
                val cleanReason = flagged.note
                    .ifBlank { "Requires manual verification by an operator." }
                    .replace(Regex("""\s*—\s*approve as pass-15 or reject\.?""", RegexOption.IGNORE_CASE), "")
                Text(
                    "SociaBuzz payment received — operator review required",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = fg,
                )
                Text(
                    "We received your payment (ref ${flagged.reference}), but it could not be auto-activated yet.\nReason: $cleanReason",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurface,
                )
                Text(
                    "An operator will review and activate or adjust your pass shortly — no need to re-upload a receipt.",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            } else if (manualPending != null) {
                Text(
                    "Payment receipt pending operator review",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = fg,
                )
                Text(
                    "Your manual receipt for ${manualPending.planId} (ref ${manualPending.reference}) is in the review queue. Activation typically takes 10 minutes to 24 hours.",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurface,
                )
            }
        }
    }
}

@Composable
fun PaymentHistorySection(
    requests: List<PaymentRequestInfo>,
    country: CountryCurrency,
    fxRates: Map<String, Double>,
    onOpenReceiptUrl: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    SectionTitle("Recent Payments", subtitle = if (requests.isEmpty()) "No receipt submissions yet." else "${requests.size} submission(s)")
    if (requests.isEmpty()) return

    Column {
        requests.forEachIndexed { idx, req ->
            GroupItem(idx, requests.size) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            val amountLabel = CurrencyManager.formatFromMyr(req.amountMyr, country.currency, fxRates).text
                            Text(
                                "${req.planId} · $amountLabel",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                            val coinsSuffix = if (req.creditGranted > 0) " · +${req.creditGranted} Coins" else ""
                            Text(
                                "${req.intentCode?.takeIf { it.isNotBlank() } ?: req.reference} · ${req.createdAt.take(10)}$coinsSuffix",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        val badgeColor = when (req.status) {
                            "approved", "converted" -> Safe
                            "rejected" -> cs.error
                            else -> Caution
                        }
                        val statusLabel = if (req.status == "converted") "CONVERTED" else req.status.uppercase()
                        Surface(shape = CircleShape, color = badgeColor.copy(alpha = 0.16f)) {
                            Text(
                                statusLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = badgeColor,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }

                    if (req.decisionNote.isNotBlank()) {
                        Text(
                            "Operator note: ${req.decisionNote}",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    } else if (req.status == "pending" && req.source == "sociabuzz_webhook" && req.note.isNotBlank()) {
                        val cleaned = req.note.replace(Regex("""\s*—\s*approve as pass-15 or reject\.?""", RegexOption.IGNORE_CASE), "")
                        Text(
                            "Review reason: $cleaned",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }

                    val safeReceiptUrl = req.receiptUrl?.trim()?.takeIf { OpenmiNotifications.isSafeActionUrl(it) }
                    if (safeReceiptUrl != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(
                                onClick = { onOpenReceiptUrl(safeReceiptUrl) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Icon(Sym.OpenInNew, null, Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("View receipt")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CountryCurrencyPill(
    country: CountryCurrency,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = cs.surfaceContainerHigh,
        border = BorderStroke(1.dp, cs.outlineVariant),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(country.flag, style = MaterialTheme.typography.labelLarge)
            Text(
                "${country.code} · ${country.currency}",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            )
            Icon(Sym.ArrowDropDown, "Select country", Modifier.size(16.dp))
        }
    }
}

@Composable
fun CountryPickerSheet(
    currentCountry: CountryCurrency,
    isManual: Boolean,
    onSelect: (String) -> Unit,
    onResetAuto: () -> Unit,
    onDismiss: () -> Unit,
) = OpenmiSheet(onDismiss) {
    val cs = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }

    SheetTitle(
        title = "Country & Currency",
        icon = Sym.Public,
        subtitle = if (isManual) "Manual selection (${currentCountry.name})" else "Auto-detected (${currentCountry.name})",
    )
    Spacer(Modifier.height(10.dp))

    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search country or currency…") },
            leadingIcon = { Icon(Sym.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) { Icon(Sym.Close, "Clear") }
                }
            },
            singleLine = true,
            shape = Pill,
            modifier = Modifier.weight(1f),
        )
        if (isManual) {
            TextButton(onClick = onResetAuto) { Text("Auto") }
        }
    }

    Spacer(Modifier.height(10.dp))

    val filtered = remember(query) {
        val q = query.trim().lowercase()
        if (q.isBlank()) CurrencyManager.COUNTRIES
        else CurrencyManager.COUNTRIES.filter { c ->
            c.name.lowercase().contains(q) ||
                c.code.lowercase().contains(q) ||
                c.currency.lowercase().contains(q)
        }
    }

    Column(
        Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (filtered.isEmpty()) {
            Text(
                "No countries match \"$query\"",
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            filtered.forEach { item ->
                val selected = item.code == currentCountry.code
                Surface(
                    onClick = { onSelect(item.code) },
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) cs.secondaryContainer else cs.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(item.flag, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            item.name,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            item.currency,
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                            color = if (selected) cs.onSecondaryContainer else cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun TurnstileBotCheck(
    resetKey: Int,
    token: String,
    onToken: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, if (token.isNotBlank()) Safe.copy(alpha = 0.6f) else cs.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    if (token.isNotBlank()) Sym.CheckCircleFilled else Sym.Public,
                    null,
                    tint = if (token.isNotBlank()) Safe else cs.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    if (token.isNotBlank()) "Verification check complete" else "Security verification required",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (token.isNotBlank()) Safe else cs.onSurfaceVariant,
                )
            }
            key(resetKey) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            @Suppress("DEPRECATION")
                            settings.allowFileAccessFromFileURLs = false
                            @Suppress("DEPRECATION")
                            settings.allowUniversalAccessFromFileURLs = false
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            addJavascriptInterface(
                                object {
                                    @JavascriptInterface
                                    fun onSolved(t: String) {
                                        post { onToken(t) }
                                    }

                                    @JavascriptInterface
                                    fun onExpired() {
                                        post { onToken("") }
                                    }
                                },
                                "OpenmiTurnstile",
                            )
                            val html = """
                                <!doctype html>
                                <html>
                                <head>
                                  <meta name="viewport" content="width=device-width,initial-scale=1" />
                                  <script src="https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit" async defer></script>
                                  <style>body{margin:0;padding:4px 0;background:transparent;display:flex;justify-content:center;}</style>
                                </head>
                                <body>
                                  <div id="ts"></div>
                                  <script>
                                    function mount() {
                                      if (!window.turnstile) { setTimeout(mount, 250); return; }
                                      window.turnstile.render('#ts', {
                                        sitekey: '$TURNSTILE_SITE_KEY',
                                        callback: function(tok) { OpenmiTurnstile.onSolved(tok); },
                                        'expired-callback': function() { OpenmiTurnstile.onExpired(); },
                                        'error-callback': function() { OpenmiTurnstile.onExpired(); }
                                      });
                                    }
                                    mount();
                                  </script>
                                </body>
                                </html>
                            """.trimIndent()
                            loadDataWithBaseURL("https://www.openmi.space/receipt", html, "text/html", "UTF-8", null)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(78.dp),
                )
            }
        }
    }
}
