"""
Telefon uchun hayvon topadigan modelni tayyorlash (GitHub Actions'da ishlaydi).

YOLO11s (COCO): sinovlarda YOLO-World'dan ~2 baravar ko'p hayvon topdi va tezroq ishladi.
Echkilarni ham "sheep" sinfi bilan topadi; itlar alohida "dog" sinfi bo'lgani uchun sanalmaydi.
Dinamik kirish: telefon faqat sanash zonasi atrofidagi tasmani hisoblaydi.
"""
import shutil
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "android" / "app" / "src" / "main" / "assets"


def main():
    from ultralytics import YOLO

    onnx_path = YOLO("yolo11s.pt").export(format="onnx", imgsz=416, dynamic=True, simplify=True)

    import onnxruntime as ort
    s = ort.InferenceSession(str(onnx_path))
    n = s.get_inputs()[0].name
    out = s.run(None, {n: np.zeros((1, 3, 416, 416), np.float32)})[0]
    out2 = s.run(None, {n: np.zeros((1, 3, 224, 416), np.float32)})[0]
    print("ONNX chiqish shakli:", out.shape, out2.shape)
    if out.shape[1] != 84:
        sys.exit(f"Kutilmagan chiqish shakli: {out.shape}")

    ASSETS.mkdir(parents=True, exist_ok=True)
    shutil.copy(onnx_path, ASSETS / "model.onnx")
    (ASSETS / "labels.txt").unlink(missing_ok=True)
    (ASSETS / "model_config.txt").write_text(
        "min_conf=0.1\nhigh_conf=0.25\nnew_conf=0.3\nanalyze_fps=8\nimgsz=416\n"
    )
    print("Model tayyor:", (ASSETS / "model.onnx").stat().st_size // 1024, "KB")


if __name__ == "__main__":
    main()
