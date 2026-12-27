# SufferedGram

A fast, unofficial client for Android 12 and newer (arm64). It uses the Telegram API through
[TDLib](https://github.com/tdlib/td) and is not affiliated with Telegram.

Chats, groups and channels; voice messages and round videos; folders, search, reactions, polls,
several accounts, a local message archive encrypted with SQLCipher, and an offline demo account.

## Download

The APK is on the [releases page](https://github.com/moonvent/SufferedGram/releases/latest).

## Building

Requirements: Android SDK (platform 36), NDK and CMake for building TDLib, JDK 17 or newer.

1. Get your own `api_id` and `api_hash` at https://my.telegram.org and put them into
   `secrets.properties` (see `secrets.properties.example`). This file is ignored by git.
   Without it the app builds and says the API keys are missing.
2. Build TDLib and its Java bindings once: `tools/build_tdlib.sh`.
3. Build the app: `./gradlew :app:assembleRelease`.

## License

MIT, see [LICENSE](LICENSE). Third-party licenses (TDLib, SQLCipher, OpenSSL, AndroidX, fonts and
others) are in `app/src/main/assets/licenses` and on the app's Licenses screen.
