"""
Server: videoni qabul qiladi, navbatga qo'yadi, sanaydi va natijani qaytaradi.

Ishga tushirish:
    pip install -r requirements.txt
    uvicorn app:app --host 0.0.0.0 --port 8000

API:
    POST /videos            (multipart: file, line_orientation=h|v, line_pos=0..1) -> {"job_id": ...}
    GET  /jobs/{id}         -> holat, foiz, natija
    GET  /jobs/{id}/video   -> ramkalar chizilgan video
    GET  /jobs              -> oxirgi ishlar ro'yxati
"""

import json
import os
import queue
import shutil
import threading
import time
import traceback
import uuid
from pathlib import Path

from fastapi import FastAPI, File, Form, HTTPException, UploadFile
from fastapi.responses import FileResponse

DATA = Path(os.environ.get("DATA_DIR", "data"))
try:
    import torch
    HAS_GPU = torch.cuda.is_available()
except Exception:
    HAS_GPU = False
# Videokarta bo'lsa katta va aniq model, bo'lmasa (oddiy kompyuter) kichik va tez model
WEIGHTS = os.environ.get("MODEL_WEIGHTS", "yolov8x-worldv2.pt" if HAS_GPU else "yolov8s-worldv2.pt")
IMGSZ = int(os.environ.get("IMGSZ", "1280" if HAS_GPU else "960"))
FRAME_STEP = int(os.environ.get("FRAME_STEP", "1" if HAS_GPU else "2"))
LAMB_RATIO = float(os.environ.get("LAMB_RATIO", "0.55"))  # qo'zi = qo'ylar o'rtachasidan shuncha kichik
(DATA / "videos").mkdir(parents=True, exist_ok=True)
(DATA / "results").mkdir(parents=True, exist_ok=True)
(DATA / "jobs").mkdir(parents=True, exist_ok=True)

app = FastAPI(title="Chorva sanash")
jobs: dict[str, dict] = {}
lock = threading.Lock()
q: "queue.Queue[str]" = queue.Queue()


def save_job(job_id: str, **upd) -> None:
    with lock:
        jobs[job_id].update(upd)
        (DATA / "jobs" / f"{job_id}.json").write_text(json.dumps(jobs[job_id], ensure_ascii=False))


def load_jobs() -> None:
    for p in (DATA / "jobs").glob("*.json"):
        j = json.loads(p.read_text())
        if j["status"] in ("navbatda", "jarayonda"):
            j["status"] = "navbatda"
            q.put(j["id"])
        jobs[j["id"]] = j


def worker() -> None:
    from counter import LivestockCounter

    counter = LivestockCounter(WEIGHTS, imgsz=IMGSZ, lamb_ratio=LAMB_RATIO, frame_step=FRAME_STEP)
    print(f"Model tayyor: {WEIGHTS}, GPU: {HAS_GPU}, imgsz={IMGSZ}, har {FRAME_STEP}-kadr", flush=True)
    while True:
        job_id = q.get()
        job = jobs[job_id]
        try:
            save_job(job_id, status="jarayonda", progress=0.0)
            res = counter.process(
                job["video_path"],
                str(DATA / "results" / f"{job_id}.mp4"),
                orientation=job["line_orientation"],
                position=job["line_pos"],
                on_progress=lambda p: save_job(job_id, progress=round(p, 3)),
            )
            save_job(job_id, status="tayyor", progress=1.0, result=res, finished=time.time())
        except Exception as e:
            traceback.print_exc()
            save_job(job_id, status="xato", error=str(e))
        finally:
            q.task_done()


@app.on_event("startup")
def startup() -> None:
    load_jobs()
    threading.Thread(target=worker, daemon=True).start()


@app.get("/health")
def health():
    return {"ok": True, "navbatda": q.qsize(), "model": WEIGHTS, "gpu": HAS_GPU}


@app.post("/videos")
def upload_video(
    file: UploadFile = File(...),
    line_orientation: str = Form("h"),
    line_pos: float = Form(0.5),
):
    if line_orientation not in ("h", "v") or not 0.05 <= line_pos <= 0.95:
        raise HTTPException(400, "Chiziq parametrlari noto'g'ri")
    job_id = uuid.uuid4().hex[:12]
    ext = Path(file.filename or "video.mp4").suffix or ".mp4"
    path = DATA / "videos" / f"{job_id}{ext}"
    with open(path, "wb") as f:
        shutil.copyfileobj(file.file, f, length=1024 * 1024)
    jobs[job_id] = {}
    save_job(
        job_id, id=job_id, status="navbatda", progress=0.0, created=time.time(),
        video_path=str(path), line_orientation=line_orientation, line_pos=line_pos,
        result=None, error=None,
    )
    q.put(job_id)
    return {"job_id": job_id}


def public(j: dict) -> dict:
    return {k: v for k, v in j.items() if k != "video_path"}


@app.get("/jobs/{job_id}")
def get_job(job_id: str):
    j = jobs.get(job_id)
    if not j:
        raise HTTPException(404, "Topilmadi")
    out = public(j)
    if j["status"] == "navbatda":
        out["navbatdagi_orni"] = list(q.queue).index(job_id) + 1 if job_id in q.queue else 1
    return out


@app.get("/jobs/{job_id}/video")
def get_video(job_id: str):
    p = DATA / "results" / f"{job_id}.mp4"
    if not p.exists():
        raise HTTPException(404, "Video hali tayyor emas")
    return FileResponse(p, media_type="video/mp4")


@app.get("/jobs")
def list_jobs(limit: int = 50):
    items = sorted(jobs.values(), key=lambda j: j.get("created", 0), reverse=True)[:limit]
    return [public(j) for j in items]
