package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.FaceRetouchingNatural
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.camera.BiometricCameraController
import com.example.camera.BoundCameraHandles
import com.example.camera.CameraCaptureHelper
import com.example.camera.CaptureAndExtractOutcome
import com.example.camera.SmartCameraAnalyzer
import com.example.face.EnrollmentPoseStep
import com.example.face.QualityIssue
import com.example.face.ScannerState
import com.example.face.ScannerUiSnapshot
import com.example.metrics.PerformanceMetricsTracker
import com.example.ui.components.BiometricHolographicOverlay
import com.example.ui.i18n.LocalHorizonStrings
import com.example.ui.i18n.localizedInstruction
import com.example.ui.i18n.localizedMessage
import com.example.ui.i18n.localizedTitle
import com.example.ui.theme.AcceptedGreenDark
import com.example.ui.theme.AcceptedGreenMid
import com.example.ui.theme.PrimaryViolet
import com.example.vision.FaceRecognitionEngine
import com.example.vision.SoundFeedbackPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

private val OrderedEnrollmentSteps = listOf(
    EnrollmentPoseStep.FRONT,
    EnrollmentPoseStep.LEFT,
    EnrollmentPoseStep.RIGHT
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FaceCaptureDialogScreen(
    studentName: String,
    studentClass: String,
    useFrontCamera: Boolean,
    faceEngine: FaceRecognitionEngine,
    metricsTracker: PerformanceMetricsTracker = remember { PerformanceMetricsTracker() },
    studentReferenceId: String = "",
    onEmbeddingCaptured: (String) -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler { onDismiss() }

    val strings = LocalHorizonStrings.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val captureExecutor = remember { Executors.newSingleThreadExecutor() }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraError by remember { mutableStateOf<String?>(null) }
    val snapshotFlow = remember { MutableStateFlow(ScannerUiSnapshot()) }
    val scannerSnapshot by snapshotFlow.collectAsState()
    var capturedPoses by remember { mutableStateOf<Map<EnrollmentPoseStep, FloatArray>>(emptyMap()) }
    var captureCompleted by remember { mutableStateOf(false) }
    var boundHandles by remember { mutableStateOf<BoundCameraHandles?>(null) }
    var activeAnalyzer by remember { mutableStateOf<SmartCameraAnalyzer?>(null) }

    val activePoseStep = remember(capturedPoses) {
        OrderedEnrollmentSteps.firstOrNull { it !in capturedPoses }
    }
    val candidatePoseSteps = remember(capturedPoses) {
        when {
            EnrollmentPoseStep.FRONT !in capturedPoses -> setOf(EnrollmentPoseStep.FRONT)
            EnrollmentPoseStep.LEFT !in capturedPoses || EnrollmentPoseStep.RIGHT !in capturedPoses ->
                setOf(EnrollmentPoseStep.LEFT, EnrollmentPoseStep.RIGHT) - capturedPoses.keys
            else -> emptySet()
        }
    }

    val latestActiveStep by rememberUpdatedState(activePoseStep)
    val latestCandidates by rememberUpdatedState(candidatePoseSteps)
    val latestCapturedPoses by rememberUpdatedState(capturedPoses)

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            analysisExecutor.shutdown()
            captureExecutor.shutdown()
        }
    }

    val finalizeMultiAngleEnrollment: (Map<EnrollmentPoseStep, FloatArray>) -> Unit = { poses ->
        if (!captureCompleted && poses.isNotEmpty()) {
            captureCompleted = true
            snapshotFlow.value = snapshotFlow.value.copy(
                state = ScannerState.SUCCESS,
                qualityIssue = QualityIssue.NONE,
                stabilizationProgress = 1f,
                activePoseStep = null,
                completedPoseSteps = poses.keys
            )
            SoundFeedbackPlayer.playAccepted(true)
            coroutineScope.launch {
                val encrypted = withContext(Dispatchers.Default) {
                    val fused = faceEngine.fuseMultiAngleDescriptors(poses)
                    faceEngine.cryptoManager.encryptEmbedding(fused)
                }
                onEmbeddingCaptured(encrypted)
            }
        }
    }

    val recordCapturedAngle: (EnrollmentPoseStep, FloatArray, SmartCameraAnalyzer?) -> Unit =
        { step, descriptor, analyzer ->
            if (!captureCompleted) {
                val updated = latestCapturedPoses + (step to descriptor)
                capturedPoses = updated
                if (updated.size >= OrderedEnrollmentSteps.size) {
                    finalizeMultiAngleEnrollment(updated)
                } else {
                    val nextStep = OrderedEnrollmentSteps.firstOrNull { it !in updated }
                    snapshotFlow.value = snapshotFlow.value.copy(
                        state = ScannerState.STABILIZING,
                        qualityIssue = QualityIssue.NONE,
                        stabilizationProgress = 0f,
                        activePoseStep = nextStep,
                        completedPoseSteps = updated.keys
                    )
                    analyzer?.markCaptureCycleFinished()
                }
            }
        }

    val performManualStepCapture: () -> Unit = {
        val handles = boundHandles
        val target = latestActiveStep
        if (!captureCompleted && handles != null && target != null) {
            snapshotFlow.value = snapshotFlow.value.copy(
                state = ScannerState.CAPTURING,
                qualityIssue = QualityIssue.NONE,
                stabilizationProgress = 1f
            )
            coroutineScope.launch {
                when (
                    val outcome = CameraCaptureHelper.captureAndExtractDescriptor(
                        imageCapture = handles.imageCapture,
                        executor = captureExecutor,
                        engine = faceEngine,
                        metricsTracker = metricsTracker,
                        timeoutMs = 1200L,
                        allowAnyPoseAngle = true
                    )
                ) {
                    is CaptureAndExtractOutcome.Success -> {
                        recordCapturedAngle(target, outcome.descriptor, activeAnalyzer)
                    }
                    is CaptureAndExtractOutcome.RetryRequired -> {
                        snapshotFlow.value = snapshotFlow.value.copy(
                            state = outcome.state,
                            qualityIssue = outcome.issue
                        )
                        activeAnalyzer?.markCaptureCycleFinished()
                    }
                    is CaptureAndExtractOutcome.Error -> {
                        snapshotFlow.value = snapshotFlow.value.copy(
                            state = ScannerState.ERROR,
                            errorMessage = outcome.reason
                        )
                        activeAnalyzer?.markCaptureCycleFinished()
                    }
                }
            }
        }
    }

    val bgMidnightTop = Color(0xFF060E1F)
    val bgMidnightBottom = Color(0xFF0B1A33)
    val holoCyan = Color(0xFF00E5FF)

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("face_capture_screen"),
        color = bgMidnightTop
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(bgMidnightTop, bgMidnightBottom)))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Top Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(holoCyan.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FaceRetouchingNatural,
                                contentDescription = null,
                                tint = holoCyan
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = String.format(strings.faceEnrollmentTitleFmt, studentName),
                                color = Color.White,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val subtitleText = buildString {
                                append(
                                    String.format(
                                        strings.faceModelLabelFmt,
                                        studentClass,
                                        FaceRecognitionEngine.MODEL_VERSION
                                    )
                                )
                                if (studentReferenceId.isNotBlank()) {
                                    append(" • ")
                                    append(studentReferenceId)
                                }
                            }
                            Text(
                                text = subtitleText,
                                color = Color.White.copy(alpha = 0.72f),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (capturedPoses.isNotEmpty() && !captureCompleted) {
                        IconButton(
                            onClick = {
                                capturedPoses = emptyMap()
                                activeAnalyzer?.resetTracker(clearCooldown = true)
                            },
                            modifier = Modifier.testTag("reset_multi_angle_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = strings.resetMultiAngleButton,
                                tint = holoCyan
                            )
                        }
                    }

                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = strings.closeCaptureDesc,
                            tint = Color.White
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // 3-Position Progress Chips (Devant -> Gauche -> Droite)
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("multi_angle_step_bar"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OrderedEnrollmentSteps.forEach { step ->
                        val isDone = step in capturedPoses
                        val isCurrent = step == activePoseStep
                        val stepIcon = when (step) {
                            EnrollmentPoseStep.FRONT -> Icons.Rounded.FaceRetouchingNatural
                            EnrollmentPoseStep.LEFT -> Icons.AutoMirrored.Rounded.ArrowBack
                            EnrollmentPoseStep.RIGHT -> Icons.AutoMirrored.Rounded.ArrowForward
                        }
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = when {
                                isDone -> AcceptedGreenMid.copy(alpha = 0.24f)
                                isCurrent -> holoCyan.copy(alpha = 0.20f)
                                else -> Color.White.copy(alpha = 0.08f)
                            },
                            modifier = Modifier.border(
                                width = if (isCurrent) 1.5.dp else 1.dp,
                                color = when {
                                    isDone -> AcceptedGreenMid
                                    isCurrent -> holoCyan
                                    else -> Color.White.copy(alpha = 0.18f)
                                },
                                shape = RoundedCornerShape(50)
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = if (isDone) Icons.Rounded.Check else stepIcon,
                                    contentDescription = null,
                                    tint = when {
                                        isDone -> AcceptedGreenMid
                                        isCurrent -> holoCyan
                                        else -> Color.White.copy(alpha = 0.55f)
                                    },
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = step.localizedTitle(strings),
                                    color = if (isDone || isCurrent) Color.White else Color.White.copy(alpha = 0.62f),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isCurrent || isDone) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Camera Positioning Area with 5-Sector Holographic Scanner
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(28.dp))
                        .background(Color(0xFF060E1F)),
                    contentAlignment = Alignment.Center
                ) {
                    if (hasCameraPermission && cameraError == null) {
                        val previewView = remember {
                            PreviewView(context).apply {
                                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                scaleType = PreviewView.ScaleType.FILL_CENTER
                            }
                        }

                        DisposableEffect(useFrontCamera, hasCameraPermission) {
                            var disposed = false
                            lateinit var analyzer: SmartCameraAnalyzer
                            analyzer = SmartCameraAnalyzer(
                                engine = faceEngine,
                                metricsTracker = metricsTracker,
                                isAutoMode = { true },
                                isQrEnabled = { false },
                                isMirrorFront = { boundHandles?.usingFrontCamera ?: useFrontCamera },
                                canAcceptAnalysis = { !captureCompleted && !disposed && latestActiveStep != null },
                                getTargetPoseStep = { latestActiveStep },
                                getCandidatePoseSteps = { latestCandidates },
                                getCompletedPoseSteps = { latestCapturedPoses.keys },
                                requiredStableFrames = 2,
                                captureCooldownMs = 280L,
                                maxCenterDelta = 0.075f,
                                maxScaleDelta = 0.085f,
                                maxAngleDeltaDeg = 11f,
                                callbackExecutor = analysisExecutor,
                                onSnapshotUpdated = { snap ->
                                    if (!disposed && !captureCompleted) {
                                        snapshotFlow.value = snap
                                    }
                                },
                                onFaceReadyForCapture = { captured ->
                                    if (!disposed && !captureCompleted) {
                                        val step = captured.matchedPoseStep ?: latestActiveStep
                                        if (step != null) {
                                            coroutineScope.launch {
                                                recordCapturedAngle(step, captured.descriptor, analyzer)
                                            }
                                        } else {
                                            analyzer.markCaptureCycleFinished()
                                        }
                                    }
                                },
                                onQrBadgeScanned = {}
                            )
                            analyzer.markSessionStarted()
                            activeAnalyzer = analyzer

                            BiometricCameraController.bind(
                                context = context,
                                lifecycleOwner = lifecycleOwner,
                                previewView = previewView,
                                executor = analysisExecutor,
                                analyzer = analyzer,
                                preferFrontCamera = useFrontCamera,
                                highResolution = true,
                                metricsTracker = metricsTracker,
                                onBound = { handles ->
                                    if (!disposed) {
                                        boundHandles = handles
                                        cameraError = null
                                    } else {
                                        runCatching { handles.provider.unbindAll() }
                                    }
                                },
                                onNoCamera = {
                                    if (!disposed) cameraError = strings.noCameraAvailable
                                },
                                onError = { e ->
                                    Log.e("FaceCapture", "Camera init error", e)
                                    if (!disposed) cameraError = strings.cannotOpenCamera
                                }
                            )

                            onDispose {
                                disposed = true
                                analyzer.resetTracker(clearCooldown = true)
                                runCatching { boundHandles?.provider?.unbindAll() }
                                boundHandles = null
                                activeAnalyzer = null
                            }
                        }

                        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

                        BiometricHolographicOverlay(
                            snapshot = scannerSnapshot.copy(
                                activePoseStep = activePoseStep,
                                completedPoseSteps = capturedPoses.keys
                            ),
                            showStatusPill = false,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CameraAlt,
                                contentDescription = null,
                                tint = holoCyan,
                                modifier = Modifier.size(54.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = cameraError ?: strings.cameraPermissionRequiredEnroll,
                                color = Color.White,
                                textAlign = TextAlign.Center
                            )
                            if (!hasCameraPermission) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Button(
                                    onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryViolet)
                                ) {
                                    Text(strings.authorizeCameraButton)
                                }
                            }
                        }
                    }

                    // Visual Confirmation overlay upon completing enrollment
                    androidx.compose.animation.AnimatedVisibility(
                        visible = captureCompleted,
                        enter = fadeIn() + scaleIn(initialScale = 0.8f)
                    ) {
                        LaunchedEffect(Unit) {
                            delay(950L)
                            onDismiss()
                        }
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = AcceptedGreenDark.copy(alpha = 0.94f),
                            shadowElevation = 12.dp
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 28.dp, vertical = 22.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(64.dp)
                                        .clip(CircleShape)
                                        .background(Color.White),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = AcceptedGreenDark,
                                        modifier = Modifier.size(38.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = strings.faceCapturedSuccessTitle,
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = strings.faceCapturedSuccessSub,
                                    color = Color.White.copy(alpha = 0.9f),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Guided Step Prompt + Quality Status + Actions Footer
                val isGoodPose = scannerSnapshot.state in setOf(
                    ScannerState.STABILIZING,
                    ScannerState.READY,
                    ScannerState.CAPTURING,
                    ScannerState.SUCCESS
                )
                val stepIndex = (capturedPoses.size + 1).coerceAtMost(OrderedEnrollmentSteps.size)
                val primaryBannerText = when {
                    captureCompleted -> strings.faceCapturedSuccessTitle
                    scannerSnapshot.state == ScannerState.NO_FACE ->
                        activePoseStep?.let {
                            String.format(strings.poseStepProgressFmt, stepIndex, it.localizedInstruction(strings))
                        } ?: strings.scannerStateNoFace
                    scannerSnapshot.state == ScannerState.MULTIPLE_FACES -> strings.scannerStateMultipleFaces
                    isGoodPose -> scannerSnapshot.state.localizedMessage(strings, scannerSnapshot.qualityIssue)
                    activePoseStep != null ->
                        String.format(
                            strings.poseStepProgressFmt,
                            stepIndex,
                            if (scannerSnapshot.qualityIssue != QualityIssue.NONE) {
                                scannerSnapshot.qualityIssue.localizedMessage(strings)
                            } else {
                                activePoseStep.localizedInstruction(strings)
                            }
                        )
                    else -> scannerSnapshot.state.localizedMessage(strings, scannerSnapshot.qualityIssue)
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (isGoodPose) {
                            AcceptedGreenMid.copy(alpha = 0.22f)
                        } else {
                            Color.White.copy(alpha = 0.12f)
                        },
                        modifier = Modifier.border(
                            1.dp,
                            if (isGoodPose) AcceptedGreenMid else holoCyan.copy(alpha = 0.45f),
                            RoundedCornerShape(50)
                        )
                    ) {
                        Text(
                            text = primaryBannerText,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                        )
                    }

                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val manualCaptureEnabled = !captureCompleted &&
                            boundHandles != null &&
                            activePoseStep != null &&
                            scannerSnapshot.faces.size == 1
                        val canEarlyFinalize = !captureCompleted &&
                            capturedPoses.containsKey(EnrollmentPoseStep.FRONT)

                        if (maxWidth < 500.dp) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Rounded.Shield,
                                        contentDescription = null,
                                        tint = AcceptedGreenMid,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = strings.noPhotoSavedLocalAes,
                                        color = Color.White.copy(alpha = 0.78f),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = performManualStepCapture,
                                        enabled = manualCaptureEnabled,
                                        shape = RoundedCornerShape(50),
                                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryViolet),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("capture_step_button")
                                    ) {
                                        Text(
                                            text = strings.captureStepNowButton,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (canEarlyFinalize) {
                                        OutlinedButton(
                                            onClick = { finalizeMultiAngleEnrollment(capturedPoses) },
                                            shape = RoundedCornerShape(50),
                                            border = ButtonDefaults.outlinedButtonBorder(enabled = true).copy(
                                                brush = SolidColor(AcceptedGreenMid)
                                            ),
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("finish_multi_angle_button")
                                        ) {
                                            Text(
                                                text = String.format(
                                                    strings.finishMultiAngleButton,
                                                    capturedPoses.size
                                                ),
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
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
                                        imageVector = Icons.Rounded.Shield,
                                        contentDescription = null,
                                        tint = AcceptedGreenMid,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = strings.noPhotoSavedLocalAes,
                                        color = Color.White.copy(alpha = 0.78f),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (canEarlyFinalize) {
                                        OutlinedButton(
                                            onClick = { finalizeMultiAngleEnrollment(capturedPoses) },
                                            shape = RoundedCornerShape(50),
                                            border = ButtonDefaults.outlinedButtonBorder(enabled = true).copy(
                                                brush = SolidColor(AcceptedGreenMid)
                                            ),
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("finish_multi_angle_button")
                                        ) {
                                            Text(
                                                text = String.format(
                                                    strings.finishMultiAngleButton,
                                                    capturedPoses.size
                                                ),
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Button(
                                        onClick = performManualStepCapture,
                                        enabled = manualCaptureEnabled,
                                        shape = RoundedCornerShape(50),
                                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryViolet),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("capture_step_button")
                                    ) {
                                        Text(strings.captureStepNowButton, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
