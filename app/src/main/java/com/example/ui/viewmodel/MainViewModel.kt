package com.example.ui.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.attendance.AttendanceManager
import com.example.attendance.AttendanceSyncQueueDao
import com.example.attendance.AttendanceSyncWorker
import com.example.attendance.RemoteAttendanceDispatcher
import com.example.cast.CastConnectionState
import com.example.cast.DiscoveredTvDevice
import com.example.cast.HorizonTvReceiverServer
import com.example.cast.StudentPhotoMemoryCache
import com.example.cast.TvCastEvent
import com.example.cast.TvCastManager
import com.example.cast.TvDisplaySnapshot
import com.example.data.local.AppDatabase
import com.example.data.local.AppSettings
import com.example.data.local.DbImportMode
import com.example.data.local.DecodedFaceVectorRecord
import com.example.data.local.DualDatabaseStorage
import com.example.data.local.DualDbImportResult
import com.example.data.local.DualDbUploadInspection
import com.example.data.local.MealPhotoStorage
import com.example.data.local.ParsedFacesDb
import com.example.data.local.ProfilePhotoStorage
import com.example.data.local.SettingsStore
import com.example.data.local.VectorMatchReason
import com.example.data.local.entity.AttendanceEntity
import com.example.data.local.entity.CustomMealItemEntity
import com.example.data.local.entity.MealPlanEntity
import com.example.data.local.entity.SchoolClassEntity
import com.example.data.local.entity.StudentEntity
import com.example.data.repository.CanteenRepository
import com.example.data.repository.CheckInOutcome
import com.example.data.repository.LocalBackupSummary
import com.example.data.security.ArchiveInspectionResult
import com.example.data.security.EncryptedArchivePayload
import com.example.face.AmbientMoodCue
import com.example.face.MatchDecision
import com.example.face.QualityIssue
import com.example.face.ScannerState
import com.example.face.ScannerUiSnapshot
import com.example.metrics.LatencyStage
import com.example.metrics.PerformanceMetricsTracker
import com.example.metrics.PerformanceSnapshot
import com.example.security.ConsentManager
import com.example.ui.i18n.HorizonStrings
import com.example.ui.i18n.stringsForLanguage
import com.example.vision.DetectedFaceBox
import com.example.vision.FaceRecognitionEngine
import com.example.vision.SoundFeedbackPlayer
import com.example.vision.VoiceAssistantPlayer
import com.example.vision.VoiceAvailability
import com.example.vision.VoiceSpeechPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

sealed interface CheckInScreenState {
    data object Detecting : CheckInScreenState
    data class Accepted(
        val student: StudentEntity,
        val record: AttendanceEntity,
        val countdownSeconds: Int
    ) : CheckInScreenState

    data class AlreadyCheckedIn(
        val student: StudentEntity,
        val existingRecord: AttendanceEntity,
        val countdownSeconds: Int
    ) : CheckInScreenState

    data class Unknown(
        val countdownSeconds: Int
    ) : CheckInScreenState
}

data class DailyTrendPoint(
    val dayLabel: String,
    val count: Int
)

data class ClassShareSlice(
    val level: String,
    val count: Int,
    val percentage: Int,
    val colorHex: Long
)

data class HistorySummary(
    val dateKey: String,
    val presentCount: Int,
    val absentCount: Int,
    val attendanceRatePercent: Int,
    val rows: List<HistoryRow>
)

data class HistoryRow(
    val student: StudentEntity,
    val isPresent: Boolean,
    val timeFormatted: String?,
    val method: String?
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val database = AppDatabase.getInstance(application)
    private val settingsStore = SettingsStore(application)
    val repository = CanteenRepository(application, database, settingsStore)
    val faceEngine = FaceRecognitionEngine(repository.cryptoManager)
    val metricsTracker = PerformanceMetricsTracker()
    val consentManager = ConsentManager(repository)
    private val voicePlayer = VoiceAssistantPlayer(application)

    val tvCastManager = TvCastManager(application)
    val tvReceiverServer = HorizonTvReceiverServer(application)

    private val syncWorker = AttendanceSyncWorker(
        queueDao = object : AttendanceSyncQueueDao {
            override suspend fun loadPending(maxAttempts: Int): List<AttendanceEntity> =
                repository.getPendingSyncAttendances(maxAttempts)

            override suspend fun markSyncResult(id: Int, syncStatus: String, syncAttempts: Int) {
                repository.updateAttendanceSyncState(id, syncStatus, syncAttempts)
            }
        },
        dispatcher = RemoteAttendanceDispatcher { record ->
            // In local-first canteen architecture, mark synced cleanly once persisted & snapshot updated;
            // if a remote TV receiver is connected, Cast snapshot refresh happens asynchronously.
            tvCastManager.updateTvSnapshot(buildTvSnapshot(), pushToActiveCast = true)
            record.eventUid.isNotBlank()
        },
        metricsTracker = metricsTracker,
        scope = viewModelScope
    )

    private val attendanceManager = AttendanceManager(
        repository = repository,
        metricsTracker = metricsTracker,
        syncWorker = syncWorker
    )

    val castState: StateFlow<CastConnectionState> = tvCastManager.state
    val tvReceiverListening: StateFlow<Boolean> = tvReceiverServer.isListening
    val voiceAvailability: StateFlow<VoiceAvailability> = voicePlayer.availability
    val performanceSnapshot: StateFlow<PerformanceSnapshot> = metricsTracker.snapshot
    val pendingSyncCount: StateFlow<Int> = repository.pendingSyncCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val _dualDbUploadState = MutableStateFlow(DualDbUploadInspection())
    val dualDbUploadState: StateFlow<DualDbUploadInspection> = _dualDbUploadState.asStateFlow()

    private val initialSettings = repository.getFastInitialSettings()

    val settings: StateFlow<AppSettings> = repository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), initialSettings)

    val classes: StateFlow<List<SchoolClassEntity>> = repository.allClasses
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val students: StateFlow<List<StudentEntity>> = repository.allStudents
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allAttendance: StateFlow<List<AttendanceEntity>> = repository.allAttendance
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val weeklyMeals: StateFlow<List<MealPlanEntity>> = repository.weeklyMeals
        .map { meals ->
            if (meals.size >= MealPlanEntity.SCHOOL_DAY_INDICES.size) {
                meals
            } else {
                val byDay = meals.associateBy { it.dayIndex }
                MealPlanEntity.defaultWeekMeals().map { fallback ->
                    byDay[fallback.dayIndex] ?: fallback
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), MealPlanEntity.defaultWeekMeals())

    val customMealItems: StateFlow<List<CustomMealItemEntity>> = repository.customMealItems
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val todayKey: String
        get() = CanteenRepository.currentDateKey()

    val todayAttendance: StateFlow<List<AttendanceEntity>> =
        repository.observeAttendanceForDate(todayKey)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val latestTodayAttendance: StateFlow<AttendanceEntity?> =
        repository.observeLatestAttendanceForDate(todayKey)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _currentTime = MutableStateFlow(formatTimeNow())
    val currentTime: StateFlow<String> = _currentTime.asStateFlow()

    private val _currentShortDate = MutableStateFlow(formatShortDate(initialSettings.language))
    val currentShortDate: StateFlow<String> = _currentShortDate.asStateFlow()

    private val _currentFullDate = MutableStateFlow(formatFullDate(initialSettings.language))
    val currentFullDate: StateFlow<String> = _currentFullDate.asStateFlow()

    private val _checkInState = MutableStateFlow<CheckInScreenState>(CheckInScreenState.Detecting)
    val checkInState: StateFlow<CheckInScreenState> = _checkInState.asStateFlow()

    private val _isCameraScanningActive = MutableStateFlow(false)
    val isCameraScanningActive: StateFlow<Boolean> = _isCameraScanningActive.asStateFlow()

    private val _detectedFaceBoxes = MutableStateFlow<List<DetectedFaceBox>>(emptyList())
    val detectedFaceBoxes: StateFlow<List<DetectedFaceBox>> = _detectedFaceBoxes.asStateFlow()

    private val _scannerSnapshot = MutableStateFlow(ScannerUiSnapshot())
    val scannerSnapshot: StateFlow<ScannerUiSnapshot> = _scannerSnapshot.asStateFlow()

    // Active full-screen TV overlay event (auto-returns to TV welcome home screen after ~4s)
    private val _activeTvOverlayEvent = MutableStateFlow<TvCastEvent?>(null)
    val activeTvOverlayEvent: StateFlow<TvCastEvent?> = _activeTvOverlayEvent.asStateFlow()

    private val _remoteLiveStreamUrl = MutableStateFlow<String?>(null)
    val remoteLiveStreamUrl: StateFlow<String?> = _remoteLiveStreamUrl.asStateFlow()

    private val _remoteTvStatus = MutableStateFlow<TvCastEvent?>(null)
    val remoteTvStatus: StateFlow<TvCastEvent?> = _remoteTvStatus.asStateFlow()

    private val _zeroPhotosVerified = MutableStateFlow(true)
    val zeroPhotosVerified: StateFlow<Boolean> = _zeroPhotosVerified.asStateFlow()

    private var autoReturnJob: Job? = null
    private var tvOverlayClearJob: Job? = null
    private val isCheckInDispatching = AtomicBoolean(false)

    @Volatile
    private var cachedActiveStudentCount: Int = 0

    @Volatile
    private var cachedStudentsById: Map<Int, StudentEntity> = emptyMap()

    private val _selectedHistoryDate = MutableStateFlow(todayKey)
    val selectedHistoryDate: StateFlow<String> = _selectedHistoryDate.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val selectedDateAttendance = _selectedHistoryDate
        .flatMapLatest { dateKey -> repository.observeAttendanceForDate(dateKey) }

    val historySummary: StateFlow<HistorySummary> = combine(
        students,
        selectedDateAttendance,
        _selectedHistoryDate
    ) { allStudents, records, dateKey ->
        val active = allStudents.filter { it.isActive }
        val byStudentId = records.associateBy { it.studentId }
        val rows = active.map { stu ->
            val rec = byStudentId[stu.id]
            HistoryRow(
                student = stu,
                isPresent = rec != null,
                timeFormatted = rec?.timeFormatted,
                method = rec?.method
            )
        }.sortedWith(
            compareByDescending<HistoryRow> { it.isPresent }
                .thenByDescending { it.timeFormatted ?: "" }
                .thenBy { it.student.fullName }
        )
        val present = rows.count { it.isPresent }
        val absent = (active.size - present).coerceAtLeast(0)
        val rate = if (active.isNotEmpty()) ((present * 100f) / active.size).toInt() else 0
        HistorySummary(
            dateKey = dateKey,
            presentCount = present,
            absentCount = absent,
            attendanceRatePercent = rate,
            rows = rows
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        HistorySummary(todayKey, 0, 0, 0, emptyList())
    )

    val weeklyTrend: StateFlow<List<DailyTrendPoint>> = combine(
        allAttendance,
        settings.map { it.language }.distinctUntilChanged()
    ) { records, language ->
        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.FRANCE)
        val locale = localeForLanguage(language)
        val shortDayFmt = SimpleDateFormat("EEE", locale)
        val countsByDate = records.groupingBy { it.dateKey }.eachCount()
        (6 downTo 0).map { daysAgo ->
            val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -daysAgo) }
            val key = dayFmt.format(cal.time)
            val rawLabel = shortDayFmt.format(cal.time).replace(".", "")
            val label = if (language.equals("AR", ignoreCase = true)) {
                rawLabel
            } else {
                rawLabel.replaceFirstChar { it.uppercase() }.take(3)
            }
            DailyTrendPoint(dayLabel = label, count = countsByDate[key] ?: 0)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val classDistribution: StateFlow<List<ClassShareSlice>> = combine(
        students,
        todayAttendance
    ) { allStudents, records ->
        val active = allStudents.filter { it.isActive }
        val levelPalette = mapOf(
            "CP" to 0xFFEA580CL,
            "CE1" to 0xFF22C55EL,
            "CE2" to 0xFFFBBF24L,
            "CM1" to 0xFFF97316L,
            "CM2" to 0xFFE11D48L
        )
        val grouped = if (records.isNotEmpty()) {
            records.groupBy { it.className.substringBefore(" ") }
        } else {
            active.groupBy { it.className.substringBefore(" ") }
        }
        val total = grouped.values.sumOf { it.size }.coerceAtLeast(1)
        grouped.entries.sortedByDescending { it.value.size }.map { (level, list) ->
            val pct = ((list.size * 100f) / total).toInt()
            ClassShareSlice(
                level = level,
                count = list.size,
                percentage = pct,
                colorHex = levelPalette[level] ?: 0xFFEA580CL
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _backups = MutableStateFlow<List<LocalBackupSummary>>(emptyList())
    val backups: StateFlow<List<LocalBackupSummary>> = _backups.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    init {
        viewModelScope.launch {
            repository.ensureDefaultMealsSeeded()
        }
        viewModelScope.launch {
            settings.map { it.language }.distinctUntilChanged().collect { lang ->
                tvCastManager.updateLanguage(lang)
                _currentTime.value = formatTimeNow()
                _currentShortDate.value = formatShortDate(lang)
                _currentFullDate.value = formatFullDate(lang)
            }
        }
        viewModelScope.launch {
            while (true) {
                val lang = settings.value.language
                _currentTime.value = formatTimeNow()
                _currentShortDate.value = formatShortDate(lang)
                _currentFullDate.value = formatFullDate(lang)
                delay(10_000L)
            }
        }
        viewModelScope.launch {
            StudentPhotoMemoryCache.preloadCampusBackdrop(getApplication())
            StudentPhotoMemoryCache.warmTvLocalDiskCacheIntoMemory(getApplication())
        }
        viewModelScope.launch {
            combine(
                students,
                settings.map { it.requireParentalConsent }.distinctUntilChanged()
            ) { allStudents, requireConsent ->
                allStudents to requireConsent
            }.collectLatest { (allStudents, requireConsent) ->
                withContext(Dispatchers.Default) {
                    cachedActiveStudentCount = allStudents.count { it.isActive }
                    cachedStudentsById = allStudents.associateBy { it.id }
                    faceEngine.warmUpCache(allStudents, requireConsent)
                }
                StudentPhotoMemoryCache.preloadStudents(getApplication(), allStudents)
                tvCastManager.onStudentsUpdated(allStudents)
            }
        }
        syncWorker.observeNetworkConnectivity(getApplication())
        syncWorker.triggerImmediateFlush()
        viewModelScope.launch {
            combine(
                settings,
                students,
                todayAttendance,
                latestTodayAttendance,
                combine(weeklyMeals, _currentTime, _currentFullDate) { meals, timeNow, fullDateNow ->
                    Triple(meals, timeNow, fullDateNow)
                }
            ) { currentSettings, allStudents, todayList, latestRecord, (meals, timeNow, fullDateNow) ->
                val dayIdx = MealPlanEntity.currentSchoolDayIndex()
                val todayMeal = meals.find { it.dayIndex == dayIdx }
                    ?: MealPlanEntity.defaultWeekMeals()[dayIdx]
                buildTvSnapshot(
                    currentSettings = currentSettings,
                    allStudents = allStudents,
                    todayList = todayList,
                    latestRecord = latestRecord,
                    activeEvent = _activeTvOverlayEvent.value,
                    timeNow = timeNow,
                    fullDateNow = fullDateNow,
                    todayMeal = todayMeal
                )
            }.collect { snapshot ->
                // Never allow a background Room/clock tick to interrupt or overwrite an active overlay
                if (_activeTvOverlayEvent.value == null) {
                    tvCastManager.updateTvSnapshot(snapshot, pushToActiveCast = true)
                } else {
                    tvCastManager.updateTvSnapshot(snapshot, pushToActiveCast = false)
                }
            }
        }
        viewModelScope.launch {
            tvReceiverServer.incomingEvents.collect { incoming ->
                _remoteTvStatus.value = incoming
                _remoteLiveStreamUrl.value = null
                if (incoming.type != "STREAM_STATUS" && incoming.type != "PHOTO_SYNC") {
                    showTvOverlayEvent(incoming)
                }
            }
        }
        viewModelScope.launch {
            val prefsAndEnabledFlow = settings
                .map { it.voiceAssistantEnabled to VoiceSpeechPreferences.fromSettings(it) }
                .distinctUntilChanged()

            combine(students, prefsAndEnabledFlow) { allStudents, (voiceEnabled, voicePrefs) ->
                Triple(allStudents.filter { it.isActive }, voiceEnabled, voicePrefs)
            }.collect { (activeStudents, _, voicePrefs) ->
                voicePlayer.refreshCustomCacheStats(activeStudents, voicePrefs)
            }
        }
        viewModelScope.launch {
            @OptIn(FlowPreview::class)
            combine(
                students.map { list -> list.filter { it.isActive } },
                settings.map { it.voiceAssistantEnabled to VoiceSpeechPreferences.fromSettings(it) }.distinctUntilChanged()
            ) { activeStudents, (voiceEnabled, voicePrefs) ->
                Triple(activeStudents, voiceEnabled, voicePrefs)
            }
                .debounce(650L)
                .collectLatest { (activeStudents, voiceEnabled, voicePrefs) ->
                    if (voiceEnabled && activeStudents.isNotEmpty()) {
                        voicePlayer.precacheCustomStudentGreetings(activeStudents, voicePrefs)
                    }
                }
        }
        refreshBackups()
        verifyPhotoPrivacy()
    }

    private fun currentStrings(): HorizonStrings = stringsForLanguage(settings.value.language)

    fun verifyPhotoPrivacy() {
        viewModelScope.launch {
            _zeroPhotosVerified.value = repository.verifyZeroStoredPhotos()
        }
    }

    fun setCameraScanningActive(active: Boolean) {
        _isCameraScanningActive.value = active
        if (!active) {
            _detectedFaceBoxes.value = emptyList()
            _scannerSnapshot.value = ScannerUiSnapshot()
        } else {
            _scannerSnapshot.value = ScannerUiSnapshot(state = ScannerState.NO_FACE, qualityIssue = QualityIssue.NO_FACE)
        }
        tvCastManager.setCameraStreamingActive(active)
    }

    fun canAcceptLiveCameraFrame(): Boolean = false

    fun updateLiveCameraFrame(bitmap: Bitmap) {
        bitmap.recycle()
    }

    fun updateDetectedFaceBoxes(boxes: List<DetectedFaceBox>) {
        if (_detectedFaceBoxes.value.isEmpty() && boxes.isEmpty()) return
        _detectedFaceBoxes.value = boxes
    }

    fun updateScannerSnapshot(snapshot: ScannerUiSnapshot) {
        _scannerSnapshot.value = snapshot
        val boxes = snapshot.faces.map { face ->
            DetectedFaceBox(
                normalizedRect = android.graphics.RectF(face.left, face.top, face.right, face.bottom),
                isCentered = face.isAligned
            )
        }
        if (_detectedFaceBoxes.value.isNotEmpty() || boxes.isNotEmpty()) {
            _detectedFaceBoxes.value = boxes
        }
    }

    fun markScannerState(state: ScannerState, issue: QualityIssue = QualityIssue.NONE, errorMessage: String? = null) {
        _scannerSnapshot.value = _scannerSnapshot.value.copy(
            state = state,
            qualityIssue = issue,
            stabilizationProgress = when (state) {
                ScannerState.CAPTURING, ScannerState.RECOGNIZING, ScannerState.SUCCESS -> 1f
                ScannerState.NO_FACE, ScannerState.ERROR, ScannerState.UNKNOWN -> 0f
                else -> _scannerSnapshot.value.stabilizationProgress
            },
            errorMessage = errorMessage
        )
    }

    fun onAmbientCueDetected(cue: AmbientMoodCue) {
        if (_checkInState.value !is CheckInScreenState.Detecting) return
        if (isCheckInDispatching.get()) return
        val currentSettings = settings.value
        if (!currentSettings.ambientVoiceEnabled) return
        voicePlayer.speakAmbientCue(
            cue = cue,
            enabled = true,
            voiceLanguage = currentSettings.ambientVoiceLanguage,
            speechRate = currentSettings.voiceSpeechRate
        )
    }

    fun onLiveFaceCaptured(descriptor: FloatArray, capturePipelineStartMs: Long = System.currentTimeMillis()) {
        if (_checkInState.value !is CheckInScreenState.Detecting) return
        if (!isCheckInDispatching.compareAndSet(false, true)) return

        markScannerState(ScannerState.RECOGNIZING)
        viewModelScope.launch {
            try {
                val currentSettings = settings.value
                val cached = students.value
                val all = if (cached.isNotEmpty()) cached else repository.getAllStudentsOnce()
                val decision = metricsTracker.measureSuspend(LatencyStage.IDENTITY_MATCHING) {
                    withContext(Dispatchers.Default) {
                        faceEngine.matchWithDecision(
                            probe = descriptor,
                            students = all,
                            threshold = currentSettings.confidenceThreshold,
                            requireConsent = currentSettings.requireParentalConsent
                        )
                    }
                }
                when (decision) {
                    is MatchDecision.Matched -> {
                        _scannerSnapshot.value = _scannerSnapshot.value.copy(
                            state = ScannerState.SUCCESS,
                            qualityIssue = QualityIssue.NONE,
                            stabilizationProgress = 1f,
                            confidenceScore = decision.confidence
                        )
                        processStudentCheckIn(
                            student = decision.student,
                            method = "FACIAL",
                            cycleStartMs = capturePipelineStartMs
                        )
                    }
                    is MatchDecision.Uncertain, is MatchDecision.Unknown -> {
                        markScannerState(ScannerState.UNKNOWN)
                        triggerUnknownResult()
                    }
                }
            } finally {
                isCheckInDispatching.set(false)
            }
        }
    }

    fun onQrBadgeScanned(badgeCode: String) {
        if (_checkInState.value !is CheckInScreenState.Detecting) return
        if (!isCheckInDispatching.compareAndSet(false, true)) return
        val trimmed = badgeCode.trim()
        viewModelScope.launch {
            try {
                val inMemoryStudent = students.value.firstOrNull { stu ->
                    stu.isActive && (
                        stu.badgeCode.equals(trimmed, ignoreCase = true) ||
                            stu.studentUid.equals(trimmed, ignoreCase = true)
                        )
                }
                val student = inMemoryStudent ?: repository.getStudentByBadgeCode(trimmed)
                if (student != null) {
                    processStudentCheckIn(student, method = "QR_BADGE")
                } else {
                    triggerUnknownResult()
                }
            } finally {
                isCheckInDispatching.set(false)
            }
        }
    }

    fun triggerManualCheckIn(student: StudentEntity, method: String = "MANUEL") {
        viewModelScope.launch {
            processStudentCheckIn(student, method)
        }
    }

    fun triggerUnknownDemo() {
        triggerUnknownResult()
    }

    private suspend fun processStudentCheckIn(
        student: StudentEntity,
        method: String,
        cycleStartMs: Long = System.currentTimeMillis()
    ) {
        val currentSettings = settings.value
        val soundOn = currentSettings.soundEnabled
        val delaySecs = currentSettings.autoReturnSeconds.coerceIn(2, 6)
        val allActiveCount = if (cachedActiveStudentCount > 0) {
            cachedActiveStudentCount
        } else {
            val cached = students.value
            if (cached.isNotEmpty()) {
                cached.count { it.isActive }
            } else {
                withContext(Dispatchers.IO) { repository.getAllStudentsOnce() }.count { it.isActive }
            }
        }
        when (val outcome = attendanceManager.recordCheckIn(student, method, todayKey)) {
            is CheckInOutcome.Accepted -> {
                val presentCount = todayAttendance.value.size + 1
                // Update UI confirmation immediately without waiting for network, Cast, or audio
                _checkInState.value = CheckInScreenState.Accepted(outcome.student, outcome.record, delaySecs)
                metricsTracker.recordDuration(
                    LatencyStage.TOTAL_CHECKIN,
                    (System.currentTimeMillis() - cycleStartMs).coerceAtLeast(1L)
                )
                startAutoReturnCountdown { sec ->
                    CheckInScreenState.Accepted(outcome.student, outcome.record, sec)
                }

                val tvEvent = TvCastEvent(
                    type = "ACCEPTED",
                    studentUid = outcome.student.studentUid,
                    displayName = outcome.student.fullName,
                    className = outcome.student.className,
                    gender = outcome.student.gender,
                    timeFormatted = outcome.record.timeFormatted,
                    presentCount = presentCount,
                    remainingCount = (allActiveCount - presentCount).coerceAtLeast(0),
                    profilePhotoUri = outcome.student.profilePhotoUri
                )
                broadcastAndDisplayTvEvent(tvEvent)

                val voicePrefs = VoiceSpeechPreferences.fromSettings(currentSettings)
                voicePlayer.speakStudentGreeting(
                    student = outcome.student,
                    preferences = voicePrefs,
                    enabled = currentSettings.voiceAssistantEnabled,
                    speechRate = currentSettings.voiceSpeechRate,
                    preferImmediateOnCacheMiss = true,
                    delayMillis = 0L
                )
                SoundFeedbackPlayer.playAccepted(soundOn)
            }
            is CheckInOutcome.AlreadyCheckedIn -> {
                val presentCount = todayAttendance.value.size
                _checkInState.value = CheckInScreenState.AlreadyCheckedIn(
                    outcome.student,
                    outcome.existingRecord,
                    delaySecs
                )
                startAutoReturnCountdown { sec ->
                    CheckInScreenState.AlreadyCheckedIn(outcome.student, outcome.existingRecord, sec)
                }

                val tvEvent = TvCastEvent(
                    type = "ALREADY_CHECKED_IN",
                    studentUid = outcome.student.studentUid,
                    displayName = outcome.student.fullName,
                    className = outcome.student.className,
                    gender = outcome.student.gender,
                    timeFormatted = outcome.existingRecord.timeFormatted,
                    presentCount = presentCount,
                    remainingCount = (allActiveCount - presentCount).coerceAtLeast(0),
                    profilePhotoUri = outcome.student.profilePhotoUri
                )
                broadcastAndDisplayTvEvent(tvEvent)
                voicePlayer.speakAlreadyCheckedIn(
                    enabled = currentSettings.voiceAssistantEnabled,
                    voiceLanguage = currentSettings.voiceAssistantLanguage,
                    speechRate = currentSettings.voiceSpeechRate
                )
                SoundFeedbackPlayer.playAlreadyCheckedIn(soundOn)
            }
            CheckInOutcome.Unknown -> triggerUnknownResult()
        }
    }

    private fun triggerUnknownResult() {
        // Keep voice assistant completely silent on failure / unrecognized scan
        voicePlayer.silenceOnCheckInFailure()
        SoundFeedbackPlayer.playUnknown(settings.value.soundEnabled)
        val delaySecs = settings.value.autoReturnSeconds.coerceIn(2, 6)
        _checkInState.value = CheckInScreenState.Unknown(delaySecs)
        startAutoReturnCountdown { sec ->
            CheckInScreenState.Unknown(sec)
        }

        broadcastAndDisplayTvEvent(
            TvCastEvent(
                type = "UNKNOWN",
                displayName = "",
                className = "",
                presentCount = todayAttendance.value.size
            )
        )
    }

    private fun buildTvSnapshot(
        currentSettings: AppSettings = settings.value,
        allStudents: List<StudentEntity> = students.value,
        todayList: List<AttendanceEntity> = todayAttendance.value,
        latestRecord: AttendanceEntity? = latestTodayAttendance.value,
        activeEvent: TvCastEvent? = _activeTvOverlayEvent.value,
        timeNow: String = _currentTime.value,
        fullDateNow: String = _currentFullDate.value,
        todayMeal: MealPlanEntity = MealPlanEntity.currentSchoolDayIndex().let { dayIdx ->
            weeklyMeals.value.find { it.dayIndex == dayIdx }
                ?: MealPlanEntity.defaultWeekMeals()[dayIdx]
        }
    ): TvDisplaySnapshot {
        val activeCount = if (allStudents === students.value && cachedActiveStudentCount > 0) {
            cachedActiveStudentCount
        } else {
            allStudents.count { it.isActive }
        }
        val presentCount = todayList.size
        val remainingCount = (activeCount - presentCount).coerceAtLeast(0)
        val latestStu = latestRecord?.let { rec ->
            if (allStudents === students.value && cachedStudentsById.isNotEmpty()) {
                cachedStudentsById[rec.studentId]
            } else {
                allStudents.find { it.id == rec.studentId }
            }
        }
        return TvDisplaySnapshot(
            schoolName = currentSettings.schoolName,
            languageCode = currentSettings.language,
            tvWelcomeTitle = currentSettings.tvWelcomeTitle,
            tvWelcomeSubtitle = currentSettings.tvWelcomeSubtitle,
            tvFooterMessage = currentSettings.tvFooterMessage,
            tvShowClass = currentSettings.tvShowClass,
            tvShowRemainingCount = currentSettings.tvShowRemainingCount,
            fullDate = fullDateNow,
            currentTime = timeNow,
            presentCount = presentCount,
            remainingCount = remainingCount,
            latestStudentUid = latestStu?.studentUid,
            latestStudentName = latestRecord?.studentName,
            latestStudentClass = latestRecord?.className,
            latestStudentGender = latestRecord?.gender,
            latestStudentAvatarColorHex = latestStu?.avatarColorHex,
            latestStudentPhotoUri = latestStu?.profilePhotoUri,
            todayMealDayIndex = todayMeal.dayIndex,
            todayMealMainDish = todayMeal.mainDish,
            todayMealSideDish = todayMeal.sideDish,
            todayMealDessert = todayMeal.dessert,
            todayMealStyleKey = todayMeal.dishStyleKey,
            todayMealMainPhotoUri = todayMeal.mainPhotoUri,
            todayMealSidePhotoUri = todayMeal.sidePhotoUri,
            todayMealDessertPhotoUri = todayMeal.dessertPhotoUri,
            activeEvent = activeEvent
        )
    }

    private fun broadcastAndDisplayTvEvent(event: TvCastEvent) {
        // Set _activeTvOverlayEvent first so concurrent Room/clock updates do not clear it
        showTvOverlayEvent(event)
        if (tvCastManager.state.value.connectedDevice != null) {
            val snapshot = buildTvSnapshot(activeEvent = event)
            tvCastManager.sendCheckInEvent(event, snapshot)
        }
    }

    private fun showTvOverlayEvent(event: TvCastEvent) {
        _activeTvOverlayEvent.value = event
        tvOverlayClearJob?.cancel()
        val displayMs = settings.value.autoReturnSeconds.coerceIn(2, 6) * 1000L
        tvOverlayClearJob = viewModelScope.launch {
            delay(displayMs)
            _activeTvOverlayEvent.value = null
            tvCastManager.updateTvSnapshot(buildTvSnapshot(activeEvent = null), pushToActiveCast = true)
        }
    }

    fun testVoiceGreeting(preferences: VoiceSpeechPreferences, speechRate: Float) {
        val sampleStudent = students.value.firstOrNull { it.isActive }
            ?: if (preferences.voiceLanguage.equals("AR", ignoreCase = true)) {
                StudentEntity(
                    firstName = "إيناس",
                    lastName = "بن علي",
                    fullName = "إيناس بن علي",
                    className = "",
                    badgeCode = ""
                )
            } else {
                StudentEntity(
                    firstName = "Yanis",
                    lastName = "Bouchareb",
                    fullName = "Yanis Bouchareb",
                    className = "",
                    badgeCode = ""
                )
            }
        voicePlayer.speakStudentGreeting(
            student = sampleStudent,
            preferences = preferences,
            enabled = true,
            speechRate = speechRate,
            preferImmediateOnCacheMiss = false,
            delayMillis = 0L
        )
    }

    fun refreshVoiceAvailability() {
        voicePlayer.refreshVoices()
        val activeStudents = students.value.filter { it.isActive }
        voicePlayer.refreshCustomCacheStats(
            activeStudents,
            VoiceSpeechPreferences.fromSettings(settings.value)
        )
    }

    fun refreshVoiceCacheStats(preferences: VoiceSpeechPreferences) {
        val activeStudents = students.value.filter { it.isActive }
        voicePlayer.refreshCustomCacheStats(activeStudents, preferences)
    }

    fun precacheAllStudentVoices(preferences: VoiceSpeechPreferences) {
        val activeStudents = students.value.filter { it.isActive }
        voicePlayer.precacheCustomStudentGreetings(activeStudents, preferences)
    }

    fun sendTestTvBroadcast() {
        val strings = currentStrings()
        val sample = students.value.firstOrNull { it.isActive }
        val event = TvCastEvent(
            type = "ACCEPTED",
            studentUid = sample?.studentUid.orEmpty(),
            displayName = sample?.fullName ?: strings.tvTestStudentName,
            className = sample?.className ?: strings.tvTestClassName,
            gender = sample?.gender ?: "F",
            timeFormatted = formatTimeNow(),
            presentCount = todayAttendance.value.size,
            remainingCount = (students.value.count { it.isActive } - todayAttendance.value.size).coerceAtLeast(0),
            profilePhotoUri = sample?.profilePhotoUri
        )
        broadcastAndDisplayTvEvent(event)
    }

    fun startCastDiscovery() = tvCastManager.startDiscovery()
    fun stopCastDiscovery() = tvCastManager.stopDiscovery()
    fun connectCastDevice(device: DiscoveredTvDevice) = tvCastManager.connectToDevice(device)
    fun connectCastIp(ip: String) = tvCastManager.connectDirectLocalIp(ip)
    fun disconnectCast() = tvCastManager.disconnect()

    /**
     * Broadcasts the latest dashboard metrics, today's meal menu, and active check-in status
     * directly to the TV display / paired Cast receiver with zero buffering delay.
     */
    fun castDashboardAndMealsNow() {
        val currentState = tvCastManager.state.value
        if (currentState.connectedDevice == null) {
            tvCastManager.startDiscovery()
            val singleDevice = currentState.discoveredDevices.singleOrNull()
            if (singleDevice != null) {
                tvCastManager.connectToDevice(singleDevice)
            }
        }
        tvCastManager.updateTvSnapshot(
            buildTvSnapshot(activeEvent = _activeTvOverlayEvent.value),
            pushToActiveCast = true
        )
        _snackbarMessage.value = currentStrings().directorCastLiveStatus
    }

    fun startTvReceiverServer() = tvReceiverServer.start()
    fun stopTvReceiverServer() {
        tvReceiverServer.stop()
        _remoteLiveStreamUrl.value = null
        _remoteTvStatus.value = null
    }

    fun getLocalWifiIpAddress(): String {
        return TvCastManager.resolveWifiLanIpv4Address(getApplication()) ?: "Wi-Fi local"
    }

    private fun startAutoReturnCountdown(builder: (Int) -> CheckInScreenState) {
        autoReturnJob?.cancel()
        val total = settings.value.autoReturnSeconds.coerceIn(2, 6)
        autoReturnJob = viewModelScope.launch {
            for (sec in total downTo 1) {
                _checkInState.value = builder(sec)
                delay(1000L)
            }
            _checkInState.value = CheckInScreenState.Detecting
        }
    }

    fun returnToDetection() {
        autoReturnJob?.cancel()
        isCheckInDispatching.set(false)
        _scannerSnapshot.value = ScannerUiSnapshot(
            state = ScannerState.NO_FACE,
            qualityIssue = QualityIssue.NO_FACE
        )
        _checkInState.value = CheckInScreenState.Detecting
        if (_activeTvOverlayEvent.value != null) {
            tvOverlayClearJob?.cancel()
            _activeTvOverlayEvent.value = null
            tvCastManager.updateTvSnapshot(buildTvSnapshot(activeEvent = null), pushToActiveCast = true)
        }
    }

    fun pauseAutoReturn() {
        autoReturnJob?.cancel()
    }

    fun setHistoryDate(dateKey: String) {
        _selectedHistoryDate.value = dateKey
    }

    fun updateHistoryAttendanceStatus(student: StudentEntity, dateKey: String, markPresent: Boolean) {
        viewModelScope.launch {
            attendanceManager.clearStudentBurst(student.id)
            val isNowPresent = repository.setStudentAttendanceStatus(
                student = student,
                dateKey = dateKey,
                markPresent = markPresent
            )
            val strings = currentStrings()
            _snackbarMessage.value = if (isNowPresent) {
                String.format(strings.snackMarkedPresentFmt, student.fullName)
            } else {
                String.format(strings.snackMarkedAbsentFmt, student.fullName)
            }
            if (dateKey == todayKey) {
                val allStudents = repository.getAllStudentsOnce()
                val updatedToday = repository.getAttendanceForDateOnce(todayKey)
                val latest = updatedToday.firstOrNull()
                tvCastManager.updateTvSnapshot(
                    buildTvSnapshot(
                        allStudents = allStudents,
                        todayList = updatedToday,
                        latestRecord = latest,
                        activeEvent = _activeTvOverlayEvent.value
                    ),
                    pushToActiveCast = true
                )
            }
        }
    }

    suspend fun savePickedProfilePhoto(sourceUri: Uri): String? =
        ProfilePhotoStorage.savePickedPhoto(getApplication(), sourceUri)

    suspend fun saveStudentAndReturnId(student: StudentEntity): Int {
        val normalizedName = student.displayFullName
        val id = repository.upsertStudent(student).toInt()
        if (id > 0) faceEngine.invalidateStudentCache(id)
        _snackbarMessage.value = String.format(currentStrings().snackStudentSavedFmt, normalizedName)
        return id
    }

    fun saveStudent(student: StudentEntity) {
        viewModelScope.launch {
            val id = repository.upsertStudent(student).toInt()
            if (id > 0) faceEngine.invalidateStudentCache(id)
            _snackbarMessage.value = String.format(currentStrings().snackStudentSavedFmt, student.displayFullName)
        }
    }

    fun enrollEncryptedFaceVector(studentId: Int, encryptedEmbedding: String) {
        viewModelScope.launch {
            faceEngine.invalidateStudentCache(studentId)
            val updated = repository.enrollStudentEmbedding(studentId, encryptedEmbedding)
            verifyPhotoPrivacy()
            if (updated != null) {
                _snackbarMessage.value = String.format(currentStrings().snackFaceEnrolledFmt, updated.fullName)
            }
        }
    }

    suspend fun generateAllVectorsJson(): String = repository.createAllVectorsJson()

    suspend fun generateStudentVectorJson(student: StudentEntity): String? =
        repository.createSingleStudentVectorJson(student)

    suspend fun inspectVectorPickerUris(uris: List<Uri>): ParsedFacesDb? =
        repository.inspectVectorFiles(uris)

    fun assignVectorRecordToStudent(student: StudentEntity, record: DecodedFaceVectorRecord) {
        viewModelScope.launch {
            val updated = repository.assignDecodedVectorToStudent(student, record)
            if (updated != null) {
                faceEngine.invalidateStudentCache(updated.id)
                verifyPhotoPrivacy()
                _snackbarMessage.value = String.format(currentStrings().snackVectorAssignedFmt, updated.displayFullName)
            } else {
                _snackbarMessage.value = currentStrings().snackDualDbInvalidFiles
            }
        }
    }

    fun clearStudentFaceVector(student: StudentEntity) {
        viewModelScope.launch {
            faceEngine.invalidateStudentCache(student.id)
            consentManager.withdrawConsentAndDeleteVector(student)
            _snackbarMessage.value = String.format(currentStrings().snackFaceClearedFmt, student.fullName)
        }
    }

    fun deleteStudent(student: StudentEntity) {
        viewModelScope.launch {
            repository.deleteStudent(student)
            _snackbarMessage.value = String.format(currentStrings().snackStudentDeletedFmt, student.fullName)
        }
    }

    fun addClass(name: String, level: String, teacherName: String) {
        viewModelScope.launch {
            val color = when (level) {
                "CP" -> 0xFF3B82F6L
                "CE1" -> 0xFF22C55EL
                "CE2" -> 0xFF06B6D4L
                "CM1" -> 0xFFF59E0BL
                else -> 0xFF8B5CF6L
            }
            val strings = currentStrings()
            repository.insertClass(
                SchoolClassEntity(
                    name = name.trim(),
                    level = level.trim(),
                    teacherName = teacherName.trim().ifEmpty { strings.defaultTeacherName },
                    colorHex = color
                )
            )
            _snackbarMessage.value = String.format(strings.snackClassAddedFmt, name)
        }
    }

    fun updateClass(oldClass: SchoolClassEntity, newName: String, newLevel: String, newTeacher: String) {
        val cleanName = newName.trim()
        if (cleanName.isEmpty()) return
        val levelClean = newLevel.trim().ifEmpty { oldClass.level }
        val color = when (levelClean) {
            "CP" -> 0xFF3B82F6L
            "CE1" -> 0xFF22C55EL
            "CE2" -> 0xFF06B6D4L
            "CM1" -> 0xFFF59E0BL
            else -> 0xFF8B5CF6L
        }
        viewModelScope.launch {
            val strings = currentStrings()
            val updated = oldClass.copy(
                name = cleanName,
                level = levelClean,
                teacherName = newTeacher.trim().ifEmpty { strings.defaultTeacherName },
                colorHex = color
            )
            repository.updateClass(oldClass.name, updated)
            _snackbarMessage.value = String.format(strings.snackClassUpdatedFmt, cleanName)
        }
    }

    fun deleteClass(schoolClass: SchoolClassEntity) {
        viewModelScope.launch {
            repository.deleteClass(schoolClass)
            _snackbarMessage.value = String.format(currentStrings().snackClassDeletedFmt, schoolClass.name)
        }
    }

    suspend fun savePickedMealPhoto(sourceUri: Uri): String? =
        MealPhotoStorage.savePickedPhoto(getApplication(), sourceUri)

    fun saveCustomMealItem(
        name: String,
        category: String,
        photoUri: String?,
        dishStyleKey: String
    ) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return
        viewModelScope.launch {
            repository.saveCustomMealItem(
                name = cleanName,
                category = category,
                photoUri = photoUri,
                dishStyleKey = dishStyleKey
            )
            _snackbarMessage.value = String.format(currentStrings().snackCustomMealAddedFmt, cleanName)
        }
    }

    fun deleteCustomMealItem(item: CustomMealItemEntity) {
        viewModelScope.launch {
            repository.deleteCustomMealItem(item)
            _snackbarMessage.value = String.format(currentStrings().snackCustomMealDeletedFmt, item.name)
        }
    }

    fun saveDayMeal(
        dayIndex: Int,
        mainDish: String,
        sideDish: String,
        dessert: String,
        dishStyleKey: String?,
        mainPhotoUri: String? = null,
        sidePhotoUri: String? = null,
        dessertPhotoUri: String? = null,
        isLastMinute: Boolean = false
    ) {
        viewModelScope.launch {
            repository.saveMealForDay(
                dayIndex = dayIndex,
                mainDish = mainDish,
                sideDish = sideDish,
                dessert = dessert,
                dishStyleKey = dishStyleKey,
                mainPhotoUri = mainPhotoUri,
                sidePhotoUri = sidePhotoUri,
                dessertPhotoUri = dessertPhotoUri,
                isLastMinuteModified = isLastMinute
            )
            val strings = currentStrings()
            val dayLabel = dayLabelForIndex(dayIndex, strings)
            _snackbarMessage.value = if (isLastMinute) {
                String.format(strings.snackMealQuickUpdatedFmt, dayLabel)
            } else {
                String.format(strings.snackMealSavedFmt, dayLabel)
            }
        }
    }

    fun resetWeeklyMeals() {
        viewModelScope.launch {
            repository.resetWeeklyMealsToDefaults()
            _snackbarMessage.value = currentStrings().snackMealsResetDefaults
        }
    }

    private fun dayLabelForIndex(dayIndex: Int, strings: HorizonStrings): String = when (dayIndex) {
        0 -> strings.mealsDaySunday
        1 -> strings.mealsDayMonday
        2 -> strings.mealsDayTuesday
        3 -> strings.mealsDayWednesday
        else -> strings.mealsDayThursday
    }

    fun saveSchoolSetup(schoolName: String, language: String) {
        val updated = settings.value.copy(
            schoolName = schoolName.trim(),
            schoolSetupCompleted = true,
            language = language,
            voiceAssistantLanguage = if (language.equals("AR", ignoreCase = true)) "AR" else settings.value.voiceAssistantLanguage
        )
        saveSettings(updated)
    }

    fun saveSettings(newSettings: AppSettings) {
        viewModelScope.launch {
            repository.saveSettings(newSettings)
            tvCastManager.updateLanguage(newSettings.language)
            _currentTime.value = formatTimeNow()
            _currentShortDate.value = formatShortDate(newSettings.language)
            _currentFullDate.value = formatFullDate(newSettings.language)
            tvCastManager.updateTvSnapshot(
                buildTvSnapshot(currentSettings = newSettings, activeEvent = _activeTvOverlayEvent.value),
                pushToActiveCast = true
            )
            _snackbarMessage.value = stringsForLanguage(newSettings.language).snackSettingsSaved
        }
    }

    suspend fun generateEncryptedArchive(
        password: String,
        includeAttendanceHistory: Boolean
    ): String = repository.createEncryptedBackupArchive(password, includeAttendanceHistory)

    fun saveEncryptedLocalSnapshot(password: String, includeAttendanceHistory: Boolean) {
        viewModelScope.launch {
            val summary = repository.saveEncryptedLocalSnapshot(password, includeAttendanceHistory)
            refreshBackups()
            _snackbarMessage.value = String.format(currentStrings().snackLocalBackupCreatedFmt, summary.studentCount)
        }
    }

    fun inspectArchive(rawText: String, password: String): ArchiveInspectionResult =
        repository.inspectEncryptedArchive(rawText, password)

    suspend fun readLocalBackup(fileName: String): String? =
        repository.readLocalBackupText(fileName)

    fun applyValidatedArchive(payload: EncryptedArchivePayload) {
        viewModelScope.launch {
            val restoredCount = repository.applyValidatedArchive(payload)
            verifyPhotoPrivacy()
            _snackbarMessage.value = String.format(currentStrings().snackArchiveImportedFmt, restoredCount)
        }
    }

    fun refreshBackups() {
        viewModelScope.launch {
            _backups.value = repository.listLocalBackups()
        }
    }

    fun purgeBiometrics() {
        viewModelScope.launch {
            faceEngine.invalidateAllCache()
            val count = consentManager.purgeAllBiometricTemplates()
            _snackbarMessage.value = String.format(currentStrings().snackBiometricsPurgedFmt, count)
        }
    }

    suspend fun generateCsvExport(dateKey: String? = null): String =
        repository.createAttendanceCsv(dateKey)

    fun exportDualDatabases() {
        viewModelScope.launch {
            val strings = currentStrings()
            runCatching {
                repository.exportDualDatabasesToEcoleFolder()
            }.onSuccess { result ->
                _snackbarMessage.value = String.format(
                    strings.snackDualDbExportSuccessFmt,
                    result.folderDisplayPath,
                    result.studentsCount,
                    result.faceVectorCount
                )
            }.onFailure { err ->
                _snackbarMessage.value = String.format(
                    strings.snackDualDbExportErrorFmt,
                    err.localizedMessage ?: "SQLite"
                )
            }
        }
    }

    fun restoreDualDatabasesFromEcoleFolder(onNeedFilePicker: () -> Unit) {
        viewModelScope.launch {
            val (schoolUri, facesUri) = repository.findPublicEcoleDatabaseUris()
            if (schoolUri == null && facesUri == null) {
                onNeedFilePicker()
                return@launch
            }
            val result = runCatching {
                repository.importDualDatabasesFromEcoleFolder()
            }.getOrNull()
            applyDualDbImportSnackbar(result, onFallbackPicker = onNeedFilePicker)
        }
    }

    fun restoreDualDatabasesFromPickedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val result = runCatching {
                repository.importDualDatabasesFromUris(uris)
            }.getOrNull()
            applyDualDbImportSnackbar(result, onFallbackPicker = null)
        }
    }

    fun prepareDualDbUploadDialog() {
        viewModelScope.launch {
            val publicFound = runCatching { repository.inspectPublicEcoleFolder() }
                .getOrElse { DualDbUploadInspection(candidateStudents = students.value) }
            _dualDbUploadState.value = DualDatabaseStorage.refreshAttributions(publicFound, students.value)
        }
    }

    fun clearDualDbUploadState() {
        _dualDbUploadState.value = DualDbUploadInspection()
    }

    fun setDualDbImportMode(mode: DbImportMode) {
        _dualDbUploadState.value = _dualDbUploadState.value.copy(importMode = mode)
    }

    fun clearPendingArchiveInUploadState() {
        _dualDbUploadState.value = _dualDbUploadState.value.copy(
            pendingEncryptedArchiveRaw = null,
            pendingEncryptedFileName = null
        )
    }

    fun reassignUploadedVector(vectorIndex: Int, targetStudent: StudentEntity?) {
        val current = _dualDbUploadState.value
        val updatedList = current.vectorAttributions.map { item ->
            if (item.vectorIndex == vectorIndex) {
                if (targetStudent == null) {
                    item.copy(
                        targetStudentUid = null,
                        targetStudentName = null,
                        targetStudentClass = null,
                        matchReason = VectorMatchReason.UNMATCHED
                    )
                } else {
                    item.copy(
                        targetStudentUid = targetStudent.referenceId,
                        targetStudentName = targetStudent.displayFullName,
                        targetStudentClass = targetStudent.className,
                        matchReason = VectorMatchReason.MANUAL
                    )
                }
            } else {
                item
            }
        }
        _dualDbUploadState.value = current.copy(vectorAttributions = updatedList)
    }

    fun inspectPickedDualDbUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val updated = runCatching {
                repository.inspectDualDbUris(_dualDbUploadState.value, uris)
            }.getOrElse { _dualDbUploadState.value }
            _dualDbUploadState.value = DualDatabaseStorage.refreshAttributions(updated, students.value)
            if (updated.unrecognizedFilesCount > 0 && !updated.hasAnyValidDb && !updated.hasPendingEncryptedArchive) {
                _snackbarMessage.value = updated.diagnostics.firstOrNull() ?: currentStrings().snackDualDbInvalidFiles
            }
        }
    }

    fun loadPublicEcoleIntoUploadDialog() {
        viewModelScope.launch {
            val publicFound = runCatching { repository.inspectPublicEcoleFolder() }
                .getOrElse { DualDbUploadInspection(candidateStudents = students.value) }
            _dualDbUploadState.value = DualDatabaseStorage.refreshAttributions(publicFound, students.value)
            if (!publicFound.hasAnyValidDb) {
                _snackbarMessage.value = currentStrings().snackDualDbNotFoundInEcole
            }
        }
    }

    fun confirmApplyDualDbUpload(onDone: () -> Unit) {
        val current = _dualDbUploadState.value
        if (!current.hasAnyValidDb) {
            _snackbarMessage.value = currentStrings().snackDualDbInvalidFiles
            return
        }
        viewModelScope.launch {
            val result = runCatching {
                repository.applyInspectedDualDatabase(current)
            }.getOrNull()
            faceEngine.invalidateAllCache()
            _dualDbUploadState.value = DualDbUploadInspection()
            applyDualDbImportSnackbar(result, onFallbackPicker = null)
            refreshVoiceCacheStats(VoiceSpeechPreferences.fromSettings(settings.value))
            tvCastManager.updateTvSnapshot(buildTvSnapshot(), pushToActiveCast = true)
            onDone()
        }
    }

    private fun applyDualDbImportSnackbar(
        result: DualDbImportResult?,
        onFallbackPicker: (() -> Unit)?
    ) {
        val strings = currentStrings()
        if (result == null || (!result.hasSchoolDatabase && !result.hasFacesDatabase)) {
            if (onFallbackPicker != null) {
                onFallbackPicker()
            } else {
                _snackbarMessage.value = strings.snackDualDbInvalidFiles
            }
            return
        }
        verifyPhotoPrivacy()
        _snackbarMessage.value = when {
            result.hasSchoolDatabase -> String.format(
                strings.snackDualDbImportSuccessFmt,
                result.importedStudentsCount,
                result.attachedFacesCount
            )
            else -> String.format(
                strings.snackVisagesOnlyImportedFmt,
                result.attachedFacesCount
            )
        }
    }

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    override fun onCleared() {
        super.onCleared()
        syncWorker.stop()
        faceEngine.close()
        voicePlayer.release()
        tvCastManager.release()
        tvReceiverServer.stop()
    }

    companion object {
        fun localeForLanguage(languageCode: String): Locale = when (languageCode.uppercase()) {
            "AR" -> Locale.forLanguageTag("ar-u-nu-latn")
            "EN" -> Locale.ENGLISH
            else -> Locale.FRANCE
        }

        fun formatTimeNow(): String =
            SimpleDateFormat("HH:mm", Locale.US).format(Date())

        fun formatShortDate(languageCode: String = "FR"): String {
            val raw = SimpleDateFormat("EEE dd MMM yyyy", localeForLanguage(languageCode)).format(Date())
            return if (languageCode.equals("AR", ignoreCase = true)) {
                raw
            } else {
                raw.split(" ").joinToString(" ") { part ->
                    part.replaceFirstChar { it.uppercase() }
                }
            }
        }

        fun formatFullDate(languageCode: String = "FR"): String {
            val raw = SimpleDateFormat("EEEE d MMM yyyy", localeForLanguage(languageCode)).format(Date())
            return if (languageCode.equals("AR", ignoreCase = true)) {
                raw
            } else {
                raw.split(" ").joinToString(" ") { part ->
                    part.replaceFirstChar { it.uppercase() }
                }
            }
        }
    }
}
