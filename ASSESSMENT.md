# Assessment for 0.1.1

## Result

Development MVP suitable for trying locally. Gmail login cannot be declared production-ready until the owner's Google OAuth configuration, HTTPS service deployment, and real-account end-to-end tests are completed.

## Findings fixed

| Finding | Effect | Correction and evidence |
| --- | --- | --- |
| Refresh cleared existing mail before network success | Temporary outages left an empty inbox | Refresh replaces only successful accounts; InboxMergeTest covers failed/successful/empty results |
| Failed first-page accounts lacked pagination state | Load-more skipped those accounts | Null cursor marks a retryable first page; tested independently from exhausted cursors |
| Every upstream OAuth failure became HTTP 400 | UI told users to log in again during temporary outages | 429, 502, and 503 are preserved; mock upstream and HTTP tests cover the status contract |
| Text bodies were always decoded as UTF-8 | Non-UTF-8 messages displayed corrupted characters | Honor MIME charset with UTF-8 fallback; verified on Android with ISO-8859-1 text |
| List divider reset removed intended spacing | Message cards touched | Transparent divider retains the configured height |

## Validation

- Android debug APK and instrumentation APK built successfully using JDK 21 / SDK 35.
- 8 Java unit tests passed (4 code detection, 4 inbox merge/retry).
- 13 Python tests passed, including localhost HTTP tests and mocked Google token responses.
- 6 Android instrumented regressions passed on an API 34 emulator: encrypted vault persistence, removed-account refresh handling, pending-login isolation, MIME charset decoding, attachment exclusion, and demo/search without fake account persistence.
- Android lint passed with zero errors; warnings remain for UI string localization and newer SDK availability.
- The offline Gradle connected-test task could not resolve uncached UTP dependencies. The compiled test APK was installed and its instrumentation executed directly through ADB; see scripts/test-device.ps1.
- GitHub Actions builds the instrumentation APK, but does not run emulator tests.

## Remaining limits

- No real Gmail login tested; OAuth client and HTTPS deployment are not configured in this repository.
- No physical-device run or Android 8 runtime run yet; min-SDK API compatibility is checked by lint.
- Inbox aggregation fetches 15 messages per account per page. It sorts loaded results, not every unseen message globally. Requests are sequential; large account collections can sync slowly.
- Local email cache, background sync, push, attachments, sending mail, and public-release signing are not implemented.
- UI is Indonesian and strings are largely in Java rather than translation resources.
- OAuth bridge stores transient flow state in one process and uses a basic HTTP server behind a reverse proxy. Public deployment needs connection limits and operational review; the socket now has a timeout. No hosting has been deployed.
- Custom-scheme callback has verifier/state validation; a public release should also use verified HTTPS App Links.
- Google test-user, scope verification, and quota requirements still apply; no unlimited-account promise.

## Versioning

- version.properties is the source of Android version name and integer version code.
- v0.1.0 marks the initial MVP baseline; v0.1.1 marks the assessed fixes.
- For the next patch, update both properties, add a changelog entry, run the checks, commit, then create the matching annotated vX.Y.Z tag.
- APK files are release assets/build outputs and ignored by Git. Never commit local.properties, OAuth secrets, or signing keys.
