package uz.chorva.sanash

import kotlin.math.hypot
import kotlin.math.max

class Track(val id: Int, var box: FloatArray, var conf: Float, var cls: Int) {
    var vx = 0f
    var vy = 0f
    var hits = 1
    var miss = 0
    var pred: FloatArray = box
}

/**
 * Har bir hayvonga raqam berib, kadrdan kadrga kuzatadi.
 * 1-bosqich: ishonchli topilmalar, 2-bosqich: past ishonchli (qisman to'silgan) topilmalar.
 * Hayvon maxAge kadr ko'rinmay qolsa ham raqami saqlanadi.
 */
class Tracker(
    private val maxAge: Int = 36,
    private val minHits: Int = 2,
    private val highConf: Float = 0.25f,
    private val newConf: Float = 0.3f,
    private val maxDist: Float = 0.6f,   // kadrlar orasida qancha siljishi mumkin (ramka o'lchamiga nisbatan)
) {
    private val tracks = ArrayList<Track>()
    private var nextId = 1

    fun update(dets: List<Detection>): List<Track> {
        for (t in tracks) {
            t.pred = floatArrayOf(t.box[0] + t.vx, t.box[1] + t.vy, t.box[2] + t.vx, t.box[3] + t.vy)
        }
        val matched = HashSet<Int>()
        val unmatchedHigh = match(dets.filter { it.conf >= highConf }, matched)
        match(dets.filter { it.conf < highConf }, matched)

        for ((i, t) in tracks.withIndex()) {
            if (i !in matched) {
                t.miss++
                t.box = t.pred
            }
        }
        tracks.removeAll { it.miss > maxAge }
        for (d in unmatchedHigh) {
            if (d.conf >= newConf) tracks.add(Track(nextId++, floatArrayOf(d.x1, d.y1, d.x2, d.y2), d.conf, d.cls))
        }
        return tracks.filter { it.miss == 0 && it.hits >= minHits }
    }

    private fun match(dets: List<Detection>, matched: MutableSet<Int>): List<Detection> {
        if (dets.isEmpty()) return dets
        val pairs = ArrayList<Triple<Float, Int, Int>>()
        for ((ti, t) in tracks.withIndex()) {
            if (ti in matched) continue
            val p = t.pred
            val pw = p[2] - p[0]
            val ph = p[3] - p[1]
            val pcx = (p[0] + p[2]) / 2
            val pcy = (p[1] + p[3]) / 2
            for ((di, d) in dets.withIndex()) {
                val s = iou(p[0], p[1], p[2], p[3], d.x1, d.y1, d.x2, d.y2)
                val dist = hypot((d.x1 + d.x2) / 2 - pcx, (d.y1 + d.y2) / 2 - pcy) / max(max(pw, ph), 1f)
                if (s > 0.1f || dist < maxDist) pairs.add(Triple(s - 0.3f * dist, ti, di))
            }
        }
        pairs.sortByDescending { it.first }
        val usedD = HashSet<Int>()
        for ((_, ti, di) in pairs) {
            if (ti in matched || di in usedD) continue
            matched.add(ti)
            usedD.add(di)
            val t = tracks[ti]
            val d = dets[di]
            val ob = t.box
            t.vx = 0.5f * t.vx + 0.5f * (((d.x1 + d.x2) - (ob[0] + ob[2])) / 2)
            t.vy = 0.5f * t.vy + 0.5f * (((d.y1 + d.y2) - (ob[1] + ob[3])) / 2)
            t.box = floatArrayOf(d.x1, d.y1, d.x2, d.y2)
            t.conf = d.conf
            t.cls = d.cls
            t.hits++
            t.miss = 0
        }
        return dets.filterIndexed { i, _ -> i !in usedD }
    }

    /** Hozir kuzatilayotgan (yaqinda ko'ringan) hayvonlar bormi */
    fun hasActive(): Boolean = tracks.any { it.miss <= 2 }
}
