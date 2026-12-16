package jp.solutus.skydiveremote.video

import android.graphics.Bitmap
import android.media.Image
import android.graphics.ImageFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import java.nio.ByteBuffer

/**
 * Low-latency Android API 29+ hardware H.264 Annex-B decoder backed by [MediaCodec].
 *
 * - Gates incoming P-frames after init/reset until the first `isKeyframe == true` (SPS + PPS + IDR) arrives.
 * - Handles dynamic resolution / macroblock crop updates via [MediaCodec.INFO_OUTPUT_FORMAT_CHANGED]
 *   (`width`, `height`, `crop-left`, `crop-top`, `crop-right`, `crop-bottom`).
 * - Converts `YUV_420_888` [Image] planes directly into [Bitmap] (`ARGB_8888` or `RGB_565`) using
 *   branchless precomputed integer LUTs and reusable plane scratch arrays (zero `YuvImage` JPEG roundtrip).
 * - Catches all [MediaCodec] runtime failures cleanly and notifies [onDecoderError] for seamless JPEG fallback.
 */
class H264VideoDecoder(
    private val outputConfig: Bitmap.Config = Bitmap.Config.ARGB_8888,
    private val onDecoderError: ((Throwable) -> Unit)? = null
) {
    private val lock = Any()
    private var codec: MediaCodec? = null
    private var bufferInfo = MediaCodec.BufferInfo()
    private var hasReceivedKeyframe: Boolean = false
    private var presentationTimeUs: Long = 0L

    private var formatWidth: Int = 1280
    private var formatHeight: Int = 800
    private var cropLeft: Int = 0
    private var cropTop: Int = 0
    private var cropRight: Int = -1
    private var cropBottom: Int = -1

    // Reusable scratch buffers to eliminate per-frame GC churn
    private var yScratch = ByteArray(0)
    private var uScratch = ByteArray(0)
    private var vScratch = ByteArray(0)
    private var argbScratch = IntArray(0)

    var decodedWidth: Int = 0
        private set
    var decodedHeight: Int = 0
        private set

    val isWaitingForKeyframe: Boolean
        get() = synchronized(lock) { !hasReceivedKeyframe }

    /**
     * Feeds a single Annex-B H.264 access unit into [MediaCodec] and returns the latest decoded [Bitmap]
     * if available, or `null` while waiting for a keyframe / decoder output.
     */
    fun decodeFrame(
        annexBData: ByteArray,
        offset: Int = 0,
        length: Int = annexBData.size - offset,
        isKeyframe: Boolean
    ): Bitmap? = synchronized(lock) {
        if (length <= 0 || offset < 0 || offset + length > annexBData.size) {
            return null
        }

        if (!hasReceivedKeyframe) {
            if (!isKeyframe) {
                return null
            }
            hasReceivedKeyframe = true
        }

        try {
            val activeCodec = ensureCodecStartedLocked(annexBData, offset, length)

            var inputIndex = activeCodec.dequeueInputBuffer(INPUT_DEQUEUE_TIMEOUT_US)
            if (inputIndex < 0) {
                // Drain one pending output buffer if input queue is full, then retry once
                drainLatestBitmapLocked(activeCodec, initialTimeoutUs = 2_000L)
                inputIndex = activeCodec.dequeueInputBuffer(INPUT_DEQUEUE_TIMEOUT_US)
            }

            if (inputIndex >= 0) {
                val inputBuffer = activeCodec.getInputBuffer(inputIndex)
                if (inputBuffer != null) {
                    inputBuffer.clear()
                    val copyLen = length.coerceAtMost(inputBuffer.remaining())
                    inputBuffer.put(annexBData, offset, copyLen)
                    val flags = if (isKeyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    presentationTimeUs += FRAME_PTS_STEP_US
                    activeCodec.queueInputBuffer(inputIndex, 0, copyLen, presentationTimeUs, flags)
                } else {
                    activeCodec.queueInputBuffer(inputIndex, 0, 0, 0L, 0)
                }
            }

            return drainLatestBitmapLocked(activeCodec, initialTimeoutUs = OUTPUT_DEQUEUE_TIMEOUT_US)
        } catch (t: Throwable) {
            releaseCodecLocked()
            hasReceivedKeyframe = false
            onDecoderError?.invoke(t)
            return null
        }
    }

    /**
     * Flushes decoder state after reconnect or packet loss so P-frames are ignored until the next keyframe.
     */
    fun reset() = synchronized(lock) {
        hasReceivedKeyframe = false
        try {
            codec?.flush()
        } catch (_: Throwable) {
            releaseCodecLocked()
        }
    }

    /**
     * Releases the underlying hardware [MediaCodec] instance and frees scratch buffers.
     */
    fun release() = synchronized(lock) {
        hasReceivedKeyframe = false
        releaseCodecLocked()
        yScratch = ByteArray(0)
        uScratch = ByteArray(0)
        vScratch = ByteArray(0)
        argbScratch = IntArray(0)
    }

    // MARK: - Internal MediaCodec Lifecycle

    private fun ensureCodecStartedLocked(
        initialKeyframe: ByteArray,
        offset: Int,
        length: Int
    ): MediaCodec {
        codec?.let { return it }

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, formatWidth, formatHeight).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )
            setInteger(MediaFormat.KEY_MAX_WIDTH, 1920)
            setInteger(MediaFormat.KEY_MAX_HEIGHT, 1200)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
            setInteger(MediaFormat.KEY_PRIORITY, 0) // Real-time priority
        }

        // Attach csd-0 (SPS) and csd-1 (PPS) if present in the initial Annex-B keyframe for broad SoC compatibility
        val (sps, pps) = extractSpsAndPps(initialKeyframe, offset, length)
        if (sps != null) {
            format.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
        }
        if (pps != null) {
            format.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
        }

        val created = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            created.configure(format, null, null, 0)
            created.start()
        } catch (t: Throwable) {
            try {
                created.release()
            } catch (_: Throwable) {
            }
            throw t
        }

        bufferInfo = MediaCodec.BufferInfo()
        cropLeft = 0
        cropTop = 0
        cropRight = -1
        cropBottom = -1
        codec = created
        return created
    }

    private fun releaseCodecLocked() {
        val existing = codec ?: return
        codec = null
        try {
            existing.stop()
        } catch (_: Throwable) {
        }
        try {
            existing.release()
        } catch (_: Throwable) {
        }
    }

    private fun applyOutputFormatLocked(format: MediaFormat) {
        if (format.containsKey(MediaFormat.KEY_WIDTH)) {
            formatWidth = format.getInteger(MediaFormat.KEY_WIDTH).coerceAtLeast(2)
        }
        if (format.containsKey(MediaFormat.KEY_HEIGHT)) {
            formatHeight = format.getInteger(MediaFormat.KEY_HEIGHT).coerceAtLeast(2)
        }

        if (format.containsKey(KEY_CROP_LEFT) &&
            format.containsKey(KEY_CROP_RIGHT) &&
            format.containsKey(KEY_CROP_TOP) &&
            format.containsKey(KEY_CROP_BOTTOM)
        ) {
            cropLeft = format.getInteger(KEY_CROP_LEFT).coerceAtLeast(0)
            cropTop = format.getInteger(KEY_CROP_TOP).coerceAtLeast(0)
            cropRight = format.getInteger(KEY_CROP_RIGHT)
            cropBottom = format.getInteger(KEY_CROP_BOTTOM)
        } else {
            cropLeft = 0
            cropTop = 0
            cropRight = formatWidth - 1
            cropBottom = formatHeight - 1
        }
    }

    private fun drainLatestBitmapLocked(activeCodec: MediaCodec, initialTimeoutUs: Long): Bitmap? {
        var latestOutputIndex = -1
        var timeoutUs = initialTimeoutUs

        while (true) {
            val outIndex = activeCodec.dequeueOutputBuffer(bufferInfo, timeoutUs)
            when {
                outIndex >= 0 -> {
                    if (latestOutputIndex >= 0) {
                        // Drop superseded frame without color-converting it to minimize display latency
                        activeCodec.releaseOutputBuffer(latestOutputIndex, false)
                    }
                    if (bufferInfo.size > 0) {
                        latestOutputIndex = outIndex
                    } else {
                        activeCodec.releaseOutputBuffer(outIndex, false)
                    }
                    // Poll non-blocking once we already hold a valid output frame
                    timeoutUs = 0L
                }

                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    applyOutputFormatLocked(activeCodec.outputFormat)
                    timeoutUs = 4_000L
                }

                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    break
                }

                else -> {
                    break
                }
            }
        }

        if (latestOutputIndex < 0) {
            return null
        }

        var image: Image? = null
        return try {
            applyOutputFormatLocked(activeCodec.outputFormat)
            image = activeCodec.getOutputImage(latestOutputIndex)
            if (image != null && image.format == ImageFormat.YUV_420_888) {
                convertYuv420ImageToBitmapLocked(image)
            } else {
                null
            }
        } finally {
            try {
                image?.close()
            } catch (_: Throwable) {
            }
            activeCodec.releaseOutputBuffer(latestOutputIndex, false)
        }
    }

    // MARK: - Fast Integer LUT YUV_420_888 -> Bitmap Conversion

    private fun convertYuv420ImageToBitmapLocked(image: Image): Bitmap? {
        val planes = image.planes
        if (planes.size < 3) return null

        val imgWidth = image.width
        val imgHeight = image.height
        if (imgWidth <= 0 || imgHeight <= 0) return null

        val left = cropLeft.coerceIn(0, imgWidth - 1)
        val top = cropTop.coerceIn(0, imgHeight - 1)
        val right = (if (cropRight >= left) cropRight else imgWidth - 1).coerceIn(left, imgWidth - 1)
        val bottom = (if (cropBottom >= top) cropBottom else imgHeight - 1).coerceIn(top, imgHeight - 1)

        val outW = right - left + 1
        val outH = bottom - top + 1
        if (outW <= 0 || outH <= 0) return null

        decodedWidth = outW
        decodedHeight = outH

        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yLen = yBuf.remaining()
        val uLen = uBuf.remaining()
        val vLen = vBuf.remaining()

        if (yScratch.size < yLen) yScratch = ByteArray(yLen)
        if (uScratch.size < uLen) uScratch = ByteArray(uLen)
        if (vScratch.size < vLen) vScratch = ByteArray(vLen)
        val pixelCount = outW * outH
        if (argbScratch.size < pixelCount) argbScratch = IntArray(pixelCount)

        yBuf.get(yScratch, 0, yLen)
        uBuf.get(uScratch, 0, uLen)
        vBuf.get(vScratch, 0, vLen)

        val yArr = yScratch
        val uArr = uScratch
        val vArr = vScratch
        val dst = argbScratch

        val yLut = Y_LUT
        val rvLut = RV_LUT
        val guLut = GU_LUT
        val gvLut = GV_LUT
        val buLut = BU_LUT
        val clamp = CLAMP_LUT

        for (dy in 0 until outH) {
            val srcY = top + dy
            val yRowBase = srcY * yRowStride
            val chromaY = srcY shr 1
            val uRowBase = chromaY * uRowStride
            val vRowBase = chromaY * vRowStride
            val dstRowBase = dy * outW

            var dx = 0
            if (yPixelStride == 1 && ((left and 1) == 0)) {
                // Fast path: process horizontal pairs sharing the same (U, V) chroma sample
                val pairEnd = outW - 1
                while (dx < pairEnd) {
                    val srcX = left + dx
                    val chromaX = srcX shr 1
                    val uIdx = uRowBase + chromaX * uPixelStride
                    val vIdx = vRowBase + chromaX * vPixelStride

                    val u = if (uIdx < uLen) (uArr[uIdx].toInt() and 0xFF) else 128
                    val v = if (vIdx < vLen) (vArr[vIdx].toInt() and 0xFF) else 128

                    val cR = rvLut[v]
                    val cG = guLut[u] + gvLut[v]
                    val cB = buLut[u]

                    val y0Idx = yRowBase + srcX
                    val y0 = yLut[if (y0Idx < yLen) (yArr[y0Idx].toInt() and 0xFF) else 16]
                    val r0 = clamp[((y0 + cR) shr 8) + CLAMP_OFFSET]
                    val g0 = clamp[((y0 - cG) shr 8) + CLAMP_OFFSET]
                    val b0 = clamp[((y0 + cB) shr 8) + CLAMP_OFFSET]
                    dst[dstRowBase + dx] = -0x1000000 or (r0 shl 16) or (g0 shl 8) or b0

                    val y1Idx = y0Idx + 1
                    val y1 = yLut[if (y1Idx < yLen) (yArr[y1Idx].toInt() and 0xFF) else 16]
                    val r1 = clamp[((y1 + cR) shr 8) + CLAMP_OFFSET]
                    val g1 = clamp[((y1 - cG) shr 8) + CLAMP_OFFSET]
                    val b1 = clamp[((y1 + cB) shr 8) + CLAMP_OFFSET]
                    dst[dstRowBase + dx + 1] = -0x1000000 or (r1 shl 16) or (g1 shl 8) or b1

                    dx += 2
                }
            }

            // Remaining pixels (or arbitrary pixelStride / odd left crop)
            while (dx < outW) {
                val srcX = left + dx
                val yIdx = yRowBase + srcX * yPixelStride
                val chromaX = srcX shr 1
                val uIdx = uRowBase + chromaX * uPixelStride
                val vIdx = vRowBase + chromaX * vPixelStride

                val yVal = yLut[if (yIdx < yLen) (yArr[yIdx].toInt() and 0xFF) else 16]
                val u = if (uIdx < uLen) (uArr[uIdx].toInt() and 0xFF) else 128
                val v = if (vIdx < vLen) (vArr[vIdx].toInt() and 0xFF) else 128

                val r = clamp[((yVal + rvLut[v]) shr 8) + CLAMP_OFFSET]
                val g = clamp[((yVal - guLut[u] - gvLut[v]) shr 8) + CLAMP_OFFSET]
                val b = clamp[((yVal + buLut[u]) shr 8) + CLAMP_OFFSET]

                dst[dstRowBase + dx] = -0x1000000 or (r shl 16) or (g shl 8) or b
                dx++
            }
        }

        return Bitmap.createBitmap(dst, 0, outW, outW, outH, outputConfig)
    }

    companion object {
        const val WIRE_PACKET_TYPE: Int = 0x06

        private const val KEY_CROP_LEFT = "crop-left"
        private const val KEY_CROP_TOP = "crop-top"
        private const val KEY_CROP_RIGHT = "crop-right"
        private const val KEY_CROP_BOTTOM = "crop-bottom"

        private const val INPUT_DEQUEUE_TIMEOUT_US = 8_000L
        private const val OUTPUT_DEQUEUE_TIMEOUT_US = 12_000L
        private const val FRAME_PTS_STEP_US = 41_667L // ~24 fps monotonic PTS
        private const val CLAMP_OFFSET = 384

        private val Y_LUT = IntArray(256) { y -> 298 * (y - 16).coerceAtLeast(0) + 128 }
        private val RV_LUT = IntArray(256) { v -> 409 * (v - 128) }
        private val GU_LUT = IntArray(256) { u -> 100 * (u - 128) }
        private val GV_LUT = IntArray(256) { v -> 208 * (v - 128) }
        private val BU_LUT = IntArray(256) { u -> 516 * (u - 128) }
        private val CLAMP_LUT = IntArray(1024) { idx -> (idx - CLAMP_OFFSET).coerceIn(0, 255) }

        /**
         * Scans an Annex-B buffer (`00 00 01` or `00 00 00 01` start codes) for SPS (`nal_unit_type == 7`)
         * and PPS (`nal_unit_type == 8`) NAL units (including their 4-byte Annex-B start codes) for `csd-0`/`csd-1`.
         */
        fun extractSpsAndPps(
            data: ByteArray,
            offset: Int = 0,
            length: Int = data.size - offset
        ): Pair<ByteArray?, ByteArray?> {
            val end = (offset + length).coerceAtMost(data.size)
            val nalStarts = ArrayList<Int>(6)
            val payloadStarts = ArrayList<Int>(6)

            var i = offset
            while (i + 3 < end) {
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                    if (data[i + 2].toInt() == 1) {
                        nalStarts.add(i)
                        payloadStarts.add(i + 3)
                        i += 3
                        continue
                    } else if (i + 4 <= end && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) {
                        nalStarts.add(i)
                        payloadStarts.add(i + 4)
                        i += 4
                        continue
                    }
                }
                i++
            }

            var sps: ByteArray? = null
            var pps: ByteArray? = null

            for (idx in nalStarts.indices) {
                val pStart = payloadStarts[idx]
                if (pStart >= end) continue
                val nalEnd = if (idx + 1 < nalStarts.size) nalStarts[idx + 1] else end
                val payloadLen = nalEnd - pStart
                if (payloadLen <= 0) continue

                val nalType = data[pStart].toInt() and 0x1F
                if (nalType == 7 && sps == null) {
                    sps = ByteArray(4 + payloadLen)
                    sps[3] = 1
                    System.arraycopy(data, pStart, sps, 4, payloadLen)
                } else if (nalType == 8 && pps == null) {
                    pps = ByteArray(4 + payloadLen)
                    pps[3] = 1
                    System.arraycopy(data, pStart, pps, 4, payloadLen)
                }
            }

            return sps to pps
        }
    }
}
