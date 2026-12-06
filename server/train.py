"""
O'z modelingizni o'qitish (qo'y / qo'zi / echki).

1. CVAT yoki Roboflow'da rasmlarni belgilang va "YOLO" formatida eksport qiling.
2. dataset/data.yaml fayli shunday bo'lsin:

    path: dataset
    train: images/train
    val: images/val
    names:
      0: qoy
      1: qozi
      2: echki

3. Ishga tushiring:  python train.py
4. Natija: runs/detect/train/weights/best.pt
   Serverda ishlatish:  MODEL_WEIGHTS=runs/detect/train/weights/best.pt uvicorn app:app --host 0.0.0.0
"""
from ultralytics import YOLO

if __name__ == "__main__":
    model = YOLO("yolo11m.pt")  # COCO'da o'qitilgan boshlang'ich model
    model.train(data="dataset/data.yaml", epochs=100, imgsz=960, batch=8, patience=20)
