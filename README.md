# Jarvis / Chikki AI Assistant (Android v3.0.0)

Personal AI phone companion featuring a **full-screen Rainbow Edge Glow**, **floating animated Chibi, Anime Girl/Boy, Cyber Pet, Jarvis & Ultron characters** with live action props, **always-on & screen-off `"Hey Chikki"` / `"Hey Chikku"` wake engine**, **complete Android Siri AI feature suite**, **Screen Vision Chrome/OTP automation**, **Album & Document OCR scanning**, and **all-app Accessibility control**.

## Direct APK Download (Tap on Your Android Phone)
- **Direct APK Download**: [Download JarvisAssistant-v1.0.apk](https://github.com/darshanpatel02/jarvis-ai-assistant/raw/main/releases/JarvisAssistant-v1.0.apk)
- **GitHub Releases Page**: [Releases](https://github.com/darshanpatel02/jarvis-ai-assistant/releases/latest)

## Features (v3.0.0)
- **Fixed Background & Screen-Off Wake (`Hey Chikki` / `Hey Chikku`)**: Automatically downloads the 100% offline Vosk Indian-English model on Start, adds a 2.2s rolling circular PCM ring-buffer fallback (`EXTRA_AUDIO_SOURCE`) so syllables are never cut off, releases microphone contention cleanly, and launches the overlay directly from `WakeWordService` (`foregroundServiceType="microphone|specialUse"`) with Accessibility window fallback across Chrome, WhatsApp, Instagram, YouTube, and Lockscreen (`WakeScreenActivity`).
- **Pure Voice Overlay & Bounded Dragging**: Dragging stays safely clamped inside visible screen bounds; tap character or say `"bas"`/`"stop"` to hide the overlay while keeping wake listening active; say `"close app"` to shut down completely.
- **Siri Phone, Messages & Contacts**: Hands-free Answer/Hang Up/Decline/Speakerphone calls, WhatsApp voice/video calls, SMS, notification inline direct reply (`"Reply 'on my way' to Harsha"`), unread email/message summaries, optional Call/Message Announcer, relationship mapping (`"Sarah is my sister"`), and contact email/birthday/address lookup.
- **Siri Organization & Scheduling**: Simultaneous named timers (`"pasta timer"`), time/contact/location reminders, shared Lists (`Groceries`, `To-Do`), Notes & Journal, Calendar schedule/conflict checks/event creation (`CalendarContract`), and Delayed Actions (`"turn off torch in 5 minutes"`).
- **Offline Math, Conversions, Live Weather & Ambient Sounds**: Bill splitter (`"split 1200 by 4"`), percentages, tip math, length/weight/temp/currency/world timezone conversion, live Open-Meteo weather (zero API key needed), dictionary definitions, and procedural offline Rain/Ocean/White Noise audio.
- **System Controls, Navigation & Voice Grid**: Exact Brightness % & Volume %, Flashlight intensity %, Do Not Disturb / Focus, Quick Settings toggles (Wi-Fi, Bluetooth, Hotspot, Mobile Data, Airplane Mode, Dark Mode, Screen Record), Storage/Device info, Lock Screen & Power Menu, Parked Car GPS (`"I parked here"` / `"Where did I park?"`), Walking/Cycling/Transit directions, Live 3×5 Voice Control Grid (`"Show grid"` / `"Tap 7"`), Music controls + Song ID, Camera Selfie/Video, and Harry Potter spells (`"Lumos"`, `"Nox"`, `"Accio"`), Coin Flip, Dice & Easter Eggs.
- **24-Step Vision Agent & Album/Doc OCR**: Captures screenshots + UI tree + ML Kit OCR/`PdfRenderer` across Albums/Documents + OTP clipboard copy-paste while pausing safely for owner confirmation on CAPTCHAs or UPI PINs.
- **8 Indian Languages & Customizable Voice/HUD**: Hindi, Kannada, Gujarati, English (India), Tamil, Telugu, Marathi, Bengali, pitch/speed sliders, and Studio standalone Type-to-Ask bar.

## Phone Setup After Installing APK
1. Open the app → **Home** tab → tap **START** to grant Microphone, Calls, Calendar, Contacts, Location, SMS, Camera, and Photos permissions.
2. Enable **Overlay**, **Accessibility (Control All APKs)** *(on Android 13+, tap App Info → ⋮ → Allow restricted settings if greyed out)*, and **Battery Unrestricted**.
3. Optionally in **Apps & Setup**, grant **Notification & OTP Reader**, **Documents & All Files Access**, **Modify System Settings** (for Brightness %), and **Do Not Disturb Access**.
4. Say **"Hey Chikki"** or **"Hey Chikku"** anywhere (wait ~15s on first Start with Wi-Fi/internet while the 36 MB offline Vosk engine auto-installs)!
