package com.example.ui.screens.lockcenter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.security.AppLockManager
import com.example.security.InstalledAppInfo
import com.example.security.SecuritySettingsState
import com.example.security.UsageAccessDiagnostic
import com.example.ui.theme.AzureBlue
import com.example.ui.theme.CinemaAmber
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ErrorRed
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SlateContainer
import com.example.ui.theme.SlateOutline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AppLockScreen(
    settings: SecuritySettingsState,
    installedApps: List<InstalledAppInfo>,
    isLoading: Boolean,
    hasUsageAccess: Boolean,
    hasOverlayPermission: Boolean,
    usageDiagnostic: UsageAccessDiagnostic,
    isServiceRunning: Boolean,
    onToggleServiceEnabled: (Boolean) -> Unit,
    onToggleAppLocked: (String, Boolean) -> Unit,
    onRefreshPermissions: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var searchQuery by remember { mutableStateOf("") }
    var filterMode by remember { mutableStateOf("ALL") } // ALL, LOCKED, POPULAR
    var isIgnoringBatteryOpt by remember {
        mutableStateOf(AppLockManager.isIgnoringBatteryOptimizations(context))
    }
    val enforcementActive = AppLockManager.isEnforcementActive(
        settings = settings,
        hasUsageAccess = hasUsageAccess,
        hasOverlayPermission = hasOverlayPermission,
        serviceRunning = isServiceRunning
    )

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isIgnoringBatteryOpt = AppLockManager.isIgnoringBatteryOptimizations(context)
                onRefreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val filteredApps = remember(installedApps, searchQuery, filterMode) {
        val q = searchQuery.trim().lowercase()
        installedApps.filter { app ->
            val matchesFilter = when (filterMode) {
                "LOCKED" -> app.isLocked
                "POPULAR" -> app.isPopularCategory
                else -> true
            }
            val matchesQuery = q.isEmpty() ||
                app.appName.lowercase().contains(q) ||
                app.packageName.lowercase().contains(q)
            matchesFilter && matchesQuery
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianCanvas)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("applock_back_btn")) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "App Lock",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = "${settings.lockedAppPackages.size} locked app${if (settings.lockedAppPackages.size == 1) "" else "s"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan
                )
            }
            Switch(
                checked = settings.appLockServiceEnabled,
                onCheckedChange = onToggleServiceEnabled,
                modifier = Modifier.testTag("applock_master_switch")
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Honest live enforcement banner
            item {
                val bannerColor = if (enforcementActive) ElectricCyan else CinemaAmber
                val statusTitle = if (enforcementActive) {
                    "App Lock Protection Active"
                } else {
                    "App Lock Not Yet Enforcing"
                }
                val missingReason = when {
                    enforcementActive -> "Actively protecting ${settings.lockedAppPackages.size} selected app(s) with PIN/biometrics."
                    !settings.hasPin -> "Create a Lock Center PIN first."
                    !settings.appLockServiceEnabled -> "Turn ON the App Lock switch in the top-right corner."
                    settings.lockedAppPackages.isEmpty() -> "Select at least one app below to lock."
                    !hasUsageAccess -> "Usage Access permission is not granted yet."
                    !hasOverlayPermission -> "Grant Display Over Other Apps so Android 10–16 allows the lock screen to open."
                    !isServiceRunning -> "Protection service is starting — tap Refresh Status to verify."
                    else -> "Setup incomplete."
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = SlateContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, bannerColor.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                        .testTag("applock_enforcement_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (enforcementActive) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = bannerColor,
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = statusTitle,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = bannerColor
                            )
                            Text(
                                text = missingReason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Permission cards
            item {
                PermissionStatusCard(
                    title = "Usage Access Permission",
                    subtitle = if (hasUsageAccess) {
                        "Granted — App Lock can detect when selected apps open."
                    } else {
                        "Required so WAQAS can detect when locked apps are launched."
                    },
                    granted = hasUsageAccess,
                    actionLabel = "Grant Access",
                    onAction = { AppLockManager.openUsageAccessSettings(context) }
                )
            }

            // Android 13–16 Restricted Settings ("App was denied access") official manual guide
            if (!hasUsageAccess && usageDiagnostic.requiresRestrictedSettingsGuide) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = SlateContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, ErrorRed.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                            .testTag("applock_restricted_settings_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Rounded.Info,
                                    contentDescription = null,
                                    tint = CinemaAmber,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Fix \"App was denied access\" (Android 13–16)",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = CinemaAmber
                                )
                            }
                            Text(
                                text = "Android restricts Usage Access for apps installed outside Google Play (Enhanced Confirmation Mode / Restricted Settings). Unlock it manually using Android's official App Info screen:",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "1. Tap \"Grant Access\" above once (even if blocked).\n" +
                                    "2. Tap \"Open App Info\" below.\n" +
                                    "3. Tap the ⋮ menu (top-right) → \"Allow restricted settings\".\n" +
                                    "4. Return here, tap \"Grant Access\", and turn ON Usage Access.\n" +
                                    "5. Enable \"Display Over Other Apps\" below.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = { AppLockManager.openAppInfoSettings(context) },
                                    modifier = Modifier.weight(1f).testTag("applock_open_app_info_btn")
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Open App Info", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = { AppLockManager.openUsageAccessSettings(context) },
                                    modifier = Modifier.weight(1f).testTag("applock_open_usage_btn")
                                ) {
                                    Text("Usage Access", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            item {
                PermissionStatusCard(
                    title = "Display Over Other Apps",
                    subtitle = if (hasOverlayPermission) {
                        "Granted — Lock screen overlay can launch reliably."
                    } else {
                        "Required on Android 10–16 so WAQAS can show the lock screen over protected apps."
                    },
                    granted = hasOverlayPermission,
                    actionLabel = "Enable Overlay",
                    onAction = { AppLockManager.openOverlaySettings(context) }
                )
            }
            item {
                PermissionStatusCard(
                    title = "Keep App Lock Active (Battery)",
                    subtitle = if (isIgnoringBatteryOpt) {
                        "Unrestricted — App Lock stays protected in background and after screen off."
                    } else {
                        "Set Battery to Unrestricted so your phone does not turn off App Lock after idle time."
                    },
                    granted = isIgnoringBatteryOpt,
                    actionLabel = "Unrestricted",
                    onAction = { AppLockManager.openBatteryOptimizationSettings(context) }
                )
            }
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = SlateContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, SlateOutline.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = AzureBlue,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Note: Android restricts locking core system screens (System UI, Lock Screen, Permission Dialogs) to prevent lock-screen loops. Settings has a grace period after tapping Grant Access or Open App Info. WAQAS does not use Accessibility Service workarounds because Android also restricts them and Google Play reserves Accessibility for disability tools.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Search box & filters
            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    placeholder = { Text("Search WhatsApp, Facebook, Gallery…") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("applock_search_input")
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("ALL" to "All Apps", "POPULAR" to "Popular", "LOCKED" to "Locked (${settings.lockedAppPackages.size})").forEach { (id, label) ->
                        FilterChip(
                            selected = filterMode == id,
                            onClick = { filterMode = id },
                            label = { Text(label) }
                        )
                    }
                    OutlinedButton(onClick = onRefreshPermissions) {
                        Text("Refresh Status", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            if (isLoading) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = ElectricCyan)
                    }
                }
            } else if (filteredApps.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No matching installed apps found.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(filteredApps, key = { it.packageName }) { app ->
                    InstalledAppRow(
                        app = app,
                        onToggle = { locked -> onToggleAppLocked(app.packageName, locked) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionStatusCard(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SlateContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (granted) ElectricCyan.copy(alpha = 0.5f) else CinemaAmber.copy(alpha = 0.6f),
                RoundedCornerShape(16.dp)
            )
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = if (granted) ElectricCyan else CinemaAmber,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!granted) {
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(onClick = onAction) {
                    Text(actionLabel, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun InstalledAppRow(
    app: InstalledAppInfo,
    onToggle: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val iconBitmap by produceState<ImageBitmap?>(initialValue = null, app.packageName) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val drawable = context.packageManager.getApplicationIcon(app.packageName)
                drawableToBitmap(drawable).asImageBitmap()
            }.getOrNull()
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SlateContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                1.dp,
                if (app.isLocked) ElectricCyan.copy(alpha = 0.5f) else SlateOutline.copy(alpha = 0.5f),
                RoundedCornerShape(16.dp)
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (iconBitmap != null) {
                Image(
                    bitmap = iconBitmap!!,
                    contentDescription = app.appName,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(ObsidianCanvas),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Apps, contentDescription = null, tint = AzureBlue)
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.appName,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (app.isLocked) {
                        Icon(
                            Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = ElectricCyan,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                    Text(
                        text = if (app.isLocked) "Locked" else "Unlocked",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (app.isLocked) ElectricCyan else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Switch(
                checked = app.isLocked,
                onCheckedChange = onToggle
            )
        }
    }
}

private fun drawableToBitmap(drawable: Drawable): Bitmap {
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
        return drawable.bitmap
    }
    val w = drawable.intrinsicWidth.coerceAtLeast(1).coerceAtMost(144)
    val h = drawable.intrinsicHeight.coerceAtLeast(1).coerceAtMost(144)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bmp
}
