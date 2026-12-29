# Changelog

Version numbers follow Semantic Versioning. The Android version code increases on each release.

## Unreleased

### Fixed
- Preserve the one-use OAuth exchange ticket after retryable Google failures (HTTP 429, 502, or 503), keeping its original expiry so login can be retried without restarting the browser flow. Successful exchange and non-retryable rejection still consume the ticket, and concurrent exchange of the same ticket is rejected.

## 0.1.2
- Fix OAuth HTTP 401 invalid_client classification and malformed upstream JSON handling; add two regression tests.
- Initialize the Android SDK explicitly on GitHub runners instead of assuming sdkmanager is on PATH.

## 0.1.1

### Fixed
- Keep previously loaded messages for failed accounts when refreshing the same inbox/search.
- Retry a failed first page instead of treating that account as fully loaded.
- Distinguish temporary Google outages/rate limits and service configuration errors from expired login sessions.
- Decode declared MIME charsets before rendering email text.
- Restore visible spacing between inbox message cards.

### Added
- Central version.properties: VERSION_NAME=0.1.1, VERSION_CODE=2.
- Eight Java unit tests, thirteen Python tests, and six Android instrumented regressions in total.
- GitHub Actions build, unit test, lint, and backend test workflow.
- Repeatable emulator test script and an assessment report.

## 0.1.0
- Initial Android client, encrypted account vault, browser OAuth bridge, inbox search/pagination, email reader, code copying, and clearly labeled demo.
