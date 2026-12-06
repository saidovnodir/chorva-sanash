"""
Qo'y va echkini taniydigan modelni telefon uchun tayyorlash (GitHub Actions'da ishlaydi).

YOLO-World - so'z bilan aytilgan narsani topadigan model. Unga "sheep" va "goat" so'zlari
oldindan kiritiladi va oddiy 2 sinfli detektor sifatida ONNX formatiga eksport qilinadi.
Muvaffaqiyatli bo'lsagina android/app/src/main/assets ichidagi model almashtiriladi.
"""
import shutil
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "android" / "app" / "src" / "main" / "assets"
CLASSES = ["sheep", "goat"]


def main():
    from ultralytics import YOLO, YOLOWorld

    m = YOLOWorld("yolov8s-worldv2.pt")
    m.set_classes(CLASSES)
    m.save("chorva_world.pt")
    onnx_path = YOLO("chorva_world.pt").export(format="onnx", imgsz=416, dynamic=True, simplify=True)

    # Tekshirish: chiqish shakli [1, 4+2, N] bo'lishi kerak
    import onnxruntime as ort
    s = ort.InferenceSession(str(onnx_path))
    # Dinamik kirish: kvadrat va tasma shakllari ishlashini tekshirish
    out = s.run(None, {s.get_inputs()[0].name: np.zeros((1, 3, 416, 416), np.float32)})[0]
    out2 = s.run(None, {s.get_inputs()[0].name: np.zeros((1, 3, 224, 416), np.float32)})[0]
    print("ONNX chiqish shakli:", out.shape, out2.shape)
    if out.ndim != 3 or out.shape[1] != 4 + len(CLASSES):
        sys.exit(f"Kutilmagan chiqish shakli: {out.shape}")

    ASSETS.mkdir(parents=True, exist_ok=True)
    shutil.copy(onnx_path, ASSETS / "model.onnx")
    (ASSETS / "labels.txt").write_text("\n".join(CLASSES) + "\n")
    # YOLO-World ishonch qiymatlari odatdagidan pastroq bo'ladi
    (ASSETS / "model_config.txt").write_text(
        "min_conf=0.06\nhigh_conf=0.18\nnew_conf=0.22\nanalyze_fps=8\nimgsz=416\n"
    )
    (ROOT / "model_info.txt").write_text(
        "Model: YOLO-World (yolov8s-worldv2), sinflar: qo'y, echki. Qo'zi o'lchamidan ajratiladi.\n"
    )
    print("Model tayyor:", ASSETS / "model.onnx", (ASSETS / "model.onnx").stat().st_size // 1024, "KB")


if __name__ == "__main__":
    main()
