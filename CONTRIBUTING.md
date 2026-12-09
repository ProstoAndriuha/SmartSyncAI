# Contributing to SmartSync AI

1. Pick a [good first issue](https://github.com/ProstoAndriuha/SmartSyncAI/issues?q=is%3Aissue%20is%3Aopen%20label%3A%22good%20first%20issue%22), or open an issue with your idea. Comment if you want to coordinate with someone already working on it.
2. Fork the repository, clone your fork, and create a branch.
3. Make one focused change. For a bug fix, add a regression check when practical. Use disposable accounts, notes and attachments for testing.
4. Run `./gradlew smoke` with JDK 21 for desktop changes. See [development setup](docs/development.md) for server and Android checks.
5. Open a pull request. Link the issue, explain what changed and include the test result. Add a screenshot if the interface changed.

Source paths: desktop in `src/main/kotlin/smartsync/`, Android in `android/`, current server in `server/java/`. Open a draft PR if you want feedback before finishing. New documentation and test cases are welcome.

Report security concerns using [private vulnerability reporting](https://github.com/ProstoAndriuha/SmartSyncAI/security/advisories/new).

## Quickstart: run the checks locally

These are the same checks CI runs on every pull request (`.github/workflows/checks.yml`). Run them from the repository root. Full details are in [development setup](docs/development.md).

| Area | Requirements | Command |
|---|---|---|
| Desktop | JDK 21 | `./gradlew smoke` |
| Server | JDK 25 | `./server/java/build.sh` (set `JAVA25_HOME=/path/to/jdk-25` if JDK 25 is not your default `javac`) |
| Android | JDK 21, Python 3, Android SDK with `platforms;android-35` and `build-tools;35.0.0` | `ANDROID_SDK_ROOT=/path/to/sdk ./android/build.sh` |

`./gradlew smoke` runs offline. The Android build writes `android/build/SmartSyncAI-Android.apk`.

### Start the local test server

```sh
docker compose up --build -d
curl http://127.0.0.1:18796/health   # prints "SmartSync AI" when ready
```

Stop it with `docker compose down`.

### Launch the apps against it

- **Desktop:** run `./gradlew run`. It uses the `~/.smartsync-test` profile and connects to `http://127.0.0.1:18796`. With the server running, `./gradlew teamSmoke` creates disposable accounts and runs the team check.
- **Android:** with an emulator, or a phone with USB debugging enabled, run:

  ```sh
  adb reverse tcp:18796 tcp:18796
  adb install -r android/build/SmartSyncAI-Android.apk
  ```

- **Server API checks:** run `python3 server/java/collaboration_smoke.py http://127.0.0.1:18796`.
