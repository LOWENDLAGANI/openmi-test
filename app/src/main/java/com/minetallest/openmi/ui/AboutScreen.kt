package com.minetallest.openmi.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import com.minetallest.openmi.BuildConfig
import com.minetallest.openmi.data.formatTokenBalance
import com.minetallest.openmi.data.formatTokens
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun AboutScreen(
    vm: MainViewModel,
    bottomPadding: Dp,
    onLaunchCustomTab: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val session by vm.session.collectAsState()
    var flipped by remember { mutableStateOf(false) }

    LaunchedEffect(flipped) {
        if (flipped) {
            delay(5000)
            flipped = false
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .readableWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 10.dp, bottom = bottomPadding + 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // 3D Flippable Hero Logo Coin (10 taps triggers hidden admin)
        Column(
            Modifier.fillMaxWidth().reveal(0),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            OpenmiHeroCoin(
                flipped = flipped,
                onTap = {
                    vm.haptic(H.LIGHT)
                    flipped = !flipped
                    vm.onLogoTap()
                },
            )
            Text("Openmi", style = MaterialTheme.typography.displaySmallEmphasized, color = cs.onSurface)
            Text(
                "Making for everyone",
                Modifier.padding(top = 2.dp),
                style = MaterialTheme.typography.titleSmall,
                color = cs.primary,
                textAlign = TextAlign.Center,
            )
            Text(
                "v${BuildConfig.VERSION_NAME} · ${vm.paths.termuxArch}",
                Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }

        // Token & Plan Card
        val c = vm.credits
        val (bg, fg) = tonal(cs.primary)
        var shown by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { shown = true }
        val targetFrac = if (c.passQuotaTotal > 0) {
            (c.passQuotaRemaining.toFloat() / c.passQuotaTotal.toFloat()).coerceIn(0f, 1f)
        } else {
            (c.quotaWallet.toFloat() / c.freeStarterQuota.coerceAtLeast(1L).toFloat()).coerceIn(0.08f, 1f)
        }
        val prog by animateFloatAsState(
            targetValue = if (!shown) 0f else targetFrac,
            animationSpec = MaterialTheme.motionScheme.slowSpatialSpec(),
            label = "quota_prog",
        )
        Column(
            Modifier
                .fillMaxWidth()
                .reveal(1)
                .springClick(RoundedCornerShape(28.dp)) { vm.overlay = OverlayScreen.PLANS }
                .background(bg)
                .padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).background(fg.copy(alpha = 0.14f), MaterialShapes.Cookie9Sided.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Sym.AccountBalanceWallet, null, tint = fg)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(formatTokenBalance(c.totalAvailableUnits) + " tokens", style = MaterialTheme.typography.titleLargeEmphasized, color = fg)
                    Text(c.plan.uppercase(), style = MaterialTheme.typography.labelMedium, color = fg.copy(alpha = 0.85f))
                }
                Icon(Sym.ChevronRight, null, tint = fg)
            }
            LinearWavyProgressIndicator(
                progress = { prog },
                modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                color = fg,
                trackColor = fg.copy(alpha = 0.2f),
            )
        }

        // Open Source Links
        Column(Modifier.fillMaxWidth().reveal(2)) {
            SectionTitle("Links")
            val links = listOf(
                Triple(Sym.BrandGitHub, "GitHub", Color(0xFF6366F1)) to "https://github.com/LOWENDLAGANI/Openmi-Android",
                Triple(Sym.Terminal, "Termux", Safe) to "https://github.com/termux/termux-app",
                Triple(Sym.Public, "Web", Color(0xFF06B6D4)) to "https://www.openmi.space",
            )
            val tileShapes = remember {
                listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Sunny, MaterialShapes.Pentagon)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                links.forEachIndexed { i, (spec, url) ->
                    val (tBg, tFg) = tonal(spec.third)
                    val src = remember { MutableInteractionSource() }
                    val pressed by src.collectIsPressedAsState()
                    val morph = remember(i) { Morph(tileShapes[i], MaterialShapes.Circle) }
                    val p by animateFloatAsState(if (pressed) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "tile_m")
                    Column(
                        Modifier
                            .springClick(RoundedCornerShape(28.dp), src = src) { onLaunchCustomTab(url) }
                            .padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.size(60.dp).clip(MorphShape(morph, p)).background(tBg),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(spec.first, spec.second, Modifier.size(26.dp), tint = tFg)
                        }
                        Text(spec.second, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        // Account
        Column(Modifier.fillMaxWidth().reveal(3)) {
            SectionTitle("Account")
            SettingRow(
                i = 0, n = 3,
                icon = Sym.Settings, iconColor = cs.primary,
                title = "Settings",
                subtitle = "Theme, dock, fonts & Linux",
                onClick = {
                    vm.overlay = OverlayScreen.NONE
                    vm.currentTab = MainTab.SETTINGS
                },
            )
            SettingRow(
                i = 1, n = 3,
                icon = Sym.AccountBalanceWallet, iconColor = Safe,
                title = "Tokens & Plans",
                subtitle = "${formatTokenBalance(vm.credits.totalAvailableUnits)} · ${vm.credits.plan.uppercase()}",
                onClick = { vm.overlay = OverlayScreen.PLANS },
            )
            SettingRow(
                i = 2, n = 3,
                icon = Sym.Person, iconColor = cs.secondary,
                title = session.email.ifBlank { "Account" },
                subtitle = "Tap to sync",
                onClick = { vm.refreshAccountData() },
            )
        }
    }
}

/** 3D flippable Cookie12Sided coin with spinning SoftBurst halo and orbiting badges. */
@Composable
private fun OpenmiHeroCoin(
    flipped: Boolean,
    onTap: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val still = LocalSettings.current.disableAnimations
    val rot by animateFloatAsState(
        targetValue = if (flipped) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.slowSpatialSpec(),
        label = "coin_flip",
    )
    val spin = if (still) {
        0f
    } else {
        rememberInfiniteTransition(label = "coin_halo").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(30_000, easing = LinearEasing)),
            label = "halo_spin",
        ).value
    }
    val burstShape = MaterialShapes.SoftBurst.toShape()
    val coinShape = MaterialShapes.Cookie12Sided.toShape()
    val orbiting = listOf(
        Sym.AutoAwesome to Color(0xFFEC4899),
        Sym.Terminal to Safe,
        Sym.Palette to Color(0xFFA855F7),
    )

    Box(Modifier.size(240.dp, 184.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(164.dp)
                .graphicsLayer { rotationZ = spin }
                .background(cs.primary.copy(alpha = 0.24f), burstShape),
        )
        orbiting.forEachIndexed { i, (ic, accent) ->
            val (bg, fg) = tonal(accent)
            Box(
                Modifier
                    .size(36.dp)
                    .graphicsLayer {
                        val a = Math.toRadians((spin * 2f + i * 120f).toDouble())
                        translationX = (cos(a) * 102.dp.toPx()).toFloat()
                        translationY = (sin(a) * 62.dp.toPx()).toFloat()
                        val z = sin(a).toFloat()
                        scaleX = 0.85f + 0.2f * z
                        scaleY = scaleX
                        alpha = 0.72f + 0.28f * z
                    }
                    .clip(CircleShape)
                    .background(bg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(ic, null, Modifier.size(18.dp), tint = fg)
            }
        }

        Box(
            Modifier
                .size(120.dp)
                .graphicsLayer {
                    rotationY = if (rot > 90f) rot - 180f else rot
                    cameraDistance = 12 * density
                    shadowElevation = 16.dp.toPx() * abs(cos(Math.toRadians(rot.toDouble()))).toFloat()
                    shape = CircleShape
                }
                .springClick(coinShape, onClick = onTap),
            contentAlignment = Alignment.Center,
        ) {
            if (rot <= 90f) {
                Box(Modifier.fillMaxSize().background(cs.primaryContainer), contentAlignment = Alignment.Center) {
                    Icon(OpenmiLogoVector, "Openmi", Modifier.size(54.dp), tint = cs.onPrimaryContainer)
                }
            } else {
                Column(
                    Modifier.fillMaxSize().background(cs.tertiaryContainer),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(OpenmiLogoVector, null, Modifier.size(34.dp), tint = cs.onTertiaryContainer)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "MIT\nv${BuildConfig.VERSION_NAME}",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelMediumEmphasized,
                        color = cs.onTertiaryContainer,
                    )
                }
            }
        }
    }
}
