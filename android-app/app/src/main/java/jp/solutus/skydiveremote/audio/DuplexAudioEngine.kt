package jp.solutus.skydiveremote.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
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
 * - Plays incoming Mac system audio (Skydive voice responses) with low-latency AudioTrack,
 *   applying automatic ducking while Push-to-Talk is held down.
 * - Keeps AudioRecord warm in VOICE_COMMUNICATION mode (hardware AcousticEchoCanceler + NoiseSuppressor)
 *   while foregrounded, automatically recovering if Android suspends or invalidates the mic handle
 *   after backgrounding. Transmits frames ONLY while PTT is pressed.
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
    private var audioTrack: AudioTrack? = null
    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var captureJob: Job? = null

    private val isRunning = AtomicBoolean(false)
    private val isPttActive = AtomicBoolean(false)
    @Volatile
    private var micPermissionGranted: Boolean = false
    @Volatile
    private var isSpeakerMuted: Boolean = false

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    var onPttAudioFrame: ((ByteArray) -> Unit)? = null
    var onPttReleasedPacket: (() -> Unit)? = null

    @SuppressLint("MissingPermission")
    fun start(hasMicPermission: Boolean) {
        micPermissionGranted = hasMicPermission
        if (!isRunning.getAndSet(true)) {
            configureVoiceCommunicationRouting()
            startPlaybackTrack()
        }
        if (hasMicPermission) {
            ensureMicCaptureRunning()
        }
    }

    fun onForegrounded() {
        if (!isRunning.get()) return
        configureVoiceCommunicationRouting()
        if (audioTrack == null) {
            startPlaybackTrack()
        }
        if (micPermissionGranted) {
            ensureMicCaptureRunning()
        }
    }

    fun onBackgrounded() {
        setPttPressed(false)
        stopMicCapture()
    }

    fun stop() {
        if (!isRunning.getAndSet(false)) return
        isPttActive.set(false)
        _micLevel.value = 0f

        stopMicCapture()

        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.release()
        } catch (_: Exception) {
        }
        audioTrack = null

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
            isPttActive.get() -> 0.22f // Duck Mac output while user talks into PTT
            else -> 1.0f
        }
        try {
            track.setVolume(targetGain)
        } catch (_: Exception) {
        }
    }

    private fun startPlaybackTrack() {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(FRAME_BYTES_20MS * 4)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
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

        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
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

        val sessionId = record.audioSessionId
        if (AcousticEchoCanceler.isAvailable()) {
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
                        // AudioRecord was invalidated by OS (e.g. backgrounding); recreate cleanly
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
                    // Build wire packet: [0x03][pcm_s16le...]
                    val packet = ByteArray(1 + readBytes)
                    packet[0] = 0x03
                    System.arraycopy(pcmBuf, 0, packet, 1, readBytes)
                    onPttAudioFrame?.invoke(packet)

                    // Update RMS UI level meter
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

    @Suppress("DEPRECATION")
    private fun configureVoiceCommunicationRouting() {
        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val devices = audioManager.availableCommunicationDevices
                val externalHeadset = devices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
                val target = externalHeadset ?: devices.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                }
                if (target != null) {
                    audioManager.setCommunicationDevice(target)
                }
            } else {
                audioManager.isSpeakerphoneOn = true
            }
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreNormalAudioRouting() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                audioManager.isSpeakerphoneOn = false
            }
            audioManager.mode = AudioManager.MODE_NORMAL
        } catch (_: Exception) {
        }
    }
}
