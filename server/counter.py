"""
Darvozadan o'tayotgan mayda mollarni (qo'y, qo'zi, echki) videodan sanash.

Ishlash tartibi:
  1. YOLO har bir kadrda hayvonlarni topadi (detection).
  2. ByteTrack har bir hayvonga ID beradi va kadrdan kadrga kuzatadi (tracking).
  3. Har bir ID ning turi barcha kadrlardagi ovozlar bo'yicha aniqlanadi (ko'pchilik ovoz).
  4. Hayvon markazi sanash chizig'ini kesib o'tganda sanaladi:
       kirish (+): chiziqning bir tomonidan ikkinchisiga
       chiqish (-): teskari yo'nalishda
     Sof son = kirgan - chiqqan.
"""

from __future__ import annotations

import os
import shutil
import subprocess
from collections import defaultdict
from dataclasses import dataclass, field
from typing import Callable, Optional

# COCO modelida faqat "sheep" sinfi bor (echki/qo'zi yo'q).
# O'zingiz o'qitgan model bo'lsa, uning sinf nomlari ishlatiladi.
COCO_SHEEP_ID = 18
LABEL_UZ = {"sheep": "qoy", "goat": "echki", "lamb": "qozi", "kid": "uloq"}


# --------------------------------------------------------------------------
# Sanash mantiqi (modelsiz ham test qilsa bo'ladi)
# --------------------------------------------------------------------------
@dataclass
class LineCounter:
    orientation: str = "h"      # "h" - gorizontal chiziq, "v" - vertikal chiziq
    position: float = 0.5       # chiziq o'rni, kadr o'lchamiga nisbatan (0..1)
    margin: float = 0.01        # chiziq atrofidagi "o'lik zona" (titrashga qarshi)

    last_side: dict = field(default_factory=dict)                       # id -> -1 / +1
    votes: dict = field(default_factory=lambda: defaultdict(lambda: defaultdict(float)))
    crossings: list = field(default_factory=list)                       # (id, +1/-1, frame)
    areas: dict = field(default_factory=dict)                           # (id, frame) -> nisbiy maydon
    lamb_ratio: float = 0.0     # >0 bo'lsa: qo'ylar medianasidan shuncha kichik bo'lgan "qoy" -> "qozi"
    size_labels: dict = field(default_factory=dict)                     # id -> o'lcham bo'yicha tur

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
            side = self._side((x1 + x2) / 2, (y1 + y2) / 2, w, h)
            if side == 0:
                continue
            prev = self.last_side.get(tid)
            if prev is not None and prev != side:
                # -1 -> +1 : kirish (pastga / o'ngga),  +1 -> -1 : chiqish
                area = (x2 - x1) * (y2 - y1) / (w * h)
                self.crossings.append((tid, 1 if side > 0 else -1, frame_idx))
                self.areas[(tid, frame_idx)] = area
            self.last_side[tid] = side

    def label_of(self, tid: int) -> str:
        if tid in self.size_labels:
            return self.size_labels[tid]
        v = self.votes.get(tid)
        return max(v, key=v.get) if v else "nomalum"

    def apply_size_rule(self, min_sheep: int = 5) -> None:
        """Qo'zini o'lchamidan ajratish: chiziqdan o'tish paytidagi maydoni
        qo'ylar medianasining lamb_ratio qismidan kichik bo'lsa -> qozi."""
        if self.lamb_ratio <= 0:
            return
        sheep = {}
        for tid, _, fr in self.crossings:
            if self.label_of(tid) == "qoy":
                sheep.setdefault(tid, self.areas.get((tid, fr), 0))
        if len(sheep) < min_sheep:
            return
        vals = sorted(sheep.values())
        median = vals[len(vals) // 2]
        for tid, a in sheep.items():
            if a < self.lamb_ratio * median:
                self.size_labels[tid] = "qozi"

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
# Video bilan ishlash
# --------------------------------------------------------------------------
COLORS = {"qoy": (60, 180, 75), "qozi": (255, 180, 0), "echki": (0, 140, 255), "uloq": (200, 80, 220)}


class LivestockCounter:
    def __init__(self, weights: str, conf: float = 0.3, imgsz: int = 960, lamb_ratio: float = 0.55):
        from ultralytics import YOLO

        self.conf = conf
        self.imgsz = imgsz
        self.is_world = "world" in weights.lower()
        if self.is_world:
            # O'qitishsiz: so'z bilan aytilgan hayvonlarni topadi
            from ultralytics import YOLOWorld
            self.model = YOLOWorld(weights)
            self.model.set_classes(["sheep", "goat"])
            self.conf = min(conf, 0.15)
        else:
            self.model = YOLO(weights)
        names = self.model.names  # {id: name}
        self.is_coco = (not self.is_world) and len(names) == 80 and names.get(COCO_SHEEP_ID) == "sheep"
        if self.is_world:
            self.classes = None
            self.id2label = {0: "qoy", 1: "echki"}
        elif self.is_coco:
            # Hozircha tayyor COCO model: faqat qo'yni taniydi.
            self.classes = [COCO_SHEEP_ID]
            self.id2label = {COCO_SHEEP_ID: "qoy"}
        else:
            self.classes = None
            self.id2label = {i: LABEL_UZ.get(n, n) for i, n in names.items()}
        self.labels = list(dict.fromkeys(self.id2label.values()))
        # Modelda "qozi" sinfi bo'lmasa, qo'zini o'lchamidan ajratamiz
        self.lamb_ratio = 0.0 if "qozi" in self.labels else lamb_ratio
        if self.lamb_ratio and "qozi" not in self.labels:
            self.labels.insert(1, "qozi")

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
        fps = cap.get(cv2.CAP_PROP_FPS) or 25
        n_frames = int(cap.get(cv2.CAP_PROP_FRAME_COUNT)) or 0
        cap.release()

        lc = LineCounter(orientation=orientation, position=position, lamb_ratio=self.lamb_ratio)
        writer = None
        tmp_out = (out_path + ".tmp.mp4") if out_path else None

        results = self.model.track(
            source=video_path, stream=True, persist=True, tracker="bytetrack.yaml",
            classes=self.classes, conf=self.conf, imgsz=self.imgsz, verbose=False,
        )
        for i, r in enumerate(results):
            img = r.orig_img
            h, w = img.shape[:2]
            tracks = []
            b = r.boxes
            if b is not None and b.id is not None:
                ids = b.id.int().tolist()
                cls = b.cls.int().tolist()
                confs = b.conf.tolist()
                xyxy = b.xyxy.tolist()
                for tid, c, cf, (x1, y1, x2, y2) in zip(ids, cls, confs, xyxy):
                    tracks.append((tid, self.id2label.get(c, str(c)), cf, x1, y1, x2, y2))
            lc.update(i, w, h, tracks)

            if out_path:
                if writer is None:
                    writer = cv2.VideoWriter(tmp_out, cv2.VideoWriter_fourcc(*"mp4v"), fps, (w, h))
                self._draw(img, lc, tracks, w, h)
                writer.write(img)

            if on_progress and n_frames and i % 10 == 0:
                on_progress(min(i / n_frames, 0.99))

        if writer is not None:
            writer.release()
            _to_h264(tmp_out, out_path)

        res = lc.summary(self.labels)
        res["model"] = ("yolo-world (o'qitishsiz)" if self.is_world
                        else "coco (faqat qoy)" if self.is_coco else "maxsus")
        res["kadrlar"] = n_frames
        return res

    def _draw(self, img, lc: LineCounter, tracks, w, h):
        import cv2

        # Sanash chizig'i
        if lc.orientation == "h":
            y = int(lc.position * h)
            cv2.line(img, (0, y), (w, y), (0, 0, 255), 3)
        else:
            x = int(lc.position * w)
            cv2.line(img, (x, 0), (x, h), (0, 0, 255), 3)
        # Hayvonlar
        for tid, label, cf, x1, y1, x2, y2 in tracks:
            lb = lc.label_of(tid)
            col = COLORS.get(lb, (200, 200, 200))
            cv2.rectangle(img, (int(x1), int(y1)), (int(x2), int(y2)), col, 2)
            cv2.putText(img, f"#{tid} {lb}", (int(x1), max(int(y1) - 6, 12)),
                        cv2.FONT_HERSHEY_SIMPLEX, 0.6, col, 2)
        # Hisoblagich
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
