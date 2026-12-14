# OpenHaylou for Android

[![build](https://img.shields.io/github/actions/workflow/status/thebakercat/openhaylou-android/ci.yml?style=flat-square&label=build)](https://github.com/TheBakerCat/openhaylou-android/actions/workflows/ci.yml)
[![release](https://img.shields.io/github/v/release/thebakercat/openhaylou-android?style=flat-square&color=555)](https://github.com/TheBakerCat/openhaylou-android/releases)
[![license](https://img.shields.io/badge/license-BSD--3--Clause-555?style=flat-square)](LICENSE)
[![Telegram](https://telegram-badge.vercel.app/api/telegram-badge?channelId=@thebakerc_at&style=flat-square)](https://t.me/thebakerc_at)

> [!NOTE]
> Most of this codebase was written with AI. If you find this unacceptable and are experiencing butthurt, feel free to leave this repository and write your own absolutely true implementation.

Android companion app for stock Haylou headphones/earbuds and devices running [phon-fw](https://github.com/TheBakerCat/phon-fw), built with Jetpack Compose on top of [libphon](https://github.com/TheBakerCat/libphon).

## Features

- Stock Haylou devices: ANC/transparency modes, EQ presets and custom EQ, touch remapping (on supported TWS models), battery telemetry, and `.ufw` firmware updates.
- Phon firmware: parametric EQ & AutoEQ import, convolver and psychoacoustics, Smart ANC, LE Audio / Auracast / multipoint settings, device logs and crash reports, bank switching, and signed `.phonota` OTA updates.

## Download

Prebuilt builds are available on the [Releases](https://github.com/TheBakerCat/openhaylou-android/releases) page.

## Build & test

Requires Android SDK and NDK (`ANDROID_HOME`).

```bash
git clone --recursive https://github.com/TheBakerCat/openhaylou-android.git
cd openhaylou-android
./gradlew lintDebug testDebugUnitTest assembleDebug
```

## Related projects

- Firmware: [phon-fw](https://github.com/TheBakerCat/phon-fw) · Library: [libphon](https://github.com/TheBakerCat/libphon)
- Other platforms: [iOS / macOS](https://github.com/TheBakerCat/openhaylou-ios) · [Desktop](https://github.com/TheBakerCat/openhaylou-desktop)

## License

BSD-3-Clause. See [`LICENSE`](LICENSE).
