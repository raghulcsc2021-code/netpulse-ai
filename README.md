# NetPulse AI — Fullstack Smart Radio & 12h AM/PM Timer (Android 10–17)

**NetPulse AI** is a fullstack Flutter + Kotlin + FastAPI mobile application that automates turning off/on **Wi-Fi, Bluetooth, Mobile Data, Do Not Disturb, Location, Hotspot, NFC, and Airplane Mode** with **12-hour AM/PM exact timers** and **AI natural-language scheduling**.

## Features
- **Android 10–17 Compatible (`minSdk 29`, `compileSdk 36`, `targetSdk 35`)**:
  - Native DND & Ringer control via `NotificationManager`
  - Pre-API 33 Bluetooth control + Android 13–17 support
  - Built-in **Accessibility Auto-Toggler** (`RadioAccessibilityService`) for hands-free Wi-Fi, Bluetooth & Mobile Data toggling on Android 10–17 without root
  - Optional Root (`su`) `svc wifi/bluetooth/data disable` fast-path
  - Android 10+ `Settings.Panel.ACTION_INTERNET_CONNECTIVITY` & `ACTION_WIFI` fallback
- **12-Hour AM/PM Exact Timer**:
  - Custom 12h AM/PM selector (`01:00 AM`–`12:59 PM`), quick presets (`+15m`, `+30m`, `11:30 PM`), daily repeat, and `AlarmManager.setExactAndAllowWhileIdle`.
- **Advanced AI Copilot**:
  - Natural-language schedule parser (*"Turn off Wi-Fi and Bluetooth at 11:30 PM every night"*)
  - Smart battery drain & mAh savings insights + routine recommendations
  - Works with the FastAPI cloud backend AND offline on-device NLP fallback.
- **Fullstack Backend (`backend/`)**:
  - FastAPI + SQLite (`netpulse.db`) + optional Gemini 2.0 Flash integration (`GEMINI_API_KEY`).

## Project Structure
- `flutter_app/` — Flutter + Kotlin Android application
- `backend/` — FastAPI AI & Cloud Sync backend (`Dockerfile`, `main.py`, `test_main.py`)
