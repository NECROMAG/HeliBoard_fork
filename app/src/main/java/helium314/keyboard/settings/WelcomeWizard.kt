// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import helium314.keyboard.addons.OverlayPermissionHelper
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.latin.utils.UncachedInputMethodManagerUtils
import helium314.keyboard.latin.utils.previewDark
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun WelcomeWizard(
    close: () -> Unit,
    finish: () -> Unit
) {
    val ctx = LocalContext.current
    val imm = remember { ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager }
    val scope = rememberCoroutineScope()

    val mediaPermission = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    fun checkMediaGranted(): Boolean =
        ContextCompat.checkSelfPermission(ctx, mediaPermission) == PackageManager.PERMISSION_GRANTED

    var isEnabled by remember { mutableStateOf(UncachedInputMethodManagerUtils.isThisImeEnabled(ctx, imm)) }
    var isCurrent by remember { mutableStateOf(UncachedInputMethodManagerUtils.isThisImeCurrent(ctx, imm)) }
    var hasMediaPerm by remember { mutableStateOf(checkMediaGranted()) }
    var mediaHandled by rememberSaveable { mutableStateOf(checkMediaGranted()) }
    var hasOverlayPerm by remember { mutableStateOf(OverlayPermissionHelper.canDrawOverlays(ctx)) }
    var overlayHandled by rememberSaveable { mutableStateOf(OverlayPermissionHelper.canDrawOverlays(ctx)) }
    var testText by rememberSaveable { mutableStateOf("") }

    var pendingAutoPerm by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMediaPerm = granted || checkMediaGranted()
        mediaHandled = true
    }

    val openPicker = {
        pendingAutoPerm = true
        imm.showInputMethodPicker()
    }

    val settingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val enabledNow = UncachedInputMethodManagerUtils.isThisImeEnabled(ctx, imm)
        val currentNow = UncachedInputMethodManagerUtils.isThisImeCurrent(ctx, imm)
        isEnabled = enabledNow
        isCurrent = currentNow
        if (enabledNow && !currentNow) {
            scope.launch {
                delay(250L)
                openPicker()
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            isEnabled = UncachedInputMethodManagerUtils.isThisImeEnabled(ctx, imm)
            isCurrent = UncachedInputMethodManagerUtils.isThisImeCurrent(ctx, imm)
            val granted = checkMediaGranted()
            hasMediaPerm = granted
            if (granted) mediaHandled = true
            val overlay = OverlayPermissionHelper.canDrawOverlays(ctx)
            hasOverlayPerm = overlay
            if (overlay) overlayHandled = true
            delay(250L)
        }
    }

    LaunchedEffect(isCurrent) {
        if (isCurrent && pendingAutoPerm) {
            pendingAutoPerm = false
            if (!hasMediaPerm && !mediaHandled) {
                delay(300L)
                permissionLauncher.launch(mediaPermission)
            }
        }
    }

    val appName = if (ctx.applicationInfo.labelRes != 0) {
        stringResource(ctx.applicationInfo.labelRes)
    } else {
        "HeliBoard"
    }

    val activeStep = when {
        !isEnabled -> 1
        !isCurrent -> 2
        !hasMediaPerm && !mediaHandled -> 3
        !hasOverlayPerm && !overlayHandled -> 4
        else -> 5
    }

    val openEnableSettings = {
        val intent = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        settingsLauncher.launch(intent)
    }

    val openOverlaySettings = {
        overlayHandled = true
        OverlayPermissionHelper.requestOverlayPermission(ctx, showToast = false)
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding(),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 460.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = appName,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "Быстрая настройка — раскладка и конфиг уже применены.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(4.dp))

                SetupStepCard(
                    number = "1",
                    title = "Включить клавиатуру",
                    subtitle = if (isEnabled) "Готово" else "Включи «$appName» в списке и нажми «Назад»",
                    done = isEnabled,
                    active = activeStep == 1,
                    enabled = true,
                    onClick = openEnableSettings
                )

                SetupStepCard(
                    number = "2",
                    title = "Сделать основной",
                    subtitle = when {
                        isCurrent -> "Готово"
                        isEnabled -> "Выбери «$appName» в системном окне"
                        else -> "Откроется автоматически после шага 1"
                    },
                    done = isCurrent,
                    active = activeStep == 2,
                    enabled = isEnabled,
                    onClick = openPicker
                )

                SetupStepCard(
                    number = "3",
                    title = "Скриншоты в буфер",
                    subtitle = when {
                        hasMediaPerm -> "Разрешено"
                        mediaHandled -> "Пропущено (нажми, чтобы разрешить)"
                        else -> "Доступ к фото для авто-добавления скриншотов"
                    },
                    done = hasMediaPerm,
                    active = activeStep == 3,
                    enabled = isEnabled,
                    onClick = { permissionLauncher.launch(mediaPermission) }
                )

                SetupStepCard(
                    number = "4",
                    title = "Плавающие панели",
                    subtitle = when {
                        hasOverlayPerm -> "Разрешено"
                        overlayHandled -> "Пропущено (нажми, чтобы разрешить)"
                        else -> "«Поверх других окон» для панелей списков и навигации"
                    },
                    done = hasOverlayPerm,
                    active = activeStep == 4,
                    enabled = isEnabled,
                    onClick = openOverlaySettings
                )

                if (isEnabled && isCurrent) {
                    Spacer(Modifier.height(2.dp))
                    OutlinedTextField(
                        value = testText,
                        onValueChange = { testText = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        placeholder = { Text("Попробуй что-нибудь написать…") }
                    )
                }

                Spacer(Modifier.height(6.dp))

                val primaryLabel = when (activeStep) {
                    1 -> "1. Включить клавиатуру"
                    2 -> "2. Выбрать клавиатуру"
                    3 -> "3. Разрешить доступ к скриншотам"
                    4 -> "4. Разрешить плавающие панели"
                    else -> "Готово"
                }

                Button(
                    onClick = {
                        when (activeStep) {
                            1 -> openEnableSettings()
                            2 -> openPicker()
                            3 -> permissionLauncher.launch(mediaPermission)
                            4 -> openOverlaySettings()
                            else -> finish()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = primaryLabel,
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    if (activeStep == 3 || activeStep == 4) {
                        TextButton(onClick = {
                            if (activeStep == 3) mediaHandled = true
                            else overlayHandled = true
                        }) {
                            Text("Пропустить")
                        }
                        Spacer(Modifier.width(8.dp))
                    }
                    TextButton(onClick = close) {
                        Text("Открыть настройки")
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupStepCard(
    number: String,
    title: String,
    subtitle: String,
    done: Boolean,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    val containerColor = when {
        done -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        active -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    }
    val borderColor = when {
        active -> MaterialTheme.colorScheme.primary
        done -> Color(0xFF2E7D32).copy(alpha = 0.45f)
        else -> Color.Transparent
    }
    val badgeColor = when {
        done -> Color(0xFF2E7D32)
        active -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
    }
    val badgeTextColor = when {
        done -> Color.White
        active -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurface
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(containerColor)
            .border(
                width = if (active || done) 1.5.dp else 0.dp,
                color = borderColor,
                shape = shape
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(badgeColor),
            contentAlignment = Alignment.Center
        ) {
            if (done) {
                Icon(
                    painter = painterResource(R.drawable.ic_setup_check),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            } else {
                Text(
                    text = number,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = badgeTextColor
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled || done) 1f else 0.55f)
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled || done) 1f else 0.6f)
            )
        }
    }
}

@Preview
@Composable
private fun Preview() {
    Theme(previewDark) {
        Surface {
            WelcomeWizard({}, {})
        }
    }
}
