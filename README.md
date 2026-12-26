<div align="center">

<img src="screenshots/logo.png" alt="Voxum">

**Turn an Android phone into a hands-free voice remote for Android TV, IR gear and Tuya smart home.**

[English](README.md) | [Русский](README.ru.md) · [Website](https://brandmauer.github.io/voxum/) · [Download](https://github.com/brandmauer/voxum/releases/latest)

<table><tr><td><img src="screenshots/sc.main.jpg" width="200"><br><sub>Home</sub></td><td><img src="screenshots/sc.pult.jpg" width="200"><br><sub>Remote</sub></td><td><img src="screenshots/sc.voice.jpg" width="200"><br><sub>Voice</sub></td><td><img src="screenshots/sc.devices.jpg" width="200"><br><sub>Devices</sub></td></tr></table>

</div>

## Features
- Voice commands in Russian with custom wake words and synonyms.
- Android TV over Wi-Fi ADB, phone IR blaster, Tuya scenes and IR remotes.
- Online recognition or offline: Vosk small, sherpa-onnx Zipformer, GigaAM v3 (downloaded on demand).
- Apps, movie search, TV channels, playlists, volume, timers, weather.
- AI answers: Groq, Google or any OpenAI-compatible API.
- One-tap learning of unrecognized phrases, diagnostics, settings import/export.

## Setup
1. Install the APK from Releases (Android 6.0+).
2. On the TV enable developer options and network debugging, then add its IP in Settings → Devices.
3. Optional: add your Tuya cloud and AI keys in Settings. No keys are bundled.

## Network and privacy
No ads or analytics. Online recognition, Tuya, AI, weather and model downloads use the internet; offline engines process speech on the phone.

## Build
Open in Android Studio, sync Gradle, run `app`.

## Why Voxum
About 1 MB (speech models are downloaded separately), free, open source, no ads or sign-up. An old Android 6 phone becomes a smart home hub.

[Manual (PDF, in Russian)](web/voxum.pdf)
