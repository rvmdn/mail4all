Mail4All 0.1.2 - development preview APK installer.

- Fix OAuth HTTP 401 invalid_client being reported as an expired session.
- Correctly classify malformed Google JSON responses.
- Fix Android SDK setup in CI.
- Android versionCode 3; versionName 0.1.2.

Build, unit tests and lint passed. The preceding source commit also passed 15 Python tests and 6 emulator regressions.

Install Mail4All-0.1.2-debug.apk on Android 8.0+. The APK is debug-signed with the same local key as the previous version.

Real Gmail login requires your configured Google OAuth client and HTTPS bridge. Demo mode can be tried immediately.
