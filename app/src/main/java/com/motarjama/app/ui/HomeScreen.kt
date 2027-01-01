package com.motarjama.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.motarjama.app.service.LiveCaptionService

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    serviceState: LiveCaptionService.ServiceUiState,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    apiKey: String,
    onSaveApiKey: (String) -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onStartClicked: () -> Unit,
    onStopClicked: () -> Unit,
    onClearClicked: () -> Unit,
    onTogglePassThroughClicked: () -> Unit
) {
    var apiKeyDraft by remember(apiKey) { mutableStateOf(apiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var savedBanner by remember { mutableStateOf(false) }

    val hasApiKey = apiKey.isNotBlank()
    val dotColor by animateColorAsState(
        targetValue = when (serviceState.status) {
            LiveCaptionService.Status.ACTIVE -> Color(0xFF22C55E)
            LiveCaptionService.Status.CONNECTING,
            LiveCaptionService.Status.RECONNECTING -> Color(0xFFF59E0B)
            LiveCaptionService.Status.SILENCE_PAUSED -> Color(0xFF64748B)
            LiveCaptionService.Status.ERROR -> Color(0xFFEF4444)
            LiveCaptionService.Status.STOPPED -> Color(0xFF475569)
        },
        label = "statusDot"
    )

    val allReady = hasOverlayPermission && hasNotificationPermission && hasApiKey

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Subtitles,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "مترجمه",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Minimal Status Card (status title + message only)
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Text(
                            text = when (serviceState.status) {
                                LiveCaptionService.Status.ACTIVE -> "الترجمة الفورية نشطة"
                                LiveCaptionService.Status.CONNECTING -> "جاري الاتصال..."
                                LiveCaptionService.Status.RECONNECTING -> "إعادة الاتصال..."
                                LiveCaptionService.Status.SILENCE_PAUSED -> "صمت مؤقت"
                                LiveCaptionService.Status.ERROR -> "تنبيه"
                                LiveCaptionService.Status.STOPPED -> "متوقف"
                            },
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.SemiBold
                            )
                        )
                    }
                    Text(
                        text = serviceState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (serviceState.status == LiveCaptionService.Status.ERROR) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }

            // Primary Start/Stop Action
            Button(
                onClick = {
                    if (serviceState.isRunning) {
                        onStopClicked()
                    } else if (allReady) {
                        onStartClicked()
                    } else if (!hasApiKey) {
                        if (apiKeyDraft.isNotBlank()) {
                            onSaveApiKey(apiKeyDraft)
                            savedBanner = true
                        }
                    } else if (!hasOverlayPermission) {
                        onRequestOverlayPermission()
                    } else {
                        onRequestNotificationPermission()
                    }
                },
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (serviceState.isRunning) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    contentColor = if (serviceState.isRunning) {
                        MaterialTheme.colorScheme.onError
                    } else {
                        MaterialTheme.colorScheme.onPrimary
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
            ) {
                Icon(
                    imageVector = if (serviceState.isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (serviceState.isRunning) {
                        "إيقاف الترجمة العائمة"
                    } else if (allReady) {
                        "بدء الترجمة النصية العائمة"
                    } else {
                        "استكمال المتطلبات للبدء"
                    },
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold
                    )
                )
            }

            // Quick live controls while running
            if (serviceState.isRunning) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = onClearClicked,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("مسح النص")
                    }

                    FilledTonalButton(
                        onClick = onTogglePassThroughClicked,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (serviceState.touchPassThrough) {
                                Icons.Rounded.LockOpen
                            } else {
                                Icons.Rounded.Lock
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (serviceState.touchPassThrough) "فك القفل" else "قفل النافذة"
                        )
                    }
                }
            }

            // Inline Gemini API Key card (single-screen app)
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "مفتاح Gemini API",
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                    OutlinedTextField(
                        value = apiKeyDraft,
                        onValueChange = {
                            apiKeyDraft = it
                            savedBanner = false
                        },
                        singleLine = true,
                        placeholder = { Text("AIza...") },
                        visualTransformation = if (showApiKey) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(
                                    imageVector = if (showApiKey) {
                                        Icons.Rounded.VisibilityOff
                                    } else {
                                        Icons.Rounded.Visibility
                                    },
                                    contentDescription = if (showApiKey) "إخفاء" else "إظهار"
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (savedBanner) "تم حفظ المفتاح محلياً" else "يُحفظ محلياً على الجهاز فقط",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (savedBanner) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Button(
                            onClick = {
                                onSaveApiKey(apiKeyDraft)
                                savedBanner = true
                            },
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text("حفظ")
                        }
                    }
                }
            }

            // Permissions
            RequirementRow(
                icon = Icons.Rounded.Layers,
                title = "إذن الظهور فوق التطبيقات",
                subtitle = if (hasOverlayPermission) "مفعّل" else "مطلوب لعرض سطري الترجمة فوق الفيديو",
                ready = hasOverlayPermission,
                actionLabel = "تفعيل",
                onAction = onRequestOverlayPermission
            )

            RequirementRow(
                icon = Icons.Rounded.Notifications,
                title = "إذن الإشعارات",
                subtitle = if (hasNotificationPermission) "مفعّل" else "مطلوب لإشعار التحكم السريع بالخدمة",
                ready = hasNotificationPermission,
                actionLabel = "تفعيل",
                onAction = onRequestNotificationPermission
            )
        }
    }
}

@Composable
private fun RequirementRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    ready: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (ready) Color(0xFF22C55E) else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (ready) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "جاهز",
                    tint = Color(0xFF22C55E),
                    modifier = Modifier.size(22.dp)
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = Color(0xFFF59E0B),
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .size(18.dp)
                )
                OutlinedButton(
                    onClick = onAction,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}
