package com.example.ui.screens.share

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.share.ShareCategory
import com.example.share.ShareSubScreen
import com.example.share.ShareUiState
import com.example.share.formatTransferSize

@Composable
fun ShareHomeScreen(
    uiState: ShareUiState,
    connectedCount: Int,
    nearbyStatus: String,
    wifiDirectStatus: String,
    isServerRunning: Boolean,
    onNavigate: (ShareSubScreen) -> Unit,
    onOpenShareApps: () -> Unit,
    onCreateGroup: () -> Unit,
    onOpenSettings: () -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Brand Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.share_title),
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "${stringResource(R.string.brand_full_name)} · Offline P2P",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("share_open_settings_btn")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = stringResource(R.string.nav_settings)
                    )
                }
            }
        }

        // Live Device & Offline Network Status Card
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Wifi,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = uiState.deviceName,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val ipText = if (uiState.localIp == "0.0.0.0") {
                            "Connect Wi-Fi or Hotspot for direct IP"
                        } else {
                            "Local IP: ${uiState.localIp} · AES-256 Encrypted"
                        }
                        Text(
                            text = ipText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (isServerRunning || connectedCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xFF16A34A).copy(alpha = 0.2f)
                        ) {
                            Text(
                                text = if (connectedCount > 0) "$connectedCount live" else "Ready",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFF4ADE80),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }

        // Selected files banner (if any)
        if (uiState.selectedFiles.isNotEmpty()) {
            item {
                Surface(
                    onClick = { onNavigate(ShareSubScreen.RADAR) },
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.ArrowUpward,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "${uiState.selectedFiles.size} file(s) ready · ${formatTransferSize(uiState.selectedTotalBytes)}",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "Send now",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // Hero SEND & RECEIVE Large Buttons (Zapya-inspired)
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                HeroShareButton(
                    title = stringResource(R.string.share_send),
                    subtitle = "Videos, Photos, APKs",
                    icon = Icons.Rounded.ArrowUpward,
                    gradientColors = listOf(Color(0xFF0284C7), Color(0xFF2563EB)),
                    onClick = { onNavigate(ShareSubScreen.SEND_PICKER) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("share_btn_send")
                )
                HeroShareButton(
                    title = stringResource(R.string.share_receive),
                    subtitle = "Accept securely",
                    icon = Icons.Rounded.ArrowDownward,
                    gradientColors = listOf(Color(0xFF059669), Color(0xFF0D9488)),
                    onClick = { onNavigate(ShareSubScreen.RECEIVE) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("share_btn_receive")
                )
            }
        }

        // Secondary Action Grid (CREATE GROUP, JOIN GROUP, QR CODE, RADAR, SHARE APPS, PHONE CLONE, HISTORY)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ShareTileButton(
                        title = stringResource(R.string.share_create_group),
                        subtitle = "Host multi-device",
                        icon = Icons.Rounded.Groups,
                        accent = Color(0xFF8B5CF6),
                        onClick = onCreateGroup,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("share_btn_create_group")
                    )
                    ShareTileButton(
                        title = stringResource(R.string.share_join_group),
                        subtitle = "Scan group QR",
                        icon = Icons.Rounded.GroupAdd,
                        accent = Color(0xFFEC4899),
                        onClick = { onNavigate(ShareSubScreen.QR_SCANNER) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("share_btn_join_group")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ShareTileButton(
                        title = stringResource(R.string.share_qr_code),
                        subtitle = "Show or scan QR",
                        icon = Icons.Rounded.QrCode2,
                        accent = Color(0xFFF59E0B),
                        onClick = { onNavigate(ShareSubScreen.QR_GENERATOR) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("share_btn_qr_code")
                    )
                    ShareTileButton(
                        title = stringResource(R.string.share_radar),
                        subtitle = "Scan & shake",
                        icon = Icons.Rounded.Radar,
                        accent = Color(0xFF06B6D4),
                        onClick = { onNavigate(ShareSubScreen.RADAR) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("share_btn_radar")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ShareTileButton(
                        title = stringResource(R.string.share_apps),
                        subtitle = "Installed APKs",
                        icon = Icons.Rounded.Android,
                        accent = Color(0xFF22C55E),
                        onClick = onOpenShareApps,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("share_btn_share_apps")
                    )
                    ShareTileButton(
                        title = stringResource(R.string.share_phone_clone),
                        subtitle = "Migrate media",
                        icon = Icons.Rounded.PhoneAndroid,
                        accent = Color(0xFF3B82F6),
                        onClick = { onNavigate(ShareSubScreen.PHONE_CLONE) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("share_btn_phone_clone")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ShareTileButton(
                        title = stringResource(R.string.share_history),
                        subtitle = "Sent & received",
                        icon = Icons.Rounded.History,
                        accent = Color(0xFF64748B),
                        onClick = { onNavigate(ShareSubScreen.HISTORY) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("share_btn_history")
                    )
                    ShareTileButton(
                        title = "Scan QR Camera",
                        subtitle = "Direct pairing",
                        icon = Icons.Rounded.QrCodeScanner,
                        accent = Color(0xFFF97316),
                        onClick = { onNavigate(ShareSubScreen.QR_SCANNER) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("share_btn_scan_qr")
                    )
                }
            }
        }

        // Cross-platform Card (Android / iPhone / PC)
        item {
            Card(
                onClick = { onNavigate(ShareSubScreen.CROSS_PLATFORM) },
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("share_btn_cross_platform")
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Devices, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Cross-Platform Transfer",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Android · iPhone (Safari) · PC (Browser) over local Wi-Fi",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Security & Engine Status Note
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Offline · Encrypted · Zero Cloud Upload",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "AES-256-GCM chunks · SHA-256 verified · Receiver approval required.\n" +
                                "Nearby: $nearbyStatus · Direct: $wifiDirectStatus",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroShareButton(
    title: String,
    subtitle: String,
    icon: ImageVector,
    gradientColors: List<Color>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(128.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Brush.linearGradient(gradientColors))
            .clickable(onClick = onClick)
            .padding(16.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = title, tint = Color.White, modifier = Modifier.size(26.dp))
            }
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                    color = Color.White
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.85f)
                )
            }
        }
    }
}

@Composable
private fun ShareTileButton(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
        modifier = modifier.height(84.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = title, tint = accent, modifier = Modifier.size(22.dp))
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
