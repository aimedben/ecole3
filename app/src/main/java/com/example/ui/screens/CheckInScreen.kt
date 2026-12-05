package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.HourglassBottom
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SupportAgent
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.camera.BiometricCameraController
import com.example.camera.BoundCameraHandles
import com.example.camera.SmartCameraAnalyzer
import com.example.cast.CastConnectionState
import com.example.data.local.AppSettings
import com.example.data.local.entity.AttendanceEntity
import com.example.data.local.entity.MealPlanEntity
import com.example.data.local.entity.StudentEntity
import com.example.face.AmbientMoodCue
import com.example.face.QualityIssue
import com.example.face.ScannerState
import com.example.face.ScannerUiSnapshot
import com.example.metrics.PerformanceMetricsTracker
import com.example.ui.components.BiometricHolographicOverlay
import com.example.ui.components.CastStatusButton
import com.example.ui.components.LightScreenBackdrop
import com.example.ui.components.ResultSunbeamBackdrop
import com.example.ui.components.ResultTone
import com.example.ui.components.StudentAvatar
import com.example.ui.i18n.LocalHorizonStrings
import com.example.ui.i18n.localizedMessage
import com.example.ui.theme.AcceptedGreenBgSoft
import com.example.ui.theme.AcceptedGreenDark
import com.example.ui.theme.AcceptedGreenMid
import com.example.ui.theme.CyanFrame
import com.example.ui.theme.ErrorRedDark
import com.example.ui.theme.ErrorRedMid
import com.example.ui.theme.PrimaryBlue
import com.example.ui.theme.PrimaryViolet
import com.example.ui.theme.SidebarNavyTop
import com.example.ui.theme.SoftLavender
import com.example.ui.theme.TextPrimaryNavy
import com.example.ui.theme.TextSecondarySlate
import com.example.ui.theme.WarningOrangeDark
import com.example.ui.theme.WarningOrangeMid
import com.example.ui.viewmodel.CheckInScreenState
import com.example.ui.viewmodel.ClassShareSlice
import com.example.ui.viewmodel.DailyTrendPoint
import com.example.vision.DetectedFaceBox
import com.example.vision.FaceRecognitionEngine
import java.util.concurrent.Executors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CheckInScreen(
    checkInState: CheckInScreenState,
    detectedFaceBoxes: List<DetectedFaceBox>,
    scannerSnapshot: ScannerUiSnapshot = ScannerUiSnapshot(),
    isCameraScanningActive: Boolean,
    todayCount: Int,
    shortDate: String,
    currentTime: String,
    settings: AppSettings,
    castState: CastConnectionState,
    students: List<StudentEntity>,
    faceEngine: FaceRecognitionEngine,
    metricsTracker: PerformanceMetricsTracker = remember { PerformanceMetricsTracker() },
    showInlineCastButton: Boolean = true,
    isFullscreen: Boolean = false,
    onToggleFullscreen: (Boolean) -> Unit = {},
    onSetCameraScanningActive: (Boolean) -> Unit,
    canAcceptLiveFrame: () -> Boolean = { true },
    onLiveCameraFrame: (Bitmap) -> Unit,
    onFaceBoxesUpdated: (List<DetectedFaceBox>) -> Unit,
    onScannerSnapshotUpdated: (ScannerUiSnapshot) -> Unit = {},
    onMarkScannerState: (ScannerState, QualityIssue, String?) -> Unit = { _, _, _ -> },
    onFaceCaptured: (FloatArray, Long) -> Unit,
    onQrScanned: (String) -> Unit,
    onAmbientCueDetected: (AmbientMoodCue) -> Unit = {},
    onManualCheckIn: (StudentEntity, String) -> Unit,
    onTriggerUnknown: () -> Unit,
    onReturnToDetection: () -> Unit,
    onPauseAutoReturn: () -> Unit,
    onOpenCastSheet: () -> Unit,
    weeklyMeals: List<MealPlanEntity> = MealPlanEntity.defaultWeekMeals(),
    todayMealDayIndex: Int = MealPlanEntity.currentSchoolDayIndex(),
    onOpenMealsManager: () -> Unit = {},
    onQuickEditMealDay: (Int) -> Unit = {},
    absentCount: Int = 0,
    attendanceRate: Int = 0,
    weeklyTrend: List<DailyTrendPoint> = emptyList(),
    classDistribution: List<ClassShareSlice> = emptyList(),
    recentAttendance: List<AttendanceEntity> = emptyList(),
    isKioskLocked: Boolean = false,
    onOpenDashboard: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showSupervisorSheet by remember { mutableStateOf(false) }

    if (checkInState !is CheckInScreenState.Detecting) {
        BackHandler { onReturnToDetection() }
    } else if (isFullscreen) {
        BackHandler { onToggleFullscreen(false) }
    }

    val isDetectingState = checkInState is CheckInScreenState.Detecting

    Box(modifier = modifier.fillMaxSize()) {
        DetectingContent(
            isDetectingActive = isDetectingState,
            scannerSnapshot = scannerSnapshot,
            isCameraScanningActive = isCameraScanningActive,
            todayCount = todayCount,
            shortDate = shortDate,
            currentTime = currentTime,
            settings = settings,
            castState = castState,
            faceEngine = faceEngine,
            metricsTracker = metricsTracker,
            showInlineCastButton = showInlineCastButton,
            isFullscreen = isFullscreen,
            onToggleFullscreen = onToggleFullscreen,
            onSetCameraScanningActive = onSetCameraScanningActive,
            onScannerSnapshotUpdated = onScannerSnapshotUpdated,
            onMarkScannerState = onMarkScannerState,
            onFaceCaptured = onFaceCaptured,
            onQrScanned = onQrScanned,
            onAmbientCueDetected = onAmbientCueDetected,
            onOpenSupervisorSheet = { showSupervisorSheet = true },
            onOpenCastSheet = onOpenCastSheet,
            weeklyMeals = weeklyMeals,
            todayMealDayIndex = todayMealDayIndex,
            onOpenMealsManager = onOpenMealsManager,
            onQuickEditMealDay = onQuickEditMealDay,
            absentCount = absentCount,
            attendanceRate = attendanceRate,
            weeklyTrend = weeklyTrend,
            classDistribution = classDistribution,
            recentAttendance = recentAttendance,
            isKioskLocked = isKioskLocked,
            onOpenDashboard = onOpenDashboard
        )

        AnimatedContent(
            targetState = checkInState,
            contentKey = { it::class },
            transitionSpec = {
                (fadeIn(tween(150)) + scaleIn(initialScale = 0.97f, animationSpec = tween(150)))
                    .togetherWith(fadeOut(tween(120)))
            },
            label = "checkInStateTransition"
        ) { state ->
            when (state) {
                is CheckInScreenState.Detecting -> {
                    Spacer(modifier = Modifier.size(0.dp))
                }

                is CheckInScreenState.Accepted -> {
                    AcceptedResultView(
                        state = state,
                        onDismiss = onReturnToDetection
                    )
                }

                is CheckInScreenState.AlreadyCheckedIn -> {
                    AlreadyCheckedInResultView(
                        state = state,
                        onDismiss = onReturnToDetection
                    )
                }

                is CheckInScreenState.Unknown -> {
                    UnknownResultView(
                        state = state,
                        schoolDisplayName = settings.schoolName.ifBlank { LocalHorizonStrings.current.appName },
                        onCallSupervisor = {
                            onPauseAutoReturn()
                            showSupervisorSheet = true
                        },
                        onDismiss = onReturnToDetection
                    )
                }
            }
        }
    }

    if (showSupervisorSheet) {
        SupervisorVerificationSheet(
            students = students.filter { it.isActive },
            onSelectStudent = { student, method ->
                showSupervisorSheet = false
                onManualCheckIn(student, method)
            },
            onSimulateUnknown = {
                showSupervisorSheet = false
                onTriggerUnknown()
            },
            onDismiss = {
                showSupervisorSheet = false
                if (checkInState is CheckInScreenState.Unknown) {
                    onReturnToDetection()
                }
            }
        )
    }
}

@Composable
private fun DetectingContent(
    isDetectingActive: Boolean,
    scannerSnapshot: ScannerUiSnapshot,
    isCameraScanningActive: Boolean,
    todayCount: Int,
    shortDate: String,
    currentTime: String,
    settings: AppSettings,
    castState: CastConnectionState,
    faceEngine: FaceRecognitionEngine,
    metricsTracker: PerformanceMetricsTracker,
    showInlineCastButton: Boolean,
    isFullscreen: Boolean,
    onToggleFullscreen: (Boolean) -> Unit,
    onSetCameraScanningActive: (Boolean) -> Unit,
    onScannerSnapshotUpdated: (ScannerUiSnapshot) -> Unit,
    onMarkScannerState: (ScannerState, QualityIssue, String?) -> Unit,
    onFaceCaptured: (FloatArray, Long) -> Unit,
    onQrScanned: (String) -> Unit,
    onAmbientCueDetected: (AmbientMoodCue) -> Unit,
    onOpenSupervisorSheet: () -> Unit,
    onOpenCastSheet: () -> Unit,
    weeklyMeals: List<MealPlanEntity>,
    todayMealDayIndex: Int,
    onOpenMealsManager: () -> Unit,
    onQuickEditMealDay: (Int) -> Unit,
    absentCount: Int,
    attendanceRate: Int,
    weeklyTrend: List<DailyTrendPoint>,
    classDistribution: List<ClassShareSlice>,
    recentAttendance: List<AttendanceEntity>,
    isKioskLocked: Boolean,
    onOpenDashboard: () -> Unit
) {
    val strings = LocalHorizonStrings.current
    val context = LocalContext.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraError by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
        if (granted) {
            onSetCameraScanningActive(true)
        }
    }

    val startScanningAction: () -> Unit = {
        cameraError = null
        if (hasCameraPermission) {
            onSetCameraScanningActive(true)
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    if (isFullscreen) {
        val cameraRunning = isCameraScanningActive && hasCameraPermission && cameraError == null
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF060E1F))
        ) {
            CameraViewportBox(
                isCameraScanningActive = isCameraScanningActive,
                isDetectingActive = isDetectingActive,
                hasCameraPermission = hasCameraPermission,
                cameraError = cameraError,
                isFullscreen = true,
                showOverlayControls = false,
                onToggleFullscreen = onToggleFullscreen,
                onCameraError = { err ->
                    cameraError = err
                    if (err != null) onSetCameraScanningActive(false)
                },
                onStartScanning = startScanningAction,
                onStopScanning = { onSetCameraScanningActive(false) },
                scannerSnapshot = scannerSnapshot,
                settings = settings,
                faceEngine = faceEngine,
                metricsTracker = metricsTracker,
                onScannerSnapshotUpdated = onScannerSnapshotUpdated,
                onMarkScannerState = onMarkScannerState,
                onFaceCaptured = onFaceCaptured,
                onQrScanned = onQrScanned,
                onAmbientCueDetected = onAmbientCueDetected,
                modifier = Modifier.fillMaxSize()
            )

            // Floating Top Bar: live count pill on left, Stop + Exit Fullscreen on right
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color.Black.copy(alpha = 0.56f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (cameraRunning) AcceptedGreenMid else WarningOrangeMid)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = String.format(strings.todayCheckedInPillFmt, todayCount),
                            color = Color.White,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (cameraRunning) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = Color.Black.copy(alpha = 0.56f),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(50))
                                .testTag("stop_scanning_button")
                                .clickable { onSetCameraScanningActive(false) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Stop,
                                    contentDescription = strings.stopScanningButton,
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = strings.stopScanningButton,
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(50),
                        color = PrimaryViolet.copy(alpha = 0.90f),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(50))
                            .testTag("exit_scan_fullscreen_button")
                            .clickable { onToggleFullscreen(false) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FullscreenExit,
                                contentDescription = strings.exitFullscreenButton,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = strings.exitFullscreenButton,
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // Bottom floating quick Badge / Manual verification pill
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.56f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 18.dp)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(50))
                    .testTag("manual_or_qr_checkin_button")
                    .clickable { onOpenSupervisorSheet() }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.QrCodeScanner,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (settings.autoMode) strings.badgeManualButton else strings.checkInStudentButton,
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isCompactScreen = maxWidth < 560.dp

        LightScreenBackdrop()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .let { if (showInlineCastButton) it.statusBarsPadding() else it }
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(
                    horizontal = if (isCompactScreen) 12.dp else 20.dp,
                    vertical = if (isCompactScreen) 10.dp else 14.dp
                ),
            verticalArrangement = Arrangement.spacedBy(if (isCompactScreen) 10.dp else 14.dp)
        ) {
            // Top Header: Tablet keeps exact single-row prototype; phone wraps cleanly without overlap
            if (!isCompactScreen) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                        shadowElevation = 2.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = strings.localOfflineBadge,
                                tint = AcceptedGreenMid,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = strings.localOfflineBadge,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.CalendarMonth,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = shortDate,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Icon(
                            imageVector = Icons.Outlined.Schedule,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = currentTime,
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1
                        )
                        if (showInlineCastButton) {
                            Spacer(modifier = Modifier.width(12.dp))
                            CastStatusButton(
                                castState = castState,
                                onClick = onOpenCastSheet
                            )
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
                        shadowElevation = 2.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = strings.localOfflineBadge,
                                tint = AcceptedGreenMid,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = strings.offlineBadgeShort,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = shortDate,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = currentTime,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1
                        )
                    }
                }
            }

            // Central Camera + Instruction Card matching prototype
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isCompactScreen) 410.dp else 430.dp),
                shape = RoundedCornerShape(if (isCompactScreen) 22.dp else 28.dp),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 10.dp
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(if (isCompactScreen) 10.dp else 14.dp)
                ) {
                    val isWide = maxWidth >= 560.dp
                    val cameraRunning = isCameraScanningActive && hasCameraPermission && cameraError == null

                    if (isWide) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CameraViewportBox(
                                isCameraScanningActive = isCameraScanningActive,
                                isDetectingActive = isDetectingActive,
                                hasCameraPermission = hasCameraPermission,
                                cameraError = cameraError,
                                isFullscreen = false,
                                showOverlayControls = true,
                                onToggleFullscreen = onToggleFullscreen,
                                onCameraError = { err ->
                                    cameraError = err
                                    if (err != null) onSetCameraScanningActive(false)
                                },
                                onStartScanning = startScanningAction,
                                onStopScanning = { onSetCameraScanningActive(false) },
                                scannerSnapshot = scannerSnapshot,
                                settings = settings,
                                faceEngine = faceEngine,
                                metricsTracker = metricsTracker,
                                onScannerSnapshotUpdated = onScannerSnapshotUpdated,
                                onMarkScannerState = onMarkScannerState,
                                onFaceCaptured = onFaceCaptured,
                                onQrScanned = onQrScanned,
                                onAmbientCueDetected = onAmbientCueDetected,
                                modifier = Modifier
                                    .weight(1.42f)
                                    .fillMaxHeight()
                            )

                            Box(
                                modifier = Modifier
                                    .weight(1.12f)
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState()),
                                contentAlignment = Alignment.Center
                            ) {
                                CameraRightInstructionPanel(
                                    isCameraRunning = cameraRunning,
                                    isAutoMode = settings.autoMode,
                                    scannerSnapshot = scannerSnapshot,
                                    onOpenSupervisorSheet = onOpenSupervisorSheet,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CameraViewportBox(
                                isCameraScanningActive = isCameraScanningActive,
                                isDetectingActive = isDetectingActive,
                                hasCameraPermission = hasCameraPermission,
                                cameraError = cameraError,
                                isFullscreen = false,
                                showOverlayControls = true,
                                onToggleFullscreen = onToggleFullscreen,
                                onCameraError = { err ->
                                    cameraError = err
                                    if (err != null) onSetCameraScanningActive(false)
                                },
                                onStartScanning = startScanningAction,
                                onStopScanning = { onSetCameraScanningActive(false) },
                                scannerSnapshot = scannerSnapshot,
                                settings = settings,
                                faceEngine = faceEngine,
                                metricsTracker = metricsTracker,
                                onScannerSnapshotUpdated = onScannerSnapshotUpdated,
                                onMarkScannerState = onMarkScannerState,
                                onFaceCaptured = onFaceCaptured,
                                onQrScanned = onQrScanned,
                                onAmbientCueDetected = onAmbientCueDetected,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )

                            CameraMobileBottomPanel(
                                isCameraRunning = cameraRunning,
                                isAutoMode = settings.autoMode,
                                scannerSnapshot = scannerSnapshot,
                                onOpenSupervisorSheet = onOpenSupervisorSheet,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            // Bottom Counter Pill matching prototype ("245 pointés aujourd'hui")
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = 6.dp,
                    modifier = Modifier.testTag("today_checkin_counter_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(
                            horizontal = if (isCompactScreen) 18.dp else 24.dp,
                            vertical = if (isCompactScreen) 9.dp else 12.dp
                        ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Groups,
                            contentDescription = null,
                            tint = PrimaryViolet,
                            modifier = Modifier.size(if (isCompactScreen) 20.dp else 22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = String.format(strings.todayCheckedInPillFmt, todayCount),
                            style = if (isCompactScreen) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // Integrated Live Dashboard ("Tableau de bord") inside Pointage
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.dashboardTitle,
                    style = if (isCompactScreen) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (!isKioskLocked) {
                    TextButton(
                        onClick = onOpenDashboard,
                        modifier = Modifier.testTag("checkin_open_dashboard_button")
                    ) {
                        Text(
                            text = strings.detailedStatisticsTitle,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            DashboardKpiRow(
                presentCount = todayCount,
                absentCount = absentCount,
                attendanceRate = attendanceRate
            )

            if (isCompactScreen) {
                RecentPassagesCard(
                    recentAttendance = recentAttendance,
                    isPhone = true
                )
                DashboardChartsRow(
                    weeklyTrend = weeklyTrend,
                    classDistribution = classDistribution
                )
            } else {
                DashboardChartsRow(
                    weeklyTrend = weeklyTrend,
                    classDistribution = classDistribution
                )
                RecentPassagesCard(
                    recentAttendance = recentAttendance,
                    isPhone = false
                )
            }
        }
    }
}

@Composable
private fun CameraViewportBox(
    isCameraScanningActive: Boolean,
    isDetectingActive: Boolean,
    hasCameraPermission: Boolean,
    cameraError: String?,
    isFullscreen: Boolean,
    showOverlayControls: Boolean,
    onToggleFullscreen: (Boolean) -> Unit,
    onCameraError: (String?) -> Unit,
    onStartScanning: () -> Unit,
    onStopScanning: () -> Unit,
    scannerSnapshot: ScannerUiSnapshot,
    settings: AppSettings,
    faceEngine: FaceRecognitionEngine,
    metricsTracker: PerformanceMetricsTracker,
    onScannerSnapshotUpdated: (ScannerUiSnapshot) -> Unit,
    onMarkScannerState: (ScannerState, QualityIssue, String?) -> Unit,
    onFaceCaptured: (FloatArray, Long) -> Unit,
    onQrScanned: (String) -> Unit,
    onAmbientCueDetected: (AmbientMoodCue) -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalHorizonStrings.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val latestAutoMode by rememberUpdatedState(settings.autoMode)
    val latestQrEnabled by rememberUpdatedState(settings.qrFallbackEnabled)
    val latestUseFront by rememberUpdatedState(settings.useFrontCamera)
    val latestAmbientVoiceEnabled by rememberUpdatedState(settings.ambientVoiceEnabled)
    val latestIsDetecting by rememberUpdatedState(isDetectingActive)
    var boundHandles by remember { mutableStateOf<BoundCameraHandles?>(null) }
    var activeAnalyzer by remember { mutableStateOf<SmartCameraAnalyzer?>(null) }

    LaunchedEffect(isDetectingActive) {
        if (isDetectingActive) {
            activeAnalyzer?.markCaptureCycleFinished()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            executor.shutdown()
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(if (isFullscreen) 0.dp else 22.dp))
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF060E1F), Color(0xFF0B1A33))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        if (isCameraScanningActive && hasCameraPermission && cameraError == null) {
            val previewView = remember {
                PreviewView(context).apply {
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                }
            }

            DisposableEffect(
                isCameraScanningActive,
                settings.useFrontCamera,
                settings.highResolution
            ) {
                var disposed = false
                lateinit var smartAnalyzer: SmartCameraAnalyzer
                smartAnalyzer = SmartCameraAnalyzer(
                    engine = faceEngine,
                    metricsTracker = metricsTracker,
                    isAutoMode = { latestAutoMode },
                    isQrEnabled = { latestQrEnabled },
                    isMirrorFront = { boundHandles?.usingFrontCamera ?: latestUseFront },
                    canAcceptAnalysis = { isCameraScanningActive && !disposed && latestIsDetecting },
                    isAmbientVoiceEnabled = { latestAmbientVoiceEnabled },
                    requiredStableFrames = 2,
                    captureCooldownMs = 550L,
                    callbackExecutor = executor,
                    onSnapshotUpdated = { snapshot ->
                        if (!disposed && latestIsDetecting) {
                            onScannerSnapshotUpdated(snapshot)
                        }
                    },
                    onFaceReadyForCapture = { captured ->
                        if (disposed || !latestIsDetecting) {
                            smartAnalyzer.markCaptureCycleFinished()
                            return@SmartCameraAnalyzer
                        }
                        val cycleStartMs = System.currentTimeMillis()
                        // Immediate check-in using stabilized live descriptor (zero still-shutter lag)
                        onFaceCaptured(captured.descriptor, cycleStartMs)
                        smartAnalyzer.markCaptureCycleFinished()
                    },
                    onQrBadgeScanned = { code ->
                        if (!disposed && latestIsDetecting) onQrScanned(code)
                    },
                    onAmbientCueDetected = { cue ->
                        if (!disposed && latestIsDetecting) onAmbientCueDetected(cue)
                    }
                )
                smartAnalyzer.markSessionStarted()
                activeAnalyzer = smartAnalyzer

                BiometricCameraController.bind(
                    context = context,
                    lifecycleOwner = lifecycleOwner,
                    previewView = previewView,
                    executor = executor,
                    analyzer = smartAnalyzer,
                    preferFrontCamera = settings.useFrontCamera,
                    highResolution = settings.highResolution,
                    metricsTracker = metricsTracker,
                    onBound = { handles ->
                        if (!disposed) {
                            boundHandles = handles
                            onCameraError(null)
                        } else {
                            runCatching { handles.provider.unbindAll() }
                        }
                    },
                    onNoCamera = {
                        if (!disposed) {
                            onMarkScannerState(ScannerState.ERROR, QualityIssue.NONE, strings.noCameraDetected)
                            onCameraError(strings.noCameraDetected)
                        }
                    },
                    onError = { err ->
                        Log.e("CheckInCamera", "Camera bind failed", err)
                        if (!disposed) {
                            onMarkScannerState(ScannerState.ERROR, QualityIssue.NONE, strings.cameraUnavailableFallback)
                            onCameraError(strings.cameraUnavailableFallback)
                        }
                    }
                )

                onDispose {
                    disposed = true
                    smartAnalyzer.resetTracker(clearCooldown = false)
                    runCatching { boundHandles?.provider?.unbindAll() }
                    boundHandles = null
                    activeAnalyzer = null
                }
            }

            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize()
            )

            // Futuristic Midnight-Blue & Cyan Holographic Biometric Scanner Overlay
            if (settings.showDetectionOverlay) {
                BiometricHolographicOverlay(
                    snapshot = scannerSnapshot,
                    showStatusPill = true,
                    modifier = Modifier.fillMaxSize()
                )
            }
        } else {
            // Manual camera start prompt ("Commencer") — camera stays off until user taps
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF00E5FF).copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoCamera,
                        contentDescription = null,
                        tint = Color(0xFF00E5FF),
                        modifier = Modifier.size(38.dp)
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = cameraError ?: if (!hasCameraPermission && isCameraScanningActive) {
                        strings.cameraPermissionRequiredCheckIn
                    } else {
                        strings.pressStartPrompt
                    },
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(18.dp))
                Button(
                    onClick = onStartScanning,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryViolet),
                    modifier = Modifier
                        .heightIn(min = 52.dp)
                        .testTag("start_scanning_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = strings.startScanningButton,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(end = 4.dp)
                    )
                }
            }
        }

        if (showOverlayControls) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isCameraScanningActive && hasCameraPermission && cameraError == null) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color(0xFF060E1F).copy(alpha = 0.72f),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(50))
                            .testTag("stop_scanning_button")
                            .clickable { onStopScanning() }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = strings.stopScanningButton,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = strings.stopScanningButton,
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color(0xFF060E1F).copy(alpha = 0.72f),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(50))
                        .testTag("scan_fullscreen_button")
                        .clickable { onToggleFullscreen(true) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Fullscreen,
                            contentDescription = strings.fullscreenScanButton,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = strings.fullscreenScanButton,
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraRightInstructionPanel(
    isCameraRunning: Boolean,
    isAutoMode: Boolean,
    scannerSnapshot: ScannerUiSnapshot,
    onOpenSupervisorSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalHorizonStrings.current
    Column(
        modifier = modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(SoftLavender),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.PhotoCamera,
                contentDescription = null,
                tint = TextPrimaryNavy,
                modifier = Modifier.size(36.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = if (isCameraRunning) {
                scannerSnapshot.state.localizedMessage(strings, scannerSnapshot.qualityIssue)
            } else {
                strings.placeFaceInFrame
            },
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            lineHeight = 28.sp
        )

        Spacer(modifier = Modifier.height(16.dp))

        Surface(
            shape = RoundedCornerShape(50),
            color = if (isCameraRunning) AcceptedGreenBgSoft else SoftLavender,
            modifier = Modifier.border(
                1.dp,
                if (isCameraRunning) AcceptedGreenMid.copy(alpha = 0.25f) else Color.Transparent,
                RoundedCornerShape(50)
            )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (isCameraRunning) AcceptedGreenMid else WarningOrangeMid)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isCameraRunning) strings.cameraActive else strings.cameraStandby,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        OutlinedButton(
            onClick = onOpenSupervisorSheet,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("manual_or_qr_checkin_button")
        ) {
            Icon(
                imageVector = Icons.Outlined.QrCodeScanner,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isAutoMode) strings.badgeManualButton else strings.checkInStudentButton,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun CameraMobileBottomPanel(
    isCameraRunning: Boolean,
    isAutoMode: Boolean,
    scannerSnapshot: ScannerUiSnapshot,
    onOpenSupervisorSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val strings = LocalHorizonStrings.current
    Column(
        modifier = modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(SoftLavender),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoCamera,
                        contentDescription = null,
                        tint = TextPrimaryNavy,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = if (isCameraRunning) {
                        scannerSnapshot.state.localizedMessage(strings, scannerSnapshot.qualityIssue)
                    } else {
                        strings.placeFaceInFrame
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(50),
                color = if (isCameraRunning) AcceptedGreenBgSoft else SoftLavender
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (isCameraRunning) AcceptedGreenMid else WarningOrangeMid)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isCameraRunning) strings.cameraActiveShort else strings.cameraStandbyShort,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                }
            }
        }

        OutlinedButton(
            onClick = onOpenSupervisorSheet,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("manual_or_qr_checkin_button")
        ) {
            Icon(
                imageVector = Icons.Outlined.QrCodeScanner,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isAutoMode) strings.badgeManualMobileButton else strings.checkInStudentButton,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AcceptedResultView(
    state: CheckInScreenState.Accepted,
    onDismiss: () -> Unit
) {
    val strings = LocalHorizonStrings.current
    val isGirl = state.student.gender == "F"
    val presentLabel = if (isGirl) strings.presentFemaleToday else strings.presentMaleToday

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable { onDismiss() }
            .testTag("result_accepted_screen")
    ) {
        ResultSunbeamBackdrop(ResultTone.ACCEPTED)

        // Small top-right badge matching prototype
        Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(20.dp),
            shape = CircleShape,
            color = Color.White.copy(alpha = 0.90f),
            shadowElevation = 4.dp
        ) {
            Box(modifier = Modifier.padding(10.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = AcceptedGreenDark,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            // Top glossy green checkmark circle
            Box(
                modifier = Modifier
                    .size(86.dp)
                    .shadow(16.dp, CircleShape, ambientColor = AcceptedGreenDark)
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(listOf(Color(0xFF4ADE80), AcceptedGreenDark))
                    )
                    .border(4.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = strings.checkInAcceptedTitle,
                    tint = Color.White,
                    modifier = Modifier.size(48.dp)
                )
            }

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isWide = maxWidth >= 560.dp
                if (isWide) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 820.dp)
                            .align(Alignment.Center),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        StudentAvatar(
                            student = state.student,
                            size = 164.dp,
                            borderColor = AcceptedGreenMid,
                            borderWidth = 5.dp,
                            modifier = Modifier.shadow(12.dp, CircleShape),
                            instantRender = true
                        )
                        Spacer(modifier = Modifier.width(36.dp))
                        AcceptedTextColumn(
                            student = state.student,
                            presentLabel = presentLabel,
                            isCompact = false
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        StudentAvatar(
                            student = state.student,
                            size = 122.dp,
                            borderColor = AcceptedGreenMid,
                            borderWidth = 4.dp,
                            modifier = Modifier.shadow(10.dp, CircleShape),
                            instantRender = true
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        AcceptedTextColumn(
                            student = state.student,
                            presentLabel = presentLabel,
                            isCompact = true
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Outlined.HourglassBottom,
                    contentDescription = null,
                    tint = TextPrimaryNavy,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = String.format(strings.autoReturnCountdownFmt, state.countdownSeconds),
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimaryNavy,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun AcceptedTextColumn(
    student: StudentEntity,
    presentLabel: String,
    isCompact: Boolean = false
) {
    val strings = LocalHorizonStrings.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = strings.checkInAcceptedTitle,
            style = if (isCompact) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.displayMedium,
            fontWeight = FontWeight.ExtraBold,
            color = AcceptedGreenDark,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color.White.copy(alpha = 0.85f),
            shadowElevation = 4.dp
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 36.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = student.fullName,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimaryNavy
                )
                Text(
                    text = student.className,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextSecondarySlate,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(50),
            color = AcceptedGreenMid,
            shadowElevation = 6.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(Color.White),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = AcceptedGreenDark,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = presentLabel,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun AlreadyCheckedInResultView(
    state: CheckInScreenState.AlreadyCheckedIn,
    onDismiss: () -> Unit
) {
    val strings = LocalHorizonStrings.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable { onDismiss() }
            .testTag("result_already_checked_in_screen")
    ) {
        ResultSunbeamBackdrop(ResultTone.ALREADY_CHECKED_IN)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            // Large expressive emoji badge for already checked-in student
            Box(
                modifier = Modifier
                    .size(110.dp)
                    .shadow(16.dp, CircleShape, ambientColor = WarningOrangeDark)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.96f))
                    .border(4.dp, WarningOrangeMid, CircleShape)
                    .testTag("already_checked_in_emoji"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "😝",
                    fontSize = 64.sp,
                    textAlign = TextAlign.Center
                )
            }

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isWide = maxWidth >= 560.dp
                if (isWide) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 840.dp)
                            .align(Alignment.Center),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        StudentAvatar(
                            student = state.student,
                            size = 160.dp,
                            borderColor = WarningOrangeMid,
                            borderWidth = 5.dp,
                            modifier = Modifier.shadow(12.dp, CircleShape),
                            instantRender = true
                        )
                        Spacer(modifier = Modifier.width(34.dp))
                        AlreadyCheckedInTextColumn(state, isCompact = false)
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        StudentAvatar(
                            student = state.student,
                            size = 118.dp,
                            borderColor = WarningOrangeMid,
                            borderWidth = 4.dp,
                            instantRender = true
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        AlreadyCheckedInTextColumn(state, isCompact = true)
                    }
                }
            }

            Text(
                text = String.format(strings.autoReturnCountdownFmt, state.countdownSeconds),
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimaryNavy,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun AlreadyCheckedInTextColumn(
    state: CheckInScreenState.AlreadyCheckedIn,
    isCompact: Boolean = false
) {
    val strings = LocalHorizonStrings.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = strings.alreadyCheckedInTitle,
            style = if (isCompact) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.displayMedium,
            fontWeight = FontWeight.ExtraBold,
            color = WarningOrangeDark,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color.White.copy(alpha = 0.85f),
            shadowElevation = 3.dp
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "${state.student.fullName} (${state.student.className})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimaryNavy
                )
                Text(
                    text = strings.thanksForPassing,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextSecondarySlate,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(50),
            color = Color(0xFFFFEDD5),
            shadowElevation = 4.dp,
            modifier = Modifier.border(1.dp, WarningOrangeMid.copy(alpha = 0.35f), RoundedCornerShape(50))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.CalendarToday,
                    contentDescription = null,
                    tint = WarningOrangeDark,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = String.format(strings.checkInRecordedAtFmt, state.existingRecord.timeFormatted),
                    color = TextPrimaryNavy,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun UnknownResultView(
    state: CheckInScreenState.Unknown,
    schoolDisplayName: String,
    onCallSupervisor: () -> Unit,
    onDismiss: () -> Unit
) {
    val strings = LocalHorizonStrings.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("result_unknown_screen")
    ) {
        ResultSunbeamBackdrop(ResultTone.UNKNOWN)

        // Top-left dark navy brand badge matching Middle-Left prototype
        Surface(
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            color = SidebarNavyTop
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.School,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(strings.schoolSubtitle, color = Color.White.copy(alpha = 0.8f), fontSize = 10.sp)
                    Text(schoolDisplayName, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Top-right faint warning triangle
        Icon(
            imageVector = Icons.Rounded.Warning,
            contentDescription = null,
            tint = ErrorRedMid.copy(alpha = 0.25f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(24.dp)
                .size(56.dp)
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            Spacer(modifier = Modifier.height(52.dp))

            // Large expressive emoji badge for unrecognized student
            Box(
                modifier = Modifier
                    .size(110.dp)
                    .shadow(16.dp, CircleShape, ambientColor = ErrorRedDark)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.96f))
                    .border(4.dp, ErrorRedMid, CircleShape)
                    .testTag("unknown_student_emoji"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "😔",
                    fontSize = 64.sp,
                    textAlign = TextAlign.Center
                )
            }

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isWide = maxWidth >= 560.dp
                if (isWide) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 820.dp)
                            .align(Alignment.Center),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        UnknownSilhouetteFrame()
                        Spacer(modifier = Modifier.width(36.dp))
                        UnknownTextColumn(onCallSupervisor = onCallSupervisor, isCompact = false)
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        UnknownSilhouetteFrame(sizeDp = 114)
                        Spacer(modifier = Modifier.height(14.dp))
                        UnknownTextColumn(onCallSupervisor = onCallSupervisor, isCompact = true)
                    }
                }
            }

            TextButton(onClick = onDismiss) {
                Text(
                    text = String.format(strings.returnToCameraFmt, state.countdownSeconds),
                    color = TextPrimaryNavy,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun UnknownSilhouetteFrame(sizeDp: Int = 156) {
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Color.White.copy(alpha = 0.65f)),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(10.dp)) {
            val w = size.width
            val h = size.height
            val c = w * 0.22f
            val stroke = 5.dp.toPx()
            val frameColor = PrimaryBlue
            drawLine(frameColor, Offset(0f, c), Offset(0f, 0f), stroke, StrokeCap.Round)
            drawLine(frameColor, Offset(0f, 0f), Offset(c, 0f), stroke, StrokeCap.Round)
            drawLine(frameColor, Offset(w - c, 0f), Offset(w, 0f), stroke, StrokeCap.Round)
            drawLine(frameColor, Offset(w, 0f), Offset(w, c), stroke, StrokeCap.Round)
            drawLine(frameColor, Offset(0f, h - c), Offset(0f, h), stroke, StrokeCap.Round)
            drawLine(frameColor, Offset(0f, h), Offset(c, h), stroke, StrokeCap.Round)
            drawLine(frameColor, Offset(w - c, h), Offset(w, h), stroke, StrokeCap.Round)
            drawLine(frameColor, Offset(w, h), Offset(w, h - c), stroke, StrokeCap.Round)
        }
        Icon(
            imageVector = Icons.Rounded.Person,
            contentDescription = null,
            tint = com.example.ui.theme.TextSecondarySlate,
            modifier = Modifier.size((sizeDp * 0.60f).dp)
        )
    }
}

@Composable
private fun UnknownTextColumn(
    onCallSupervisor: () -> Unit,
    isCompact: Boolean = false
) {
    val strings = LocalHorizonStrings.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = strings.unknownStudentTitle,
            style = if (isCompact) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.displayMedium,
            fontWeight = FontWeight.ExtraBold,
            color = ErrorRedDark,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = strings.contactSupervisorMessage,
            style = if (isCompact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            color = TextPrimaryNavy,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(16.dp))
        Button(
            onClick = onCallSupervisor,
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(containerColor = ErrorRedDark),
            modifier = Modifier
                .heightIn(min = 52.dp)
                .testTag("call_supervisor_button")
        ) {
            Icon(
                imageVector = Icons.Rounded.SupportAgent,
                contentDescription = null,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = strings.callSupervisorButton,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SupervisorVerificationSheet(
    students: List<StudentEntity>,
    onSelectStudent: (StudentEntity, String) -> Unit,
    onSimulateUnknown: () -> Unit,
    onDismiss: () -> Unit
) {
    val strings = LocalHorizonStrings.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(students, query) {
        if (query.isBlank()) students
        else students.filter {
            it.firstName.contains(query, ignoreCase = true) ||
                it.lastName.contains(query, ignoreCase = true) ||
                it.fullName.contains(query, ignoreCase = true) ||
                it.className.contains(query, ignoreCase = true) ||
                it.badgeCode.contains(query, ignoreCase = true) ||
                it.referenceId.contains(query, ignoreCase = true)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PersonSearch,
                        contentDescription = null,
                        tint = PrimaryViolet
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = strings.supervisorSheetTitle,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Outlined.Close, contentDescription = strings.closeDesc)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(strings.supervisorSearchPlaceholder) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("supervisor_search_input")
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = strings.supervisorSelectStudentPrompt,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(onClick = onSimulateUnknown) {
                    Text(strings.simulateUnknownButton, color = ErrorRedDark)
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { it.id }) { stu ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                val trimmedQ = query.trim()
                                val method = if (
                                    trimmedQ.startsWith("HORIZON-", ignoreCase = true) ||
                                    StudentEntity.isOfficialNumericId(trimmedQ)
                                ) {
                                    "QR_BADGE"
                                } else {
                                    "MANUEL"
                                }
                                onSelectStudent(stu, method)
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StudentAvatar(student = stu, size = 42.dp)
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stu.fullName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${stu.className} • ${stu.badgeCode}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = PrimaryViolet
                            ) {
                                Text(
                                    text = strings.checkInActionChip,
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
        }
    }
}
