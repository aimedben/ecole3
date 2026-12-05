package com.example

import com.example.attendance.AttendanceSyncQueueDao
import com.example.attendance.AttendanceSyncWorker
import com.example.attendance.RemoteAttendanceDispatcher
import com.example.camera.CameraFrameMetrics
import com.example.data.local.AppSettings
import com.example.data.local.entity.AttendanceEntity
import com.example.data.local.entity.StudentEntity
import com.example.data.security.BiometricCryptoManager
import com.example.data.security.BiometricKeyProvider
import com.example.face.AmbientBehaviorAnalyzer
import com.example.face.AmbientFrameSample
import com.example.face.AmbientMoodCue
import com.example.face.EnrollmentPoseStep
import com.example.face.FaceGeometryInput
import com.example.face.FaceMatcher
import com.example.face.FaceQualityAnalyzer
import com.example.face.FaceStabilityTracker
import com.example.face.FrameSignalMetrics
import com.example.face.MatchDecision
import com.example.face.QualityIssue
import com.example.face.ScannerState
import com.example.metrics.LatencyStage
import com.example.metrics.PerformanceMetricsTracker
import com.example.ui.i18n.ArabicStrings
import com.example.ui.i18n.EnglishStrings
import com.example.ui.i18n.FrenchStrings
import com.example.ui.i18n.localizedInstruction
import com.example.ui.i18n.localizedMessage
import com.example.ui.i18n.localizedTitle
import com.example.vision.ArabicPronunciationLexicon
import com.example.vision.FaceRecognitionEngine
import com.example.vision.VoiceAssistantPlayer
import com.example.vision.VoiceCandidateDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

private class CountingTestKeyProvider : BiometricKeyProvider {
    private val key: SecretKey = SecretKeySpec(ByteArray(32) { i -> (i * 11 + 5).toByte() }, "AES")
    var keyFetchCount: Int = 0
        private set

    override fun getOrCreateMasterKey(): SecretKey {
        keyFetchCount++
        return key
    }
}

class BiometricScannerUnitTest {

    private val analyzer = FaceQualityAnalyzer()

    private fun idealGeometry(
        centerX: Float = 0.50f,
        centerY: Float = 0.48f,
        width: Float = 0.42f,
        height: Float = 0.46f,
        yaw: Float = 1.5f,
        pitch: Float = -1.0f,
        roll: Float = 0.8f,
        hasLeftEye: Boolean = true,
        hasRightEye: Boolean = true,
        hasNose: Boolean = true,
        hasMouth: Boolean = true,
        trackingId: Int? = 42
    ): FaceGeometryInput {
        val halfW = width * 0.5f
        val halfH = height * 0.5f
        return FaceGeometryInput(
            normalizedLeft = (centerX - halfW).coerceIn(0f, 1f),
            normalizedTop = (centerY - halfH).coerceIn(0f, 1f),
            normalizedRight = (centerX + halfW).coerceIn(0f, 1f),
            normalizedBottom = (centerY + halfH).coerceIn(0f, 1f),
            yaw = yaw,
            pitch = pitch,
            roll = roll,
            hasLeftEye = hasLeftEye,
            hasRightEye = hasRightEye,
            hasNose = hasNose,
            hasMouth = hasMouth,
            trackingId = trackingId
        )
    }

    private fun goodSignal(): FrameSignalMetrics = FrameSignalMetrics(
        meanLuma = 132f,
        lumaStdDev = 28f,
        sharpnessScore = 34f
    )

    @Test
    fun faceQualityAnalyzer_rejectsAllFailureModesAndAcceptsOptimalFace() {
        val noFace = analyzer.evaluate(emptyList(), goodSignal())
        assertEquals(ScannerState.NO_FACE, noFace.state)
        assertEquals(QualityIssue.NO_FACE, noFace.issue)
        assertFalse(noFace.isAcceptable)

        val multiFace = analyzer.evaluate(listOf(idealGeometry(), idealGeometry(trackingId = 43)), goodSignal())
        assertEquals(ScannerState.MULTIPLE_FACES, multiFace.state)
        assertEquals(QualityIssue.MULTIPLE_FACES, multiFace.issue)
        assertFalse(multiFace.isAcceptable)

        val dark = analyzer.evaluate(listOf(idealGeometry()), goodSignal().copy(meanLuma = 18f))
        assertEquals(ScannerState.ALIGNING, dark.state)
        assertEquals(QualityIssue.LOW_LIGHT, dark.issue)
        assertFalse(dark.isAcceptable)

        val overExposed = analyzer.evaluate(listOf(idealGeometry()), goodSignal().copy(meanLuma = 250f))
        assertEquals(QualityIssue.LOW_LIGHT, overExposed.issue)

        // Genuine heavy motion blur is still rejected, while realistic front-camera sharpness (e.g. 5.2) passes cleanly
        val blurry = analyzer.evaluate(listOf(idealGeometry()), goodSignal().copy(sharpnessScore = 2.8f))
        assertEquals(QualityIssue.BLURRY, blurry.issue)
        assertFalse(blurry.isAcceptable)

        val frontCamIndoor = analyzer.evaluate(listOf(idealGeometry()), goodSignal().copy(sharpnessScore = 5.2f))
        assertTrue("Front camera indoor sharpness must not trigger false blur", frontCamIndoor.isAcceptable)

        val flatSpoof = analyzer.evaluate(listOf(idealGeometry()), goodSignal().copy(lumaStdDev = 2.5f))
        assertEquals(QualityIssue.SPOOF_SUSPECTED, flatSpoof.issue)
        assertFalse(flatSpoof.isAcceptable)

        val tooFar = analyzer.evaluate(listOf(idealGeometry(width = 0.12f, height = 0.14f)), goodSignal())
        assertEquals(QualityIssue.TOO_FAR, tooFar.issue)

        val tooClose = analyzer.evaluate(listOf(idealGeometry(width = 0.86f, height = 0.88f)), goodSignal())
        assertEquals(QualityIssue.TOO_CLOSE, tooClose.issue)

        val offCenter = analyzer.evaluate(listOf(idealGeometry(centerX = 0.14f)), goodSignal())
        assertEquals(QualityIssue.OFF_CENTER, offCenter.issue)

        val badYaw = analyzer.evaluate(listOf(idealGeometry(yaw = 21f)), goodSignal())
        assertEquals(QualityIssue.LOOK_STRAIGHT, badYaw.issue)

        val badPitch = analyzer.evaluate(listOf(idealGeometry(pitch = -19f)), goodSignal())
        assertEquals(QualityIssue.PITCH_HEAD, badPitch.issue)

        val badRoll = analyzer.evaluate(listOf(idealGeometry(roll = 16f)), goodSignal())
        assertEquals(QualityIssue.TILT_HEAD, badRoll.issue)

        val occluded = analyzer.evaluate(listOf(idealGeometry(hasMouth = false)), goodSignal())
        assertEquals(QualityIssue.OCCLUDED_LANDMARKS, occluded.issue)

        val optimal = analyzer.evaluate(listOf(idealGeometry()), goodSignal())
        assertEquals(ScannerState.STABILIZING, optimal.state)
        assertEquals(QualityIssue.NONE, optimal.issue)
        assertTrue(optimal.isAcceptable)
    }

    @Test
    fun cameraFrameMetrics_distinguishesDarkFlatAndSharpTexturedYuvFrames() {
        val w = 64
        val h = 64

        val dark = ByteArray(w * h) { 12.toByte() }
        val darkMetrics = CameraFrameMetrics.analyzeYByteArray(dark, w, h)
        assertTrue(darkMetrics.meanLuma < 20f)
        assertEquals(0f, darkMetrics.lumaStdDev, 0.01f)
        assertEquals(0f, darkMetrics.sharpnessScore, 0.01f)

        val flatBright = ByteArray(w * h) { 140.toByte() }
        val flatMetrics = CameraFrameMetrics.analyzeYByteArray(flatBright, w, h)
        assertEquals(140f, flatMetrics.meanLuma, 0.1f)
        assertEquals(0f, flatMetrics.lumaStdDev, 0.01f)
        assertEquals(0f, flatMetrics.sharpnessScore, 0.01f)

        val sharpPattern = ByteArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val base = if (((x / 4) + (y / 4)) % 2 == 0) 95 else 185
            val edge = if ((x + y) % 2 == 0) -25 else 25
            (base + edge).toByte()
        }
        val sharpMetrics = CameraFrameMetrics.analyzeYByteArray(sharpPattern, w, h)
        assertTrue("Expected balanced luminance", sharpMetrics.meanLuma in 80f..190f)
        assertTrue("Expected rich texture stdDev", sharpMetrics.lumaStdDev > 20f)
        assertTrue("Expected high Laplacian sharpness", sharpMetrics.sharpnessScore > 20f)
    }

    @Test
    fun faceStabilityTracker_gatesCaptureOnConsecutiveFramesCooldownAndReset() {
        val tracker = FaceStabilityTracker(
            requiredStableFrames = 4,
            captureCooldownMs = 2000L
        )
        val okEval = analyzer.evaluate(listOf(idealGeometry()), goodSignal())

        // Motion jump resets streak
        val f1 = tracker.onQualityEvaluated(okEval, nowMs = 1000L)
        assertEquals(ScannerState.STABILIZING, f1.state)
        assertFalse(f1.shouldTriggerCapture)

        val movedEval = analyzer.evaluate(listOf(idealGeometry(centerX = 0.62f)), goodSignal())
        val fJump = tracker.onQualityEvaluated(movedEval, nowMs = 1075L)
        assertEquals(ScannerState.STABILIZING, fJump.state)
        assertEquals(QualityIssue.UNSTABLE, fJump.issue)
        assertFalse(fJump.shouldTriggerCapture)

        // 4 stable frames (counting from movedEval as frame 1)
        val stable2 = tracker.onQualityEvaluated(movedEval, nowMs = 1150L)
        assertEquals(0.50f, stable2.progress, 0.01f)
        assertFalse(stable2.shouldTriggerCapture)

        val stable3 = tracker.onQualityEvaluated(movedEval, nowMs = 1225L)
        assertEquals(0.75f, stable3.progress, 0.01f)
        assertFalse(stable3.shouldTriggerCapture)

        val ready = tracker.onQualityEvaluated(movedEval, nowMs = 1300L)
        assertEquals(ScannerState.READY, ready.state)
        assertEquals(1.0f, ready.progress, 0.01f)
        assertTrue(ready.shouldTriggerCapture)
        assertTrue(tracker.consumeStabilizationDurationMs(1300L) >= 200L)

        // Subsequent frame while capture is pending must NOT re-trigger
        val whileCapturing = tracker.onQualityEvaluated(movedEval, nowMs = 1380L)
        assertEquals(ScannerState.CAPTURING, whileCapturing.state)
        assertFalse(whileCapturing.shouldTriggerCapture)

        tracker.completeCaptureCycle()

        // Within cooldown (lastTrigger=1300, cooldown=2000 -> blocked until 3300): reset preserves cooldown
        tracker.reset(clearCooldown = false)
        repeat(5) { step ->
            val res = tracker.onQualityEvaluated(okEval, nowMs = 1500L + step * 75L)
            assertFalse("Cooldown must block rapid repeated triggers", res.shouldTriggerCapture)
        }

        // After cooldown expires, 4 stable frames trigger once
        tracker.reset(clearCooldown = false)
        var triggeredAfterCooldown = false
        for (step in 0 until 4) {
            val res = tracker.onQualityEvaluated(okEval, nowMs = 3400L + step * 75L)
            if (res.shouldTriggerCapture) {
                triggeredAfterCooldown = true
            }
        }
        assertTrue(triggeredAfterCooldown)
    }

    @Test
    fun faceMatcher_handlesKnownUnknownAmbiguousConsentAndCacheHits() {
        val keyProvider = CountingTestKeyProvider()
        val crypto = BiometricCryptoManager(keyProvider)
        val matcher = FaceMatcher(
            cryptoManager = crypto,
            modelVersion = FaceRecognitionEngine.MODEL_VERSION,
            embeddingDimension = FaceRecognitionEngine.EMBEDDING_DIMENSION,
            minConfidenceMargin = 0.02f
        )

        val vecA = FloatArray(FaceRecognitionEngine.EMBEDDING_DIMENSION).apply { this[0] = 1f }
        val vecB = FloatArray(FaceRecognitionEngine.EMBEDDING_DIMENSION).apply {
            this[0] = 0.80f
            this[1] = 0.60f
        }
        val vecCNoConsent = FloatArray(FaceRecognitionEngine.EMBEDDING_DIMENSION).apply { this[2] = 1f }

        val stuA = StudentEntity(
            id = 10,
            fullName = "Inès Benali",
            className = "CP A",
            badgeCode = "H-10",
            encryptedFaceEmbedding = crypto.encryptEmbedding(vecA),
            embeddingModelVersion = FaceRecognitionEngine.MODEL_VERSION,
            embeddingDimension = FaceRecognitionEngine.EMBEDDING_DIMENSION,
            biometricConsent = true,
            faceEnrolledAt = 1_700_000_000L
        )
        val stuB = StudentEntity(
            id = 11,
            fullName = "Yanis Bouchareb",
            className = "CP A",
            badgeCode = "H-11",
            encryptedFaceEmbedding = crypto.encryptEmbedding(vecB),
            embeddingModelVersion = FaceRecognitionEngine.MODEL_VERSION,
            embeddingDimension = FaceRecognitionEngine.EMBEDDING_DIMENSION,
            biometricConsent = true,
            faceEnrolledAt = 1_700_000_000L
        )
        val stuC = StudentEntity(
            id = 12,
            fullName = "No Consent",
            className = "CP A",
            badgeCode = "H-12",
            encryptedFaceEmbedding = crypto.encryptEmbedding(vecCNoConsent),
            embeddingModelVersion = FaceRecognitionEngine.MODEL_VERSION,
            embeddingDimension = FaceRecognitionEngine.EMBEDDING_DIMENSION,
            biometricConsent = false,
            faceEnrolledAt = 1_700_000_000L
        )
        val roster = listOf(stuA, stuB, stuC)

        matcher.warmUp(roster, requireConsent = true)
        val fetchesAfterWarmup = keyProvider.keyFetchCount

        // Known student match (uses warm cache without extra Keystore decrypts)
        val probeA = FloatArray(FaceRecognitionEngine.EMBEDDING_DIMENSION).apply {
            this[0] = 0.99f
            this[1] = 0.02f
        }
        val matchA = matcher.match(probeA, roster, threshold = 0.72f, requireConsent = true)
        assertTrue(matchA is MatchDecision.Matched)
        assertEquals(10, (matchA as MatchDecision.Matched).student.id)
        assertEquals("Cache must eliminate repeated decrypts", fetchesAfterWarmup, keyProvider.keyFetchCount)

        // Unknown orthogonal probe
        val probeUnknown = FloatArray(FaceRecognitionEngine.EMBEDDING_DIMENSION).apply { this[15] = 1f }
        val unknownRes = matcher.match(probeUnknown, roster, threshold = 0.72f, requireConsent = true)
        assertTrue(unknownRes is MatchDecision.Unknown)

        // Withdrawn consent must be ignored
        val probeC = vecCNoConsent.copyOf()
        val blockedConsentRes = matcher.match(probeC, roster, threshold = 0.72f, requireConsent = true)
        assertTrue(blockedConsentRes is MatchDecision.Unknown)

        // Ambiguous runner-up close to threshold
        // Halfway vector between vecA(1,0) and vecB(0.8,0.6) tilted slightly toward orthogonal so both ~0.74
        val ambiguousProbe = FloatArray(FaceRecognitionEngine.EMBEDDING_DIMENSION).apply {
            this[0] = 0.72f
            this[1] = 0.24f
            this[5] = 0.65f
        }
        val ambiguousRes = matcher.match(ambiguousProbe, listOf(stuA, stuB), threshold = 0.72f, requireConsent = true)
        assertTrue("Close runner-up near threshold should be Uncertain", ambiguousRes is MatchDecision.Uncertain)

        // Invalidate cache forces fresh decrypt on next match
        matcher.invalidateAll()
        matcher.match(probeA, roster, threshold = 0.72f, requireConsent = true)
        assertTrue(keyProvider.keyFetchCount > fetchesAfterWarmup)
    }

    @Test
    fun attendanceSyncWorker_retriesOfflineFailuresAndMarksSyncedOnRecovery() = runBlocking {
        val tracker = PerformanceMetricsTracker()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val rows = mutableListOf(
                AttendanceEntity(
                    id = 1,
                    studentId = 10,
                    studentName = "Inès Benali",
                    className = "CP A",
                    dateKey = "2026-12-04",
                    timestampMillis = 1_796_400_000_000L,
                    timeFormatted = "12:01",
                    syncStatus = AttendanceEntity.SYNC_STATUS_PENDING,
                    syncAttempts = 0
                )
            )
            val dao = object : AttendanceSyncQueueDao {
                override suspend fun loadPending(maxAttempts: Int): List<AttendanceEntity> =
                    rows.filter { it.syncStatus == AttendanceEntity.SYNC_STATUS_PENDING && it.syncAttempts < maxAttempts }

                override suspend fun markSyncResult(id: Int, syncStatus: String, syncAttempts: Int) {
                    val idx = rows.indexOfFirst { it.id == id }
                    if (idx >= 0) {
                        rows[idx] = rows[idx].copy(syncStatus = syncStatus, syncAttempts = syncAttempts)
                    }
                }
            }

            var isOnline = false
            val worker = AttendanceSyncWorker(
                queueDao = dao,
                dispatcher = RemoteAttendanceDispatcher { isOnline },
                metricsTracker = tracker,
                scope = scope,
                maxAttempts = 3
            )

            // 1. Offline attempt fails and increments attempt counter while remaining PENDING
            val offlineReport = worker.flushPendingOnce()
            assertEquals(1, offlineReport.processedCount)
            assertEquals(0, offlineReport.syncedCount)
            assertEquals(1, offlineReport.failedCount)
            assertEquals(AttendanceEntity.SYNC_STATUS_PENDING, rows[0].syncStatus)
            assertEquals(1, rows[0].syncAttempts)

            // 2. Network returns -> flushes cleanly to SYNCED & records telemetry
            isOnline = true
            val onlineReport = worker.flushPendingOnce()
            assertEquals(1, onlineReport.processedCount)
            assertEquals(1, onlineReport.syncedCount)
            assertEquals(0, onlineReport.failedCount)
            assertEquals(AttendanceEntity.SYNC_STATUS_SYNCED, rows[0].syncStatus)
            assertEquals(2, rows[0].syncAttempts)
            assertEquals(1, tracker.currentSnapshot().statsFor(LatencyStage.BACKGROUND_SYNC).sampleCount)

            // 3. Distinct eventUids prevent collision
            val e1 = AttendanceEntity(studentId = 1, studentName = "A", className = "CP", dateKey = "2026-12-04", timestampMillis = 1L, timeFormatted = "12:00")
            val e2 = AttendanceEntity(studentId = 1, studentName = "A", className = "CP", dateKey = "2026-12-04", timestampMillis = 2L, timeFormatted = "12:00")
            assertNotEquals(e1.eventUid, e2.eventUid)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun performanceMetricsTracker_computesExactP50AndP95AndI18nCoversAllScannerStates() {
        val tracker = PerformanceMetricsTracker()
        val samples = (1L..20L).map { it * 10L } // 10, 20, ..., 200
        samples.forEach { tracker.recordDuration(LatencyStage.TOTAL_CHECKIN, it) }

        val stats = tracker.currentSnapshot().statsFor(LatencyStage.TOTAL_CHECKIN)
        assertEquals(20, stats.sampleCount)
        assertEquals(100L, stats.medianMs) // ceil(0.50 * 20) = 10th item = 100
        assertEquals(190L, stats.p95Ms)    // ceil(0.95 * 20) = 19th item = 190
        assertEquals(10L, stats.minMs)
        assertEquals(200L, stats.maxMs)

        tracker.reset()
        assertEquals(0, tracker.currentSnapshot().statsFor(LatencyStage.TOTAL_CHECKIN).sampleCount)

        // All ScannerState & QualityIssue localizations across FR, AR, EN
        ScannerState.entries.forEach { state ->
            assertTrue(state.localizedMessage(FrenchStrings, QualityIssue.TOO_FAR).isNotBlank())
            assertTrue(state.localizedMessage(ArabicStrings, QualityIssue.TOO_FAR).isNotBlank())
            assertTrue(state.localizedMessage(EnglishStrings, QualityIssue.TOO_FAR).isNotBlank())
        }
        QualityIssue.entries.forEach { issue ->
            assertTrue(issue.localizedMessage(FrenchStrings).isNotBlank())
            assertTrue(issue.localizedMessage(ArabicStrings).isNotBlank())
            assertTrue(issue.localizedMessage(EnglishStrings).isNotBlank())
        }
        EnrollmentPoseStep.entries.forEach { step ->
            assertTrue(step.localizedTitle(FrenchStrings).isNotBlank())
            assertTrue(step.localizedTitle(ArabicStrings).isNotBlank())
            assertTrue(step.localizedTitle(EnglishStrings).isNotBlank())
            assertTrue(step.localizedInstruction(FrenchStrings).isNotBlank())
            assertTrue(step.localizedInstruction(ArabicStrings).isNotBlank())
            assertTrue(step.localizedInstruction(EnglishStrings).isNotBlank())
        }
    }

    @Test
    fun multiAnglePoseEvaluationAndDescriptorFusion_coversThreePositionsFrontLeftRight() {
        val sig = goodSignal()
        val frontCamSoftSideSignal = FrameSignalMetrics(
            meanLuma = 115f,
            lumaStdDev = 18f,
            sharpnessScore = 3.8f
        )

        // 1. FRONT requires upright balanced yaw/pitch
        val frontOk = analyzer.evaluatePoseStep(
            faces = listOf(idealGeometry(yaw = 2f, pitch = -2f, hasMouth = false)),
            targetStep = EnrollmentPoseStep.FRONT,
            mirrorX = true,
            signal = sig
        )
        assertTrue(frontOk.isAcceptable)
        assertEquals(EnrollmentPoseStep.FRONT, frontOk.matchedPoseStep)

        // 2. LEFT & RIGHT side turns via mirrored nose offset & yaw (even with soft front-cam side texture)
        val leftTurn = analyzer.evaluatePoseStep(
            faces = listOf(
                idealGeometry(yaw = 22f, pitch = 2f, hasLeftEye = false).copy(
                    normalizedNoseOffsetX = 0.14f // inverted to -0.14f in mirrored preview -> LEFT
                )
            ),
            targetStep = EnrollmentPoseStep.LEFT,
            mirrorX = true,
            signal = frontCamSoftSideSignal,
            candidateSteps = setOf(EnrollmentPoseStep.LEFT, EnrollmentPoseStep.RIGHT)
        )
        assertTrue(leftTurn.isAcceptable)
        assertEquals(EnrollmentPoseStep.LEFT, leftTurn.matchedPoseStep)

        val rightTurn = analyzer.evaluatePoseStep(
            faces = listOf(
                idealGeometry(yaw = -23f, pitch = -3f, hasRightEye = false).copy(
                    normalizedNoseOffsetX = -0.15f // inverted to +0.15f in mirrored preview -> RIGHT
                )
            ),
            targetStep = EnrollmentPoseStep.RIGHT,
            mirrorX = true,
            signal = frontCamSoftSideSignal,
            candidateSteps = setOf(EnrollmentPoseStep.LEFT, EnrollmentPoseStep.RIGHT)
        )
        assertTrue(rightTurn.isAcceptable)
        assertEquals(EnrollmentPoseStep.RIGHT, rightTurn.matchedPoseStep)

        // Mismatch returns directional guidance instead of accepting wrong step
        val wrongPose = analyzer.evaluatePoseStep(
            faces = listOf(idealGeometry(yaw = 0f, pitch = 0f)),
            targetStep = EnrollmentPoseStep.LEFT,
            mirrorX = true,
            signal = sig
        )
        assertFalse(wrongPose.isAcceptable)
        assertEquals(QualityIssue.POSE_TURN_LEFT, wrongPose.issue)

        // 3. 3-position descriptor fusion preserves 52-D unit norm and prioritizes FRONT
        assertEquals(3, EnrollmentPoseStep.entries.size)
        val engine = FaceRecognitionEngine(BiometricCryptoManager(CountingTestKeyProvider()))
        val frontVec = FloatArray(FaceRecognitionEngine.EMBEDDING_DIMENSION).apply { this[0] = 1f }
        val leftVec = FloatArray(FaceRecognitionEngine.EMBEDDING_DIMENSION).apply {
            this[0] = 0.90f
            this[1] = 0.43f
        }
        val rightVec = FloatArray(FaceRecognitionEngine.EMBEDDING_DIMENSION).apply {
            this[0] = 0.90f
            this[1] = -0.43f
        }

        val fused = engine.fuseMultiAngleDescriptors(
            mapOf(
                EnrollmentPoseStep.FRONT to frontVec,
                EnrollmentPoseStep.LEFT to leftVec,
                EnrollmentPoseStep.RIGHT to rightVec
            )
        )
        assertEquals(FaceRecognitionEngine.EMBEDDING_DIMENSION, fused.size)
        val normSq = fused.sumOf { (it * it).toDouble() }
        assertEquals(1.0, normSq, 0.001)
        assertTrue(engine.cosineSimilarity(fused, frontVec) > 0.99f)
    }

    @Test
    fun faceMatcher_handlesTwoThousandEnrolledStudentsWithZeroExtraDecrypts() {
        val keyProvider = CountingTestKeyProvider()
        val crypto = BiometricCryptoManager(keyProvider)
        val matcher = FaceMatcher(
            cryptoManager = crypto,
            modelVersion = FaceRecognitionEngine.MODEL_VERSION,
            embeddingDimension = FaceRecognitionEngine.EMBEDDING_DIMENSION
        )

        val dim = FaceRecognitionEngine.EMBEDDING_DIMENSION
        fun makeUniqueVec(idx: Int): FloatArray = FloatArray(dim).apply {
            this[idx % dim] = 1f
            this[(idx / dim) % dim] += 0.65f
            this[(idx * 7 + 3) % dim] += 0.35f + (idx % 13) * 0.03f
            this[(idx * 13 + 19) % dim] += 0.25f + ((idx / 13) % 17) * 0.025f
        }
        val roster = (1..2000).map { idx ->
            val vec = makeUniqueVec(idx)
            StudentEntity(
                id = idx,
                studentUid = StudentEntity.generateNumericReferenceId(
                    gender = if (idx % 2 == 0) "M" else "F",
                    seedIndex = idx
                ),
                fullName = "Student $idx",
                className = "1AM ${(idx % 6) + 1}",
                badgeCode = "B-$idx",
                encryptedFaceEmbedding = crypto.encryptEmbedding(vec),
                embeddingModelVersion = FaceRecognitionEngine.MODEL_VERSION,
                embeddingDimension = dim,
                biometricConsent = true,
                faceEnrolledAt = 1_700_000_000L
            )
        }

        matcher.warmUp(roster, requireConsent = true)
        val fetchesAfterWarmup = keyProvider.keyFetchCount

        val targetIdx = 1337
        val probe = makeUniqueVec(targetIdx)
        val startNs = System.nanoTime()
        val decision = matcher.match(probe, roster, threshold = 0.72f, requireConsent = true)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertTrue(decision is MatchDecision.Matched)
        assertEquals(targetIdx, (decision as MatchDecision.Matched).student.id)
        assertEquals(fetchesAfterWarmup, keyProvider.keyFetchCount)
        assertTrue("2,000-student match took ${elapsedMs}ms", elapsedMs < 250L)
    }

    @Test
    fun ambientBehaviorAnalyzer_detectsLaughingAndRestlessWithStrictCooldown() {
        val analyzer = AmbientBehaviorAnalyzer(cooldownMs = 7_000L)

        fun sample(
            ts: Long,
            smile: Float? = 0.1f,
            unstable: Boolean = false,
            cx: Float = 0.5f,
            yaw: Float = 0f
        ) = AmbientFrameSample(
            centerX = cx,
            centerY = 0.5f,
            widthRatio = 0.42f,
            heightRatio = 0.52f,
            yaw = yaw,
            pitch = 0f,
            roll = 0f,
            smilingProbability = smile,
            isUnstable = unstable,
            trackingId = 7,
            timestampMs = ts
        )

        // Single smiling frame must NOT trigger
        assertEquals(null, analyzer.evaluate(sample(ts = 1_000L, smile = 0.80f)))
        assertEquals(null, analyzer.evaluate(sample(ts = 1_050L, smile = 0.81f)))
        // Sustained laughing triggers LAUGHING
        assertEquals(AmbientMoodCue.LAUGHING, analyzer.evaluate(sample(ts = 1_100L, smile = 0.82f)))

        // Strict cooldown blocks triggers within 7,000 ms (even across NO_FACE resets)
        assertEquals(null, analyzer.evaluate(null))
        assertEquals(null, analyzer.evaluate(sample(ts = 4_000L, smile = 0.95f)))
        assertEquals(null, analyzer.evaluate(sample(ts = 4_050L, smile = 0.95f)))
        assertEquals(null, analyzer.evaluate(sample(ts = 4_100L, smile = 0.95f)))

        // After cooldown (>= 7,000 ms) consecutive agitation triggers RESTLESS
        assertEquals(null, analyzer.evaluate(sample(ts = 8_200L, unstable = true, yaw = 12f)))
        assertEquals(null, analyzer.evaluate(sample(ts = 8_250L, unstable = true, yaw = -14f)))
        assertEquals(null, analyzer.evaluate(sample(ts = 8_300L, unstable = true, yaw = 15f)))
        assertEquals(AmbientMoodCue.RESTLESS, analyzer.evaluate(sample(ts = 8_350L, unstable = true, yaw = -11f)))
    }

    @Test
    fun voiceAssistantPlayer_buildsAlreadyCheckedInAndAmbientPhrasesInFrenchAndArabic() {
        assertEquals("Déjà pointé", VoiceAssistantPlayer.buildAlreadyCheckedInPhrase("FR"))
        assertEquals("مُسَجَّل مْسَبَّقاً", VoiceAssistantPlayer.buildAlreadyCheckedInPhrase("AR"))

        val laughFr = VoiceAssistantPlayer.selectAmbientPhrase(AmbientMoodCue.LAUGHING, "FR", 0)
        val laughAr = VoiceAssistantPlayer.selectAmbientPhrase(AmbientMoodCue.LAUGHING, "AR", 0)
        val restlessFr = VoiceAssistantPlayer.selectAmbientPhrase(AmbientMoodCue.RESTLESS, "FR", 0)
        val restlessAr = VoiceAssistantPlayer.selectAmbientPhrase(AmbientMoodCue.RESTLESS, "AR", 0)

        assertTrue(laughFr.contains("rigoler", ignoreCase = true))
        assertTrue(VoiceAssistantPlayer.containsArabicScript(laughAr))
        assertTrue(restlessFr.isNotBlank())
        assertTrue(VoiceAssistantPlayer.containsArabicScript(restlessAr))

        val defaults = AppSettings()
        assertTrue(defaults.ambientVoiceEnabled)
        assertEquals("FR", defaults.ambientVoiceLanguage)
    }

    @Test
    fun arabicPronunciationLexicon_enforcesHarakatSsmlIpaAndCustomRules() {
        val lexicon = ArabicPronunciationLexicon()

        // Exact vocalization eliminates fatha/kasra ambiguity for both unvocalized & tanwin forms
        assertEquals("مُسَجَّل مْسَبَّقاً", lexicon.applyVocalizedLexicon("مسجل مسبقا"))
        assertEquals("مُسَجَّل مْسَبَّقاً", lexicon.applyVocalizedLexicon("مسجل مسبقاً"))
        assertEquals("مَرْحَبًا، إيناس بن علي", lexicon.applyVocalizedLexicon("مرحباً، إيناس بن علي"))

        // Valid W3C SSML starting with <speak> and wrapping IPA + exact harakats
        val ssmlAlready = lexicon.buildArabicSsml("مسجل مسبقا", "ar-XA")
        assertTrue(ssmlAlready.startsWith("<speak>"))
        assertTrue(ssmlAlready.endsWith("</speak>"))
        assertTrue(ssmlAlready.contains("<lang xml:lang=\"ar-XA\">"))
        assertTrue(ssmlAlready.contains("<phoneme alphabet=\"ipa\" ph=\"mu.sadʒ.dʒal msab.ba.qan\">"))
        assertTrue(ssmlAlready.contains("مُسَجَّل مْسَبَّقاً</phoneme>"))

        // Ambient phrase preserves exclamation mark and includes explicit IPA + vocalized Arabic
        val ssmlLaugh = lexicon.buildArabicSsml("لا تضحك، توقف عن الضحك !", "ar-SA")
        assertTrue(ssmlLaugh.contains("<lang xml:lang=\"ar-SA\">"))
        assertTrue(ssmlLaugh.contains("<phoneme alphabet=\"ipa\""))
        assertTrue(ssmlLaugh.contains("لَا تَضْحَكْ، تَوَقَّفْ عَنِ الضَّحِكِ!</phoneme>"))

        // Runtime pronunciation lexicon override injects domain terms on the fly
        lexicon.registerPronunciationRule(
            term = "فطور الصباح",
            vocalized = "فُطُورُ الصَّبَاحِ",
            ipa = "fu.tˤuː.ru sˤ.sˤa.baː.ħi"
        )
        assertEquals("فُطُورُ الصَّبَاحِ", lexicon.applyVocalizedLexicon("فطور الصباح"))
        val customSsml = lexicon.buildArabicSsml("فطور الصباح", "ar-XA")
        assertTrue(customSsml.contains("ph=\"fu.tˤuː.ru sˤ.sˤa.baː.ħi\""))
        assertTrue(customSsml.contains("فُطُورُ الصَّبَاحِ"))

        assertTrue(VoiceAssistantPlayer.supportsSsmlEngine(VoiceAssistantPlayer.GOOGLE_TTS_PACKAGE))
        assertFalse(VoiceAssistantPlayer.supportsSsmlEngine("org.espeak.unknown"))
    }

    @Test
    fun arabicVoiceSelector_prioritizesHighFidelityLocaleAndNetworkWithOfflineFallback() {
        val candidates = listOf(
            VoiceCandidateDescriptor(
                id = "ar-eg-local-normal",
                localeTag = "ar-EG",
                quality = 300,
                latency = 100,
                isNetworkRequired = false,
                isInstalled = true
            ),
            VoiceCandidateDescriptor(
                id = "ar-sa-local-high",
                localeTag = "ar-SA",
                quality = 400,
                latency = 120,
                isNetworkRequired = false,
                isInstalled = true
            ),
            VoiceCandidateDescriptor(
                id = "ar-xa-network-very-high",
                localeTag = "ar-XA",
                quality = 500,
                latency = 200,
                isNetworkRequired = true,
                isInstalled = true
            ),
            VoiceCandidateDescriptor(
                id = "ar-xa-local-high",
                localeTag = "ar-XA",
                quality = 400,
                latency = 110,
                isNetworkRequired = false,
                isInstalled = true
            ),
            VoiceCandidateDescriptor(
                id = "ar-xa-not-installed",
                localeTag = "ar-XA",
                quality = 500,
                latency = 90,
                isNetworkRequired = false,
                isInstalled = false
            )
        )

        val (onlinePrimary, onlineOfflineFallback) = ArabicPronunciationLexicon.selectPrimaryAndOfflineVoices(
            candidates = candidates,
            langPrefix = "ar",
            preferredTags = ArabicPronunciationLexicon.HIGH_FIDELITY_ARABIC_TAGS,
            networkAvailable = true
        )
        assertEquals("ar-xa-network-very-high", onlinePrimary?.id)
        assertEquals("ar-xa-local-high", onlineOfflineFallback?.id)

        // When device goes offline, transparent fallback picks installed high-quality ar-XA voice
        val (offlinePrimary, offlineBackup) = ArabicPronunciationLexicon.selectPrimaryAndOfflineVoices(
            candidates = candidates,
            langPrefix = "ar",
            preferredTags = ArabicPronunciationLexicon.HIGH_FIDELITY_ARABIC_TAGS,
            networkAvailable = false
        )
        assertEquals("ar-xa-local-high", offlinePrimary?.id)
        assertEquals("ar-xa-local-high", offlineBackup?.id)
    }
}
