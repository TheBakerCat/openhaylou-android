# OpenHaylou Android

Material 3 Expressive Android companion app for Haylou audio devices and [Phon](https://github.com/openhaylou) custom firmware, powered natively by `libphon`.

## Features

- **Universal Stock Haylou Support**: Auto-discovery and Bluetooth Classic RFCOMM + JieLi RCSP `.ufw` OTA support across Haylou headphones, TWS earbuds, and open-ear models.
- **Phon Firmware Integration (`deps/libphon`)**:
  - 64-band Pro PEQ Studio with layer stacking, AutoEQ import, RBJ biquad evaluation, and conflated live RAM updates
  - 48 kHz Psychoacoustics (Fletcher-Munson loudness, BS2B spatial crossfeed, tube warmth, sub-bass harmonics) and partitioned stereo Convolver (`.wav` / `.irs`)
  - Smart ANC v2 Lab (Quiet Room, Wind, Hood, Anti-Shock, Hum Notch, Speak-to-Chat, Fit/Seal calibration)
  - LE Audio Unicast, Auracast sink scanning/joining, Dual-Mode Multipoint, Fast Pair / Swift Pair, Find-My siren & offline beacons, and signed dual-bank `.phonota` OTA
- **Material 3 Expressive (`MD3E`)**: `MaterialExpressiveTheme`, `MotionScheme.expressive()`, and Android 12+ Dynamic Color (`useDynamicColor = true`).

## Building & Testing

```bash
git clone --recursive <repo-url>
cd openhaylou-android
ANDROID_HOME=/path/to/android-sdk ./gradlew lintDebug testDebugUnitTest assembleDebug
```

## License

Licensed under the [3-Clause BSD License](LICENSE). Copyright (c) 2026 Oleg Mishlanov.
