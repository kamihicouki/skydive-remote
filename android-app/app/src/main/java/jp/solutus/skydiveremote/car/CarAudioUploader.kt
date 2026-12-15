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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures vehicle microphone audio via AndroidX Car App Library [CarAudioRecord]
 * (16 kHz mono s16le from AARE / Android Auto), resamples to 24 kHz mono s16le, and streams
 * `[0x03]` packets to the MacBook host.
 *
 * If the host cannot open [CarAudioRecord] (for example, Car API level < 5 or host refusal),
 * falls back cleanly to [SkydiveSessionRepository.setFallbackPhoneMicStreaming] (which works
 * with AARE's Shizuku "Car microphone for phone apps" routing).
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
            onStateChanged(true, "マイク送信中 (端末/Shizuku)")
            return true
        }

        usingFallbackMic.set(false)
        carAudioRecord = record
        resampler.reset()
        active.set(true)
        repository.setCarMicStreamingState(true)
        onStateChanged(true, "車載マイク送信中")

        readJob = scope.launch {
            val buf = ByteArray(CHUNK_BYTES_16K)
            try {
                while (isActive && active.get()) {
                    val bytesRead = try {
                        record.read(buf, 0, buf.size)
                    } catch (e: Exception) {
                        Log.w(TAG, "CarAudioRecord read ended: ${e.message}")
                        -1
                    }
                    if (bytesRead <= 0) {
                        // Host stopped the car microphone (e.g., second steering-wheel button press)
                        break
                    }
                    val (packet, level) = resampler.upsampleToWirePacket(buf, bytesRead)
                    if (packet.size > 1) {
                        repository.sendCarAudioPacket(packet, level)
                    }
                }
            } finally {
                stopInternal(notify = true)
            }
        }
        return true
    }

    fun stop() {
        stopInternal(notify = true)
    }

    @androidx.annotation.OptIn(ExperimentalCarApi::class)
    private fun stopInternal(notify: Boolean) {
        val wasActive = active.getAndSet(false)
        readJob?.cancel()
        readJob = null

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
            onStateChanged(false, null)
        }
    }

    fun destroy() {
        stopInternal(notify = false)
        scope.cancel()
    }
}
