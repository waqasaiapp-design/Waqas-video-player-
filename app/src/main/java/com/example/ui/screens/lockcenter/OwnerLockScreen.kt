package com.example.ui.screens.lockcenter

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.example.R
import com.example.security.BiometricAuthHelper
import com.example.security.BiometricCapabilityStatus
import com.example.security.OwnerAuthManager
import com.example.security.OwnerAuthState
import com.example.security.OwnerVerifyResult
import com.example.ui.theme.AzureBlue
import com.example.ui.theme.CinemaAmber
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.SlateOutline
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Premium Permanent Owner Lock Screen for WAQAS VIDEO PLAYER.
 *
 * - Blocks all app content, deep links, shortcuts, and notification entry points until unlocked.
 * - Never displays the owner password and intentionally provides no change/remove/disable/reset controls.
 * - Offers real Android BiometricPrompt (Fingerprint and eligible Face Unlock) strictly as an
 *   optional convenience when hardware is enrolled and enabled.
 */
@Composable
fun OwnerLockScreen(
    activity: FragmentActivity?,
    ownerState: OwnerAuthState,
    biometricCaps: BiometricCapabilityStatus,
    fingerprintPrefEnabled: Boolean,
    facePrefEnabled: Boolean,
    isVerifying: Boolean,
    title: String = "Camera & Video Recording",
    subtitle: String = "WAQAS POS SOFTWARE · Recording Access Protected",
    onVerifyPassword: suspend (String) -> OwnerVerifyResult,
    onBiometricAuthenticated: suspend (isFace: Boolean) -> Boolean,
    onBackPressed: () -> Unit = { activity?.moveTaskToBack(true) }
) {
    val scope = rememberCoroutineScope()
    var password by rememberSaveable { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var remainingLockoutSec by remember {
        mutableIntStateOf(OwnerAuthManager.remainingLockoutSeconds(ownerState.lockoutUntilEpochMs))
    }
    var autoPromptedBio by remember { mutableStateOf(false) }

    val shakeOffset = remember { Animatable(0f) }

    val canFingerprint = OwnerAuthManager.canUseFingerprintUnlock(biometricCaps, fingerprintPrefEnabled)
    val canFace = OwnerAuthManager.canUseFaceUnlock(biometricCaps, facePrefEnabled)
    val anyBioReady = canFingerprint || canFace

    LaunchedEffect(ownerState.lockoutUntilEpochMs) {
        while (true) {
            val left = OwnerAuthManager.remainingLockoutSeconds(ownerState.lockoutUntilEpochMs)
            remainingLockoutSec = left
            if (left <= 0) break
            delay(500L)
        }
    }

    suspend fun triggerShake() {
        val offsets = listOf(-18f, 18f, -12f, 12f, -6f, 6f, 0f)
        for (target in offsets) {
            shakeOffset.animateTo(target, animationSpec = tween(42))
        }
    }

    fun submitPassword() {
        if (isVerifying) return
        if (remainingLockoutSec > 0) {
            errorMessage = "Too many failed attempts. Try again in ${remainingLockoutSec}s."
            return
        }
        val candidate = password
        if (candidate.isEmpty()) {
            errorMessage = "Enter the owner password to unlock."
            scope.launch { triggerShake() }
            return
        }
        errorMessage = null
        scope.launch {
            when (val res = onVerifyPassword(candidate)) {
                OwnerVerifyResult.Success -> {
                    password = ""
                    showPassword = false
                    errorMessage = null
                }
                is OwnerVerifyResult.LockedOut -> {
                    remainingLockoutSec = res.remainingSeconds
                    errorMessage = "Too many failed attempts. Try again in ${res.remainingSeconds}s."
                    triggerShake()
                }
                is OwnerVerifyResult.InvalidPassword -> {
                    password = ""
                    remainingLockoutSec = res.lockoutSeconds
                    errorMessage = if (res.lockoutSeconds > 0) {
                        "Incorrect owner password (${res.failedAttempts} failed attempts). Locked for ${res.lockoutSeconds}s."
                    } else {
                        "Incorrect owner password. Access denied."
                    }
                    triggerShake()
                }
            }
        }
    }

    fun launchBiometric(mode: BiometricAuthHelper.PromptMode, isFace: Boolean) {
        val host = activity ?: return
        if (remainingLockoutSec > 0) {
            errorMessage = "Biometric unlock paused during cooldown (${remainingLockoutSec}s)."
            return
        }
        errorMessage = null
        BiometricAuthHelper.authenticate(
            activity = host,
            title = "Unlock WAQAS VIDEO PLAYER",
            subtitle = if (isFace) {
                "Verify face to open app"
            } else {
                "Verify fingerprint to open app"
            },
            mode = mode
        ) { outcome ->
            when (outcome) {
                BiometricAuthHelper.AuthOutcome.Success -> {
                    scope.launch {
                        val ok = onBiometricAuthenticated(isFace)
                        if (!ok) {
                            errorMessage = "Please enter the owner password to unlock."
                        }
                    }
                }
                is BiometricAuthHelper.AuthOutcome.FailedAttempt -> {
                    errorMessage = outcome.message
                }
                is BiometricAuthHelper.AuthOutcome.Error -> {
                    errorMessage = outcome.message
                }
                else -> Unit
            }
        }
    }

    LaunchedEffect(anyBioReady, remainingLockoutSec) {
        if (anyBioReady && remainingLockoutSec == 0 && !autoPromptedBio) {
            autoPromptedBio = true
            val mode = when {
                canFace && !canFingerprint -> BiometricAuthHelper.PromptMode.FACE_PREFERRED
                canFingerprint && !canFace -> BiometricAuthHelper.PromptMode.FINGERPRINT_ONLY
                else -> BiometricAuthHelper.PromptMode.ANY_ENABLED
            }
            launchBiometric(mode, isFace = canFace && !canFingerprint)
        }
    }

    BackHandler(enabled = true) {
        onBackPressed()
    }

    val pulseTransition = rememberInfiniteTransition(label = "owner_lock_glow")
    val glowAlpha by pulseTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.65f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glow_alpha"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        ObsidianCanvas,
                        Color(0xFF0A1424),
                        SlateContainer.copy(alpha = 0.92f),
                        ObsidianCanvas
                    )
                )
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding()
            .testTag("owner_lock_screen"),
        contentAlignment = Alignment.Center
    ) {
        // Subtle radial cyan ambient glow behind emblem
        Box(
            modifier = Modifier
                .size(260.dp)
                .align(Alignment.TopCenter)
                .offset(y = 52.dp)
                .alpha(glowAlpha)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            ElectricCyan.copy(alpha = 0.22f),
                            AzureBlue.copy(alpha = 0.08f),
                            Color.Transparent
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // App Logo + Shield Badge
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(98.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(92.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(ElectricCyan.copy(alpha = 0.28f), AzureBlue.copy(alpha = 0.16f))
                            )
                        )
                        .border(1.5.dp, ElectricCyan.copy(alpha = 0.72f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_launcher_foreground),
                        contentDescription = "WAQAS VIDEO PLAYER logo",
                        modifier = Modifier.size(74.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .align(Alignment.BottomEnd)
                        .clip(CircleShape)
                        .background(ObsidianCanvas)
                        .border(1.5.dp, ElectricCyan, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = "Locked",
                        tint = ElectricCyan,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.8.sp
                ),
                color = Color.White,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium.copy(
                    letterSpacing = 0.5.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = ElectricCyan.copy(alpha = 0.9f),
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(22.dp))

            // Anti-tamper banner if state file integrity verification ever failed
            AnimatedVisibility(visible = ownerState.tamperDetected, enter = fadeIn(), exit = fadeOut()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CinemaAmber.copy(alpha = 0.14f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .border(1.dp, CinemaAmber.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = CinemaAmber,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Security check detected modified lock data. The app stayed locked safely.",
                            style = MaterialTheme.typography.bodySmall,
                            color = CinemaAmber
                        )
                    }
                }
            }

            // Glassmorphic Authentication Card
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = SlateContainer.copy(alpha = 0.88f),
                tonalElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(shakeOffset.value.roundToInt(), 0) }
                    .border(
                        width = 1.dp,
                        color = if (errorMessage != null) {
                            Color(0xFFFF5A5F).copy(alpha = 0.7f)
                        } else {
                            ElectricCyan.copy(alpha = 0.35f)
                        },
                        shape = RoundedCornerShape(24.dp)
                    )
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = null,
                            tint = ElectricCyan,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Recording Password Required",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Enter the fixed owner password to open Camera preview, recording controls, settings, and saved recordings. All other app features remain open without this password.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            if (errorMessage != null && remainingLockoutSec == 0) {
                                errorMessage = null
                            }
                        },
                        label = { Text("Owner Password") },
                        singleLine = true,
                        enabled = !isVerifying && remainingLockoutSec == 0,
                        visualTransformation = if (showPassword) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                            autoCorrectEnabled = false
                        ),
                        keyboardActions = KeyboardActions(onDone = { submitPassword() }),
                        trailingIcon = {
                            IconButton(
                                onClick = { showPassword = !showPassword },
                                modifier = Modifier.testTag("owner_password_toggle")
                            ) {
                                Icon(
                                    imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = if (showPassword) "Hide password" else "Show password",
                                    tint = ElectricCyan
                                )
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ElectricCyan,
                            unfocusedBorderColor = SlateOutline,
                            focusedLabelColor = ElectricCyan,
                            cursorColor = ElectricCyan
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("owner_password_input")
                    )

                    // Error / Lockout countdown message
                    AnimatedVisibility(
                        visible = errorMessage != null || remainingLockoutSec > 0,
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        val displayMsg = if (remainingLockoutSec > 0) {
                            "Too many incorrect attempts. Try again in ${remainingLockoutSec}s."
                        } else {
                            errorMessage.orEmpty()
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFFFF5A5F).copy(alpha = 0.14f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp)
                                .border(
                                    1.dp,
                                    Color(0xFFFF5A5F).copy(alpha = 0.45f),
                                    RoundedCornerShape(10.dp)
                                )
                        ) {
                            Text(
                                text = displayMsg,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = Color(0xFFFF8A8E),
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .padding(horizontal = 12.dp, vertical = 8.dp)
                                    .testTag("owner_lock_error")
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Button(
                        onClick = { submitPassword() },
                        enabled = !isVerifying && remainingLockoutSec == 0,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricCyan,
                            contentColor = ObsidianCanvas,
                            disabledContainerColor = SlateOutline,
                            disabledContentColor = Color.White.copy(alpha = 0.55f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("owner_unlock_button")
                    ) {
                        if (isVerifying) {
                            CircularProgressIndicator(
                                strokeWidth = 2.5.dp,
                                color = ObsidianCanvas,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Verifying…",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (remainingLockoutSec > 0) "Locked (${remainingLockoutSec}s)" else "Unlock",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                    }

                    // Optional real Android biometric buttons (only enabled when hardware is enrolled)
                    if (canFingerprint || canFace) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (canFingerprint) {
                                OutlinedButton(
                                    onClick = {
                                        launchBiometric(
                                            mode = BiometricAuthHelper.PromptMode.FINGERPRINT_ONLY,
                                            isFace = false
                                        )
                                    },
                                    enabled = remainingLockoutSec == 0 && !isVerifying,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("owner_fingerprint_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Fingerprint,
                                        contentDescription = "Unlock with Fingerprint",
                                        tint = ElectricCyan,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Fingerprint", color = Color.White, maxLines = 1)
                                }
                            }
                            if (canFace) {
                                OutlinedButton(
                                    onClick = {
                                        launchBiometric(
                                            mode = BiometricAuthHelper.PromptMode.FACE_PREFERRED,
                                            isFace = true
                                        )
                                    },
                                    enabled = remainingLockoutSec == 0 && !isVerifying,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("owner_face_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Face,
                                        contentDescription = "Unlock with Face",
                                        tint = ElectricCyan,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Face Unlock", color = Color.White, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            OutlinedButton(
                onClick = onBackPressed,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("owner_lock_back_button")
            ) {
                Text("Back to App", color = ElectricCyan, fontWeight = FontWeight.SemiBold)
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "Only the Camera & Video Recording System is locked with this fixed owner password. Active background recordings continue uninterrupted. There is no option to change, remove, disable, or reset this password.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
        }
    }
}
