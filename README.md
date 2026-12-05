# SmartSync AI

SmartSync keeps project folders in sync across computers and Android devices. Use the same account for your own devices or invite teammates with editor or reader access.

- **Work offline.** Sync resumes when you reconnect. History keeps versions available for review and restore.
- **Resolve overlapping edits.** Review both versions or request an AI proposal. A project administrator or one of the authors can approve it.
- **Sync notes and attachments.** Connect the same project to the local Obsidian vault on each device.
- **Share files.** Create a temporary link or code. The server can convert DOCX files to PDF.

## Try locally

1. Run `docker compose up --build -d` from this repository to start the test server on your computer.
2. Open the desktop package from [GitHub Releases](https://github.com/ProstoAndriuha/SmartSyncAI/releases/latest), or run `./gradlew run` with JDK 21.
3. Register a test account, create a project and select a disposable folder. To try Android, install the separate local APK and use `adb reverse tcp:18796 tcp:18796` on your emulator or USB-connected phone.

Windows users should extract the whole ZIP and open `SmartSyncAI.exe`. On Linux, run `SmartSyncAI/bin/SmartSyncAI`. On macOS 13+, extract and open `SmartSync AI.app`. The macOS archive is not notarized.

The public builds connect to the local test API and use a separate profile. See [development setup](docs/development.md) for health checks, Android instructions, and manual setup. Model-assisted operations need a key from your own provider account.

[Romanian user guide](docs/guide-ro.md) · [Android guide](android/README.md)

## Develop

The desktop app uses Kotlin, Compose and SQLite. The Android app uses Java and Android's folder picker. The server uses Java 25, PostgreSQL and pgvector.

With JDK 21, run `./gradlew smoke` to verify the desktop client without an account or server. Run `./gradlew run` to open it. See [local server setup](docs/development.md) and [how to contribute](CONTRIBUTING.md).

## Contributors

Thanks to everyone who reports bugs, tests builds and sends changes. [GitHub lists the people whose commits are in the project](https://github.com/ProstoAndriuha/SmartSyncAI/graphs/contributors).

[MIT license](LICENSE)
