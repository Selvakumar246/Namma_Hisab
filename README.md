# NammaHisab

<p align="center">
  <img src="assets/images/nammahisab_logo.png" alt="NammaHisab Logo" width="120" />
</p>

**Speak to Bill. Track Stock.** — An offline-first voice POS assistant built for Indian kirana stores, tiffin hotels, and small shopkeepers, paired with an optional Dockerized Python LiveKit voice agent backend.

---

## Quick Start (Docker)

Runs immediately **without any `.env` file or secret API keys** (offline POS mode):

1. `docker compose up --build`
2. Open `http://localhost:8000` in your browser to see the NammaHisab POS & Voice Demo main screen.

Optional cloud voice worker setup:
1. `cp .env.example .env` (and add your LiveKit / Groq / OpenAI keys)
2. `docker compose up --build`

---

## Key Features

- **Hands-Free Wake Word (Home Screen & Lockscreen)**
  - Always-on background microphone service listens for **`"Hey Hisab"`**, **`"Hisab"`**, or **`"Hello Hisab"`** using offline **Zipformer KWS + Silero VAD** with fallback pronunciation matching.
  - Opens a floating overlay on the home screen or a lockscreen popup via high-priority full-screen intent on Android.
  - Speaks the localized *"ready to help"* greeting **once per calendar day**, and responds **`"Yes?"`** on every subsequent wake call that day.
- **Multilingual Voice Recognition & Responses**
  - Supports **English**, **Tamil (Tanglish)**, **Hindi**, and **Kannada** with language-matched voice enrollment phrases and localized TTS replies.
- **Conversational Billing & Ledger**
  - Instant voice billing such as `"2 coffee cash"`, `"dosa 50 rupees add"`, or `"2 idli"`, asking **`"Cash or UPI?"`** when payment mode is omitted.
  - Pre-seeded and custom vocabulary for common Indian shop & 25 South Indian tiffin/mess items (`Idli`, `Dosa`, `Vada`, `Tea`, `Filter Coffee`, `Biryani`, `Curd Rice`, etc.), with noise/chatter filtering to prevent unintended billing.
  - Interactive multi-turn stock addition wizard, product removal, revenue/profit analytics, top-selling item queries, and PIN-guarded destructive actions (`1234` default owner PIN).
- **Pre-Registered Stock & Ledger UI**
  - Add, edit, restock, or delete products in the **Stock** tab and inspect Cash/UPI/Revenue/Profit metrics in the **Ledger** tab.

---

## Architecture & Tech Stack

| Layer | Technology | Purpose |
|---|---|---|
| **Mobile UI** | Flutter (Dart) + Riverpod | Setup flow, animated logo splash, Shift Mode, Ledger & Stock tabs |
| **On-Device Voice** | Sherpa-ONNX `v2.0.3` (Zipformer KWS, Silero VAD, CAM++, Whisper Base INT8) | Offline wake-word detection, speaker verification, and multilingual ASR |
| **Local Database** | Android Room (SQLite) | Persistent inventory, sales transactions, and credit ledger |
| **Voice Backend** | Python `3.11`, LiveKit Agents `1.9.0`, Groq / OpenAI plugins | Optional cloud-connected real-time voice agent worker |
| **Containerization** | Docker & Docker Compose | Reproducible backend deployment exposing port `8000` |

### Project Structure

```text
NammaHisab/
├── lib/
│   ├── main.dart                     # App shell, animated splash, onboarding, Shift/Ledger/Stock UI
│   ├── pos/pos_models.dart           # Dart POS state models
│   └── voice/voice_service.dart      # MethodChannel / EventChannel bridge to Android service
├── android/app/
│   ├── libs/sherpa-onnx-2.0.3.aar    # Native Sherpa-ONNX Android runtime
│   └── src/main/kotlin/com/nammahisab/nammahisab/
│       ├── MainActivity.kt
│       ├── pos/
│       │   ├── ConversationalPosEngine.kt
│       │   ├── PosDatabase.kt
│       │   └── PosEntities.kt
│       └── voice/
│           ├── AssistantOverlayManager.kt
│           ├── LockscreenAssistantActivity.kt
│           ├── ModelManager.kt
│           ├── OwnerVoiceStore.kt
│           ├── PreRollAudioBuffer.kt
│           ├── SherpaEngineManager.kt
│           ├── WakeWordForegroundService.kt
│           └── WakeWordStateMachine.kt
├── backend/
│   ├── agent.py                      # LiveKit Agents Python voice worker (binds 0.0.0.0:8000)
│   └── requirements.txt              # Python backend dependencies
├── assets/images/nammahisab_logo.png # App logo asset
├── test/                             # Flutter widget tests
├── Dockerfile                        # Python 3.11-slim container definition
├── docker-compose.yml                # Service definition on port 8000
├── .env.example                      # Environment variable template (copy to .env)
├── .dockerignore                     # Excludes build, .env, venv, heavy local model weights
└── THIRD_PARTY_NOTICES.md            # Open-source runtime & AI model attributions
```

---

## Running the Flutter Android App

### Prerequisites
- Flutter SDK (`>= 3.x`) & Android SDK / Platform Tools
- Physical Android device (recommended for microphone, wake-word, overlay & lockscreen testing)

### Setup & Build
```bash
flutter pub get
flutter analyze --no-pub
flutter test --no-pub
flutter build apk --release --target-platform android-arm64 --no-pub
```

Install the generated release APK onto a connected Android device:
```bash
adb install -r build/app/outputs/flutter-apk/app-release.apk
```

On first launch, NammaHisab downloads (or imports) the offline Sherpa-ONNX model bundle (~186 MB total; omitted from Git to stay within repository file limits) and walks through language selection and 3-phrase voice registration.

---

## Running Tests

- **Flutter widget test**: `flutter test --no-pub`
- **Android Kotlin unit tests** (`ConversationalPosEngineTest`, `WakeWordStateMachineTest`):
  ```bash
  cd android
  ./gradlew testDebugUnitTest --offline
  ```

---

## License & Third-Party Models

See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for license details and SHA-256 checksums of the Sherpa-ONNX runtime and pretrained models (Zipformer KWS, CAM++, Silero VAD, and Whisper Base INT8).
