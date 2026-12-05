package com.example.vision

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.example.data.local.AppSettings
import com.example.data.local.entity.StudentEntity
import com.example.face.AmbientMoodCue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class VoiceSpeechPreferences(
    val voiceLanguage: String = "FR",
    val readNameOrder: String = ORDER_FIRST_LAST,
    val customGreeting: String = "",
    val closingEnabled: Boolean = false,
    val customClosing: String = ""
) {
    companion object {
        const val ORDER_FIRST_ONLY = "FIRST_ONLY"
        const val ORDER_LAST_ONLY = "LAST_ONLY"
        const val ORDER_FIRST_LAST = "FIRST_LAST"
        const val ORDER_LAST_FIRST = "LAST_FIRST"

        fun fromSettings(settings: AppSettings): VoiceSpeechPreferences = VoiceSpeechPreferences(
            voiceLanguage = settings.voiceAssistantLanguage,
            readNameOrder = settings.voiceReadNameOrder,
            customGreeting = settings.voiceCustomGreeting,
            closingEnabled = settings.voiceClosingEnabled,
            customClosing = settings.voiceCustomClosing
        )
    }
}

data class VoiceAvailability(
    val isReady: Boolean = true,
    val hasFrenchVoice: Boolean = true,
    val hasArabicVoice: Boolean = true,
    val hasSystemArabicVoice: Boolean = false,
    val hasSystemFrenchVoice: Boolean = false,
    val cachedStudentCount: Int = 0,
    val totalActiveStudents: Int = 0,
    val isPrecaching: Boolean = false,
    val lastNeuralError: String? = null,
    val activeEnginePackage: String? = "firebase.ai.tts",
    val activeArabicLocaleTag: String = ArabicPronunciationLexicon.DEFAULT_ARABIC_HIGH_FIDELITY_LOCALE,
    val hasNetworkArabicVoice: Boolean = false,
    val hasOfflineArabicVoice: Boolean = false
)

data class SpeechSegment(
    val text: String,
    val languageCode: String // "fr" or "ar"
)

/**
 * Neural-first multilingual voice assistant (Arabic + French):
 * 1. Primary: Plays natural studio-grade neural audio via [GeminiNeuralTtsEngine] (`gemini-3.8-flash-lite-tts`
 *    with `gemini-3.8-flash-tts` failover) + persistent local WAV disk cache (`0 ms` offline replay).
 * 2. Fallback: If a greeting is not cached yet and the device is offline, falls back gracefully to
 *    Android [TextToSpeech] so check-in never blocks or crashes.
 */
class VoiceAssistantPlayer(context: Context) {

    private enum class SpeechCategory {
        NONE,
        HIGH_PRIORITY,
        AMBIENT
    }

    private data class PcmWavData(
        val sampleRate: Int,
        val channelCount: Int,
        val pcmBytes: ByteArray
    )

    private data class PendingFallbackRequest(
        val segments: List<SpeechSegment>,
        val speechRate: Float,
        val generation: Long,
        val createdAtMs: Long
    )

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val playbackExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "horizon-voice-playback").apply {
            priority = Thread.MAX_PRIORITY
            isDaemon = true
        }
    }
    private val playbackDispatcher = playbackExecutor.asCoroutineDispatcher()
    private val dispatchLock = Any()
    private val playbackLock = Any()

    private val neuralEngine = GeminiNeuralTtsEngine(appContext)
    private val arabicLexicon = ArabicPronunciationLexicon()
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val speechGeneration = AtomicLong(0L)
    private val lastHighPrioritySpeechMs = AtomicLong(0L)
    private val lastAmbientSpeechMs = AtomicLong(0L)
    private val ambientPhraseCursor = AtomicInteger(0)

    @Volatile
    private var activeSpeechCategory: SpeechCategory = SpeechCategory.NONE

    private var activeSpeechJob: Job? = null
    private var precacheJob: Job? = null
    private var delayedStartRunnable: Runnable? = null
    private var segmentTimeoutRunnable: Runnable? = null
    private var activeFocusRequest: AudioFocusRequest? = null

    @Volatile
    private var mediaPlayer: MediaPlayer? = null

    @Volatile
    private var activeAudioTrack: AudioTrack? = null

    @Volatile
    private var fallbackTts: TextToSpeech? = null

    @Volatile
    private var activeSystemEnginePackage: String? = null

    @Volatile
    private var engineRebindAttempted: Boolean = false

    @Volatile
    private var ssmlRejectedByEngine: Boolean = false

    @Volatile
    private var systemFrenchVoice: Voice? = null

    @Volatile
    private var systemFrenchOfflineVoice: Voice? = null

    @Volatile
    private var systemArabicVoice: Voice? = null

    @Volatile
    private var systemArabicOfflineVoice: Voice? = null

    @Volatile
    private var activeArabicLocaleTag: String = ArabicPronunciationLexicon.DEFAULT_ARABIC_HIGH_FIDELITY_LOCALE

    @Volatile
    private var systemTtsReady: Boolean = false

    @Volatile
    private var lastFallbackVoiceKey: String? = null

    @Volatile
    private var lastFallbackSpeechRate: Float = -1f

    @Volatile
    private var pendingFallbackSpeech: PendingFallbackRequest? = null

    @Volatile
    private var isReleased: Boolean = false

    private val _availability = MutableStateFlow(VoiceAvailability())
    val availability: StateFlow<VoiceAvailability> = _availability.asStateFlow()

    init {
        initFallbackSystemTts()
    }

    /**
     * Injects a custom pronunciation / vowelization / IPA mapping rule at runtime into this TTS player.
     */
    fun registerArabicPronunciation(term: String, vocalized: String, ipa: String? = null) {
        arabicLexicon.registerPronunciationRule(term, vocalized, ipa)
    }

    private fun initFallbackSystemTts(preferredEnginePackage: String? = null) {
        runCatching {
            lateinit var createdEngine: TextToSpeech
            val listener = TextToSpeech.OnInitListener { status ->
                if (isReleased) {
                    runCatching { createdEngine.shutdown() }
                    return@OnInitListener
                }
                if (status != TextToSpeech.SUCCESS) {
                    // If a preferred engine failed to initialize cleanly, fall back transparently to default engine
                    if (preferredEnginePackage != null) {
                        runCatching { createdEngine.shutdown() }
                        initFallbackSystemTts(preferredEnginePackage = null)
                    }
                    return@OnInitListener
                }

                // Ensure Google / Samsung high-fidelity TTS engine is selected when available
                if (preferredEnginePackage == null && !engineRebindAttempted) {
                    engineRebindAttempted = true
                    val installed = runCatching {
                        createdEngine.engines?.mapNotNull { it.name }.orEmpty()
                    }.getOrDefault(emptyList())
                    val currentDefault = runCatching { createdEngine.defaultEngine }.getOrNull()
                    val targetEngine = buildPreferredEngineOrder(installed, currentDefault).firstOrNull()
                    if (!targetEngine.isNullOrBlank() && !targetEngine.equals(currentDefault, ignoreCase = true)) {
                        runCatching { createdEngine.shutdown() }
                        systemTtsReady = false
                        initFallbackSystemTts(preferredEnginePackage = targetEngine)
                        return@OnInitListener
                    }
                    activeSystemEnginePackage = targetEngine ?: currentDefault
                } else {
                    activeSystemEnginePackage = preferredEnginePackage ?: runCatching { createdEngine.defaultEngine }.getOrNull()
                }

                fallbackTts = createdEngine
                runCatching {
                    createdEngine.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                }
                systemTtsReady = true
                ssmlRejectedByEngine = false
                lastFallbackVoiceKey = null
                lastFallbackSpeechRate = -1f
                refreshVoices()

                val pending = pendingFallbackSpeech
                pendingFallbackSpeech = null
                if (pending != null &&
                    speechGeneration.get() == pending.generation &&
                    (System.currentTimeMillis() - pending.createdAtMs) <= 2_500L
                ) {
                    speakSegmentsWithSystemFallback(
                        segments = pending.segments,
                        speechRate = pending.speechRate,
                        generation = pending.generation
                    )
                } else {
                    // Pre-warm Arabic & French voices so first check-in speaks with 0ms cold-start lag
                    mainHandler.post {
                        if (!isReleased && speechGeneration.get() == 0L) {
                            applyFallbackVoice(createdEngine, isArabic = systemArabicVoice != null || systemArabicOfflineVoice != null)
                            runCatching {
                                createdEngine.playSilentUtterance(1L, TextToSpeech.QUEUE_ADD, "horizon_tts_warmup")
                            }
                        }
                    }
                }
            }
            createdEngine = if (preferredEnginePackage.isNullOrBlank()) {
                TextToSpeech(appContext, listener)
            } else {
                TextToSpeech(appContext, listener, preferredEnginePackage)
            }
            fallbackTts = createdEngine
        }.onFailure { err ->
            Log.w(TAG, "Optional system TTS fallback init skipped", err)
        }
    }

    fun refreshVoices() {
        if (isReleased) return
        val engine = fallbackTts
        if (engine != null && systemTtsReady) {
            val voices = runCatching { engine.voices?.toList().orEmpty() }.getOrDefault(emptyList())
            val isOnline = isDeviceOnline()

            val frenchPair = selectBestVoicePair(voices, "fr", FRENCH_PREFERRED_TAGS, isOnline)
            systemFrenchVoice = frenchPair.first
            systemFrenchOfflineVoice = frenchPair.second

            val arabicPair = selectBestVoicePair(
                voices,
                "ar",
                ArabicPronunciationLexicon.HIGH_FIDELITY_ARABIC_TAGS,
                isOnline
            )
            systemArabicVoice = arabicPair.first
            systemArabicOfflineVoice = arabicPair.second

            val resolvedArabicLocale = resolveHighestArabicLocaleTag(engine, arabicPair.first ?: arabicPair.second)
            activeArabicLocaleTag = resolvedArabicLocale

            val hasSysFr = systemFrenchVoice != null || systemFrenchOfflineVoice != null ||
                isLocaleSupported(engine, FRENCH_FALLBACK_LOCALES)
            val hasSysAr = systemArabicVoice != null || systemArabicOfflineVoice != null ||
                isLocaleSupported(engine, ARABIC_FALLBACK_LOCALES)

            _availability.update {
                it.copy(
                    isReady = true,
                    hasFrenchVoice = true,
                    hasArabicVoice = true,
                    hasSystemFrenchVoice = hasSysFr,
                    hasSystemArabicVoice = hasSysAr,
                    activeArabicLocaleTag = resolvedArabicLocale,
                    hasNetworkArabicVoice = voices.any { v ->
                        v.locale?.language.equals("ar", ignoreCase = true) &&
                            v.isNetworkConnectionRequired &&
                            !v.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
                    },
                    hasOfflineArabicVoice = systemArabicOfflineVoice != null || isLocaleSupported(engine, ARABIC_FALLBACK_LOCALES)
                )
            }
        }
    }

    fun refreshCacheStats(studentNames: List<String>, voiceLanguage: String) {
        if (isReleased) return
        val activeNames = studentNames.filter { it.isNotBlank() }
        val cached = neuralEngine.countCachedGreetings(activeNames, voiceLanguage)
        _availability.update {
            it.copy(
                cachedStudentCount = cached,
                totalActiveStudents = activeNames.size
            )
        }
    }

    fun refreshCustomCacheStats(students: List<StudentEntity>, preferences: VoiceSpeechPreferences) {
        if (isReleased) return
        val transcripts = students
            .map { buildCustomGreetingTranscript(it, preferences) }
            .filter { it.isNotBlank() }
        val cached = neuralEngine.countCachedTranscripts(transcripts, preferences.voiceLanguage)
        _availability.update {
            it.copy(
                cachedStudentCount = cached,
                totalActiveStudents = transcripts.size
            )
        }
    }

    fun precacheStudentGreetings(studentNames: List<String>, voiceLanguage: String) {
        val prefs = VoiceSpeechPreferences(voiceLanguage = voiceLanguage)
        val syntheticStudents = studentNames
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .map { name -> StudentEntity(fullName = name, className = "", badgeCode = "") }
        precacheCustomStudentGreetings(syntheticStudents, prefs)
    }

    fun precacheCustomStudentGreetings(
        students: List<StudentEntity>,
        preferences: VoiceSpeechPreferences
    ) {
        if (isReleased) return
        precacheJob?.cancel()
        if (students.isEmpty()) {
            _availability.update {
                it.copy(cachedStudentCount = 0, totalActiveStudents = 0, isPrecaching = false)
            }
            return
        }

        precacheJob = scope.launch {
            val transcripts = students
                .map { buildCustomGreetingTranscript(it, preferences) }
                .filter { it.isNotBlank() }
                .distinct()
            if (transcripts.isEmpty()) {
                _availability.update {
                    it.copy(cachedStudentCount = 0, totalActiveStudents = 0, isPrecaching = false)
                }
                return@launch
            }

            val pendingCount = transcripts.count {
                neuralEngine.getCachedAudioFileForTranscript(it, preferences.voiceLanguage) == null
            }
            if (pendingCount == 0) {
                _availability.update {
                    it.copy(
                        cachedStudentCount = transcripts.size,
                        totalActiveStudents = transcripts.size,
                        isPrecaching = false
                    )
                }
                return@launch
            }

            _availability.update {
                it.copy(
                    isPrecaching = true,
                    totalActiveStudents = transcripts.size,
                    lastNeuralError = null
                )
            }
            var firstError: String? = null
            for (transcript in transcripts) {
                if (neuralEngine.getCachedAudioFileForTranscript(transcript, preferences.voiceLanguage) != null) {
                    continue
                }
                val res = neuralEngine.getOrSynthesizeTranscript(transcript, preferences.voiceLanguage)
                if (res is NeuralTtsResult.Failure && firstError == null) {
                    firstError = res.errorMessage
                }
                val count = neuralEngine.countCachedTranscripts(transcripts, preferences.voiceLanguage)
                _availability.update {
                    it.copy(
                        cachedStudentCount = count,
                        totalActiveStudents = transcripts.size
                    )
                }
            }
            val finalCount = neuralEngine.countCachedTranscripts(transcripts, preferences.voiceLanguage)
            _availability.update {
                it.copy(
                    cachedStudentCount = finalCount,
                    totalActiveStudents = transcripts.size,
                    isPrecaching = false,
                    lastNeuralError = firstError
                )
            }
        }
    }

    fun speakStudentGreeting(
        studentFullName: String,
        enabled: Boolean,
        voiceLanguage: String,
        speechRate: Float = DEFAULT_SPEECH_RATE,
        delayMillis: Long = 0L
    ) {
        speakStudentGreeting(
            student = StudentEntity(fullName = studentFullName, className = "", badgeCode = ""),
            preferences = VoiceSpeechPreferences(voiceLanguage = voiceLanguage),
            enabled = enabled,
            speechRate = speechRate,
            preferImmediateOnCacheMiss = true,
            delayMillis = delayMillis
        )
    }

    fun speakStudentGreeting(
        student: StudentEntity,
        preferences: VoiceSpeechPreferences,
        enabled: Boolean,
        speechRate: Float = DEFAULT_SPEECH_RATE,
        preferImmediateOnCacheMiss: Boolean = true,
        delayMillis: Long = 0L
    ) {
        if (isReleased) return
        if (!enabled) {
            interruptAmbientIfActive()
            return
        }
        val transcript = buildCustomGreetingTranscript(student, preferences)
        if (transcript.isBlank()) return

        val clampedRate = speechRate.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE)
        val gen: Long
        synchronized(dispatchLock) {
            gen = speechGeneration.incrementAndGet()
            lastHighPrioritySpeechMs.set(System.currentTimeMillis())
            activeSpeechCategory = SpeechCategory.HIGH_PRIORITY
            activeSpeechJob?.cancel()
            activeSpeechJob = scope.launch(playbackDispatcher) {
                cancelActivePlayback()
                if (delayMillis > 0L) {
                    kotlinx.coroutines.delay(delayMillis)
                }
                if (isReleased || speechGeneration.get() != gen) return@launch

                val cachedWav = neuralEngine.getCachedAudioFileForTranscript(transcript, preferences.voiceLanguage)
                if (cachedWav != null) {
                    _availability.update { it.copy(lastNeuralError = null) }
                    playWavFileDirect(cachedWav, clampedRate, gen)
                    return@launch
                }

                if (preferImmediateOnCacheMiss) {
                    // Speak immediately via local TTS engine (0 ms network stall), while caching neural WAV in background.
                    speakCustomWithSystemFallback(student, preferences, clampedRate, gen)
                    scope.launch {
                        neuralEngine.getOrSynthesizeTranscript(transcript, preferences.voiceLanguage)
                    }
                    return@launch
                }

                // Settings preview mode: wait briefly for neural WAV, or fall back immediately so button tap never stalls
                val result = withTimeoutOrNull(INTERACTIVE_NEURAL_TIMEOUT_MS) {
                    neuralEngine.getOrSynthesizeTranscript(transcript, preferences.voiceLanguage)
                }
                if (isReleased || speechGeneration.get() != gen) return@launch

                when (result) {
                    is NeuralTtsResult.Success -> {
                        _availability.update { it.copy(lastNeuralError = null) }
                        playWavFileDirect(result.audioFile, clampedRate, gen)
                    }
                    is NeuralTtsResult.Failure -> {
                        Log.w(TAG, "Neural TTS unavailable (${result.errorMessage}); trying local fallback")
                        _availability.update { it.copy(lastNeuralError = result.errorMessage) }
                        speakCustomWithSystemFallback(student, preferences, clampedRate, gen)
                    }
                    null -> {
                        Log.w(TAG, "Interactive neural TTS exceeded ${INTERACTIVE_NEURAL_TIMEOUT_MS}ms; using immediate fallback")
                        speakCustomWithSystemFallback(student, preferences, clampedRate, gen)
                        scope.launch {
                            neuralEngine.getOrSynthesizeTranscript(transcript, preferences.voiceLanguage)
                        }
                    }
                }
            }
        }
    }

    /**
     * Immediately interrupts any ongoing speech and announces "Déjà pointé" (FR) or "مسجل مسبقا" (AR)
     * strictly off the main thread without slowing down check-in persistence or camera re-arming.
     */
    fun speakAlreadyCheckedIn(
        enabled: Boolean,
        voiceLanguage: String,
        speechRate: Float = DEFAULT_SPEECH_RATE
    ) {
        if (isReleased) return
        if (!enabled) {
            interruptAmbientIfActive()
            return
        }
        val normalizedLang = if (voiceLanguage.equals("AR", ignoreCase = true)) "AR" else "FR"
        val phrase = buildAlreadyCheckedInPhrase(normalizedLang)
        val clampedRate = speechRate.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE)

        synchronized(dispatchLock) {
            val gen = speechGeneration.incrementAndGet()
            lastHighPrioritySpeechMs.set(System.currentTimeMillis())
            activeSpeechCategory = SpeechCategory.HIGH_PRIORITY
            activeSpeechJob?.cancel()
            activeSpeechJob = scope.launch(playbackDispatcher) {
                cancelActivePlayback()
                if (isReleased || speechGeneration.get() != gen) return@launch

                val cachedWav = neuralEngine.getCachedAudioFileForTranscript(phrase, normalizedLang)
                if (cachedWav != null) {
                    playWavFileDirect(cachedWav, clampedRate, gen)
                } else {
                    speakTextWithSystemFallback(phrase, normalizedLang, clampedRate, gen)
                    scope.launch {
                        neuralEngine.getOrSynthesizeTranscript(phrase, normalizedLang)
                    }
                }
            }
        }
    }

    /**
     * Plays a short, friendly ambient voice prompt when laughing or restlessness is detected.
     * Never interrupts a high-priority check-in announcement and enforces a strict 6–8s cooldown.
     */
    fun speakAmbientCue(
        cue: AmbientMoodCue,
        enabled: Boolean,
        voiceLanguage: String,
        speechRate: Float = DEFAULT_SPEECH_RATE,
        cooldownMs: Long = AMBIENT_COOLDOWN_MS
    ): Boolean {
        if (!enabled || isReleased) return false
        val normalizedLang = if (voiceLanguage.equals("AR", ignoreCase = true)) "AR" else "FR"
        val clampedRate = speechRate.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE)

        synchronized(dispatchLock) {
            val now = System.currentTimeMillis()
            if ((now - lastHighPrioritySpeechMs.get()) < HIGH_PRIORITY_GRACE_MS) {
                return false
            }
            val highPriorityBusy = activeSpeechCategory == SpeechCategory.HIGH_PRIORITY && (
                activeSpeechJob?.isActive == true || isAnyPlaybackActive()
                )
            if (highPriorityBusy) {
                return false
            }
            val prevAmbient = lastAmbientSpeechMs.get()
            if (prevAmbient > 0L && (now - prevAmbient) < cooldownMs) {
                return false
            }

            lastAmbientSpeechMs.set(now)
            activeSpeechCategory = SpeechCategory.AMBIENT
            val gen = speechGeneration.incrementAndGet()
            val phrase = selectAmbientPhrase(
                cue = cue,
                voiceLanguage = normalizedLang,
                index = ambientPhraseCursor.getAndIncrement()
            )
            activeSpeechJob?.cancel()
            activeSpeechJob = scope.launch(playbackDispatcher) {
                cancelActivePlayback()
                if (isReleased || speechGeneration.get() != gen) return@launch

                val cachedWav = neuralEngine.getCachedAudioFileForTranscript(phrase, normalizedLang)
                if (cachedWav != null) {
                    playWavFileDirect(cachedWav, clampedRate, gen)
                } else {
                    speakTextWithSystemFallback(phrase, normalizedLang, clampedRate, gen)
                }
            }
            return true
        }
    }

    /**
     * Keeps the voice assistant completely silent on check-in failure / unknown / error,
     * stopping any active ambient chatter without producing any utterance.
     */
    fun silenceOnCheckInFailure() {
        if (isReleased) return
        synchronized(dispatchLock) {
            lastHighPrioritySpeechMs.set(System.currentTimeMillis())
            if (activeSpeechCategory == SpeechCategory.AMBIENT) {
                speechGeneration.incrementAndGet()
                activeSpeechCategory = SpeechCategory.NONE
                activeSpeechJob?.cancel()
                activeSpeechJob = scope.launch(playbackDispatcher) {
                    cancelActivePlayback()
                }
            }
        }
    }

    private fun interruptAmbientIfActive() {
        if (isReleased) return
        synchronized(dispatchLock) {
            lastHighPrioritySpeechMs.set(System.currentTimeMillis())
            if (activeSpeechCategory == SpeechCategory.AMBIENT) {
                speechGeneration.incrementAndGet()
                activeSpeechCategory = SpeechCategory.NONE
                activeSpeechJob?.cancel()
                activeSpeechJob = scope.launch(playbackDispatcher) {
                    cancelActivePlayback()
                }
            }
        }
    }

    private fun isAnyPlaybackActive(): Boolean {
        val trackPlaying = runCatching {
            activeAudioTrack?.playState == AudioTrack.PLAYSTATE_PLAYING
        }.getOrDefault(false)
        val mpPlaying = runCatching {
            mediaPlayer?.isPlaying == true
        }.getOrDefault(false)
        val ttsSpeaking = runCatching {
            fallbackTts?.isSpeaking == true
        }.getOrDefault(false)
        return trackPlaying || mpPlaying || ttsSpeaking
    }

    private suspend fun playWavFileDirect(
        file: File,
        uiSpeechRate: Float,
        generation: Long
    ) {
        if (isReleased || speechGeneration.get() != generation) return
        val neuralSpeed = (uiSpeechRate / DEFAULT_SPEECH_RATE).coerceIn(0.75f, 1.35f)
        val pcmWav = if (abs(neuralSpeed - 1.0f) < 0.03f) tryParsePcm16Wav(file) else null

        if (pcmWav != null) {
            val channelMask = if (pcmWav.channelCount == 2) {
                AudioFormat.CHANNEL_OUT_STEREO
            } else {
                AudioFormat.CHANNEL_OUT_MONO
            }
            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(pcmWav.sampleRate)
                            .setChannelMask(channelMask)
                            .build()
                    )
                    .setBufferSizeInBytes(pcmWav.pcmBytes.size)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
            }.getOrNull()

            if (track != null) {
                synchronized(playbackLock) {
                    if (isReleased || speechGeneration.get() != generation) {
                        runCatching { track.release() }
                        return
                    }
                    releaseMediaPlayerQuietly()
                    releaseAudioTrackQuietly()
                    activeAudioTrack = track
                }

                requestTransientAudioFocus()
                val written = runCatching {
                    val count = track.write(pcmWav.pcmBytes, 0, pcmWav.pcmBytes.size)
                    if (count > 0) {
                        track.play()
                        true
                    } else {
                        false
                    }
                }.getOrDefault(false)

                if (written) {
                    val bytesPerSec = pcmWav.sampleRate.toLong() * pcmWav.channelCount.toLong() * 2L
                    val totalMs = ((pcmWav.pcmBytes.size.toLong() * 1000L) / bytesPerSec.coerceAtLeast(1L)) + 45L
                    var elapsed = 0L
                    try {
                        while (elapsed < totalMs && !isReleased && speechGeneration.get() == generation) {
                            val step = minOf(30L, totalMs - elapsed)
                            kotlinx.coroutines.delay(step)
                            elapsed += step
                        }
                    } finally {
                        synchronized(playbackLock) {
                            if (activeAudioTrack === track) {
                                releaseAudioTrackQuietly()
                                abandonAudioFocus()
                            }
                        }
                    }
                    return
                } else {
                    synchronized(playbackLock) {
                        if (activeAudioTrack === track) {
                            releaseAudioTrackQuietly()
                            abandonAudioFocus()
                        }
                    }
                }
            }
        }

        // MediaPlayer path for speed-adjusted or non-PCM WAV files, started directly without Main-thread hop
        val preparedPlayer = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(file.absolutePath)
                prepare()
            }
        }.onFailure { err ->
            Log.e(TAG, "Failed to prepare neural WAV file", err)
        }.getOrNull() ?: return

        synchronized(playbackLock) {
            if (isReleased || speechGeneration.get() != generation) {
                runCatching { preparedPlayer.release() }
                return
            }
            releaseAudioTrackQuietly()
            releaseMediaPlayerQuietly()
            mediaPlayer = preparedPlayer
        }

        requestTransientAudioFocus()
        try {
            preparedPlayer.apply {
                runCatching {
                    playbackParams = playbackParams.setSpeed(neuralSpeed)
                }
                setOnCompletionListener { mp ->
                    synchronized(playbackLock) {
                        if (mediaPlayer === mp) {
                            releaseMediaPlayerQuietly()
                            abandonAudioFocus()
                        } else {
                            runCatching { mp.release() }
                        }
                    }
                }
                setOnErrorListener { mp, what, extra ->
                    Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
                    synchronized(playbackLock) {
                        if (mediaPlayer === mp) {
                            releaseMediaPlayerQuietly()
                            abandonAudioFocus()
                        } else {
                            runCatching { mp.release() }
                        }
                    }
                    true
                }
                start()
            }
        } catch (e: CancellationException) {
            synchronized(playbackLock) {
                if (mediaPlayer === preparedPlayer) mediaPlayer = null
            }
            runCatching { preparedPlayer.release() }
            abandonAudioFocus()
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start neural WAV playback", e)
            synchronized(playbackLock) {
                if (mediaPlayer === preparedPlayer) mediaPlayer = null
            }
            runCatching { preparedPlayer.release() }
            abandonAudioFocus()
        }
    }

    private fun tryParsePcm16Wav(file: File): PcmWavData? {
        val len = file.length()
        if (len <= 44L || len > 2L * 1024L * 1024L) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.size < 44) return null
        if (bytes[0] != 'R'.code.toByte() ||
            bytes[1] != 'I'.code.toByte() ||
            bytes[2] != 'F'.code.toByte() ||
            bytes[3] != 'F'.code.toByte() ||
            bytes[8] != 'W'.code.toByte() ||
            bytes[9] != 'A'.code.toByte() ||
            bytes[10] != 'V'.code.toByte() ||
            bytes[11] != 'E'.code.toByte()
        ) {
            return null
        }

        fun readUShortLE(off: Int): Int =
            (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8)

        fun readIntLE(off: Int): Int =
            (bytes[off].toInt() and 0xFF) or
                ((bytes[off + 1].toInt() and 0xFF) shl 8) or
                ((bytes[off + 2].toInt() and 0xFF) shl 16) or
                ((bytes[off + 3].toInt() and 0xFF) shl 24)

        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var pcmBytes: ByteArray? = null

        var offset = 12
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSize = readIntLE(offset + 4)
            if (chunkSize < 0) break
            val payloadStart = offset + 8
            if (id == "fmt " && chunkSize >= 16 && payloadStart + 16 <= bytes.size) {
                audioFormat = readUShortLE(payloadStart)
                channels = readUShortLE(payloadStart + 2)
                sampleRate = readIntLE(payloadStart + 4)
                bitsPerSample = readUShortLE(payloadStart + 14)
            } else if (id == "data" && chunkSize > 0 && payloadStart < bytes.size) {
                val payloadEnd = minOf(bytes.size, payloadStart + chunkSize)
                pcmBytes = bytes.copyOfRange(payloadStart, payloadEnd)
            }
            val paddedSize = chunkSize + (chunkSize and 1)
            val next = payloadStart.toLong() + paddedSize.toLong()
            if (next <= offset.toLong() || next > bytes.size.toLong()) break
            offset = next.toInt()
        }

        val data = pcmBytes ?: return null
        return if (audioFormat == 1 &&
            (channels == 1 || channels == 2) &&
            bitsPerSample == 16 &&
            sampleRate in 8_000..48_000 &&
            data.isNotEmpty()
        ) {
            PcmWavData(sampleRate = sampleRate, channelCount = channels, pcmBytes = data)
        } else {
            null
        }
    }

    private fun speakCustomWithSystemFallback(
        student: StudentEntity,
        preferences: VoiceSpeechPreferences,
        speechRate: Float,
        generation: Long
    ) {
        val avail = _availability.value
        val segments = planCustomSpeechSegments(
            firstName = student.resolvedFirstName,
            lastName = student.resolvedLastName,
            fullName = student.displayFullName,
            preferences = preferences,
            hasArabicVoice = avail.hasSystemArabicVoice,
            hasFrenchVoice = avail.hasSystemFrenchVoice
        )
        speakSegmentsWithSystemFallback(segments, speechRate, generation)
    }

    private fun speakTextWithSystemFallback(
        text: String,
        voiceLanguage: String,
        speechRate: Float,
        generation: Long
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val langCode = if (voiceLanguage.equals("AR", ignoreCase = true) || containsArabicScript(clean)) "ar" else "fr"
        speakSegmentsWithSystemFallback(listOf(SpeechSegment(clean, langCode)), speechRate, generation)
    }

    private fun speakSegmentsWithSystemFallback(
        segments: List<SpeechSegment>,
        speechRate: Float,
        generation: Long
    ) {
        if (segments.isEmpty()) return
        val engine = fallbackTts ?: return
        if (!systemTtsReady) {
            pendingFallbackSpeech = PendingFallbackRequest(
                segments = segments,
                speechRate = speechRate,
                generation = generation,
                createdAtMs = System.currentTimeMillis()
            )
            return
        }
        val dispatch: () -> Unit = {
            if (!isReleased && speechGeneration.get() == generation) {
                requestTransientAudioFocus()
                speakFallbackSegment(engine, segments, 0, speechRate, generation)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatch()
        } else {
            mainHandler.post(dispatch)
        }
    }

    private fun applyFallbackVoice(
        engine: TextToSpeech,
        isArabic: Boolean,
        forceOffline: Boolean = false
    ) {
        val voice = if (isArabic) {
            if (forceOffline || !isDeviceOnline()) {
                systemArabicOfflineVoice ?: systemArabicVoice
            } else {
                systemArabicVoice ?: systemArabicOfflineVoice
            }
        } else {
            if (forceOffline || !isDeviceOnline()) {
                systemFrenchOfflineVoice ?: systemFrenchVoice
            } else {
                systemFrenchVoice ?: systemFrenchOfflineVoice
            }
        }
        val modeTag = if (forceOffline) "off" else "pri"
        val targetKey = if (voice != null) "v:$modeTag:${voice.name}" else if (isArabic) "l:$modeTag:ar" else "l:$modeTag:fr"
        if (lastFallbackVoiceKey == targetKey) return

        var applied = false
        if (voice != null) {
            applied = runCatching { engine.setVoice(voice) == TextToSpeech.SUCCESS }.getOrDefault(false)
        }
        if (!applied) {
            val locales = if (isArabic) ARABIC_FALLBACK_LOCALES else FRENCH_FALLBACK_LOCALES
            locales.firstOrNull { locale ->
                val res = runCatching { engine.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            }
        }
        lastFallbackVoiceKey = targetKey
    }

    private fun speakFallbackSegment(
        engine: TextToSpeech,
        segments: List<SpeechSegment>,
        index: Int,
        speechRate: Float,
        generation: Long,
        forcePlainFallback: Boolean = false,
        forceOfflineVoice: Boolean = false
    ) {
        if (isReleased || speechGeneration.get() != generation || index >= segments.size) {
            if (speechGeneration.get() == generation) {
                activeSpeechCategory = SpeechCategory.NONE
            }
            abandonAudioFocus()
            return
        }
        val segment = segments[index]
        val isArabic = segment.languageCode.equals("ar", ignoreCase = true)
        applyFallbackVoice(engine, isArabic, forceOffline = forceOfflineVoice)

        val useSsml = isArabic &&
            !forcePlainFallback &&
            !ssmlRejectedByEngine &&
            supportsSsmlEngine(activeSystemEnginePackage)
        val payloadText = if (isArabic) {
            if (useSsml) {
                arabicLexicon.buildArabicSsml(segment.text, activeArabicLocaleTag)
            } else {
                arabicLexicon.applyVocalizedLexicon(segment.text)
            }
        } else {
            segment.text
        }

        val retryTag = if (forcePlainFallback || forceOfflineVoice) "fb" else "pri"
        val utteranceId = "horizon_fb_${generation}_${index}_$retryTag"
        var settled = false

        val advance = {
            mainHandler.post {
                if (!settled && !isReleased && speechGeneration.get() == generation) {
                    settled = true
                    clearSegmentTimeout()
                    if (index + 1 < segments.size) {
                        val nextRun = Runnable {
                            speakFallbackSegment(engine, segments, index + 1, speechRate, generation)
                        }
                        delayedStartRunnable = nextRun
                        mainHandler.postDelayed(nextRun, 25L)
                    } else {
                        if (speechGeneration.get() == generation) {
                            activeSpeechCategory = SpeechCategory.NONE
                        }
                        abandonAudioFocus()
                    }
                }
            }
        }

        val retryOfflineOrPlain = {
            mainHandler.post {
                if (!settled && !isReleased && speechGeneration.get() == generation) {
                    if (isArabic && (!forcePlainFallback || !forceOfflineVoice)) {
                        settled = true
                        clearSegmentTimeout()
                        if (useSsml) {
                            ssmlRejectedByEngine = true
                        }
                        speakFallbackSegment(
                            engine = engine,
                            segments = segments,
                            index = index,
                            speechRate = speechRate,
                            generation = generation,
                            forcePlainFallback = true,
                            forceOfflineVoice = true
                        )
                    } else {
                        advance()
                    }
                }
            }
        }

        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) {
                if (id == utteranceId) advance()
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                if (id == utteranceId) retryOfflineOrPlain()
            }

            override fun onError(id: String?, errorCode: Int) {
                if (id == utteranceId) retryOfflineOrPlain()
            }
        })

        clearSegmentTimeout()
        val timeoutRun = Runnable { advance() }
        segmentTimeoutRunnable = timeoutRun
        mainHandler.postDelayed(timeoutRun, 2800L)

        runCatching {
            if (abs(speechRate - lastFallbackSpeechRate) > 0.005f) {
                engine.setSpeechRate(speechRate)
                lastFallbackSpeechRate = speechRate
            }
            val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f) }
            if (engine.speak(payloadText, TextToSpeech.QUEUE_FLUSH, params, utteranceId) == TextToSpeech.ERROR) {
                retryOfflineOrPlain()
            }
        }.onFailure {
            retryOfflineOrPlain()
        }
    }

    private fun cancelActivePlayback() {
        pendingFallbackSpeech = null
        activeSpeechJob?.cancel()
        activeSpeechJob = null
        synchronized(playbackLock) {
            releaseAudioTrackQuietly()
            releaseMediaPlayerQuietly()
        }
        val stopOnMain: () -> Unit = {
            delayedStartRunnable?.let { mainHandler.removeCallbacks(it) }
            delayedStartRunnable = null
            clearSegmentTimeout()
            runCatching { fallbackTts?.stop() }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            stopOnMain()
        } else {
            mainHandler.post(stopOnMain)
        }
    }

    private fun clearSegmentTimeout() {
        segmentTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        segmentTimeoutRunnable = null
    }

    private fun releaseAudioTrackQuietly() {
        val track = activeAudioTrack
        activeAudioTrack = null
        if (track != null) {
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private fun releaseMediaPlayerQuietly() {
        val mp = mediaPlayer
        mediaPlayer = null
        if (mp != null) {
            runCatching {
                if (mp.isPlaying) mp.stop()
            }
            runCatching { mp.release() }
        }
    }

    private fun isLocaleSupported(engine: TextToSpeech, candidates: List<Locale>): Boolean {
        return candidates.any { locale ->
            val res = runCatching { engine.isLanguageAvailable(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    private fun isDeviceOnline(): Boolean {
        val cm = connectivityManager ?: return false
        return runCatching {
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(false)
    }

    private fun resolveHighestArabicLocaleTag(engine: TextToSpeech, selectedVoice: Voice?): String {
        val voiceTag = selectedVoice?.locale?.toLanguageTag()
        if (!voiceTag.isNullOrBlank()) return voiceTag
        ARABIC_FALLBACK_LOCALES.forEach { locale ->
            val res = runCatching { engine.isLanguageAvailable(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED) {
                return locale.toLanguageTag()
            }
        }
        return ArabicPronunciationLexicon.DEFAULT_ARABIC_HIGH_FIDELITY_LOCALE
    }

    private fun selectBestVoicePair(
        voices: List<Voice>,
        langPrefix: String,
        preferredTags: List<String>,
        networkAvailable: Boolean
    ): Pair<Voice?, Voice?> {
        val descriptors = voices.mapNotNull { voice ->
            val tag = voice.locale?.toLanguageTag()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            VoiceCandidateDescriptor(
                id = voice.name,
                localeTag = tag,
                quality = voice.quality,
                latency = voice.latency,
                isNetworkRequired = voice.isNetworkConnectionRequired,
                isInstalled = !voice.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
            )
        }
        val (primaryDesc, offlineDesc) = ArabicPronunciationLexicon.selectPrimaryAndOfflineVoices(
            candidates = descriptors,
            langPrefix = langPrefix,
            preferredTags = preferredTags,
            networkAvailable = networkAvailable
        )
        val byName = voices.associateBy { it.name }
        return byName[primaryDesc?.id] to byName[offlineDesc?.id]
    }

    private fun requestTransientAudioFocus() {
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener {}
                    .build()
                activeFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                activeFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        }
    }

    fun release() {
        isReleased = true
        speechGeneration.incrementAndGet()
        precacheJob?.cancel()
        cancelActivePlayback()
        abandonAudioFocus()
        scope.cancel()
        runCatching { playbackDispatcher.close() }
        runCatching { playbackExecutor.shutdownNow() }
        val tts = fallbackTts
        fallbackTts = null
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        systemTtsReady = false
    }

    companion object {
        private const val TAG = "VoiceAssistantPlayer"
        const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"
        const val SAMSUNG_TTS_PACKAGE = "com.samsung.SMT"
        const val DEFAULT_SPEECH_RATE = 0.88f
        const val MIN_SPEECH_RATE = 0.70f
        const val MAX_SPEECH_RATE = 1.15f
        const val CHIME_CLEARANCE_DELAY_MS = 340L
        const val AMBIENT_COOLDOWN_MS = 7_000L
        private const val HIGH_PRIORITY_GRACE_MS = 2_400L
        private const val INTERACTIVE_NEURAL_TIMEOUT_MS = 4_500L

        private val AMBIENT_LAUGHING_FR = listOf(
            "Arrête de rigoler, le scanner essaie de te reconnaître !",
            "Beau sourire ! Garde ton sérieux deux secondes pour le scan !",
            "On ne rigole plus un instant, la caméra valide ton passage !"
        )
        private val AMBIENT_RESTLESS_FR = listOf(
            "Doucement, ne bouge pas, le scanner a presque fini !",
            "Reste calme et regarde bien la caméra sans bouger !",
            "Un petit instant immobile, et c'est validé !"
        )
        private val AMBIENT_LAUGHING_AR = listOf(
            "لَا تَضْحَكْ، تَوَقَّفْ عَنِ الضَّحِكِ!",
            "اِبْتِسَامَةٌ جَمِيلَةٌ، لَكِنِ اثْبُتْ لَحْظَةً لِيَتَعَرَّفَ عَلَيْكَ الْمَاسِحُ!",
            "تَوَقَّفْ عَنِ الضَّحِكِ قَلِيلًا حَتَّى يَنْجَحَ الْمَسْحُ!"
        )
        private val AMBIENT_RESTLESS_AR = listOf(
            "لَا تَقْلَقْ، اثْبُتْ قَلِيلًا أَمَامَ الْكَامِيرَا!",
            "تَوَقَّفْ عَنِ الْحَرَكَةِ لَحْظَةً وَاحِدَةً وَسَيَتِمُّ تَسْجِيلُكَ فَوْرًا!",
            "اِهْدَأْ وَانْظُرْ مُبَاشَرَةً إِلَى الْكَامِيرَا!"
        )

        private val FRENCH_PREFERRED_TAGS = listOf("fr-fr", "fr-ca", "fr-be", "fr-ch", "fr")
        private val ARABIC_PREFERRED_TAGS = ArabicPronunciationLexicon.HIGH_FIDELITY_ARABIC_TAGS
        private val FRENCH_FALLBACK_LOCALES = listOf(Locale.FRANCE, Locale.FRENCH)
        private val ARABIC_FALLBACK_LOCALES = listOf(
            Locale.forLanguageTag("ar-XA"),
            Locale.forLanguageTag("ar-SA"),
            Locale.forLanguageTag("ar-AE"),
            Locale.forLanguageTag("ar-EG"),
            Locale.forLanguageTag("ar-DZ"),
            Locale.forLanguageTag("ar-MA"),
            Locale.forLanguageTag("ar")
        )

        fun supportsSsmlEngine(enginePackage: String?): Boolean {
            if (enginePackage.isNullOrBlank()) return false
            return enginePackage.equals(GOOGLE_TTS_PACKAGE, ignoreCase = true) ||
                enginePackage.equals(SAMSUNG_TTS_PACKAGE, ignoreCase = true)
        }

        fun buildAlreadyCheckedInPhrase(voiceLanguage: String): String {
            return if (voiceLanguage.equals("AR", ignoreCase = true)) {
                "مُسَجَّل مْسَبَّقاً"
            } else {
                "Déjà pointé"
            }
        }

        fun ambientLaughingPhrases(voiceLanguage: String): List<String> =
            if (voiceLanguage.equals("AR", ignoreCase = true)) AMBIENT_LAUGHING_AR else AMBIENT_LAUGHING_FR

        fun ambientRestlessPhrases(voiceLanguage: String): List<String> =
            if (voiceLanguage.equals("AR", ignoreCase = true)) AMBIENT_RESTLESS_AR else AMBIENT_RESTLESS_FR

        fun selectAmbientPhrase(
            cue: AmbientMoodCue,
            voiceLanguage: String,
            index: Int = 0
        ): String {
            val pool = when (cue) {
                AmbientMoodCue.LAUGHING -> ambientLaughingPhrases(voiceLanguage)
                AmbientMoodCue.RESTLESS -> ambientRestlessPhrases(voiceLanguage)
            }
            val safeIdx = ((index % pool.size) + pool.size) % pool.size
            return pool[safeIdx]
        }

        fun buildPreferredEngineOrder(installedEngines: List<String>, defaultEngine: String?): List<String> {
            return buildList {
                if (GOOGLE_TTS_PACKAGE in installedEngines) add(GOOGLE_TTS_PACKAGE)
                if (SAMSUNG_TTS_PACKAGE in installedEngines) add(SAMSUNG_TTS_PACKAGE)
                if (!defaultEngine.isNullOrBlank() && defaultEngine !in this) add(defaultEngine)
                installedEngines.forEach { pkg ->
                    if (pkg.isNotBlank() && pkg !in this) add(pkg)
                }
            }
        }

        fun buildGreetingPhrase(studentFullName: String, voiceLanguage: String): String {
            val cleanName = studentFullName.trim()
            return if (voiceLanguage.equals("AR", ignoreCase = true)) {
                "مرحباً $cleanName"
            } else {
                "Marhaban $cleanName"
            }
        }

        fun normalizeNameForSpeech(rawName: String): String {
            val collapsed = rawName
                .replace('_', ' ')
                .replace('/', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
            if (collapsed.isEmpty()) return ""

            return collapsed.split(" ").joinToString(" ") { token ->
                val letters = token.filter { it.isLetter() }
                if (letters.length >= 2 && letters.all { it.isUpperCase() }) {
                    token.split("-").joinToString("-") { part ->
                        part.lowercase(Locale.FRANCE).replaceFirstChar { ch ->
                            if (ch.isLowerCase()) ch.titlecase(Locale.FRANCE) else ch.toString()
                        }
                    }
                } else {
                    token
                }
            }
        }

        fun containsArabicScript(text: String): Boolean {
            return text.any { ch ->
                val code = ch.code
                code in 0x0600..0x06FF ||
                    code in 0x0750..0x077F ||
                    code in 0x08A0..0x08FF ||
                    code in 0xFB50..0xFDFF ||
                    code in 0xFE70..0xFEFF
            }
        }

        fun transliterateLatinToArabic(input: String): String {
            val normalized = input
                .lowercase(Locale.FRANCE)
                .replace('é', 'e')
                .replace('è', 'e')
                .replace('ê', 'e')
                .replace('ë', 'e')
                .replace('à', 'a')
                .replace('â', 'a')
                .replace('î', 'i')
                .replace('ï', 'i')
                .replace('ô', 'o')
                .replace('û', 'u')
                .replace('ù', 'u')
                .replace('ç', 's')
                .replace('-', ' ')

            val sb = StringBuilder(normalized.length * 2)
            var i = 0
            while (i < normalized.length) {
                val two = if (i + 1 < normalized.length) normalized.substring(i, i + 2) else ""
                when (two) {
                    "ch", "sh" -> { sb.append('ش'); i += 2; continue }
                    "ou" -> { sb.append('و'); i += 2; continue }
                    "kh" -> { sb.append('خ'); i += 2; continue }
                    "gh" -> { sb.append('غ'); i += 2; continue }
                    "th" -> { sb.append('ث'); i += 2; continue }
                    "ph" -> { sb.append('ف'); i += 2; continue }
                    "dj" -> { sb.append('ج'); i += 2; continue }
                    "ai", "ei", "ey" -> { sb.append("اي"); i += 2; continue }
                }
                val ch = normalized[i]
                val next = normalized.getOrNull(i + 1)
                when (ch) {
                    'a' -> sb.append('ا')
                    'b' -> sb.append('ب')
                    'c' -> sb.append(if (next == 'e' || next == 'i' || next == 'y') 'س' else 'ك')
                    'd' -> sb.append('د')
                    'e' -> if (next != null && next != ' ') sb.append('ي')
                    'f' -> sb.append('ف')
                    'g' -> sb.append(if (next == 'e' || next == 'i') 'ج' else 'غ')
                    'h' -> sb.append('ه')
                    'i', 'y' -> sb.append('ي')
                    'j' -> sb.append('ج')
                    'k' -> sb.append('ك')
                    'l' -> sb.append('ل')
                    'm' -> sb.append('م')
                    'n' -> sb.append('ن')
                    'o', 'u', 'w' -> sb.append('و')
                    'p' -> sb.append('ب')
                    'q' -> sb.append('ك')
                    'r' -> sb.append('ر')
                    's' -> sb.append('س')
                    't' -> sb.append('ت')
                    'v' -> sb.append('ف')
                    'x' -> sb.append("كس")
                    'z' -> sb.append('ز')
                    ' ' -> sb.append(' ')
                    else -> if (ch.isDigit()) sb.append(ch)
                }
                i++
            }
            return sb.toString().replace(Regex("\\s+"), " ").trim()
        }

        fun selectSpokenStudentName(
            firstName: String,
            lastName: String,
            fullName: String,
            readNameOrder: String
        ): String {
            val fallbackSplit = StudentEntity.splitFullName(fullName)
            val first = normalizeNameForSpeech(firstName.trim().ifEmpty { fallbackSplit.first })
            val last = normalizeNameForSpeech(lastName.trim().ifEmpty { fallbackSplit.second })
            val full = normalizeNameForSpeech(fullName)
            return when (readNameOrder.uppercase(Locale.ROOT)) {
                VoiceSpeechPreferences.ORDER_FIRST_ONLY ->
                    first.ifEmpty { last }.ifEmpty { full }
                VoiceSpeechPreferences.ORDER_LAST_ONLY ->
                    last.ifEmpty { first }.ifEmpty { full }
                VoiceSpeechPreferences.ORDER_LAST_FIRST ->
                    listOf(last, first).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { full }
                else ->
                    listOf(first, last).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { full }
            }
        }

        fun resolveGreetingText(customGreeting: String, voiceLanguage: String): String {
            val trimmed = customGreeting.trim()
            if (trimmed.isNotEmpty()) return trimmed
            return if (voiceLanguage.equals("AR", ignoreCase = true)) "مرحباً" else "Marhabane"
        }

        fun resolveClosingText(
            closingEnabled: Boolean,
            customClosing: String,
            voiceLanguage: String
        ): String {
            if (!closingEnabled) return ""
            val trimmed = customClosing.trim()
            if (trimmed.isNotEmpty()) return trimmed
            return if (voiceLanguage.equals("AR", ignoreCase = true)) "بالصحة و الهنا" else "Bon appétit"
        }

        fun buildCustomGreetingTranscript(
            student: StudentEntity,
            preferences: VoiceSpeechPreferences
        ): String = buildCustomGreetingTranscript(
            firstName = student.resolvedFirstName,
            lastName = student.resolvedLastName,
            fullName = student.displayFullName,
            preferences = preferences
        )

        fun buildCustomGreetingTranscript(
            firstName: String,
            lastName: String,
            fullName: String,
            preferences: VoiceSpeechPreferences
        ): String {
            val spokenName = selectSpokenStudentName(
                firstName = firstName,
                lastName = lastName,
                fullName = fullName,
                readNameOrder = preferences.readNameOrder
            )
            if (spokenName.isEmpty()) return ""
            val greeting = resolveGreetingText(preferences.customGreeting, preferences.voiceLanguage)
            val closing = resolveClosingText(
                closingEnabled = preferences.closingEnabled,
                customClosing = preferences.customClosing,
                voiceLanguage = preferences.voiceLanguage
            )
            val separator = if (preferences.voiceLanguage.equals("AR", ignoreCase = true)) "، " else ", "
            return listOf(greeting, spokenName, closing)
                .filter { it.isNotBlank() }
                .joinToString(separator)
        }

        fun planCustomSpeechSegments(
            firstName: String,
            lastName: String,
            fullName: String,
            preferences: VoiceSpeechPreferences,
            hasArabicVoice: Boolean,
            hasFrenchVoice: Boolean
        ): List<SpeechSegment> {
            val spokenName = selectSpokenStudentName(
                firstName = firstName,
                lastName = lastName,
                fullName = fullName,
                readNameOrder = preferences.readNameOrder
            )
            if (spokenName.isEmpty()) return emptyList()

            val preferArabic = preferences.voiceLanguage.equals("AR", ignoreCase = true)
            val parts = listOf(
                resolveGreetingText(preferences.customGreeting, preferences.voiceLanguage),
                spokenName,
                resolveClosingText(
                    preferences.closingEnabled,
                    preferences.customClosing,
                    preferences.voiceLanguage
                )
            ).filter { it.isNotBlank() }

            val rawSegments = parts.mapNotNull { part ->
                val isArabicText = containsArabicScript(part)
                when {
                    isArabicText && hasArabicVoice -> SpeechSegment(part, "ar")
                    !isArabicText && hasFrenchVoice -> SpeechSegment(part, "fr")
                    !isArabicText && hasArabicVoice ->
                        SpeechSegment(transliterateLatinToArabic(part).ifBlank { part }, "ar")
                    isArabicText -> {
                        val fallbackText = if (part == "مرحباً") "Marhabane" else part
                        if (preferArabic && hasArabicVoice) SpeechSegment(part, "ar")
                        else SpeechSegment(fallbackText, "fr")
                    }
                    else -> SpeechSegment(part, "fr")
                }
            }
            if (rawSegments.isEmpty()) return emptyList()

            // Merge consecutive segments with the same language for zero-gap fluid pronunciation
            val merged = ArrayList<SpeechSegment>(rawSegments.size)
            for (seg in rawSegments) {
                val last = merged.lastOrNull()
                if (last != null && last.languageCode == seg.languageCode) {
                    val sep = if (seg.languageCode == "ar") "، " else ", "
                    merged[merged.lastIndex] = last.copy(text = "${last.text}$sep${seg.text}")
                } else {
                    merged.add(seg)
                }
            }
            return merged
        }

        fun planSpeechSegments(
            studentFullName: String,
            preferredLanguage: String,
            hasArabicVoice: Boolean,
            hasFrenchVoice: Boolean
        ): List<SpeechSegment> {
            val cleanName = normalizeNameForSpeech(studentFullName)
            if (cleanName.isEmpty()) return emptyList()

            val preferArabicGreeting = preferredLanguage.equals("AR", ignoreCase = true)
            val greetingLang = if (preferArabicGreeting && hasArabicVoice) "ar" else "fr"
            val nameIsArabic = containsArabicScript(cleanName)

            val resolvedName: String
            val nameLang: String
            when {
                nameIsArabic && hasArabicVoice -> {
                    resolvedName = cleanName
                    nameLang = "ar"
                }
                !nameIsArabic && hasFrenchVoice -> {
                    resolvedName = cleanName
                    nameLang = "fr"
                }
                !nameIsArabic && hasArabicVoice -> {
                    resolvedName = transliterateLatinToArabic(cleanName).ifBlank { cleanName }
                    nameLang = "ar"
                }
                nameIsArabic -> {
                    resolvedName = cleanName
                    nameLang = "ar"
                }
                else -> {
                    resolvedName = cleanName
                    nameLang = "fr"
                }
            }

            return if (greetingLang == nameLang) {
                val combined = if (greetingLang == "ar") {
                    "مرحباً، $resolvedName"
                } else {
                    "Marhabane, $resolvedName"
                }
                listOf(SpeechSegment(text = combined, languageCode = greetingLang))
            } else {
                val greetingOnly = if (greetingLang == "ar") "مرحباً" else "Marhabane,"
                listOf(
                    SpeechSegment(text = greetingOnly, languageCode = greetingLang),
                    SpeechSegment(text = resolvedName, languageCode = nameLang)
                )
            }
        }

        fun openArabicVoiceInstall(context: Context) {
            val googleInstall = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
                .setPackage(GOOGLE_TTS_PACKAGE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val genericInstall = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val opened = runCatching { context.startActivity(googleInstall) }.isSuccess ||
                runCatching { context.startActivity(genericInstall) }.isSuccess
            if (!opened) {
                openTtsSettings(context)
            }
        }

        fun openTtsSettings(context: Context) {
            val ttsSettings = Intent("com.android.settings.TTS_SETTINGS")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val installData = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val fallback = Intent(Settings.ACTION_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val opened = runCatching { context.startActivity(ttsSettings) }.isSuccess ||
                runCatching { context.startActivity(installData) }.isSuccess
            if (!opened) {
                runCatching { context.startActivity(fallback) }
            }
        }
    }
}
