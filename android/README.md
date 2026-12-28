# DirectDrop for Android (v2.1.1)

Native pure-Java Android app for local Wi-Fi file, app, and text sharing with zero external runtime dependencies. Connects and transfers bidirectionally with DirectDrop PC using the shared encrypted `dd-e2e-v1` protocol (ECDH P-256 + HKDF-SHA256 + framed AES-256-GCM).

## Build in Android Code Studio

1. Extract `DirectDrop-Android-v2.1.1.zip`.
2. Optional: place your `avatar.png` in `app/src/main/assets/avatar.png`.
3. Open the folder in Android Code Studio (JDK 17) and run `./gradlew assembleDebug --no-daemon`.

## License & Open-Source Credits

Licensed under **GNU GPL-3.0**. Selected features were inspired by and cherry-picked from:

- **LocalSend** (Apache-2.0, [localsend/localsend](https://github.com/localsend/localsend)) — per-interface multicast & `/24` HTTP subnet scan fallback, selective file acceptance, Quick Save for trusted devices, direct text sharing, installed APK picker, Quick Settings tile, and extension-first file opening.
- **SpotCast** (GPL-3.0, [Cyberkillert/SpotCast](https://github.com/Cyberkillert/SpotCast)) — local shared-folder browsing and media streaming concepts.
- **Transfer** (GPL-3.0, [matan-h/Transfer](https://github.com/matan-h/Transfer)) — LAN file-sharing and CLI transfer concepts.
