package uz.chorva.sanash

import android.graphics.Bitmap
import android.graphics.Rect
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
    val corrected: Boolean = false, // foydalanuvchi qo'lda tuzatgan
    val mode: String = "video",     // video | jonli
)

/**
 * Bitta sanash jarayoni: detektor + kuzatuvchi + chiziq orqali sanash + sharoit tahlili.
 * Ham videodan, ham jonli kameradan sanashda ishlatiladi.
 */
class CountSession(
    private val det: Detector,
    val horizontal: Boolean,
    val position: Float,
    fpsHint: Float,
    /** Sanash zonasi qalinligi (kadr o'lchamiga nisbatan, 0.02..0.3) */
    val thickness: Float = 0.1f,
) {
    // Qo'zini o'lchamidan ajratish faqat qo'y alohida sinf bo'lganda (o'qitilgan model) ishlatiladi
    private val lambRatio = if (det.labels.values.contains("qozi") || !det.labels.values.contains("qoy")) 0f else 0.5f
    private val labels: List<String> = det.labels.values.distinct().toMutableList().also {
        if (lambRatio > 0f && "qozi" !in it) it.add(min(1, it.size), "qozi")
    }
    private val tracker = Tracker(
        maxAge = max(8, (fpsHint * 3).roundToInt()),
        highConf = det.highConf,
        newConf = det.newConf,
        maxDist = if (fpsHint < 8f) 1.2f else 0.7f,
    )
    val lc = LineCounter(horizontal, position, lambRatio, margin = thickness / 2)
    private val stats = ConditionStats()
    var frames = 0
        private set
    private var lastActivity = 0

    /** Chiziq atrofidagi tasma: faqat shu qism tahlil qilinadi (tezroq va aniqroq) */
    fun roiFor(w: Int, h: Int): Rect {
        val band = max(0.3f, thickness / 2 + 0.2f)
        return if (horizontal) {
            val y1 = ((position - band).coerceAtLeast(0f) * h).toInt()
            val y2 = ((position + band).coerceAtMost(1f) * h).toInt()
            Rect(0, y1, w, max(y2, y1 + 1))
        } else {
            val x1 = ((position - band).coerceAtLeast(0f) * w).toInt()
            val x2 = ((position + band).coerceAtMost(1f) * w).toInt()
            Rect(x1, 0, max(x2, x1 + 1), h)
        }
    }

    /** Bitta kadrni tahlil qiladi. Ekranda chizish uchun turi aniqlangan ramkalarni qaytaradi. */
    fun process(bmp: Bitmap): List<TrackBox> {
        val (dets, brightness) = det.detect(bmp, roiFor(bmp.width, bmp.height))
        val tracks = tracker.update(dets)
        val boxes = tracks.map {
            TrackBox(it.id, det.labels[it.cls] ?: "?", it.conf, it.box[0], it.box[1], it.box[2], it.box[3])
        }
        lc.update(frames, bmp.width, bmp.height, boxes)
        stats.update(brightness, dets.filter { it.conf >= det.highConf })
        if (dets.any { it.conf >= det.highConf }) lastActivity = frames
        frames++
        return boxes.map { TrackBox(it.id, lc.labelOf(it.id), it.conf, it.x1, it.y1, it.x2, it.y2) }
    }

    /** Hozir hayvon yo'q (bir necha kadrdan beri) - kadrlarni siyrakroq tahlil qilsa bo'ladi */
    val idle: Boolean get() = frames - lastActivity > 4 && !tracker.hasActive()

    fun liveCounts(): Map<String, Int> {
        val m = LinkedHashMap<String, Int>()
        for (lb in labels) m[lb] = 0
        m.putAll(lc.liveCounts())
        return m
    }

    fun finish(seconds: Float, fps: Float, mode: String): CountResult {
        val lambApplied = lc.applySizeRule()
        val (per, entered, exited) = lc.perLabel(labels)
        val counts = LinkedHashMap<String, Int>()
        for ((lb, arr) in per) counts[lb] = arr[0]
        val sheepEntered = per["qoy"]?.get(0) ?: 0
        val (conf, warns) = assess(stats, lc, entered, exited, sheepEntered, fps, lambApplied, lambRatio > 0f)
        val note = if (det.isCoco)
            "Qo'y va echkilar birga sanaldi (it sanalmaydi). Turlarga ajratish uchun model sizning videolaringizda o'qitiladi."
        else null
        return CountResult(counts, entered, exited, entered, conf, warns, note, seconds, mode = mode)
    }
}
