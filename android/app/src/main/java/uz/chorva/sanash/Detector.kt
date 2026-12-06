package uz.chorva.sanash

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import ai.onnxruntime.providers.NNAPIFlags
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.EnumSet
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class Detection(
    val x1: Float, val y1: Float, val x2: Float, val y2: Float,
    val conf: Float, val cls: Int,
)

/**
 * Telefonning o'zida ishlaydigan YOLO modeli (internetsiz).
 * Birinchi ishga tushishda telefonning eng tez hisoblash usulini (NPU/GPU - NNAPI, XNNPACK yoki oddiy CPU)
 * o'lchab tanlaydi va eslab qoladi.
 */
class Detector(context: Context) : AutoCloseable {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private val size: Int
    private val numClasses: Int
    private val anchors: Int

    /** sinf raqami -> tur nomi (qoy, qozi, echki) */
    val labels: Map<Int, String>
    val isCoco: Boolean
    private val classIds: IntArray

    /** Model sozlamalari (assets/model_config.txt) */
    val minConf: Float
    val highConf: Float
    val newConf: Float
    val analyzeFps: Float

    /** Tanlangan hisoblash usuli: nnapi | xnnpack | cpu */
    val backend: String

    private val input: FloatBuffer
    private val pixels: IntArray
    private val canvasBmp: Bitmap
    private val canvas: Canvas
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var out = FloatArray(0)
    private val threads = max(2, min(4, Runtime.getRuntime().availableProcessors()))

    init {
        val bytes = context.assets.open("model.onnx").use { it.readBytes() }
        val prefs = context.getSharedPreferences("chorva", Context.MODE_PRIVATE)
        val key = "backend_${bytes.size}"
        val saved = prefs.getString(key, null)
        val crashed = prefs.getString("backend_testing", null)

        var chosen: Pair<String, OrtSession>? = null
        if (saved != null && saved != crashed) {
            chosen = try { saved to createSession(bytes, saved) } catch (e: Throwable) { null }
        }
        if (chosen == null) {
            // Eng tez usulni o'lchab tanlash
            val candidates = listOf("xnnpack", "nnapi", "cpu").filter { it != crashed }
            var best: Pair<String, OrtSession>? = null
            var bestMs = Double.MAX_VALUE
            for (ep in candidates) {
                try {
                    prefs.edit().putString("backend_testing", ep).commit()
                    val s = createSession(bytes, ep)
                    val ms = benchmark(s)
                    Log.i("Chorva", "backend $ep: $ms ms")
                    if (ms < bestMs) {
                        best?.second?.close()
                        best = ep to s
                        bestMs = ms
                    } else {
                        s.close()
                    }
                } catch (e: Throwable) {
                    Log.w("Chorva", "backend $ep ishlamadi: ${e.message}")
                }
            }
            prefs.edit().remove("backend_testing").commit()
            chosen = best ?: ("cpu" to createSession(bytes, "cpu"))
            prefs.edit().putString(key, chosen.first).apply()
        }
        backend = chosen.first
        session = chosen.second

        inputName = session.inputNames.iterator().next()
        val inShape = (session.inputInfo.values.first().info as TensorInfo).shape
        size = inShape[2].toInt()
        val shape = (session.outputInfo.values.first().info as TensorInfo).shape
        numClasses = (shape[1] - 4).toInt()
        anchors = shape[2].toInt()
        isCoco = numClasses == 80
        labels = if (isCoco) mapOf(18 to "qoy") else readLabels(context, numClasses)
        classIds = labels.keys.sorted().toIntArray()

        input = ByteBuffer.allocateDirect(4 * 3 * size * size).order(ByteOrder.nativeOrder()).asFloatBuffer()
        pixels = IntArray(size * size)
        canvasBmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        canvas = Canvas(canvasBmp)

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

    private fun createSession(bytes: ByteArray, ep: String): OrtSession {
        val opts = OrtSession.SessionOptions()
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        when (ep) {
            "nnapi" -> {
                opts.addNnapi(EnumSet.of(NNAPIFlags.USE_FP16))
                opts.setIntraOpNumThreads(threads)
            }
            "xnnpack" -> {
                opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                opts.setIntraOpNumThreads(1)
            }
            else -> opts.setIntraOpNumThreads(threads)
        }
        return env.createSession(bytes, opts)
    }

    private fun benchmark(s: OrtSession): Double {
        val shp = (s.inputInfo.values.first().info as TensorInfo).shape
        val n = (shp[1] * shp[2] * shp[3]).toInt()
        val buf = ByteBuffer.allocateDirect(4 * n).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 0 until n) buf.put(i, 0.5f)
        val name = s.inputNames.iterator().next()
        fun once() {
            OnnxTensor.createTensor(env, buf, shp).use { t -> s.run(mapOf(name to t)).use { } }
        }
        once() // isitish
        val t0 = System.nanoTime()
        repeat(3) { once() }
        return (System.nanoTime() - t0) / 3e6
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

    /**
     * Kadrdagi hayvonlarni topadi. roi berilsa, faqat shu qism tahlil qilinadi (tezroq va aniqroq),
     * natija koordinatalari esa butun kadrga nisbatan qaytariladi.
     * Qaytaradi: topilmalar va yorqinlik (0..255).
     */
    fun detect(bmp: Bitmap, roi: Rect? = null): Pair<List<Detection>, Float> {
        val src = roi ?: Rect(0, 0, bmp.width, bmp.height)
        val rw = src.width()
        val rh = src.height()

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

        // Letterbox
        val r = min(size.toFloat() / rw, size.toFloat() / rh)
        val nw = (rw * r).roundToInt()
        val nh = (rh * r).roundToInt()
        val px = (size - nw) / 2
        val py = (size - nh) / 2
        canvas.drawColor(Color.rgb(114, 114, 114))
        canvas.drawBitmap(bmp, src, Rect(px, py, px + nw, py + nh), paint)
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
        val ox = src.left.toFloat()
        val oy = src.top.toFloat()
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
                (ox + (cx - bw / 2 - px) / r).coerceIn(ox, ox + rw),
                (oy + (cy - bh / 2 - py) / r).coerceIn(oy, oy + rh),
                (ox + (cx + bw / 2 - px) / r).coerceIn(ox, ox + rw),
                (oy + (cy + bh / 2 - py) / r).coerceIn(oy, oy + rh),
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
