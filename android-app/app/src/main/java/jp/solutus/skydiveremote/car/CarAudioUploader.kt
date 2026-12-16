package jp.solutus.skydiveremote.car

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.annotations.ExperimentalCarApi
import androidx.car.app.media.CarAudioRecord
import androidx.core.content.ContextCompat
import jp.solutus.skydiveremote.SkydiveSessionRepository
import jp.solutus.skydiveremote.audio.Pcm16kTo24kResampler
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
 * Captures vehicle microphone audio via AndroidX Car App Library [CarAudioRecord]
 * (16 kHz mono s16le from AARE / Android Auto), resamples to 24 kHz mono s16le, streams
 * `[0x03]` packets to the MacBook host, and runs [CarVoiceActivityDetector] to automatically
 * stop transmission after trailing silence or max duration for safe hands-free driving.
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
    private val resampler = Pcm16kTo24kResampler()
    private val vad = CarVoiceActivityDetector()

    @Volatile
    private var carAudioRecord: CarAudioRecord? = null
    private var readJob: Job? = null

    val isActive: Boolean
        get() = active.get()

    fun toggle(): Boolean {
        return if (active.get()) {
            stop()
            false
        } else {
            start()
        }
    }

    @androidx.annotation.OptIn(ExperimentalCarApi::class)
    fun start(): Boolean {
        if (active.get()) return true

        if (ContextCompat.checkSelfPermission(
                carContext,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            onStateChanged(false, "Pixel側でマイク権限を許可してください")
            return false
        }

        repository.connectIfNeeded()
        vad.reset(System.currentTimeMillis())

        val record = try {
            CarAudioRecord.create(carContext).also { it.startRecording() }
        } catch (e: Exception) {
            Log.w(TAG, "CarAudioRecord unavailable, falling back to local AudioRecord: ${e.message}")
            null
        }

        if (record == null) {
            usingFallbackMic.set(true)
            active.set(true)
            repository.setFallbackPhoneMicStreaming(true)
            onStateChanged(true, "マイク送信中 (自動停止VAD有効)")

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
            return true
        }

        usingFallbackMic.set(false)
        carAudioRecord = record
        resampler.reset()
        active.set(true)
        repository.setCarMicStreamingState(true)
        onStateChanged(true, "車載マイク送信中 (話し終えると自動停止)")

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
                    val eval = vad.onAudioFrame(level = level, nowMs = System.currentTimeMillis())
                    if (eval.shouldStop) {
                        stopMessage = stopReasonLabel(eval.stopReason)
                        break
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

        if (usingFallbackMic.getAndSet(false)) {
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
