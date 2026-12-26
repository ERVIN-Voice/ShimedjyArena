package com.gcs.shimeji.handmouse

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {

    private lateinit var prefs: HandMousePreferences
    private var settings by mutableStateOf(HandMouseSettings())
    private var cameraGranted by mutableStateOf(false)
    private var overlayGranted by mutableStateOf(false)
    private var accessibilityGranted by mutableStateOf(false)
    private var showHandPreview by mutableStateOf(false)
    private var resumeTrackingAfterPreview by mutableStateOf(false)

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            cameraGranted = granted
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = HandMousePreferences(this)
        settings = prefs.load()
        refreshPermissions()

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF66FCF1),
                    background = Color(0xFF0B1220),
                    surface = Color(0xFF161D2E),
                    onPrimary = Color(0xFF07131A),
                ),
            ) {
                val running by HandMouseRuntimeState.isRunning.collectAsState()
                val cameraStatus by HandMouseRuntimeState.cameraStatus.collectAsState()
                val cursorLabel by HandMouseRuntimeState.cursorLabel.collectAsState()
                val actions by HandMouseRuntimeState.actionsCount.collectAsState()
                val handsDetected by HandMouseRuntimeState.handsDetected.collectAsState()
                val leftHand by HandMouseRuntimeState.leftHand.collectAsState()
                val rightHand by HandMouseRuntimeState.rightHand.collectAsState()

                if (showHandPreview) {
                    HandPreviewScreen(
                        frontCamera = settings.useFrontCamera,
                        onClose = {
                            showHandPreview = false
                            if (resumeTrackingAfterPreview) {
                                resumeTrackingAfterPreview = false
                                HandMouseOverlayService.start(this@MainActivity)
                            }
                        },
                    )
                } else {
                    MainScreen(
                        settings = settings,
                        running = running,
                        cameraStatus = cameraStatus,
                        cursorLabel = cursorLabel,
                        actionsCount = actions,
                        handsDetected = handsDetected,
                        leftHand = leftHand,
                        rightHand = rightHand,
                        cameraGranted = cameraGranted,
                        overlayGranted = overlayGranted,
                        accessibilityGranted = accessibilityGranted,
                        onSettingsChange = { updated ->
                            settings = updated
                            prefs.save(updated)
                            if (running) HandMouseOverlayService.reloadSettings(this@MainActivity)
                        },
                        onRequestCamera = {
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        },
                        onOpenOverlaySettings = {
                            startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:$packageName"),
                                ),
                            )
                        },
                        onOpenAccessibilitySettings = {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onToggleService = {
                            refreshPermissions()
                            if (running) {
                                HandMouseOverlayService.stop(this@MainActivity)
                            } else {
                                HandMouseRuntimeState.resetActions()
                                HandMouseOverlayService.start(this@MainActivity)
                            }
                        },
                        onOpenPreview = {
                            if (!cameraGranted) {
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            } else {
                                val wasRunning = running
                                resumeTrackingAfterPreview = wasRunning
                                if (wasRunning) HandMouseOverlayService.stop(this@MainActivity)
                                window.decorView.postDelayed(
                                    { showHandPreview = true },
                                    if (wasRunning) 900L else 0L,
                                )
                            }
                        },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    private fun refreshPermissions() {
        cameraGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        overlayGranted = Settings.canDrawOverlays(this)
        accessibilityGranted = HandMouseAccessibilityService.isEnabled(this)
    }
}

@Composable
private fun MainScreen(
    settings: HandMouseSettings,
    running: Boolean,
    cameraStatus: String,
    cursorLabel: String,
    actionsCount: Int,
    handsDetected: Int,
    leftHand: String,
    rightHand: String,
    cameraGranted: Boolean,
    overlayGranted: Boolean,
    accessibilityGranted: Boolean,
    onSettingsChange: (HandMouseSettings) -> Unit,
    onRequestCamera: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onToggleService: () -> Unit,
    onOpenPreview: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B1220))
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "HandMouse Phone",
            color = Color(0xFF66FCF1),
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(
            "Управление самим телефоном жестами двух рук перед камерой: курсор, тапы, перетаскивание, прокрутка и системная навигация. Всё офлайн, через встроенный MediaPipe (21 точка, num_hands = 2).",
            color = Color(0xFF93A7C8),
            fontSize = 13.sp,
        )

        StatusCard(
            running = running,
            cameraStatus = cameraStatus,
            cursorLabel = cursorLabel,
            actionsCount = actionsCount,
        )

        PalmsCard(
            handsDetected = handsDetected,
            leftHand = leftHand,
            rightHand = rightHand,
            showSkeleton = settings.showSkeleton,
        )

        CameraPreviewCard(
            cameraGranted = cameraGranted,
            running = running,
            onOpenPreview = onOpenPreview,
        )

        PermissionsCard(
            cameraGranted = cameraGranted,
            overlayGranted = overlayGranted,
            accessibilityGranted = accessibilityGranted,
            onRequestCamera = onRequestCamera,
            onOpenOverlaySettings = onOpenOverlaySettings,
            onOpenAccessibilitySettings = onOpenAccessibilitySettings,
        )

        Button(
            onClick = onToggleService,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (running) Color(0xFFB3202A) else Color(0xFF1F9E6E),
                contentColor = Color.White,
            ),
        ) {
            Text(if (running) "⏹ Остановить управление" else "▶ Запустить управление камерой")
        }

        SectionCard(title = "Точность и защита от мискликов") {
            LabeledSlider(
                label = "Скорость курсора (чувствительность)",
                value = settings.sensitivity,
                range = 1.0f..2.0f,
                display = { "%.2f×".format(it) },
                onChange = { onSettingsChange(settings.copy(sensitivity = it)) },
            )
            LabeledSlider(
                label = "Подтверждение тапа",
                value = settings.tapConfirmSec,
                range = 0.02f..0.30f,
                display = { "${(it * 1000).toInt()} мс" },
                onChange = { onSettingsChange(settings.copy(tapConfirmSec = it)) },
            )
            LabeledSlider(
                label = "Удержание до перетаскивания",
                value = settings.dragHoldSec,
                range = 0.15f..0.80f,
                display = { "%.2f с".format(it) },
                onChange = { onSettingsChange(settings.copy(dragHoldSec = it)) },
            )
            LabeledSlider(
                label = "Скорость прокрутки",
                value = settings.scrollSensitivity,
                range = 6f..50f,
                display = { "%.0f".format(it) },
                onChange = { onSettingsChange(settings.copy(scrollSensitivity = it)) },
            )
            SwitchRow(
                label = "Заморозка курсора перед щипком (анти-мисклик)",
                checked = settings.freezeOnPrePinch,
                onChange = { onSettingsChange(settings.copy(freezeOnPrePinch = it)) },
            )
            SwitchRow(
                label = "Зеркалить камеру (селфи-режим)",
                checked = settings.mirrorX,
                onChange = { onSettingsChange(settings.copy(mirrorX = it)) },
            )
            SwitchRow(
                label = "Фронтальная камера",
                checked = settings.useFrontCamera,
                onChange = { onSettingsChange(settings.copy(useFrontCamera = it)) },
            )
            SwitchRow(
                label = "Показывать HUD с текущим жестом",
                checked = settings.showHud,
                onChange = { onSettingsChange(settings.copy(showHud = it)) },
            )
            SwitchRow(
                label = "🖐 Показывать скелеты ладоней (21 точка) поверх экрана",
                checked = settings.showSkeleton,
                onChange = { onSettingsChange(settings.copy(showSkeleton = it)) },
            )
            Text("Скорость отклика", color = Color(0xFFCBD7EE), fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = settings.speedProfile == SpeedProfile.SMOOTH,
                    onClick = { onSettingsChange(settings.copy(speedProfile = SpeedProfile.SMOOTH)) },
                    label = { Text("Плавно") },
                )
                FilterChip(
                    selected = settings.speedProfile == SpeedProfile.FAST,
                    onClick = { onSettingsChange(settings.copy(speedProfile = SpeedProfile.FAST)) },
                    label = { Text("Быстро") },
                )
                FilterChip(
                    selected = settings.speedProfile == SpeedProfile.TURBO,
                    onClick = { onSettingsChange(settings.copy(speedProfile = SpeedProfile.TURBO)) },
                    label = { Text("Турбо ⚡") },
                )
                FilterChip(
                    selected = settings.speedProfile == SpeedProfile.MAXIMUM,
                    onClick = { onSettingsChange(settings.copy(speedProfile = SpeedProfile.MAXIMUM)) },
                    label = { Text("Максимум 🚀") },
                )
            }
            Text(
                "${SpeedProfile.label(settings.speedProfile)}: ${settings.targetFps.toInt()} FPS, кадр " +
                    "${settings.captureWidth}×${settings.captureHeight}, предсказание " +
                    "${(SpeedProfile.lookAheadSec(settings.speedProfile) * 1000).toInt()} мс, клик ~" +
                    "${"%.2f".format(settings.toConfig(1000f, 2000f).tapConfirmSec)} с. " +
                    "Курсор интерполируется на частоте экрана между кадрами камеры.",
                color = Color(0xFF93A7C8),
                fontSize = 11.sp,
            )
        }

        SectionCard(title = "Две руки — схема управления") {
            GuideLine("🖐 Правая рука (ведущая)", "двигает курсор: указательный палец, ладонь или любой открытый жест", true)
            GuideLine("✊ Кулак ведущей руки", "сцепление: курсор замирает, можно переставить руку")
            GuideLine("🤏 Щипок ведущей руки", "клик (0.12 с подтверждение), удержание → перетаскивание")
            GuideLine("🤏 Щипок второй руки", "«второй палец»: тап точно в замороженной точке без дрожания")
            GuideLine("✌️ Мир второй руки", "Назад (Back)")
            GuideLine("✊ Кулак второй руки", "Домой (Home)")
            GuideLine("✋ Ладонь второй руки", "прокрутка вверх / вниз движением ладони")
            GuideLine("✌️✌️ Обе руки «мир»", "Обзор приложений (Recents)")
            GuideLine("✋✋ Обе ладони", "Шторка уведомлений")
            GuideLine("✊✊ Оба кулака", "стоп-кран: полная пауза, пока жесты не сменились")
        }

        SectionCard(title = "Как включить") {
            GuideLine("1", "Разрешите камеру и «Поверх других приложений».")
            GuideLine("2", "Откройте «Служба доступности» и включите HandMouse Phone — без неё нельзя нажимать в других приложениях.")
            GuideLine(
                "⚠ Если «Настройки с ограниченным доступом»",
                "Приложение → ⋮ (три точки справа сверху) → «Разрешить ограниченные настройки» → вернитесь и включите службу. Это защита Android для APK не из Play Store.",
            )
            GuideLine("3", "Нажмите «Запустить управление камерой» и поставьте телефон перед собой (лучше на подставке).")
            GuideLine("4", "Сверните приложение: курсор остаётся поверх любых окон, остановить можно из шторки уведомлений.")
        }

        Text(
            "Приватность: кадры обрабатываются только на устройстве, ничего не отправляется в интернет.",
            color = Color(0xFF6D7E9C),
            fontSize = 11.sp,
        )
    }
}

@Composable
private fun CameraPreviewCard(
    cameraGranted: Boolean,
    running: Boolean,
    onOpenPreview: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF12213A)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("📷 Камера: как регистрируются руки", color = Color(0xFF66FCF1), fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(
                "Раздел с живым предпросмотром камеры: видно каждый кадр, 21 точку и кости каждой ладони, " +
                    "распознанную позу и pinch — прямо в приложении, без наложения на другие окна.",
                color = Color(0xFF93A7C8),
                fontSize = 12.sp,
            )
            Button(
                onClick = onOpenPreview,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF66FCF1),
                    contentColor = Color(0xFF07131A),
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (cameraGranted) "Открыть камеру" else "Разрешить камеру и открыть")
            }
            if (running) {
                Text(
                    "Управление будет приостановлено, чтобы камера была свободна, и включится снова после возврата.",
                    color = Color(0xFFFFC46B),
                    fontSize = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun HandPreviewScreen(
    frontCamera: Boolean,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var stats by remember { mutableStateOf(HandPreviewStats()) }
    val controller = remember {
        HandPreviewController(
            context = context,
            lifecycleOwner = lifecycleOwner,
            frontCamera = frontCamera,
        ).also { created -> created.onStats = { snapshot -> stats = snapshot } }
    }
    DisposableEffect(controller) {
        controller.start()
        onDispose { controller.stop() }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { controller.rootView },
            modifier = Modifier.fillMaxSize(),
        )

        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .systemBarsPadding()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Button(
                onClick = onClose,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xCC0B1220),
                    contentColor = Color(0xFF66FCF1),
                ),
            ) {
                Text("← Назад")
            }
            Text(
                "${stats.fps} FPS · ${stats.handCount} рук(и)",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
            )
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xD90B1220)),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .systemBarsPadding()
                .padding(12.dp)
                .fillMaxWidth(),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Регистрация ладоней", color = Color(0xFF66FCF1), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    when (stats.handCount) {
                        0 -> "👐 Руки не в кадре — покажите обе ладони камере на расстоянии 40–70 см"
                        1 -> "🖐 В кадре 1 рука — для второй ладони сдвиньте руки в стороны"
                        else -> "🙌 В кадре 2 руки — полная схема жестов доступна"
                    },
                    color = if (stats.handCount >= 2) Color(0xFF4DE09D) else Color(0xFFFFC46B),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text("Ведущая (правая): ${stats.rightLabel}", color = Color(0xFFCBD7EE), fontSize = 12.sp)
                Text("Вторая (левая): ${stats.leftLabel}", color = Color(0xFFCBD7EE), fontSize = 12.sp)
                Text(
                    "🟢 зелёный скелет — ведущая рука · 🟡 жёлтый — вторая · кадр ${stats.resolution}",
                    color = Color(0xFF93A7C8),
                    fontSize = 11.sp,
                )
                Text(stats.status, color = Color(0xFF6B7C99), fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun PalmsCard(
    handsDetected: Int,
    leftHand: String,
    rightHand: String,
    showSkeleton: Boolean,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF161D2E)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Как регистрируются ладони", color = Color(0xFF66FCF1), fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(
                when (handsDetected) {
                    0 -> "👐 Руки не в кадре — покажите ладони камере"
                    1 -> "🖐 В кадре 1 рука — вторая нужна для второго «пальца» и навигации"
                    else -> "🙌 В кадре 2 руки — полная схема доступна"
                },
                color = if (handsDetected >= 2) Color(0xFF4DE09D) else Color(0xFFFFC46B),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
            Text("Ведущая (правая): $rightHand", color = Color(0xFFCBD7EE), fontSize = 12.sp)
            Text("Вторая (левая): $leftHand", color = Color(0xFFCBD7EE), fontSize = 12.sp)
            Text(
                if (showSkeleton) {
                    "На экране поверх всех окон: зелёный скелет = ведущая рука, жёлтый = вторая, точки = 21 landmark MediaPipe."
                } else {
                    "Включите «Показывать скелеты ладоней», чтобы видеть 21 точку и кости рук прямо поверх всех приложений."
                },
                color = Color(0xFF93A7C8),
                fontSize = 11.sp,
            )
        }
    }
}

@Composable
private fun StatusCard(
    running: Boolean,
    cameraStatus: String,
    cursorLabel: String,
    actionsCount: Int,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF161D2E)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                if (running) "● Активно" else "○ Остановлено",
                color = if (running) Color(0xFF4DE09D) else Color(0xFF93A7C8),
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
            )
            Text("Камера: $cameraStatus", color = Color(0xFFCBD7EE), fontSize = 12.sp)
            Text("Жест: $cursorLabel", color = Color(0xFFCBD7EE), fontSize = 12.sp)
            Text("Действий выполнено: $actionsCount", color = Color(0xFF93A7C8), fontSize = 12.sp)
        }
    }
}

@Composable
private fun PermissionsCard(
    cameraGranted: Boolean,
    overlayGranted: Boolean,
    accessibilityGranted: Boolean,
    onRequestCamera: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF161D2E)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Разрешения", color = Color(0xFF66FCF1), fontWeight = FontWeight.Bold, fontSize = 15.sp)
            PermissionRow("Камера", cameraGranted, "Разрешить", onRequestCamera)
            PermissionRow("Поверх других приложений", overlayGranted, "Открыть", onOpenOverlaySettings)
            PermissionRow("Служба доступности", accessibilityGranted, "Открыть", onOpenAccessibilitySettings)
        }
    }
}

@Composable
private fun PermissionRow(label: String, granted: Boolean, actionLabel: String, onAction: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${if (granted) "✅" else "⚠️"} $label",
            color = if (granted) Color(0xFFCBD7EE) else Color(0xFFFFC46B),
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
        if (!granted) {
            Button(
                onClick = onAction,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2A3A55), contentColor = Color.White),
            ) {
                Text(actionLabel, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF161D2E)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, color = Color(0xFF66FCF1), fontWeight = FontWeight.Bold, fontSize = 15.sp)
            content()
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: (Float) -> String,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, color = Color(0xFFCBD7EE), fontSize = 12.sp)
            Text(display(value), color = Color(0xFF93A7C8), fontSize = 12.sp)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Color(0xFFCBD7EE), fontSize = 12.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun GuideLine(gesture: String, action: String, highlighted: Boolean = false) {
    Column {
        Text(
            gesture,
            color = if (highlighted) Color(0xFF66FCF1) else Color(0xFFCBD7EE),
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(action, color = Color(0xFF93A7C8), fontSize = 12.sp)
    }
}
