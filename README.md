# Chorva sanash: qo'y, qo'zi va echkini videodan sanash

```
android/   Android ilova: videoga olish yoki galereyadan tanlash, chiziq belgilash, yuklash, natija
server/    Server: videoni qabul qiladi, YOLO + ByteTrack bilan sanaydi
```

## 1. Serverni ishga tushirish

Kompyuterda Python 3.10+ bo'lishi kerak. NVIDIA videokarta bo'lsa tezroq ishlaydi, bo'lmasa CPU'da ham ishlaydi (sekinroq).

```bash
cd server
pip install -r requirements.txt
uvicorn app:app --host 0.0.0.0 --port 8000
```

- Birinchi ishga tushirilganda **YOLO-World** modeli (`yolov8x-worldv2.pt`) avtomatik yuklab olinadi. U **o'qitishsiz** ishlaydi: qo'y va echkini so'z bo'yicha topadi, qo'zini esa o'lchamidan ajratadi (qo'ylar o'rtachasidan 55% dan kichik bo'lsa, qo'zi deb sanaladi). Bu ulushni `LAMB_RATIO=0.5` kabi o'zgartirish mumkin.
- Kompyuter kuchsiz bo'lsa, kichikroq modelni tanlang: `MODEL_WEIGHTS=yolov8s-worldv2.pt`
- Tekshirish: brauzerda `http://KOMPYUTER_IP:8000/health` ni oching.
- API hujjatlari: `http://KOMPYUTER_IP:8000/docs`
- Ishlangan videoni ffmpeg H.264 ga o'tkazadi, shuning uchun telefonda ochiladi. ffmpeg o'rnatilgan bo'lishi tavsiya etiladi.
- Sanash mantiqini modelsiz tekshirish: `python test_counter.py`

**Aniqroq natija kerak bo'lsa,** o'z rasmlaringizda modelni o'qiting (`train.py` yoki Colab daftari), keyin quyidagicha ishga tushiring:
```bash
MODEL_WEIGHTS=runs/detect/train/weights/best.pt uvicorn app:app --host 0.0.0.0 --port 8000
```

## 2. Android ilovani yig'ish

1. **Android Studio**'ni o'rnating (Ladybug yoki undan yangi versiya).
2. `File → Open` orqali `android` papkasini oching. Gradle o'zi kerakli narsalarni yuklab oladi.
3. Telefonni USB orqali ulang (Dasturchi rejimi va USB debugging yoqilgan bo'lsin) va **Run ▶** tugmasini bosing.
4. APK fayl kerak bo'lsa: `Build → Build App Bundle(s) / APK(s) → Build APK(s)`.

Ilovaning bosh sahifasidagi **"Server manzili"** maydoniga serverning manzilini yozing, masalan
`http://192.168.1.100:8000`. Telefon va kompyuter bitta Wi-Fi tarmog'ida bo'lishi kerak.
Internet orqali ishlatish uchun serverni bulutga (VPS) joylab, uning IP manzili yoki domenini yozing.

## Ilova qanday ishlaydi

1. **Videoga olish** (ilova ichidagi kamera) yoki **galereyadan tanlash**.
2. Videoning birinchi kadrida **qizil sanash chizig'i** belgilanadi (gorizontal yoki vertikal, o'rnini surgich bilan tanlanadi).
3. Video serverga yuklanadi (foiz ko'rsatiladi).
4. Server sanaydi. Ilova har 2 soniyada holatni tekshiradi.
5. **Natija:** qo'y, qo'zi va echki soni, jami, kirgan va qaytib chiqqanlar soni hamda ramkalar chizilgan video.

## Sanash qanday ishlaydi

- YOLO har bir kadrda hayvonlarni topadi, ByteTrack har biriga ID beradi.
- Hayvon markazi chiziqni bir tomondan ikkinchisiga kesib o'tsa, **+1** (kirdi) qo'shiladi, teskari yo'nalishda **−1** (chiqdi) olinadi.
- Har bir hayvonning turi barcha kadrlardagi ovozlar bo'yicha aniqlanadi. Shu sababli model bir kadrda adashsa ham natija buzilmaydi.

## Keyingi qadamlar
- [ ] Fermalardan videolar yig'ish va CVAT'da `qoy`, `qozi`, `echki` sinflarini belgilash
- [ ] `train.py` bilan model o'qitish
- [ ] Sanoqlar tarixi, suruvlar, Excel eksport
- [ ] Internet bo'lmaganda videoni navbatda saqlab, keyin avtomatik yuklash (WorkManager)
- [ ] Login va har bir fermerning o'z ma'lumotlari
