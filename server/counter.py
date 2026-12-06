"""
Darvozadan o'tayotgan mayda mollarni (qo'y, qo'zi, echki) videodan sanash.

Ishlash tartibi:
  1. Kadr tayyorlanadi: qorong'i/chang bo'lsa avtomatik yorqinlashtiriladi (CLAHE).
  2. YOLO har bir kadrda hayvonlarni topadi (yuqori o'lcham va bir-birini qoplagan
     ramkalarni saqlaydigan sozlama - tiqilinch uchun).
  3. ByteTrack har bir hayvonga ID beradi. Hayvon bir necha soniya ko'rinmay qolsa ham
     (boshqasi to'sib qo'ysa) ID saqlanadi.
  4. Har bir ID ning turi barcha kadrlardagi ovozlar bo'yicha aniqlanadi.
  5. Hayvon markazi sanash chizig'ini kesib o'tsa sanaladi (+ kirdi, - qaytib chiqdi).
  6. Sharoit tahlil qilinadi (qorong'ilik, tiqilinch, oldinga-orqaga yurish, qisqa
     ko'ringan hayvonlar) va sanoqqa ishonch darajasi + ogohlantirishlar qaytariladi.
"""

from __future__ import annotations

import os
import shutil
import subprocess
from collections import defaultdict
from dataclasses import dataclass, field
from typing import Callable, Optional

import numpy as np

COCO_SHEEP_ID = 18
LABEL_UZ = {"sheep": "qoy", "goat": "echki", "lamb": "qozi", "kid": "uloq"}
TRACKER_YAML = os.path.join(os.path.dirname(os.path.abspath(__file__)), "tracker_chorva.yaml")


# --------------------------------------------------------------------------
# Sanash mantiqi (modelsiz ham test qilsa bo'ladi)
# --------------------------------------------------------------------------
@dataclass
class LineCounter:
    orientation: str = "h"      # "h" - gorizontal chiziq, "v" - vertikal chiziq
    position: float = 0.5       # chiziq o'rni, kadr o'lchamiga nisbatan (0..1)
    margin: float = 0.01        # chiziq atrofidagi "o'lik zona" (titrashga qarshi)
    lamb_ratio: float = 0.0     # >0 bo'lsa: qo'ylar medianasidan shuncha kichik "qoy" -> "qozi"

    last_side: dict = field(default_factory=dict)                       # id -> -1 / +1
    votes: dict = field(default_factory=lambda: defaultdict(lambda: defaultdict(float)))
    crossings: list = field(default_factory=list)                       # (id, +1/-1, frame)
    areas: dict = field(default_factory=dict)                           # (id, frame) -> nisbiy maydon
    size_labels: dict = field(default_factory=dict)                     # id -> o'lcham bo'yicha tur
    first_seen: dict = field(default_factory=dict)
    last_seen: dict = field(default_factory=dict)

    def _side(self, cx: float, cy: float, w: int, h: int) -> int:
        v = (cy / h) if self.orientation == "h" else (cx / w)
        d = v - self.position
        if abs(d) < self.margin:
            return 0
        return 1 if d > 0 else -1

    def update(self, frame_idx: int, w: int, h: int, tracks) -> None:
        """tracks: [(track_id, label, conf, x1, y1, x2, y2), ...]"""
        for tid, label, conf, x1, y1, x2, y2 in tracks:
            self.votes[tid][label] += conf
            self.first_seen.setdefault(tid, frame_idx)
            self.last_seen[tid] = frame_idx
            side = self._side((x1 + x2) / 2, (y1 + y2) / 2, w, h)
            if side == 0:
                continue
            prev = self.last_side.get(tid)
            if prev is not None and prev != side:
                self.crossings.append((tid, 1 if side > 0 else -1, frame_idx))
                self.areas[(tid, frame_idx)] = (x2 - x1) * (y2 - y1) / (w * h)
            self.last_side[tid] = side

    def label_of(self, tid: int) -> str:
        if tid in self.size_labels:
            return self.size_labels[tid]
        v = self.votes.get(tid)
        return max(v, key=v.get) if v else "nomalum"

    def apply_size_rule(self, min_sheep: int = 5) -> bool:
        """Qo'zini o'lchamidan ajratish. Qo'llangan bo'lsa True."""
        if self.lamb_ratio <= 0:
            return False
        sheep = {}
        for tid, _, fr in self.crossings:
            if self.label_of(tid) == "qoy":
                sheep.setdefault(tid, self.areas.get((tid, fr), 0))
        if len(sheep) < min_sheep:
            return False
        vals = sorted(sheep.values())
        median = vals[len(vals) // 2]
        for tid, a in sheep.items():
            if a < self.lamb_ratio * median:
                self.size_labels[tid] = "qozi"
        return True

    def summary(self, labels: list[str]) -> dict:
        self.apply_size_rule()
        per = {lb: {"kirdi": 0, "chiqdi": 0, "sof": 0} for lb in labels}
        for tid, direction, _ in self.crossings:
            lb = self.label_of(tid)
            per.setdefault(lb, {"kirdi": 0, "chiqdi": 0, "sof": 0})
            per[lb]["kirdi" if direction > 0 else "chiqdi"] += 1
        for d in per.values():
            d["sof"] = d["kirdi"] - d["chiqdi"]
        total = {k: sum(d[k] for d in per.values()) for k in ("kirdi", "chiqdi", "sof")}
        return {"turlar": per, "jami": total}

    def live_counts(self) -> dict:
        out = defaultdict(int)
        for tid, direction, _ in self.crossings:
            out[self.label_of(tid)] += direction
        return dict(out)


# --------------------------------------------------------------------------
# Sharoitni baholash
# --------------------------------------------------------------------------
def overlap_fraction(boxes: np.ndarray, thr: float = 0.25) -> float:
    """Kadrdagi ramkalarning qancha qismi boshqa ramka bilan sezilarli qoplanadi."""
    n = len(boxes)
    if n < 2:
        return 0.0
    x1, y1, x2, y2 = boxes[:, 0], boxes[:, 1], boxes[:, 2], boxes[:, 3]
    area = (x2 - x1) * (y2 - y1)
    ix1 = np.maximum(x1[:, None], x1[None]); iy1 = np.maximum(y1[:, None], y1[None])
    ix2 = np.minimum(x2[:, None], x2[None]); iy2 = np.minimum(y2[:, None], y2[None])
    inter = np.clip(ix2 - ix1, 0, None) * np.clip(iy2 - iy1, 0, None)
    iou = inter / (area[:, None] + area[None] - inter + 1e-9)
    np.fill_diagonal(iou, 0)
    return float((iou.max(axis=1) > thr).mean())


@dataclass
class ConditionStats:
    frames: int = 0
    dark_frames: int = 0
    crowded_frames: int = 0
    frames_with_animals: int = 0
    max_animals: int = 0

    def update(self, brightness: float, n_boxes: int, overlap: float) -> None:
        self.frames += 1
        if brightness < 70:
            self.dark_frames += 1
        if n_boxes:
            self.frames_with_animals += 1
            self.max_animals = max(self.max_animals, n_boxes)
            if n_boxes >= 3 and overlap > 0.35:
                self.crowded_frames += 1


def assess(stats: ConditionStats, lc: LineCounter, summary: dict, fps: float, lamb_applied: bool,
           lamb_enabled: bool) -> tuple[str, list[str]]:
    warns: list[str] = []
    level = 0  # 0 yuqori, 1 o'rta, 2 past
    f = max(stats.frames, 1)
    fa = max(stats.frames_with_animals, 1)
    jami = summary["jami"]

    if stats.frames_with_animals == 0:
        return "past", ["Videoda birorta ham hayvon topilmadi. Kamera holati va yorug'likni tekshiring."]
    if jami["kirdi"] + jami["chiqdi"] == 0:
        warns.append("Hayvonlar topildi, lekin hech biri sanash chizig'ini kesib o'tmadi. "
                     "Chiziqni hayvonlar albatta o'tadigan joyga qo'ying.")
        level = 2

    dark = stats.dark_frames / f
    if dark > 0.3:
        warns.append(f"Video qorong'i ({dark:.0%} kadr). Tasvir avtomatik yorqinlashtirildi, "
                     "lekin ba'zi hayvonlar ko'rinmay qolgan bo'lishi mumkin. Kunduzi oling.")
        level = max(level, 2 if dark > 0.7 else 1)

    crowd = stats.crowded_frames / fa
    if crowd > 0.2:
        warns.append(f"Hayvonlar tiqilib o'tgan ({crowd:.0%} kadrda bir-birini to'sgan). "
                     "Sanoq haqiqiydan KAM chiqqan bo'lishi mumkin. Kamerani tepadan o'rnating "
                     "yoki yo'lakni toraytiring.")
        level = max(level, 2 if crowd > 0.5 else 1)

    if jami["kirdi"] >= 5 and jami["chiqdi"] > 0.2 * jami["kirdi"]:
        warns.append(f"{jami['chiqdi']} marta hayvon chiziqdan qaytib o'tgan. Chiziqni darvozadan "
                     "biroz uzoqroqqa, hayvonlar to'xtamaydigan joyga qo'ying.")
        level = max(level, 1)

    short = sum(1 for tid, _, _ in lc.crossings
                if lc.last_seen.get(tid, 0) - lc.first_seen.get(tid, 0) < max(fps * 0.3, 3))
    if lc.crossings and short / len(lc.crossings) > 0.15:
        warns.append("Ba'zi hayvonlar juda qisqa ko'ringan (tez yugurgan yoki to'silgan). "
                     "Ikki marta sanalgan yoki tushib qolgan bo'lishi mumkin.")
        level = max(level, 1)

    if lamb_enabled and not lamb_applied and summary["turlar"].get("qoy", {}).get("kirdi", 0) > 0:
        warns.append("Qo'ylar soni kam bo'lgani uchun (5 tadan kam) qo'zilar o'lcham bo'yicha "
                     "ajratilmadi.")

    return ["yuqori", "o'rta", "past"][level], warns


# --------------------------------------------------------------------------
# Video bilan ishlash
# --------------------------------------------------------------------------
COLORS = {"qoy": (60, 180, 75), "qozi": (255, 180, 0), "echki": (0, 140, 255), "uloq": (200, 80, 220)}


def enhance(frame):
    """Qorong'i yoki xira kadrni yorqinlashtirish. (kadr, yorqinlik) qaytaradi."""
    import cv2

    gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
    b = float(gray.mean())
    contrast = float(gray.std())
    if b < 90 or contrast < 35:
        lab = cv2.cvtColor(frame, cv2.COLOR_BGR2LAB)
        l, a, bb = cv2.split(lab)
        l = cv2.createCLAHE(clipLimit=3.0, tileGridSize=(8, 8)).apply(l)
        frame = cv2.cvtColor(cv2.merge((l, a, bb)), cv2.COLOR_LAB2BGR)
    return frame, b


class LivestockCounter:
    def __init__(self, weights: str, conf: float = 0.25, imgsz: int = 1280, lamb_ratio: float = 0.55,
                 frame_step: int = 1):
        from ultralytics import YOLO

        self.weights = weights
        self.frame_step = max(1, int(frame_step))  # CPU'da har 2-kadrni tahlil qilish (tezlik uchun)
        self.conf = conf
        self.imgsz = imgsz
        self.is_world = "world" in weights.lower()
        if self.is_world:
            from ultralytics import YOLOWorld
            self.model = YOLOWorld(weights)
            self.model.set_classes(["sheep", "goat"])
            self.conf = min(conf, 0.12)
        else:
            self.model = YOLO(weights)
        names = self.model.names
        self.is_coco = (not self.is_world) and len(names) == 80 and names.get(COCO_SHEEP_ID) == "sheep"
        if self.is_world:
            self.classes = None
            self.id2label = {0: "qoy", 1: "echki"}
        elif self.is_coco:
            self.classes = [COCO_SHEEP_ID]
            self.id2label = {COCO_SHEEP_ID: "qoy"}
        else:
            self.classes = None
            self.id2label = {i: LABEL_UZ.get(n, n) for i, n in names.items()}
        self.labels = list(dict.fromkeys(self.id2label.values()))
        self.lamb_ratio = 0.0 if "qozi" in self.labels else lamb_ratio
        if self.lamb_ratio and "qozi" not in self.labels:
            self.labels.insert(1, "qozi")

    def _reset_tracker(self):
        p = getattr(self.model, "predictor", None)
        if p is not None and getattr(p, "trackers", None):
            for t in p.trackers:
                t.reset()

    def process(
        self,
        video_path: str,
        out_path: Optional[str],
        orientation: str = "h",
        position: float = 0.5,
        on_progress: Optional[Callable[[float], None]] = None,
    ) -> dict:
        import cv2

        cap = cv2.VideoCapture(video_path)
        if not cap.isOpened():
            raise ValueError("Videoni ochib bo'lmadi")
        fps = (cap.get(cv2.CAP_PROP_FPS) or 25) / self.frame_step
        n_frames = int(cap.get(cv2.CAP_PROP_FRAME_COUNT)) or 0

        self._reset_tracker()
        lc = LineCounter(orientation=orientation, position=position, lamb_ratio=self.lamb_ratio)
        stats = ConditionStats()
        writer = None
        tmp_out = (out_path + ".tmp.mp4") if out_path else None
        tracker = TRACKER_YAML if os.path.exists(TRACKER_YAML) else "bytetrack.yaml"

        i = -1
        raw = -1
        try:
            while True:
                ok, frame = cap.read()
                if not ok:
                    break
                raw += 1
                if raw % self.frame_step:
                    continue
                i += 1
                img, brightness = enhance(frame)
                h, w = img.shape[:2]
                r = self.model.track(
                    img, persist=True, tracker=tracker, classes=self.classes, conf=self.conf,
                    iou=0.6, imgsz=self.imgsz, verbose=False,
                )[0]
                tracks = []
                b = r.boxes
                boxes_np = np.zeros((0, 4))
                if b is not None and len(b):
                    boxes_np = b.xyxy.cpu().numpy()
                    if b.id is not None:
                        ids = b.id.int().tolist()
                        cls = b.cls.int().tolist()
                        confs = b.conf.tolist()
                        for tid, c, cf, (x1, y1, x2, y2) in zip(ids, cls, confs, boxes_np.tolist()):
                            tracks.append((tid, self.id2label.get(c, str(c)), cf, x1, y1, x2, y2))
                lc.update(i, w, h, tracks)
                stats.update(brightness, len(boxes_np), overlap_fraction(boxes_np))

                if out_path:
                    if writer is None:
                        writer = cv2.VideoWriter(tmp_out, cv2.VideoWriter_fourcc(*"mp4v"), fps, (w, h))
                    self._draw(img, lc, tracks, w, h)
                    writer.write(img)

                if on_progress and n_frames and i % 10 == 0:
                    on_progress(min(raw / n_frames, 0.99))
        finally:
            cap.release()
            if writer is not None:
                writer.release()
        if writer is not None:
            _to_h264(tmp_out, out_path)

        res = lc.summary(self.labels)
        lamb_applied = bool(lc.size_labels) or (self.lamb_ratio > 0 and lc.apply_size_rule())
        ishonch, warns = assess(stats, lc, res, fps, lamb_applied, self.lamb_ratio > 0)
        res["ishonch"] = ishonch
        res["ogohlantirishlar"] = warns
        res["sharoit"] = {
            "kadrlar": stats.frames,
            "qorongi_kadrlar": stats.dark_frames,
            "tiqilinch_kadrlar": stats.crowded_frames,
            "bir_kadrda_eng_kop": stats.max_animals,
        }
        res["model"] = ("yolo-world (o'qitishsiz)" if self.is_world
                        else "coco (faqat qoy)" if self.is_coco else "maxsus")
        res["kadrlar"] = n_frames
        return res

    def _draw(self, img, lc: LineCounter, tracks, w, h):
        import cv2

        if lc.orientation == "h":
            y = int(lc.position * h)
            cv2.line(img, (0, y), (w, y), (0, 0, 255), 3)
        else:
            x = int(lc.position * w)
            cv2.line(img, (x, 0), (x, h), (0, 0, 255), 3)
        for tid, label, cf, x1, y1, x2, y2 in tracks:
            lb = lc.label_of(tid)
            col = COLORS.get(lb, (200, 200, 200))
            cv2.rectangle(img, (int(x1), int(y1)), (int(x2), int(y2)), col, 2)
            cv2.putText(img, f"#{tid} {lb}", (int(x1), max(int(y1) - 6, 12)),
                        cv2.FONT_HERSHEY_SIMPLEX, 0.6, col, 2)
        counts = lc.live_counts()
        lines = [f"{k}: {v}" for k, v in counts.items()] or ["0"]
        lines.append(f"JAMI: {sum(counts.values())}")
        cv2.rectangle(img, (8, 8), (230, 16 + 28 * len(lines)), (0, 0, 0), -1)
        for j, t in enumerate(lines):
            cv2.putText(img, t, (16, 36 + 28 * j), cv2.FONT_HERSHEY_SIMPLEX, 0.8, (255, 255, 255), 2)


def _to_h264(src: str, dst: str) -> None:
    """Telefonda va brauzerda ochilishi uchun H.264 ga o'tkazadi (ffmpeg bo'lsa)."""
    if shutil.which("ffmpeg"):
        r = subprocess.run(
            ["ffmpeg", "-y", "-loglevel", "error", "-i", src, "-c:v", "libx264",
             "-preset", "veryfast", "-crf", "26", "-pix_fmt", "yuv420p", "-movflags", "+faststart", dst]
        )
        if r.returncode == 0:
            os.remove(src)
            return
    os.replace(src, dst)
