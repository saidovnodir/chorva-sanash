@echo off
chcp 65001 >nul
title Chorva sanash - SERVER ISHLAYAPTI
cd /d "%~dp0server"
if not exist venv\Scripts\python.exe goto not_installed
echo ================================================
echo   CHORVA SANASH SERVERI
echo ================================================
echo.
echo Ilovadagi "Server manzili" maydoniga quyidagilardan birini yozing:
echo.
for /f "usebackq delims=" %%i in (`powershell -NoProfile -Command "Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' -and $_.InterfaceAlias -notlike 'vEthernet*' } | ForEach-Object { $_.IPAddress }"`) do echo      http://%%i:8000
echo.
echo - Telefon shu kompyuter bilan BITTA Wi-Fi tarmog'ida bo'lishi kerak.
echo - Windows "ruxsat berasizmi" deb so'rasa: "Разрешить доступ" ni bosing.
echo - Server ishlashi uchun bu oynani YOPMANG.
echo.
venv\Scripts\python -m uvicorn app:app --host 0.0.0.0 --port 8000
pause
exit /b 0
:not_installed
echo Server hali o'rnatilmagan. Avval SERVERNI_ORNATISH.bat ni ishga tushiring.
pause
