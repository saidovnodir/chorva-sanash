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

data class CountResult(
    val counts: Map<String, Int>,   // tur -> sof son
    val entered: Int,
    val exited: Int,
    val total: Int,
    val confidence: String,         // yuqori | o'rta | past
    val warnings: List<String>,
    val modelNote: String?,
    val videoSeconds: Float,
    val timestamp: Long = System.currentTimeMillis(),
)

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
                val step = max(1, (fps / det.analyzeFps).roundToInt())   // sekundiga ~10-12 kadr tahlil qilinadi
                val effFps = fps / step
                val lambRatio = if (det.labels.values.contains("qozi")) 0f else 0.55f
                val labels = det.labels.values.distinct().toMutableList()
                if (lambRatio > 0f && "qozi" !in labels) labels.add(min(1, labels.size), "qozi")

                val tracker = Tracker(maxAge = max(10, (effFps * 3).roundToInt()), highConf = det.highConf, newConf = det.newConf)
                val lc = LineCounter(horizontal, position, lambRatio)
                val stats = ConditionStats()
                var idx = 0

                fun handle(bmp: Bitmap, fraction: Float) {
                    this@withContext.ensureActive()
                    val (dets, brightness) = det.detect(bmp)
                    val tracks = tracker.update(dets)
                    val boxes = tracks.map {
                        TrackBox(it.id, det.labels[it.cls] ?: "?", it.conf, it.box[0], it.box[1], it.box[2], it.box[3])
                    }
                    lc.update(idx, bmp.width, bmp.height, boxes)
                    stats.update(brightness, dets.filter { it.conf >= det.highConf })
                    if (idx % 4 == 0) {
                        onProgress(Progress(fraction, preview(bmp, boxes, lc), lc.liveCounts()))
                    }
                    idx++
                }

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
                            if ((start + j) % step == 0) handle(b, (start + j).toFloat() / frameCount)
                            b.recycle()
                        }
                        start += n
                    }
                } else {
                    val totalUs = durMs * 1000
                    val dtUs = (1_000_000 / det.analyzeFps).toLong()
                    var t = 0L
                    while (t < totalUs) {
                        retr.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST)?.let {
                            handle(it, t.toFloat() / totalUs)
                            it.recycle()
                        }
                        t += dtUs
                    }
                }

                val lambApplied = lc.applySizeRule()
                val (per, entered, exited) = lc.perLabel(labels)
                val counts = LinkedHashMap<String, Int>()
                for ((lb, arr) in per) counts[lb] = arr[0] - arr[1]
                val sheepEntered = per["qoy"]?.get(0) ?: 0
                val (conf, warns) = assess(stats, lc, entered, exited, sheepEntered, effFps, lambApplied, lambRatio > 0f)
                val note = if (det.isCoco)
                    "Hozirgi model echkini tanimaydi: qo'y va qo'zi sanaldi. Echkini ajratish uchun model o'qitiladi."
                else null
                CountResult(counts, entered, exited, entered - exited, conf, warns, note, durMs / 1000f)
            }
        } finally {
            retr.release()
        }
    }

    private val linePaint = Paint().apply { color = 0xFFFF0000.toInt(); strokeWidth = 5f }
    private val boxPaint = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 4f }
    private val textPaint = Paint().apply { textSize = 22f; isFakeBoldText = true; isAntiAlias = true }

    private fun colorOf(label: String) = when (label) {
        "qoy" -> 0xFF3CB44B.toInt()
        "qozi" -> 0xFF00B4FF.toInt()
        "echki" -> 0xFFFF8C00.toInt()
        else -> 0xFFCCCCCC.toInt()
    }

    private fun preview(bmp: Bitmap, boxes: List<TrackBox>, lc: LineCounter): Bitmap {
        val s = 480f / bmp.width
        val pv = Bitmap.createScaledBitmap(bmp, 480, max(1, (bmp.height * s).toInt()), true)
            .copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(pv)
        if (lc.horizontal) {
            val y = lc.position * pv.height
            c.drawLine(0f, y, pv.width.toFloat(), y, linePaint)
        } else {
            val x = lc.position * pv.width
            c.drawLine(x, 0f, x, pv.height.toFloat(), linePaint)
        }
        for (b in boxes) {
            val lb = lc.labelOf(b.id)
            boxPaint.color = colorOf(lb)
            textPaint.color = colorOf(lb)
            c.drawRect(b.x1 * s, b.y1 * s, b.x2 * s, b.y2 * s, boxPaint)
            c.drawText("#${b.id}", b.x1 * s + 4, b.y1 * s + 24, textPaint)
        }
        return pv
    }
}
