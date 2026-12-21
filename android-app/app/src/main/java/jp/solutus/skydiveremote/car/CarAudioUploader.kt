package jp.solutus.skydiveremote.car

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.annotations.ExperimentalCarApi
import androidx.car.app.media.CarAudioRecord
import androidx.core.content.ContextCompat
import jp.solutus.skydiveremote.SkydiveSessionRepository
import jp.solutus.skydiveremote.audio.MicInputMode
import jp.solutus.skydiveremote.audio.Pcm16kTo24kResampler
import jp.solutus.skydiveremote.voice.EffectiveVoiceRoute
import jp.solutus.skydiveremote.voice.MicTriggerMode
import jp.solutus.skydiveremote.voice.VoiceTargetRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Unified car-side voice controller synced with Pixel 8's settings in [SkydiveSessionRepository]:
 * - Respects [MicInputMode] (`MUTE` blocks; `BUILTIN` uses Pixel 8's built-in mic directly;
 *   `AUTO`/`BLUETOOTH` prefers [CarAudioRecord] with fallback to Pixel 8 mic).
 * - Respects [VoiceTargetRouter] (`Auto` / `Skydive` / `Gemini` / `Antigravity`):
 *   - Live audio targets (Skydive live voice, Web Gemini BlackHole) stream `[0x03]` packets with `target`.
 *   - Text dictation targets (Antigravity, generic focused text fields) delegate to Pixel 8's STT pipeline.
 * - Respects [MicTriggerMode]:
 *   - `TOGGLE`: manual tap-to-start / tap-to-stop (disables VAD auto-stop so thinking pauses do not cut off).
 *   - `HOLD`: auto-stops on trailing silence via [CarVoiceActivityDetector] (or tap again to stop early).
 */
class CarAudioUploader(
    private val carContext: CarContext,
    private val repository: SkydiveSessionRepository,
    private val onStateChanged: (active: Boolean, statusText: String?) -> Unit
) {
    companion object {
        private const val TAG = "CarAudioUploader"
        // 20 ms at 16 kHz mono s16le = 320 samples = 640 bytes -> upsamples to 960 bytes (20 ms @ 24 kHz)
        private const val CHUNK_BYTES_16K = 640
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = AtomicBoolean(false)
    private val usingFallbackMic = AtomicBoolean(false)
    private val usingPhoneDictation = AtomicBoolean(false)
    private val resampler = Pcm16kTo24kResampler()
    private val vad = CarVoiceActivityDetector()

    @Volatile
    private var carAudioRecord: CarAudioRecord? = null
    private var readJob: Job? = null

    val isActive: Boolean
        get() = active.get() || repository.isPttHeld.value

    fun toggle(): Boolean {
        return if (isActive) {
            stop()
            false
        } else {
            start()
        }
    }

    @androidx.annotation.OptIn(ExperimentalCarApi::class)
    fun start(): Boolean {
        if (isActive) return true

        if (ContextCompat.checkSelfPermission(
                carContext,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            onStateChanged(false, "Pixel側でマイク権限を許可してください")
            return false
        }

        if (repository.micInputMode.value == MicInputMode.MUTE) {
            onStateChanged(false, "Pixel側でマイク消音に設定されています")
            return false
        }

        repository.connectIfNeeded()

        val route = VoiceTargetRouter.resolve(
            selected = repository.selectedVoiceTarget.value,
            macTarget = repository.macActiveTarget.value,
            skydiveInputMode = repository.skydiveInputMode.value
        )
        val triggerMode = repository.micTriggerMode.value
        val useVadAutoStop = (triggerMode == MicTriggerMode.HOLD)

        // Text dictation targets (e.g. Antigravity or generic focused text field) delegate to Pixel 8 STT pipeline
        if (route is EffectiveVoiceRoute.TextDictation) {
            usingPhoneDictation.set(true)
            active.set(true)
            repository.onPttPressed()
            onStateChanged(
                true,
                "${route.displayTargetName} 音声認識中 (${triggerMode.shortLabel})"
            )
            readJob = scope.launch {
                try {
                    while (isActive && active.get()) {
                        delay(120L)
                        if (!repository.isPttHeld.value) {
                            break
                        }
                    }
                } finally {
                    stopInternal(notify = true, statusText = null)
                }
            }
            return true
        }

        val liveRoute = route as EffectiveVoiceRoute.SkydiveAudio
        val wireTarget = liveRoute.wireTarget
        val autoSubmit = repository.voiceAutoSubmit.value
        val preferPixelBuiltInMic = (repository.micInputMode.value == MicInputMode.BUILTIN)

        vad.reset(System.currentTimeMillis())

        val record = if (preferPixelBuiltInMic) {
            null
        } else {
            try {
                CarAudioRecord.create(carContext).also { it.startRecording() }
            } catch (e: Exception) {
                Log.w(TAG, "CarAudioRecord unavailable, falling back to Pixel mic: ${e.message}")
                null
            }
        }

        if (record == null) {
            usingFallbackMic.set(true)
            active.set(true)
            repository.setFallbackPhoneMicStreaming(
                active = true,
                target = wireTarget,
                autoSubmit = autoSubmit
            )
            val micSourceLabel = if (preferPixelBuiltInMic) "Pixel内蔵マイク" else "Pixelマイク"
            val modeSuffix = if (useVadAutoStop) "自動停止VAD" else "トグル手動停止"
            onStateChanged(true, "$micSourceLabel 送信中 ($modeSuffix)")

            if (useVadAutoStop) {
                readJob = scope.launch {
                    var stopMessage: String? = null
                    try {
                        while (isActive && active.get()) {
                            delay(40L)
                            val eval = vad.onAudioFrame(
                                level = repository.micLevel.value,
                                nowMs = System.currentTimeMillis()
                            )
                            if (eval.shouldStop) {
                                stopMessage = stopReasonLabel(eval.stopReason)
                                break
                            }
                        }
                    } finally {
                        stopInternal(notify = true, statusText = stopMessage)
                    }
                }
            }
            return true
        }

        usingFallbackMic.set(false)
        carAudioRecord = record
        resampler.reset()
        active.set(true)
        repository.setCarMicStreamingState(
            active = true,
            target = wireTarget,
            autoSubmit = autoSubmit
        )
        val modeSuffix = if (useVadAutoStop) "話し終えると自動停止" else "再タップで停止"
        onStateChanged(true, "車載マイク送信中 ($modeSuffix)")

        readJob = scope.launch {
            val buf = ByteArray(CHUNK_BYTES_16K)
            var stopMessage: String? = null
            try {
                while (isActive && active.get()) {
                    val bytesRead = try {
                        record.read(buf, 0, buf.size)
                    } catch (e: Exception) {
                        Log.w(TAG, "CarAudioRecord read ended: ${e.message}")
                        -1
                    }
                    if (bytesRead <= 0) {
                        break
                    }
                    val (packet, level) = resampler.upsampleToWirePacket(buf, bytesRead)
                    if (packet.size > 1) {
                        repository.sendCarAudioPacket(packet, level)
                    }
                    if (useVadAutoStop) {
                        val eval = vad.onAudioFrame(level = level, nowMs = System.currentTimeMillis())
                        if (eval.shouldStop) {
                            stopMessage = stopReasonLabel(eval.stopReason)
                            break
                        }
                    }
                }
            } finally {
                stopInternal(notify = true, statusText = stopMessage)
            }
        }
        return true
    }

    private fun stopReasonLabel(reason: CarVoiceActivityDetector.StopReason): String? = when (reason) {
        CarVoiceActivityDetector.StopReason.TRAILING_SILENCE -> "発話終了により送信完了"
        CarVoiceActivityDetector.StopReason.INITIAL_NO_SPEECH -> "無音のためマイク送信を停止"
        CarVoiceActivityDetector.StopReason.MAX_DURATION -> "最大録音時間(45秒)に達したため自動停止"
        CarVoiceActivityDetector.StopReason.NONE -> null
    }

    fun stop() {
        if (!active.get() && repository.isPttHeld.value) {
            repository.onPttReleased()
            onStateChanged(false, null)
            return
        }
        stopInternal(notify = true, statusText = null)
    }

    @androidx.annotation.OptIn(ExperimentalCarApi::class)
    private fun stopInternal(notify: Boolean, statusText: String?) {
        val wasActive = active.getAndSet(false)
        val currentJob = readJob
        readJob = null
        if (currentJob != null && currentJob.isActive) {
            currentJob.cancel()
        }

        val rec = carAudioRecord
        carAudioRecord = null
        if (rec != null) {
            runCatching { rec.stopRecording() }
        }

        if (usingPhoneDictation.getAndSet(false)) {
            if (repository.isPttHeld.value) {
                repository.onPttReleased()
            }
        } else if (usingFallbackMic.getAndSet(false)) {
            repository.setFallbackPhoneMicStreaming(false)
        } else if (wasActive) {
            repository.setCarMicStreamingState(false)
        }

        if (wasActive && notify) {
            onStateChanged(false, statusText)
        }
    }

    fun destroy() {
        stopInternal(notify = false, statusText = null)
        scope.cancel()
    }
}
