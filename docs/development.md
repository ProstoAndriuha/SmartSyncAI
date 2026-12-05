# Development setup

## Local test server

Install Docker with the Compose plugin. From the repository root run:

```sh
docker compose up --build -d
curl http://127.0.0.1:18796/health
```

Wait for the health route to print `SmartSync AI`. To see startup progress, run `docker compose logs -f api`. This starts Java 25 and a separate PostgreSQL database with pgvector. The database has no host port, and the API is reachable from the host on loopback only. Register disposable users in the app. Stop the services with `docker compose down`. Compose volumes keep data between starts.

LibreOffice is included for testing DOCX conversion. Structural JSON merging works locally. For model-assisted operations, store your own CloseRouter key in a private file outside this checkout. For the Compose setup, copy it into the running container with `docker compose cp /path/to/closerouter.key api:/app/state/closerouter.key`. Keep keys out of Git.

## Desktop

With JDK 21:

```sh
./gradlew smoke
./gradlew run
./gradlew teamSmoke
```

The desktop build uses a separate `~/.smartsync-test` profile. It defaults to `http://127.0.0.1:18796`; set `SMARTSYNC_ENDPOINT` to point at another test instance. The first command is offline. The team check creates disposable accounts and projects. Test two clients by giving each a different `SMARTSYNC_WORKSPACE_DB`.

## Android

Install the local APK in an emulator or on a USB-connected phone with debugging enabled. With the test server running on your computer:

```sh
adb reverse tcp:18796 tcp:18796
adb install -r SmartSyncAI-Local-Android.apk
```

If multiple devices are connected, use `adb -s DEVICE_ID` for each command. Both Android and desktop can sign in to the same local test server. For building and instrumenting Android, see the [Android guide](../android/README.md).

## Without containers

Install JDK 25 and PostgreSQL with pgvector. Run this in `psql` as a database administrator:

```sql
CREATE ROLE smartsync_app LOGIN;
\password smartsync_app
CREATE DATABASE smartsync OWNER smartsync_app;
\connect smartsync
CREATE EXTENSION vector;
```

Then run the following in Bash from the repository root. Create the state files once.

```sh
umask 077
mkdir -p state
printf '{}\n' > state/access.json
openssl rand -out state/otp.key 32
read -rs -p "Database password: " smartsync_password
printf '%s\n' "$smartsync_password" > state/postgres.key
unset smartsync_password
JAVA25_HOME=/path/to/jdk-25 ./server/java/build.sh
SMARTSYNC_PORT=18796 /path/to/jdk-25/bin/java -cp 'server/java/build/smartsync-server.jar:server/java/build/lib/*' smartsync.server.Server
```

Set `SMARTSYNC_STATE`, `SMARTSYNC_JDBC` or `SMARTSYNC_DB_USER` to override the defaults. Install LibreOffice separately if testing DOCX conversion. Run `python3 server/java/collaboration_smoke.py http://127.0.0.1:18796` for the API checks.
