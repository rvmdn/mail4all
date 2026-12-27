Mail4All 0.1.1 improves inbox refresh reliability and OAuth error handling.

- Existing messages stay visible when an account refresh fails.
- Failed first pages can be retried using load-more.
- Temporary Google failures no longer appear as expired sessions.
- MIME charset decoding and message-card spacing are fixed.
- Versioning, changelog, GitHub Actions, and regression tests are included.

Validation: debug and instrumentation APK builds, Android lint, 8 Java unit tests, 13 Python tests, and 6 Android API 34 instrumented tests passed.

This is a development preview. The attached APK is debug-signed. Configure your Google Cloud OAuth client and HTTPS bridge before using real Gmail accounts. Real Gmail login and physical-device tests have not yet been performed. See README.md and ASSESSMENT.md.
