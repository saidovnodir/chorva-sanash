package uz.chorva.sanash

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class Progress(val fraction: Float, val preview: Bitmap?, val live: Map<String, Int>)

/** Videoni telefonning o'zida tahlil qilib sanaydi. Internet kerak emas. */
class VideoCounter(private val context: Context) {

    suspend fun run(
        uri: Uri,
        horizontal: Boolean,
        position: Float,
        onProgress: (Progress) -> Unit,
    ): CountResult = withContext(Dispatchers.Default) {
        val retr = MediaMetadataRetriever()
        try {
            retr.setDataSource(context, uri)
            val durMs = retr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frameCount = if (Build.VERSION.SDK_INT >= 28)
                retr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: 0
            else 0
            val fps = if (frameCount > 0 && durMs > 0) frameCount * 1000f / durMs else 30f

            Detector(context).use { det ->
                val step = max(1, (fps / det.analyzeFps).roundToInt())
                val effFps = fps / step
                val session = CountSession(det, horizontal, position, effFps)

                fun handle(bmp: Bitmap, fraction: Float) {
                    this@withContext.ensureActive()
                    val boxes = session.process(bmp)
                    if (session.frames % 4 == 0) {
                        onProgress(Progress(fraction, preview(bmp, boxes, session), session.liveCounts()))
                    }
                }

                // Hayvon yo'q paytda har 3-tekshiruvdagi kadrgina tahlil qilinadi (tezlik uchun)
                fun shouldAnalyze(i: Int): Boolean =
                    i % step == 0 && (!session.idle || (i / step) % 3 == 0)

                if (Build.VERSION.SDK_INT >= 28 && frameCount > 0) {
                    val params = MediaMetadataRetriever.BitmapParams().apply {
                        preferredConfig = Bitmap.Config.RGB_565
                    }
                    var start = 0
                    val batch = 12
                    while (start < frameCount) {
                        val n = min(batch, frameCount - start)
                        val frames = try {
                            retr.getFramesAtIndex(start, n, params)
                        } catch (e: Exception) {
                            emptyList()
                        }
                        for ((j, b) in frames.withIndex()) {
                            if (shouldAnalyze(start + j)) handle(b, (start + j).toFloat() / frameCount)
                            b.recycle()
                        }
                        start += n
                    }
                } else {
                    val totalUs = durMs * 1000
                    val dtUs = (1_000_000 / det.analyzeFps).toLong()
                    var t = 0L
                    var i = 0
                    while (t < totalUs) {
                        if (!session.idle || i % 3 == 0) {
                            retr.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST)?.let {
                                handle(it, t.toFloat() / totalUs)
                                it.recycle()
                            }
                        }
                        t += dtUs
                        i++
                    }
                }
                session.finish(durMs / 1000f, effFps, "video")
            }
        } finally {
            retr.release()
        }
    }

    private val linePaint = Paint().apply { color = 0xFFFF0000.toInt(); strokeWidth = 5f }
    private val bandPaint = Paint().apply { color = 0x22FFFF00 }
    private val boxPaint = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 4f }
    private val textPaint = Paint().apply { textSize = 22f; isFakeBoldText = true; isAntiAlias = true }

    private fun preview(bmp: Bitmap, boxes: List<TrackBox>, session: CountSession): Bitmap {
        val s = 480f / bmp.width
        val pv = Bitmap.createScaledBitmap(bmp, 480, max(1, (bmp.height * s).toInt()), true)
            .copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(pv)
        val roi = session.roiFor(bmp.width, bmp.height)
        c.drawRect(roi.left * s, roi.top * s, roi.right * s, roi.bottom * s, bandPaint)
        if (session.horizontal) {
            val y = session.position * pv.height
            c.drawLine(0f, y, pv.width.toFloat(), y, linePaint)
        } else {
            val x = session.position * pv.width
            c.drawLine(x, 0f, x, pv.height.toFloat(), linePaint)
        }
        for (b in boxes) {
            boxPaint.color = labelColor(b.label)
            textPaint.color = labelColor(b.label)
            c.drawRect(b.x1 * s, b.y1 * s, b.x2 * s, b.y2 * s, boxPaint)
            c.drawText("#${b.id}", b.x1 * s + 4, b.y1 * s + 24, textPaint)
        }
        return pv
    }
}

fun labelColor(label: String): Int = when (label) {
    "qoy" -> 0xFF3CB44B.toInt()
    "qozi" -> 0xFF00B4FF.toInt()
    "echki" -> 0xFFFF8C00.toInt()
    else -> 0xFFCCCCCC.toInt()
}
