// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import java.io.File

/** Feed one frame at a time. MiWallpaper seeks by frame index, so every linkage sample must be a sync sample. */
internal class TendiesEncoder(private val frame: Bitmap) {
    private val w = frame.width
    private val h = frame.height
    private val rgb = IntArray(w * 2)
    private val y = ByteArray(w)
    private val u = ByteArray(w)
    private val v = ByteArray(w)

    fun encode(target: File, count: Int, fps: Int, linkage: Boolean, render: (Int) -> Unit) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, if (linkage) 32_000_000 else 5_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, if (linkage) 0 else 1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val muxer = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val info = MediaCodec.BufferInfo()
                var track = -1
                var sent = 0
                var written = 0
                var progress = SystemClock.elapsedRealtime()
                while (true) {
                    check(SystemClock.elapsedRealtime() - progress < 20000)
                    val input = if (sent <= count) codec.dequeueInputBuffer(10000) else -1
                    if (input >= 0) {
                        val pts = sent * 1000000L / fps
                        if (sent == count) {
                            codec.queueInputBuffer(input, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        } else {
                            render(sent)
                            val image = checkNotNull(codec.getInputImage(input))
                            convert(image)
                            codec.queueInputBuffer(input, 0, w * h * 3 / 2, pts, 0)
                        }
                        sent++
                        progress = SystemClock.elapsedRealtime()
                    }
                    val output = codec.dequeueOutputBuffer(info, if (input < 0) 10000L else 0L)
                    if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                    } else if (output >= 0) {
                        try {
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                check(!linkage || info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
                                muxer.writeSampleData(track, checkNotNull(codec.getOutputBuffer(output)), info)
                                written++
                            }
                        } finally { codec.releaseOutputBuffer(output, false) }
                        progress = SystemClock.elapsedRealtime()
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
                check(written == count)
                muxer.stop()
            } finally { muxer.release() }
        } finally { codec.release() }
    }

    // Flexible YUV can be planar or two overlapping views of interleaved chroma.
    private fun convert(image: Image) {
        val (yp, up, vp) = image.planes
        check(yp.pixelStride == 1 && up.pixelStride in 1..2 && vp.pixelStride == up.pixelStride)
        val stride = up.pixelStride
        val yb = yp.buffer
        val ub = up.buffer
        val vb = vp.buffer
        for (row in 0 until h step 2) {
            frame.getPixels(rgb, 0, w, 0, row, w, 2)
            for (line in 0..1) {
                for (x in 0 until w) {
                    val px = rgb[line*w + x]
                    val r = px shr 16 and 255
                    val g = px shr 8 and 255
                    val b = px and 255
                    y[x] = (((66*r + 129*g + 25*b + 128) shr 8) + 16).toByte()
                    if (line == 0 && x % 2 == 0) {
                        val i = x/2 * stride
                        u[i] = (((-38*r - 74*g + 112*b + 128) shr 8) + 128).toByte()
                        v[i] = (((112*r - 94*g - 18*b + 128) shr 8) + 128).toByte()
                    }
                }
                yb.position((row+line)*yp.rowStride)
                yb.put(y)
            }
            val a = row/2 * up.rowStride
            val b = row/2 * vp.rowStride
            if (stride == 1) {
                ub.position(a); ub.put(u, 0, w/2)
                vb.position(b); vb.put(v, 0, w/2)
            } else {
                for (i in 0 until w step 2) {
                    ub.put(a + i, u[i])
                    vb.put(b + i, v[i])
                }
            }
        }
    }
}
