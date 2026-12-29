package com.example.ui.screens.lockcenter

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Face
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.security.SecurityPreferences
import com.example.security.VaultImportProgress
import com.example.ui.theme.AzureBlue
import com.example.ui.theme.AzureContainer
import com.example.ui.theme.CyanContainer
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ErrorRed
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.SlateContainerHigh
import com.example.ui.theme.SlateOutline
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun PulsingShieldBadge(
    modifier: Modifier = Modifier,
    size: Dp = 68.dp,
    isProtected: Boolean = true
) {
    val transition = rememberInfiniteTransition(label = "shield_pulse")
    val pulse by transition.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(1700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )
    val accent = if (isProtected) ElectricCyan else AzureBlue
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .scale(pulse)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(accent.copy(alpha = 0.30f), Color.Transparent)
                    )
                )
        )
        Box(
            modifier = Modifier
                .size(size * 0.76f)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(CyanContainer, AzureContainer)
                    )
                )
                .border(1.5.dp, accent.copy(alpha = 0.7f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isProtected) Icons.Rounded.Shield else Icons.Rounded.Lock,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(size * 0.40f)
            )
        }
    }
}

@Composable
fun LockCenterFeatureCard(
    title: String,
    subtitle: String,
    badgeText: String,
    icon: ImageVector,
    accentColor: Color = ElectricCyan,
    badgePositive: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        color = SlateContainer
    ) {
        Row(
            modifier = Modifier
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            accentColor.copy(alpha = 0.12f),
                            SlateContainer,
                            SlateContainer
                        )
                    )
                )
                .border(1.dp, SlateOutline.copy(alpha = 0.7f), RoundedCornerShape(20.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(accentColor.copy(alpha = 0.16f))
                    .border(1.dp, accentColor.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (badgePositive) accentColor.copy(alpha = 0.14f) else SlateContainerHigh
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (badgePositive) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun PremiumPinKeypad(
    pinLength: Int = 4,
    isSetupMode: Boolean,
    showBiometricButton: Boolean = false,
    isFacePreferred: Boolean = false,
    lockoutUntilMs: Long = 0L,
    externalError: String? = null,
    onBiometricClick: () -> Unit = {},
    onVerify: suspend (String) -> Boolean,
    onSetupComplete: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var entered by remember { mutableStateOf("") }
    var firstPin by remember { mutableStateOf<String?>(null) }
    var localError by remember { mutableStateOf<String?>(null) }
    var selectedSetupLength by remember { mutableIntStateOf(pinLength.coerceIn(4, 8)) }
    val targetLength = if (isSetupMode) selectedSetupLength else pinLength.coerceIn(4, 8)
    var remainingLockoutSec by remember(lockoutUntilMs) {
        mutableIntStateOf(SecurityPreferences.remainingLockoutSeconds(lockoutUntilMs))
    }

    LaunchedEffect(lockoutUntilMs) {
        while (true) {
            val rem = SecurityPreferences.remainingLockoutSeconds(lockoutUntilMs)
            remainingLockoutSec = rem
            if (rem <= 0) break
            delay(1000L)
        }
    }

    val isLockedOut = !isSetupMode && remainingLockoutSec > 0
    val displayError = when {
        isLockedOut -> "Too many attempts. Try again in ${remainingLockoutSec}s."
        localError != null -> localError
        else -> externalError
    }

    fun handleDigit(digit: String) {
        if (isLockedOut || entered.length >= targetLength) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        localError = null
        val updated = entered + digit
        entered = updated
        if (updated.length == targetLength) {
            if (isSetupMode) {
                val first = firstPin
                if (first == null) {
                    firstPin = updated
                    entered = ""
                } else if (first == updated) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSetupComplete(updated)
                } else {
                    localError = "PINs did not match. Start again."
                    firstPin = null
                    entered = ""
                }
            } else {
                scope.launch {
                    val ok = onVerify(updated)
                    if (!ok) {
                        localError = "Incorrect PIN. Please try again."
                        entered = ""
                    }
                }
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (isSetupMode && firstPin == null) {
            Text(
                text = "Create a 4–8 digit PIN",
                style = MaterialTheme.typography.labelLarge,
                color = ElectricCyan
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(4, 6).forEach { len ->
                    val active = selectedSetupLength == len
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                selectedSetupLength = len
                                entered = ""
                            },
                        shape = RoundedCornerShape(10.dp),
                        color = if (active) CyanContainer else SlateContainerHigh,
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (active) ElectricCyan else SlateOutline
                        )
                    ) {
                        Text(
                            text = "$len digits",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
        } else if (isSetupMode) {
            Text(
                text = "Confirm your PIN",
                style = MaterialTheme.typography.labelLarge,
                color = ElectricCyan
            )
            Spacer(modifier = Modifier.height(14.dp))
        }

        // PIN Dots
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (targetLength > 6) 10.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            repeat(targetLength) { idx ->
                val filled = idx < entered.length
                Box(
                    modifier = Modifier
                        .size(if (targetLength > 6) 14.dp else 16.dp)
                        .clip(CircleShape)
                        .background(if (filled) ElectricCyan else SlateContainerHigh)
                        .border(
                            width = 1.5.dp,
                            color = if (filled) ElectricCyan else SlateOutline,
                            shape = CircleShape
                        )
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = displayError ?: " ",
            style = MaterialTheme.typography.bodySmall,
            color = ErrorRed,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(10.dp))

        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("BIO", "0", "DEL")
        )
        rows.forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.padding(vertical = 6.dp)
            ) {
                row.forEach { key ->
                    when (key) {
                        "BIO" -> {
                            if (showBiometricButton && !isSetupMode) {
                                Surface(
                                    modifier = Modifier
                                        .size(64.dp)
                                        .clip(CircleShape)
                                        .clickable { onBiometricClick() }
                                        .testTag("pin_biometric_btn"),
                                    shape = CircleShape,
                                    color = CyanContainer
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = if (isFacePreferred) Icons.Rounded.Face else Icons.Rounded.Fingerprint,
                                            contentDescription = "Unlock with biometrics",
                                            tint = ElectricCyan,
                                            modifier = Modifier.size(30.dp)
                                        )
                                    }
                                }
                            } else {
                                Spacer(modifier = Modifier.size(64.dp))
                            }
                        }
                        "DEL" -> {
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .clickable { if (entered.isNotEmpty()) entered = entered.dropLast(1) }
                                    .testTag("pin_backspace"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Backspace,
                                    contentDescription = "Backspace",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        else -> {
                            Surface(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .clickable(enabled = !isLockedOut) { handleDigit(key) }
                                    .testTag("pin_key_$key"),
                                shape = CircleShape,
                                color = SlateContainerHigh.copy(alpha = if (isLockedOut) 0.45f else 0.95f)
                            ) {
                                Box(
                                    modifier = Modifier.border(
                                        1.dp,
                                        SlateOutline.copy(alpha = 0.5f),
                                        CircleShape
                                    ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = key,
                                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RecoveryCodeDisplayDialog(
    recoveryCode: String,
    onDismiss: () -> Unit
) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateContainer,
        icon = { Icon(Icons.Rounded.Key, contentDescription = null, tint = ElectricCyan) },
        title = { Text("Save Your Recovery Code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Store this one-time code safely offline. Only its cryptographic hash is saved on this device, so this is the only time it will be shown.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = ObsidianCanvas,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, ElectricCyan.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                ) {
                    Text(
                        text = recoveryCode,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = ElectricCyan,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 16.dp, horizontal = 12.dp)
                    )
                }
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(recoveryCode))
                        copied = true
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Rounded.CheckCircle else Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (copied) "Copied" else "Copy Code")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = ElectricCyan, contentColor = ObsidianCanvas)
            ) {
                Text("I Saved It")
            }
        }
    )
}

@Composable
fun LockRecoveryDialog(
    onDismiss: () -> Unit,
    onRecover: suspend (code: String, newPin: String) -> Result<String>
) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateContainer,
        title = { Text("Recover Access") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Enter your 12-character recovery code to set a new PIN.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.uppercase(); error = null },
                    label = { Text("Recovery Code") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = newPin,
                    onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) newPin = it; error = null },
                    label = { Text("New PIN (4–8 digits)") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) confirmPin = it; error = null },
                    label = { Text("Confirm New PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (error != null) {
                    Text(error!!, color = ErrorRed, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            Button(
                onClick = {
                    when {
                        newPin.length !in 4..8 -> error = "PIN must be 4 to 8 digits."
                        newPin != confirmPin -> error = "New PINs do not match."
                        else -> scope.launch {
                            onRecover(code, newPin)
                                .onFailure { error = it.message ?: "Recovery failed." }
                        }
                    }
                }
            ) {
                Text("Reset PIN")
            }
        }
    )
}

@Composable
fun ChangePinDialog(
    onDismiss: () -> Unit,
    onChangePin: suspend (oldPin: String, newPin: String) -> Result<Unit>
) {
    val scope = rememberCoroutineScope()
    var oldPin by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SlateContainer,
        title = { Text("Change Security PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = oldPin,
                    onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) oldPin = it; error = null },
                    label = { Text("Current PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = newPin,
                    onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) newPin = it; error = null },
                    label = { Text("New PIN (4–8 digits)") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = { if (it.length <= 8 && it.all(Char::isDigit)) confirmPin = it; error = null },
                    label = { Text("Confirm New PIN") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (error != null) {
                    Text(error!!, color = ErrorRed, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            Button(
                onClick = {
                    when {
                        oldPin.length < 4 -> error = "Enter your current PIN."
                        newPin.length !in 4..8 -> error = "New PIN must be 4 to 8 digits."
                        newPin != confirmPin -> error = "New PINs do not match."
                        else -> scope.launch {
                            onChangePin(oldPin, newPin)
                                .onSuccess { onDismiss() }
                                .onFailure { error = it.message ?: "Unable to change PIN." }
                        }
                    }
                }
            ) {
                Text("Update PIN")
            }
        }
    )
}

@Composable
fun VaultImportProgressDialog(progress: VaultImportProgress) {
    AlertDialog(
        onDismissRequest = {},
        containerColor = SlateContainer,
        title = { Text("Encrypting Private Media") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = progress.statusLabel.ifBlank { "Encrypting with AES-256-GCM…" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LinearProgressIndicator(
                    progress = { progress.fileFraction.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = ElectricCyan,
                    trackColor = SlateContainerHigh
                )
                if (progress.totalCount > 0) {
                    Text(
                        text = "${progress.completedCount} / ${progress.totalCount} completed",
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricCyan
                    )
                }
            }
        },
        confirmButton = {}
    )
}
