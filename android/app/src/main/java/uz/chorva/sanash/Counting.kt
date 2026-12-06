package uz.chorva.sanash

import kotlin.math.abs
import kotlin.math.max

class TrackBox(
    val id: Int, val label: String, val conf: Float,
    val x1: Float, val y1: Float, val x2: Float, val y2: Float,
)

/** Chiziqni kesib o'tgan hayvonlarni sanaydi (+ kirdi, - qaytib chiqdi). */
class LineCounter(
    val horizontal: Boolean,
    val position: Float,
    private val lambRatio: Float,
    private val margin: Float = 0.01f,
) {
    private val lastSide = HashMap<Int, Int>()
    private val votes = HashMap<Int, HashMap<String, Float>>()
    val crossings = ArrayList<Triple<Int, Int, Int>>() // id, yo'nalish, kadr
    private val areas = HashMap<Pair<Int, Int>, Float>()
    private val sizeLabels = HashMap<Int, String>()
    val firstSeen = HashMap<Int, Int>()
    val lastSeen = HashMap<Int, Int>()

    private fun side(cx: Float, cy: Float, w: Int, h: Int): Int {
        val v = if (horizontal) cy / h else cx / w
        val d = v - position
        if (abs(d) < margin) return 0
        return if (d > 0) 1 else -1
    }

    fun update(frame: Int, w: Int, h: Int, tracks: List<TrackBox>) {
        for (t in tracks) {
            val m = votes.getOrPut(t.id) { HashMap() }
            m[t.label] = (m[t.label] ?: 0f) + t.conf
            if (!firstSeen.containsKey(t.id)) firstSeen[t.id] = frame
            lastSeen[t.id] = frame
            val s = side((t.x1 + t.x2) / 2, (t.y1 + t.y2) / 2, w, h)
            if (s == 0) continue
            val prev = lastSide[t.id]
            if (prev != null && prev != s) {
                crossings.add(Triple(t.id, if (s > 0) 1 else -1, frame))
                areas[t.id to frame] = (t.x2 - t.x1) * (t.y2 - t.y1) / (w.toFloat() * h)
            }
            lastSide[t.id] = s
        }
    }

    fun labelOf(id: Int): String =
        sizeLabels[id] ?: votes[id]?.maxByOrNull { it.value }?.key ?: "nomalum"

    /** Qo'zini o'lchamidan ajratish. Qo'llangan bo'lsa true. */
    fun applySizeRule(minSheep: Int = 5): Boolean {
        if (lambRatio <= 0f) return false
        val sheep = LinkedHashMap<Int, Float>()
        for ((id, _, fr) in crossings) {
            if (labelOf(id) == "qoy" && !sheep.containsKey(id)) sheep[id] = areas[id to fr] ?: 0f
        }
        if (sheep.size < minSheep) return false
        val sorted = sheep.values.sorted()
        val median = sorted[sorted.size / 2]
        for ((id, a) in sheep) if (a < lambRatio * median) sizeLabels[id] = "qozi"
        return true
    }

    fun liveCounts(): Map<String, Int> {
        val m = LinkedHashMap<String, Int>()
        for ((id, dir, _) in crossings) {
            val lb = labelOf(id)
            m[lb] = (m[lb] ?: 0) + dir
        }
        return m
    }

    fun perLabel(labels: List<String>): Triple<LinkedHashMap<String, IntArray>, Int, Int> {
        val per = LinkedHashMap<String, IntArray>() // [kirdi, chiqdi]
        for (lb in labels) per[lb] = intArrayOf(0, 0)
        var inn = 0
        var outt = 0
        for ((id, dir, _) in crossings) {
            val arr = per.getOrPut(labelOf(id)) { intArrayOf(0, 0) }
            if (dir > 0) { arr[0]++; inn++ } else { arr[1]++; outt++ }
        }
        return Triple(per, inn, outt)
    }
}

/** Video sharoitini yig'ish (qorong'ilik, tiqilinch). */
class ConditionStats {
    var frames = 0
    var darkFrames = 0
    var crowdedFrames = 0
    var framesWithAnimals = 0
    var maxAnimals = 0

    fun update(brightness: Float, boxes: List<Detection>) {
        frames++
        if (brightness < 70f) darkFrames++
        if (boxes.isNotEmpty()) {
            framesWithAnimals++
            maxAnimals = max(maxAnimals, boxes.size)
            if (boxes.size >= 3 && overlapFraction(boxes) > 0.35f) crowdedFrames++
        }
    }
}

fun overlapFraction(boxes: List<Detection>, thr: Float = 0.25f): Float {
    if (boxes.size < 2) return 0f
    var n = 0
    for (i in boxes.indices) {
        for (j in boxes.indices) {
            if (i != j && iou(boxes[i], boxes[j]) > thr) { n++; break }
        }
    }
    return n.toFloat() / boxes.size
}

/** Sanoqqa ishonch darajasi va ogohlantirishlar. */
fun assess(
    stats: ConditionStats, lc: LineCounter, entered: Int, exited: Int, sheepEntered: Int,
    fps: Float, lambApplied: Boolean, lambEnabled: Boolean,
): Pair<String, List<String>> {
    val warns = ArrayList<String>()
    var level = 0
    val f = max(stats.frames, 1)
    val fa = max(stats.framesWithAnimals, 1)

    if (stats.framesWithAnimals == 0) {
        return "past" to listOf("Videoda birorta ham hayvon topilmadi. Kamera holati va yorug'likni tekshiring.")
    }
    if (entered + exited == 0) {
        warns.add("Hayvonlar topildi, lekin hech biri sanash chizig'ini kesib o'tmadi. Chiziqni hayvonlar albatta o'tadigan joyga qo'ying.")
        level = 2
    }
    val dark = stats.darkFrames.toFloat() / f
    if (dark > 0.3f) {
        warns.add("Video qorong'i (${(dark * 100).toInt()}% kadr). Tasvir avtomatik yorqinlashtirildi, lekin ba'zi hayvonlar ko'rinmay qolgan bo'lishi mumkin. Kunduzi oling.")
        level = max(level, if (dark > 0.7f) 2 else 1)
    }
    val crowd = stats.crowdedFrames.toFloat() / fa
    if (crowd > 0.2f) {
        warns.add("Hayvonlar tiqilib o'tgan (${(crowd * 100).toInt()}% kadrda bir-birini to'sgan). Sanoq haqiqiydan KAM chiqqan bo'lishi mumkin. Kamerani tepadan o'rnating yoki yo'lakni toraytiring.")
        level = max(level, if (crowd > 0.5f) 2 else 1)
    }
    if (entered >= 5 && exited > 0.2f * entered) {
        warns.add("$exited marta hayvon chiziqdan qaytib o'tgan. Chiziqni darvozadan biroz uzoqroqqa, hayvonlar to'xtamaydigan joyga qo'ying.")
        level = max(level, 1)
    }
    val minLife = max(fps * 0.3f, 3f)
    val short = lc.crossings.count { (id, _, _) -> ((lc.lastSeen[id] ?: 0) - (lc.firstSeen[id] ?: 0)) < minLife }
    if (lc.crossings.isNotEmpty() && short.toFloat() / lc.crossings.size > 0.15f) {
        warns.add("Ba'zi hayvonlar juda qisqa ko'ringan (tez yugurgan yoki to'silgan). Ikki marta sanalgan yoki tushib qolgan bo'lishi mumkin.")
        level = max(level, 1)
    }
    if (lambEnabled && !lambApplied && sheepEntered > 0) {
        warns.add("Qo'ylar soni kam bo'lgani uchun (5 tadan kam) qo'zilar o'lcham bo'yicha ajratilmadi.")
    }
    return listOf("yuqori", "o'rta", "past")[level] to warns
}
