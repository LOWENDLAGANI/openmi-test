package com.minetallest.openmi.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
fun AuthScreen(
    vm: MainViewModel,
    onLaunchCustomTab: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var isSignUp by rememberSaveable { mutableStateOf(false) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .readableWidth()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 24.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        AiOrb(size = 96.dp, fast = vm.authBusy, icon = OpenmiLogoVector, modifier = Modifier.reveal(0))

        Spacer(Modifier.height(18.dp))
        Text(
            "Openmi",
            style = MaterialTheme.typography.displaySmallEmphasized,
            color = cs.onSurface,
            modifier = Modifier.reveal(1),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Fast native AI coding assistant with an on-device Termux Linux shell",
            style = MaterialTheme.typography.bodyLarge,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.reveal(1),
        )

        Spacer(Modifier.height(18.dp))
        // One-time 2M free starter tokens highlight pill
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = cs.tertiaryContainer,
            modifier = Modifier.fillMaxWidth().reveal(2),
        ) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MorphBlob(
                    shapes = listOf(MaterialShapes.Cookie6Sided, MaterialShapes.Sunny),
                    index = 0,
                    size = 38.dp,
                    color = cs.onTertiaryContainer.copy(alpha = 0.14f),
                ) {
                    Icon(Sym.CardGiftcard, null, tint = cs.onTertiaryContainer, modifier = Modifier.size(20.dp))
                }
                Text(
                    "New accounts include 2,000,000 free starter tokens — never expires.",
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.onTertiaryContainer,
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        // Expressive M3E ToggleButton Sign In / Create Account switcher
        Row(
            Modifier.fillMaxWidth().reveal(3),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                false to (Sym.Login to "Sign In"),
                true to (Sym.RocketLaunch to "Create Account"),
            ).forEach { (signupMode, look) ->
                val active = isSignUp == signupMode
                ToggleButton(
                    checked = active,
                    onCheckedChange = {
                        vm.haptic(H.SELECTION)
                        isSignUp = signupMode
                        vm.authError = null
                        vm.authNotice = null
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                    shapes = ToggleButtonDefaults.shapesFor(50.dp),
                ) {
                    Icon(look.first, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(look.second, style = MaterialTheme.typography.titleSmall)
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("Email") },
            leadingIcon = { Icon(Sym.Mail, null) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().reveal(4),
        )

        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Password") },
            leadingIcon = { Icon(Sym.Lock, null) },
            trailingIcon = {
                IconButton(onClick = { vm.haptic(H.SELECTION); showPassword = !showPassword }) {
                    Icon(if (showPassword) Sym.VisibilityOff else Sym.Visibility, "Toggle password")
                }
            },
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                if (isSignUp) vm.signUp(email, password) else vm.signIn(email, password)
            }),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().reveal(4),
        )

        AnimatedVisibility(vm.authError != null) {
            vm.authError?.let { err ->
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = cs.errorContainer,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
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
                        ErrorReportAction(err, "authentication")
                    }
                }
            }
        }
        AnimatedVisibility(vm.authNotice != null) {
            vm.authNotice?.let { note ->
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = cs.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                ) {
                    Text(note, color = cs.onSecondaryContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        CtaButton(
            text = if (isSignUp) "Create Account & Claim 2M Tokens" else "Sign In",
            icon = if (isSignUp) Sym.RocketLaunch else Sym.Login,
            loading = vm.authBusy,
            modifier = Modifier.reveal(5),
            onClick = {
                if (isSignUp) vm.signUp(email, password) else vm.signIn(email, password)
            },
        )

        Spacer(Modifier.height(18.dp))

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().reveal(6)) {
            HorizontalDivider(Modifier.weight(1f), color = cs.outlineVariant)
            Text("  or continue with  ", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
            HorizontalDivider(Modifier.weight(1f), color = cs.outlineVariant)
        }

        Spacer(Modifier.height(14.dp))

        Row(Modifier.fillMaxWidth().reveal(6), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(
                onClick = { vm.haptic(H.LIGHT); onLaunchCustomTab(vm.oauthUrl("google")) },
                enabled = !vm.authBusy,
                shapes = ButtonDefaults.shapesFor(52.dp),
                modifier = Modifier.weight(1f).height(52.dp),
            ) {
                Icon(Sym.Public, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Google")
            }
            FilledTonalButton(
                onClick = { vm.haptic(H.LIGHT); onLaunchCustomTab(vm.oauthUrl("github")) },
                enabled = !vm.authBusy,
                shapes = ButtonDefaults.shapesFor(52.dp),
                modifier = Modifier.weight(1f).height(52.dp),
            ) {
                Icon(Sym.BrandGitHub, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("GitHub")
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            "Connected to Openmi Cloud (one account across Android, Desktop, CLI & Web)",
            style = MaterialTheme.typography.labelSmall,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
