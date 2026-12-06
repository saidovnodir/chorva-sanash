package uz.chorva.sanash

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class Detection(
    val x1: Float, val y1: Float, val x2: Float, val y2: Float,
    val conf: Float, val cls: Int,
)

/** Telefonning o'zida ishlaydigan YOLO modeli (internetsiz). */
class Detector(context: Context) : AutoCloseable {
    private val size = 640
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private val numClasses: Int
    private val anchors: Int

    /** sinf raqami -> tur nomi (qoy, qozi, echki) */
    val labels: Map<Int, String>
    val isCoco: Boolean
    private val classIds: IntArray

    /** Model sozlamalari (assets/model_config.txt): ishonch chegaralari va tahlil tezligi */
    val minConf: Float
    val highConf: Float
    val newConf: Float
    val analyzeFps: Float

    private val input = ByteBuffer.allocateDirect(4 * 3 * size * size).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val pixels = IntArray(size * size)
    private val canvasBmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(canvasBmp)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var out = FloatArray(0)

    init {
        val bytes = context.assets.open("model.onnx").use { it.readBytes() }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(max(2, min(4, Runtime.getRuntime().availableProcessors())))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        session = env.createSession(bytes, opts)
        inputName = session.inputNames.iterator().next()
        val shape = (session.outputInfo.values.first().info as TensorInfo).shape
        numClasses = (shape[1] - 4).toInt()
        anchors = shape[2].toInt()
        isCoco = numClasses == 80
        labels = if (isCoco) mapOf(18 to "qoy") else readLabels(context, numClasses)
        classIds = labels.keys.sorted().toIntArray()

        val cfg = try {
            context.assets.open("model_config.txt").bufferedReader().readLines()
                .mapNotNull { l -> l.split("=").takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
                .toMap()
        } catch (e: Exception) { emptyMap() }
        minConf = cfg["min_conf"]?.toFloatOrNull() ?: 0.1f
        highConf = cfg["high_conf"]?.toFloatOrNull() ?: 0.25f
        newConf = cfg["new_conf"]?.toFloatOrNull() ?: 0.3f
        analyzeFps = cfg["analyze_fps"]?.toFloatOrNull() ?: 12f
    }

    private fun readLabels(context: Context, n: Int): Map<Int, String> {
        val names = try {
            context.assets.open("labels.txt").bufferedReader().readLines().map { it.trim() }.filter { it.isNotEmpty() }
        } catch (e: Exception) { emptyList() }
        return (0 until n).associateWith { i -> uzName(names.getOrNull(i) ?: "tur$i") }
    }

    private fun uzName(n: String): String {
        val s = n.lowercase()
        return when {
            "lamb" in s || "qozi" in s -> "qozi"
            "goat" in s || "echki" in s -> "echki"
            "sheep" in s || "qoy" in s -> "qoy"
            else -> n
        }
    }

    /** Kadrdagi hayvonlarni topadi. Qaytaradi: topilmalar va kadr yorqinligi (0..255). */
    fun detect(bmp: Bitmap): Pair<List<Detection>, Float> {
        val w = bmp.width
        val h = bmp.height

        // Yorqinlikni o'lchash
        val small = Bitmap.createScaledBitmap(bmp, 24, 24, true)
        var sum = 0L
        for (y in 0 until 24) for (x in 0 until 24) {
            val p = small.getPixel(x, y)
            sum += (299 * Color.red(p) + 587 * Color.green(p) + 114 * Color.blue(p)) / 1000
        }
        if (small !== bmp) small.recycle()
        val brightness = sum / 576f

        // Qorong'i kadrni yorqinlashtirish
        paint.colorFilter = if (brightness < 90f) {
            val k = min(2.5f, 110f / max(brightness, 10f))
            ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                k, 0f, 0f, 0f, 10f,
                0f, k, 0f, 0f, 10f,
                0f, 0f, k, 0f, 10f,
                0f, 0f, 0f, 1f, 0f,
            )))
        } else null

        // Letterbox 640x640
        val r = min(size.toFloat() / w, size.toFloat() / h)
        val nw = (w * r).roundToInt()
        val nh = (h * r).roundToInt()
        val px = (size - nw) / 2
        val py = (size - nh) / 2
        canvas.drawColor(Color.rgb(114, 114, 114))
        canvas.drawBitmap(bmp, null, Rect(px, py, px + nw, py + nh), paint)
        canvasBmp.getPixels(pixels, 0, size, 0, 0, size, size)
        val area = size * size
        for (i in 0 until area) {
            val p = pixels[i]
            input.put(i, ((p shr 16) and 0xFF) / 255f)
            input.put(area + i, ((p shr 8) and 0xFF) / 255f)
            input.put(2 * area + i, (p and 0xFF) / 255f)
        }

        OnnxTensor.createTensor(env, input, longArrayOf(1, 3, size.toLong(), size.toLong())).use { t ->
            session.run(mapOf(inputName to t)).use { res ->
                val fb = (res[0] as OnnxTensor).floatBuffer
                if (out.size != fb.remaining()) out = FloatArray(fb.remaining())
                fb.get(out)
            }
        }

        val a = anchors
        val dets = ArrayList<Detection>()
        for (k in 0 until a) {
            var best = 0f
            var bc = -1
            for (c in classIds) {
                val v = out[(4 + c) * a + k]
                if (v > best) { best = v; bc = c }
            }
            if (best < minConf) continue
            val cx = out[k]; val cy = out[a + k]; val bw = out[2 * a + k]; val bh = out[3 * a + k]
            dets.add(Detection(
                ((cx - bw / 2 - px) / r).coerceIn(0f, w.toFloat()),
                ((cy - bh / 2 - py) / r).coerceIn(0f, h.toFloat()),
                ((cx + bw / 2 - px) / r).coerceIn(0f, w.toFloat()),
                ((cy + bh / 2 - py) / r).coerceIn(0f, h.toFloat()),
                best, bc,
            ))
        }
        dets.sortByDescending { it.conf }
        val keep = ArrayList<Detection>()
        for (d in dets) {
            if (keep.size >= 300) break
            if (keep.none { iou(it, d) > 0.6f }) keep.add(d)
        }
        return keep to brightness
    }

    override fun close() {
        session.close()
        canvasBmp.recycle()
    }
}

fun iou(a: Detection, b: Detection): Float =
    iou(a.x1, a.y1, a.x2, a.y2, b.x1, b.y1, b.x2, b.y2)

fun iou(ax1: Float, ay1: Float, ax2: Float, ay2: Float, bx1: Float, by1: Float, bx2: Float, by2: Float): Float {
    val ix = max(0f, min(ax2, bx2) - max(ax1, bx1))
    val iy = max(0f, min(ay2, by2) - max(ay1, by1))
    val inter = ix * iy
    val u = (ax2 - ax1) * (ay2 - ay1) + (bx2 - bx1) * (by2 - by1) - inter
    return if (u > 0f) inter / u else 0f
}
