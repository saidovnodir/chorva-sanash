#!/usr/bin/env bash
# GitHub'da APK yig'ilishidan oldin qo'y+echki modelini tayyorlaydi.
# Xato bo'lsa, ilova avvalgi (faqat qo'y) modeli bilan yig'iladi.
set -e
cd "$(dirname "$0")/.."
python3 -m venv /tmp/mvenv
/tmp/mvenv/bin/pip install -q torch torchvision --index-url https://download.pytorch.org/whl/cpu
/tmp/mvenv/bin/pip install -q ultralytics onnx onnxslim onnxruntime openai-clip
/tmp/mvenv/bin/python tools/export_model.py
