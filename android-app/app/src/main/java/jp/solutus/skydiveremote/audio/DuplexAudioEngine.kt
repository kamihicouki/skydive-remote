package jp.solutus.skydiveremote.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Full-duplex 24 kHz 16-bit mono audio engine:
 * - Plays incoming Mac system audio (Skydive voice responses) with low-latency AudioTrack
 *   using USAGE_MEDIA + CONTENT_TYPE_SPEECH so Bluetooth earphones stay on high-quality A2DP
 *   (and never drop into HFP/SCO call mode).
 * - Always pins microphone capture to the phone's built-in microphone (`TYPE_BUILTIN_MIC`)
 *   via `AudioRecord.setPreferredDevice(...)` + `MODE_NORMAL` + cleared communication device,
 *   even while Bluetooth earphones/headsets are connected, and dynamically re-pins via
 *   `AudioDeviceCallback` on device changes.
 * - In Android Auto / AARE car mode, uses USAGE_MEDIA playback so AARE's Shizuku audio capture
 *   forwards Mac voice output cleanly to car speakers without triggering Bluetooth HFP call mode.
 */
class DuplexAudioEngine(context: Context) {
    companion object {
        const val SAMPLE_RATE = 24000
        const val FRAME_SAMPLES_20MS = 480 // 20 ms @ 24 kHz
        const val FRAME_BYTES_20MS = FRAME_SAMPLES_20MS * 2 // 960 bytes
    }

    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val micLock = Any()
    private val trackLock = Any()
    private var audioTrack: AudioTrack? = null
    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var captureJob: Job? = null
    private var deviceCallbackRegistered = false

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (!isRunning.get() || isCarOutputMode.get()) return
            configureBuiltInMicAudioRouting()
            repinBuiltInMicOnActiveRecord()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (!isRunning.get() || isCarOutputMode.get()) return
            configureBuiltInMicAudioRouting()
            repinBuiltInMicOnActiveRecord()
        }
    }

    private val isRunning = AtomicBoolean(false)
    private val isPttActive = AtomicBoolean(false)
    private val isExternalMicActive = AtomicBoolean(false)
    private val isCarOutputMode = AtomicBoolean(false)

    @Volatile
    private var micPermissionGranted: Boolean = false
    @Volatile
    private var isSpeakerMuted: Boolean = false

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    var onPttAudioFrame: ((ByteArray) -> Unit)? = null
    var onPttReleasedPacket: (() -> Unit)? = null

    @SuppressLint("MissingPermission")
    fun start(hasMicPermission: Boolean, startLocalMic: Boolean = !isCarOutputMode.get()) {
        micPermissionGranted = hasMicPermission
        if (!isRunning.getAndSet(true)) {
            if (!isCarOutputMode.get()) {
                configureBuiltInMicAudioRouting()
                registerAudioDeviceCallback()
            }
            startPlaybackTrack()
        }
        if (hasMicPermission && startLocalMic) {
            ensureMicCaptureRunning()
        }
    }

    /**
     * Switches audio playback attributes between phone mode (VOICE_COMMUNICATION) and
     * car projection mode (USAGE_MEDIA for AARE Shizuku car speaker capture).
     */
    fun setCarOutputMode(enabled: Boolean) {
        val prev = isCarOutputMode.getAndSet(enabled)
        if (prev == enabled) return
        if (!isRunning.get()) return

        if (enabled) {
            unregisterAudioDeviceCallback()
            stopMicCapture()
            restoreNormalAudioRouting()
        } else {
            configureBuiltInMicAudioRouting()
            registerAudioDeviceCallback()
            if (micPermissionGranted) {
                ensureMicCaptureRunning()
            }
        }
        restartPlaybackTrack()
    }

    /**
     * Called by CarAudioUploader while transmitting from the vehicle's CarAudioRecord
     * so incoming Mac audio ducks cleanly and UI level meter reflects car mic input.
     */
    fun setExternalMicActive(active: Boolean) {
        isExternalMicActive.set(active)
        if (!active && !isPttActive.get()) {
            _micLevel.value = 0f
        }
        updateTrackVolume()
    }

    fun updateExternalMicLevel(level: Float) {
        if (isExternalMicActive.get()) {
            _micLevel.value = level.coerceIn(0f, 1f)
        }
    }

    /**
     * Temporarily releases AudioRecord while Android's built-in SpeechRecognizer
     * captures voice dictation for text-input targets (Antigravity / Gemini), then
     * resumes low-latency capture once dictation completes.
     */
    fun suspendMicForSpeechRecognizer(suspended: Boolean, resumeLocalMic: Boolean = true) {
        if (suspended) {
            isPttActive.set(false)
            isExternalMicActive.set(true)
            stopMicCapture()
            // Keep BT SCO cleared / MODE_NORMAL so Android SpeechRecognizer also captures
            // from the Pixel's built-in microphone rather than a Bluetooth headset mic.
            if (!isCarOutputMode.get()) {
                configureBuiltInMicAudioRouting()
            }
            updateTrackVolume()
        } else {
            isExternalMicActive.set(false)
            if (!isPttActive.get()) {
                _micLevel.value = 0f
            }
            updateTrackVolume()
            if (resumeLocalMic && isRunning.get() && micPermissionGranted && !isCarOutputMode.get()) {
                ensureMicCaptureRunning()
            }
        }
    }

    fun onForegrounded() {
        if (!isRunning.get()) return
        if (!isCarOutputMode.get()) {
            configureBuiltInMicAudioRouting()
            registerAudioDeviceCallback()
        }
        synchronized(trackLock) {
            if (audioTrack == null) {
                startPlaybackTrackLocked()
            }
        }
        if (micPermissionGranted && !isCarOutputMode.get()) {
            ensureMicCaptureRunning()
        }
    }

    fun onBackgrounded() {
        setPttPressed(false)
        if (!isCarOutputMode.get()) {
            stopMicCapture()
        }
    }

    fun stop() {
        if (!isRunning.getAndSet(false)) return
        isPttActive.set(false)
        isExternalMicActive.set(false)
        _micLevel.value = 0f

        unregisterAudioDeviceCallback()
        stopMicCapture()
        stopPlaybackTrack()
        restoreNormalAudioRouting()
    }

    fun destroy() {
        stop()
        engineScope.cancel()
    }

    fun setPttPressed(pressed: Boolean) {
        if (pressed && isRunning.get() && micPermissionGranted) {
            ensureMicCaptureRunning()
        }
        val prev = isPttActive.getAndSet(pressed)
        updateTrackVolume()
        if (!pressed && prev) {
            _micLevel.value = 0f
            onPttReleasedPacket?.invoke()
        }
    }

    fun setSpeakerMuted(muted: Boolean) {
        isSpeakerMuted = muted
        updateTrackVolume()
    }

    fun playRemotePcmFrame(data: ByteArray, offset: Int, length: Int) {
        if (!isRunning.get() || isSpeakerMuted || length <= 0) return
        val track = audioTrack ?: return
        try {
            track.write(data, offset, length, AudioTrack.WRITE_NON_BLOCKING)
        } catch (_: Exception) {
        }
    }

    private fun updateTrackVolume() {
        val track = audioTrack ?: return
        val targetGain = when {
            isSpeakerMuted -> 0.0f
            isPttActive.get() || isExternalMicActive.get() -> 0.22f
            else -> 1.0f
        }
        try {
            track.setVolume(targetGain)
        } catch (_: Exception) {
        }
    }

    private fun startPlaybackTrack() {
        synchronized(trackLock) {
            startPlaybackTrackLocked()
        }
    }

    private fun restartPlaybackTrack() {
        synchronized(trackLock) {
            stopPlaybackTrackLocked()
            startPlaybackTrackLocked()
        }
    }

    private fun stopPlaybackTrack() {
        synchronized(trackLock) {
            stopPlaybackTrackLocked()
        }
    }

    private fun stopPlaybackTrackLocked() {
        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.release()
        } catch (_: Exception) {
        }
        audioTrack = null
    }

    private fun startPlaybackTrackLocked() {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(FRAME_BYTES_20MS * 4)

        // Use USAGE_MEDIA + CONTENT_TYPE_SPEECH so Bluetooth earphones stay in high-quality A2DP
        // output mode and never force-switch microphone input to Bluetooth HFP/SCO.
        val usage = AudioAttributes.USAGE_MEDIA

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setBufferSizeInBytes(minBuf)
            .build()

        track.play()
        audioTrack = track
        updateTrackVolume()
    }

    @SuppressLint("MissingPermission")
    private fun ensureMicCaptureRunning() {
        synchronized(micLock) {
            val existing = audioRecord
            val jobActive = captureJob?.isActive == true
            if (existing != null &&
                existing.state == AudioRecord.STATE_INITIALIZED &&
                existing.recordingState == AudioRecord.RECORDSTATE_RECORDING &&
                jobActive
            ) {
                return
            }
            stopMicCaptureLocked()
            startMicCaptureLocked()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startMicCaptureLocked() {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(FRAME_BYTES_20MS * 4)

        // VOICE_RECOGNITION avoids forcing Bluetooth HFP/SCO routing while preserving
        // clean speech gain and noise suppression on the phone's built-in microphone.
        val audioSource = MediaRecorder.AudioSource.VOICE_RECOGNITION

        val record = try {
            AudioRecord(
                audioSource,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf
            )
        } catch (_: Exception) {
            return
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return
        }

        // Explicitly pin capture to the device's built-in microphone even when BT headsets are connected.
        findBuiltInMicDevice()?.let { builtInMic ->
            try {
                record.preferredDevice = builtInMic
            } catch (_: Exception) {
            }
        }

        val sessionId = record.audioSessionId
        if (!isCarOutputMode.get() && AcousticEchoCanceler.isAvailable()) {
            echoCanceler = try {
                AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            } catch (_: Exception) {
                null
            }
        }
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = try {
                NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            } catch (_: Exception) {
                null
            }
        }

        try {
            record.startRecording()
        } catch (_: Exception) {
            record.release()
            return
        }
        audioRecord = record

        captureJob = engineScope.launch {
            val pcmBuf = ByteArray(FRAME_BYTES_20MS)
            val shortView = ShortArray(FRAME_SAMPLES_20MS)
            var consecutiveErrors = 0

            while (isActive && isRunning.get()) {
                val readBytes = try {
                    record.read(pcmBuf, 0, FRAME_BYTES_20MS)
                } catch (_: Exception) {
                    -1
                }

                if (readBytes < 0) {
                    consecutiveErrors++
                    if (consecutiveErrors >= 3) {
                        delay(150L)
                        synchronized(micLock) {
                            if (audioRecord === record && isRunning.get() && micPermissionGranted) {
                                stopMicCaptureLocked()
                                startMicCaptureLocked()
                            }
                        }
                        return@launch
                    }
                    delay(20L)
                    continue
                }
                consecutiveErrors = 0
                if (readBytes == 0) {
                    delay(5L)
                    continue
                }

                if (isPttActive.get()) {
                    val packet = ByteArray(1 + readBytes)
                    packet[0] = 0x03
                    System.arraycopy(pcmBuf, 0, packet, 1, readBytes)
                    onPttAudioFrame?.invoke(packet)

                    val samples = readBytes / 2
                    ByteBuffer.wrap(pcmBuf, 0, readBytes)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .asShortBuffer()
                        .get(shortView, 0, samples)
                    var sumSq = 0.0
                    for (i in 0 until samples) {
                        val norm = shortView[i] / 32768.0
                        sumSq += norm * norm
                    }
                    val rms = sqrt(sumSq / samples.coerceAtLeast(1)).toFloat()
                    _micLevel.value = (rms * 3.8f).coerceIn(0f, 1f)
                }
            }
        }
    }

    private fun stopMicCapture() {
        synchronized(micLock) {
            stopMicCaptureLocked()
        }
    }

    private fun stopMicCaptureLocked() {
        captureJob?.cancel()
        captureJob = null

        try {
            echoCanceler?.release()
        } catch (_: Exception) {
        }
        echoCanceler = null

        try {
            noiseSuppressor?.release()
        } catch (_: Exception) {
        }
        noiseSuppressor = null

        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
    }

    private fun findBuiltInMicDevice(): AudioDeviceInfo? {
        return try {
            val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            val candidates = inputs.map { dev ->
                InputMicCandidate(
                    id = dev.id,
                    type = dev.type,
                    address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) dev.address else "",
                    productName = dev.productName?.toString().orEmpty()
                )
            }
            val preferredId = BuiltInMicRoutingPolicy.selectPreferredBuiltInMicId(candidates)
                ?: return null
            inputs.firstOrNull { it.id == preferredId }
        } catch (_: Exception) {
            null
        }
    }

    private fun repinBuiltInMicOnActiveRecord() {
        synchronized(micLock) {
            val record = audioRecord ?: return
            findBuiltInMicDevice()?.let { builtInMic ->
                try {
                    record.preferredDevice = builtInMic
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun registerAudioDeviceCallback() {
        if (deviceCallbackRegistered) return
        try {
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, null)
            deviceCallbackRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterAudioDeviceCallback() {
        if (!deviceCallbackRegistered) return
        try {
            audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        } catch (_: Exception) {
        }
        deviceCallbackRegistered = false
    }

    /**
     * Ensures Bluetooth SCO/BLE communication routing is NEVER engaged so both AudioRecord
     * and Android SpeechRecognizer always use the Pixel's built-in microphone, while playback
     * continues to route to Bluetooth A2DP earphones (or speaker) via USAGE_MEDIA.
     */
    @Suppress("DEPRECATION")
    private fun configureBuiltInMicAudioRouting() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            }
            if (audioManager.isBluetoothScoOn) {
                audioManager.isBluetoothScoOn = false
            }
            try {
                audioManager.stopBluetoothSco()
            } catch (_: Exception) {
            }
            audioManager.mode = AudioManager.MODE_NORMAL
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreNormalAudioRouting() {
        configureBuiltInMicAudioRouting()
    }
}
