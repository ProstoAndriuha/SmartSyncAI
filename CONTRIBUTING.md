# Contributing to SmartSync AI

1. Pick a [good first issue](https://github.com/ProstoAndriuha/SmartSyncAI/issues?q=is%3Aissue%20is%3Aopen%20label%3A%22good%20first%20issue%22), or open an issue with your idea. Comment if you want to coordinate with someone already working on it.
2. Fork the repository, clone your fork, and create a branch.
3. Make one focused change. For a bug fix, add a regression check when practical. Use disposable accounts, notes and attachments for testing.
4. Run `./gradlew smoke` with JDK 21 for desktop changes. See [development setup](docs/development.md) for server and Android checks.
5. Open a pull request. Link the issue, explain what changed and include the test result. Add a screenshot if the interface changed.

Source paths: desktop in `src/main/kotlin/smartsync/`, Android in `android/`, current server in `server/java/`. Open a draft PR if you want feedback before finishing. New documentation and test cases are welcome.

Report security concerns using [private vulnerability reporting](https://github.com/ProstoAndriuha/SmartSyncAI/security/advisories/new).
