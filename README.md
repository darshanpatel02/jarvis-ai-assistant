# Jarvis / Chikku AI Assistant (Android v2.0.0)

Personal AI phone companion featuring a **full-screen Rainbow Edge Glow**, **floating animated Chibi, Anime Girl/Boy, Cyber Pet, Jarvis & Ultron characters** with live action props, **always-on & screen-off background wake-word** (with optional 100% offline Vosk streaming model), **Screen Vision multi-step Chrome/OTP automation**, **Album & Document OCR scanning**, **Personal Memory Vault**, **Indian languages**, and **all-app Accessibility control**.

## Direct APK Download (Tap on Your Android Phone)
- **Direct APK Download**: [Download JarvisAssistant-v1.0.apk](https://github.com/darshanpatel02/jarvis-ai-assistant/raw/main/releases/JarvisAssistant-v1.0.apk)
- **GitHub Releases Page**: [Releases](https://github.com/darshanpatel02/jarvis-ai-assistant/releases/latest)

## Features (v2.0.0)
- **Fixed Background Dragging**: Smooth window clamping with persisted character coordinates across apps and resolutions.
- **Pure Voice Overlay & Quick Controls**: Tap the floating character or say `"bas"`/`"stop"` to dismiss the overlay while keeping background `"Hey Chikku"` wake listening active; say `"close app"` to shut down completely.
- **Always-On & Screen-Off Wake**: Holds `PARTIAL_WAKE_LOCK` with optional 1-tap offline Vosk Indian-English model (`vosk-model-small-en-in-0.4.zip`), transliteration matching (`"Hey Chikku"` / `"Hey Chikki"`), and `WakeScreenActivity` lockscreen wake.
- **24-Step Screenshot Vision Agent & Chrome/OTP Automation**: Captures compressed screenshots + UI tree + notification context to navigate complex multi-step flows, scan Albums/Documents via ML Kit OCR & `PdfRenderer` for IDs (e.g., Aadhaar/PAN/phone), and copy-paste SMS OTPs while pausing safely for owner confirmation on CAPTCHAs or UPI PINs.
- **Siri-Inspired Intelligence**: Personal Memory Vault, Onscreen Awareness summary, Notification summaries, and Recent Voice Log, alongside Gemini/Groq/OpenRouter/OpenAI API support with automatic Gemini model fallback.
- **Full-Screen Neon Rainbow Edge Glow & Customizable Characters**: `EdgeGlowView` across all 4 screen edges, Chibi Buddy, Anime Girl, Anime Boy, Cyber Pet, Jarvis Core, Ultron Prime, or custom gallery avatars with live state props (`HEADPHONES`, `LAPTOP`, `CAMERA`, `CLOCK`, `WHATSAPP`, `DONE`).
- **Indian Languages & Voices**: Hindi, Kannada, Gujarati, English (India), Tamil, Telugu, Marathi, Bengali, plus device TTS voice selector and Pitch/Speed sliders.

## Phone Setup After Installing APK
1. Open the app -> **Apps & Setup** tab.
2. Enable **Edge Glow & Floating Pop-Up** (`Display over other apps`).
3. Enable **Accessibility (Control All APKs)** *(on Android 13+, open Phone Settings -> Apps -> App info -> ⋮ -> Allow restricted settings first if the toggle is greyed out)*.
4. Grant **All Files / Documents Access**, **Notification & OTP Reader**, and **Battery Unrestricted** (recommended for reliable background & screen-off wake).
5. In **Voice & AI**, optionally tap the **Offline Vosk Model** downloader (`vosk-model-small-en-in-0.4.zip`) and toggle **Screen-Off Wake Lock**, then tap **Start** to activate `"Hey Chikku"` (or your custom wake name).

