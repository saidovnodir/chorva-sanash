package uz.chorva.sanash

import kotlin.math.abs
import kotlin.math.max

class TrackBox(
    val id: Int, val label: String, val conf: Float,
    val x1: Float, val y1: Float, val x2: Float, val y2: Float,
)

/**
 * Sanash zonasini kesib o'tgan hayvonlarni sanaydi.
 * - Zona (qalin chiziq): hayvon zonaning bir chetidan to'liq chiqib, ikkinchi chetiga o'tgandagina hisoblanadi.
 * - Har bir hayvon (trek) faqat bir marta sanaladi: chiziq oldida tebranishlar va qaytishlar bekor bo'ladi.
 * - Poda yo'nalishi avtomatik aniqlanadi; teskari yo'nalishda o'tganlar alohida ko'rsatiladi.
 */
class LineCounter(
    val horizontal: Boolean,
    val position: Float,
    private val lambRatio: Float,
    private val margin: Float = 0.05f,   // zona qalinligining yarmi (kadr o'lchamiga nisbatan)
) {
    private val lastSide = HashMap<Int, Int>()
    private val votes = HashMap<Int, HashMap<String, Float>>()
    val crossings = ArrayList<Triple<Int, Int, Int>>() // id, yo'nalish, kadr
    private val net = HashMap<Int, Int>()             // id -> yig'indi yo'nalish
    private val areasNear = HashMap<Int, ArrayList<Float>>()
    private val sizeLabels = HashMap<Int, String>()
    val firstSeen = HashMap<Int, Int>()
    val lastSeen = HashMap<Int, Int>()
    private val lastRel = HashMap<Int, Float>()      // chiziqqa nisbatan oxirgi o'rni
    private val lastAlong = HashMap<Int, Float>()    // chiziq bo'ylab oxirgi o'rni
    private val stitched = HashSet<Int>()            // boshqa raqamga ulangan treklar

    private fun rel(cx: Float, cy: Float, w: Int, h: Int): Float = (if (horizontal) cy / h else cx / w) - position

    fun update(frame: Int, w: Int, h: Int, tracks: List<TrackBox>) {
        val present = tracks.mapTo(HashSet()) { it.id }
        for (t in tracks) {
            val m = votes.getOrPut(t.id) { HashMap() }
            m[t.label] = (m[t.label] ?: 0f) + t.conf
            if (!firstSeen.containsKey(t.id)) firstSeen[t.id] = frame
            lastSeen[t.id] = frame
            val d = rel((t.x1 + t.x2) / 2, (t.y1 + t.y2) / 2, w, h)
            if (abs(d) < margin + 0.08f) {
                areasNear.getOrPut(t.id) { ArrayList() }.add((t.x2 - t.x1) * (t.y2 - t.y1) / (w.toFloat() * h))
            }
            val along = if (horizontal) (t.x1 + t.x2) / 2 / w else (t.y1 + t.y2) / 2 / h
            lastRel[t.id] = d
            lastAlong[t.id] = along
            if (abs(d) < margin) continue          // zona ichida: hali qaror yo'q
            val s = if (d > 0) 1 else -1
            val prev = lastSide[t.id]
            if (prev != null && prev != s) {
                crossings.add(Triple(t.id, s, frame))
                net[t.id] = (net[t.id] ?: 0) + s
            } else if (prev == null && abs(d) < margin + 0.15f) {
                // Raqamni ulash: zona yaqinida yo'qolgan hayvon narigi tomonda yangi raqam bilan paydo bo'ldimi?
                val cand = lastSide.keys
                    .filter { id ->
                        id !in present && id !in stitched && (net[id] ?: 0) == 0 && lastSide[id] == -s &&
                            frame - (lastSeen[id] ?: -999) in 1..15 &&
                            abs(lastRel[id] ?: 1f) < margin + 0.12f &&
                            abs((lastAlong[id] ?: -1f) - along) < 0.15f
                    }
                    .maxByOrNull { lastSeen[it] ?: 0 }
                if (cand != null) {
                    stitched.add(cand)
                    votes[cand]?.forEach { (k, v) -> m[k] = (m[k] ?: 0f) + v }
                    crossings.add(Triple(t.id, s, frame))
                    net[t.id] = (net[t.id] ?: 0) + s
                }
            }
            lastSide[t.id] = s
        }
    }

    fun labelOf(id: Int): String =
        sizeLabels[id] ?: votes[id]?.maxByOrNull { it.value }?.key ?: "nomalum"

    /** Poda yo'nalishi: +1 (pastga/o'ngga) yoki -1 */
    fun dominant(): Int {
        var s = 0
        for (v in net.values) s += Integer.signum(v)
        return if (s >= 0) 1 else -1
    }

    /**
     * Qo'zini o'lchamidan ajratish (faqat ko'p qo'y bo'lganda va kamera tepadan qaraganda ishonchli).
     * Har bir hayvonning chiziq yaqinidagi o'rtacha kattaligi olinadi.
     */
    fun applySizeRule(minSheep: Int = 8): Boolean {
        if (lambRatio <= 0f) return false
        val dom = dominant()
        val sheep = LinkedHashMap<Int, Float>()
        for ((id, n) in net) {
            if (n * dom <= 0 || labelOf(id) != "qoy") continue
            val a = areasNear[id] ?: continue
            if (a.size < 3) continue
            val sorted = a.sorted()
            sheep[id] = sorted[sorted.size / 2]
        }
        if (sheep.size < minSheep) return false
        val vals = sheep.values.sorted()
        val median = vals[vals.size / 2]
        for ((id, a) in sheep) if (a < lambRatio * median) sizeLabels[id] = "qozi"
        return true
    }

    fun liveCounts(): Map<String, Int> {
        val dom = dominant()
        val m = LinkedHashMap<String, Int>()
        for ((id, n) in net) if (n * dom > 0) {
            val lb = labelOf(id)
            m[lb] = (m[lb] ?: 0) + 1
        }
        return m
    }

    /** tur -> [sanaldi, teskari yo'nalishda], jami sanaldi, jami teskari */
    fun perLabel(labels: List<String>): Triple<LinkedHashMap<String, IntArray>, Int, Int> {
        val dom = dominant()
        val per = LinkedHashMap<String, IntArray>()
        for (lb in labels) per[lb] = intArrayOf(0, 0)
        var counted = 0
        var reverse = 0
        for ((id, n) in net) {
            if (n == 0) continue
            val arr = per.getOrPut(labelOf(id)) { intArrayOf(0, 0) }
            if (n * dom > 0) { arr[0]++; counted++ } else { arr[1]++; reverse++ }
        }
        return Triple(per, counted, reverse)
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
        warns.add("$exited ta hayvon teskari yo'nalishda o'tgandek ko'rindi (ular sanoqqa qo'shilmadi). Hayvonlar bir-birini to'sgan bo'lishi mumkin: kamerani tepaga o'rnating yoki zonani qalinroq qiling.")
        level = max(level, 1)
    }
    val minLife = max(fps * 0.3f, 3f)
    val short = lc.crossings.count { (id, _, _) -> ((lc.lastSeen[id] ?: 0) - (lc.firstSeen[id] ?: 0)) < minLife }
    if (lc.crossings.isNotEmpty() && short.toFloat() / lc.crossings.size > 0.15f) {
        warns.add("Ba'zi hayvonlar juda qisqa ko'ringan (tez yugurgan yoki to'silgan). Ikki marta sanalgan yoki tushib qolgan bo'lishi mumkin.")
        level = max(level, 1)
    }
    if (lambEnabled && !lambApplied && sheepEntered > 0) {
        warns.add("Qo'ylar kam bo'lgani uchun (8 tadan kam) qo'zilar o'lcham bo'yicha ajratilmadi.")
    }
    return listOf("yuqori", "o'rta", "past")[level] to warns
}
