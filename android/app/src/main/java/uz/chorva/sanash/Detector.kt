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
    /** Model istalgan o'lchamdagi (to'g'ri burchakli) kirishni qabul qiladimi */
    private val dynamic: Boolean
    /** Asosiy o'lcham (uzun tomon) */
    private val size: Int
    private val numClasses: Int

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

    // Kirish buferlari (o'lcham o'zgarganda qayta yaratiladi)
    private var curW = 0
    private var curH = 0
    private var input: FloatBuffer = ByteBuffer.allocateDirect(4).asFloatBuffer()
    private var pixels = IntArray(0)
    private var canvasBmp: Bitmap? = null
    private var canvas: Canvas? = null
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
        val shape = (session.outputInfo.values.first().info as TensorInfo).shape
        numClasses = (shape[1] - 4).toInt()
        isCoco = numClasses == 80
        // COCO: echkilar ham "sheep"(18) yoki ba'zan "cow"(19) deb topiladi; it(16) sanalmaydi
        labels = if (isCoco) mapOf(18 to "hayvon", 19 to "hayvon") else readLabels(context, numClasses)
        classIds = labels.keys.sorted().toIntArray()

        val cfg = try {
            context.assets.open("model_config.txt").bufferedReader().readLines()
                .mapNotNull { l -> l.split("=").takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
                .toMap()
        } catch (e: Exception) { emptyMap() }
        minConf = cfg["min_conf"]?.toFloatOrNull() ?: 0.1f
        highConf = cfg["high_conf"]?.toFloatOrNull() ?: 0.25f
        newConf = cfg["new_conf"]?.toFloatOrNull() ?: 0.3f
        analyzeFps = cfg["analyze_fps"]?.toFloatOrNull() ?: 10f
        dynamic = inShape[2] <= 0 || inShape[3] <= 0
        size = if (dynamic) (cfg["imgsz"]?.toIntOrNull() ?: 416) else inShape[2].toInt()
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
        val raw = (s.inputInfo.values.first().info as TensorInfo).shape
        val base = 416L
        val shp = longArrayOf(1, 3, if (raw[2] > 0) raw[2] else base, if (raw[3] > 0) raw[3] else base)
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

        // Letterbox: uzun tomon = size. Dinamik modelda kirish tasma shaklida (32 ga karrali) bo'ladi -
        // shunda faqat kerakli qism hisoblanadi va tezroq ishlaydi.
        val r = min(size.toFloat() / rw, size.toFloat() / rh)
        val nw = max(1, (rw * r).roundToInt())
        val nh = max(1, (rh * r).roundToInt())
        val tw = if (dynamic) ((nw + 31) / 32) * 32 else size
        val th = if (dynamic) ((nh + 31) / 32) * 32 else size
        ensureBuffers(tw, th)
        val cv = canvas!!
        val cb = canvasBmp!!
        val px = (tw - nw) / 2
        val py = (th - nh) / 2
        cv.drawColor(Color.rgb(114, 114, 114))
        cv.drawBitmap(bmp, src, Rect(px, py, px + nw, py + nh), paint)
        cb.getPixels(pixels, 0, tw, 0, 0, tw, th)
        val area = tw * th
        for (i in 0 until area) {
            val p = pixels[i]
            input.put(i, ((p shr 16) and 0xFF) / 255f)
            input.put(area + i, ((p shr 8) and 0xFF) / 255f)
            input.put(2 * area + i, (p and 0xFF) / 255f)
        }

        var a = 0
        OnnxTensor.createTensor(env, input, longArrayOf(1, 3, th.toLong(), tw.toLong())).use { t ->
            session.run(mapOf(inputName to t)).use { res ->
                val ot = res[0] as OnnxTensor
                a = ot.info.shape[2].toInt()
                val fb = ot.floatBuffer
                if (out.size != fb.remaining()) out = FloatArray(fb.remaining())
                fb.get(out)
            }
        }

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

    private fun ensureBuffers(w: Int, h: Int) {
        if (w == curW && h == curH && canvasBmp != null) return
        canvasBmp?.recycle()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        canvasBmp = bmp
        canvas = Canvas(bmp)
        pixels = IntArray(w * h)
        input = ByteBuffer.allocateDirect(4 * 3 * w * h).order(ByteOrder.nativeOrder()).asFloatBuffer()
        curW = w
        curH = h
    }

    override fun close() {
        session.close()
        canvasBmp?.recycle()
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
