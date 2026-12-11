# MaedehCall ❤️

اپ تماس صوتی اندروید (Kotlin + WebRTC).

## ساخت APK روی GitHub (بدون نصب چیزی روی سیستم)
1. پروژه را در یک repo جدید آپلود/push کن (برنچ `main`).
2. تب **Actions** ← workflow به اسم *Android CI* خودکار اجرا می‌شود.
3. بعد از ✅ سبز، پایین صفحهٔ run در بخش **Artifacts** فایل `MaedehCall-debug-apk` را دانلود کن (داخلش `app-debug.apk` است).
4. برای انتشار Release: `git tag v1.0 && git push origin v1.0` ← APK خودش به Release اضافه می‌شود.

## ساخت روی سیستم خودت
- JDK 17 + Android SDK (یا Android Studio) ← `./gradlew assembleDebug`
- خروجی: `app/build/outputs/apk/debug/app-debug.apk`

## تنظیمات تماس
در `gradle.properties` (یا Variables در GitHub: Settings → Secrets and variables → Actions → Variables):

| کلید | معنی |
|---|---|
| `SIGNALING_URL` | آدرس سرور سیگنالینگ (`wss://...`) |
| `ROOM_ID` | اسم اتاق؛ **هر دو گوشی باید یکسان باشند** |
| `TURN_URL` / `TURN_USER` / `TURN_PASS` | TURN شخصی (اختیاری ولی برای پایداری توصیه می‌شود) |

## سرور لازم نیست
اپ به سرویس رایگان TermFace (Cloudflare) وصل می‌شود و فقط پیام‌های استاندارد offer/answer/ice می‌فرستد.
هر دو گوشی یکسان‌اند و نقش ندارند: هر کدام زودتر باز شود منتظر می‌ماند و offer را هر ۴ ثانیه تکرار می‌کند تا طرف مقابل بیاید.
تست زنده بودن سرویس: `https://termface-signaling.termface.workers.dev/health`

## ساختار پروژه
```
MaedehCall/
├─ .github/workflows/android.yml
├─ build.gradle.kts · settings.gradle.kts · gradle.properties
├─ gradlew · gradlew.bat · gradle/wrapper/…
├─ app/
│  ├─ build.gradle.kts · proguard-rules.pro
│  └─ src/main/
│     ├─ AndroidManifest.xml
│     ├─ java/com/maedeh/call/   (MainActivity, CallService, WebRtcClient, SignalingClient, NetworkMonitor)
│     └─ res/                    (layout, drawable, values, anim, mipmap)
```
