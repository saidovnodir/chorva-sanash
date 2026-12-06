@echo off
chcp 65001 >nul
title Chorva sanash - server o'rnatish
cd /d "%~dp0server"
echo ================================================
echo   CHORVA SANASH - serverni o'rnatish
echo   Bu oyna 10-20 daqiqa ishlaydi. Yopmang!
echo ================================================
echo.

set "PY="
py -3.12 --version >nul 2>&1
if not errorlevel 1 set "PY=py -3.12"
if defined PY goto have_python
py -3.11 --version >nul 2>&1
if not errorlevel 1 set "PY=py -3.11"
if defined PY goto have_python
if exist "%LOCALAPPDATA%\Programs\Python\Python312\python.exe" set "PY=%LOCALAPPDATA%\Programs\Python\Python312\python.exe"
if defined PY goto have_python

echo [1/4] Python o'rnatilmoqda...
winget install -e --id Python.Python.3.12 --scope user --silent --accept-package-agreements --accept-source-agreements
if exist "%LOCALAPPDATA%\Programs\Python\Python312\python.exe" set "PY=%LOCALAPPDATA%\Programs\Python\Python312\python.exe"
if defined PY goto have_python
echo.
echo XATO: Python o'rnatilmadi.
echo python.org/downloads saytidan Python 3.12 ni o'rnating, so'ng bu faylni qayta ishga tushiring.
pause
exit /b 1

:have_python
echo [1/4] Python tayyor: %PY%
echo.
echo [2/4] Alohida muhit yaratilmoqda...
if not exist venv %PY% -m venv venv
if not exist venv\Scripts\python.exe goto venv_fail
venv\Scripts\python -m pip install --upgrade pip -q

echo.
echo [3/4] Sun'iy intellekt kutubxonalari yuklanmoqda (1-3 GB)...
where nvidia-smi >nul 2>&1
if errorlevel 1 goto cpu_torch
echo      NVIDIA videokarta topildi - GPU versiyasi o'rnatiladi
venv\Scripts\python -m pip install torch torchvision --index-url https://download.pytorch.org/whl/cu121
goto other_libs
:cpu_torch
echo      Videokarta topilmadi - oddiy (CPU) versiya o'rnatiladi
venv\Scripts\python -m pip install torch torchvision --index-url https://download.pytorch.org/whl/cpu
:other_libs
venv\Scripts\python -m pip install -r requirements.txt
if errorlevel 1 goto pip_fail

echo.
echo [4/4] Model yuklanmoqda va tekshirilmoqda...
venv\Scripts\python -c "import torch; from ultralytics import YOLOWorld; m = YOLOWorld('yolov8s-worldv2.pt'); m.set_classes(['sheep','goat']); print('Model ishlayapti. GPU:', torch.cuda.is_available())"
if errorlevel 1 goto pip_fail

echo.
echo ================================================
echo   O'RNATISH TUGADI!
echo   Endi server ishga tushadi.
echo   Keyingi safar faqat SERVERNI_YOQISH.bat ni bosing.
echo ================================================
echo.
call "%~dp0SERVERNI_YOQISH.bat"
exit /b 0

:venv_fail
echo XATO: muhit yaratilmadi. Bu oynaning rasmini Claude'ga yuboring.
pause
exit /b 1
:pip_fail
echo.
echo XATO: kutubxonalar o'rnatilmadi. Internetni tekshiring va qayta urinib ko'ring.
echo Xato davom etsa, bu oynaning rasmini Claude'ga yuboring.
pause
exit /b 1
