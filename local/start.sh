#!/bin/sh
set -eu
umask 077
mkdir -p state
[ -f state/access.json ] || printf '{}\n' > state/access.json
[ -f state/otp.key ] || openssl rand -out state/otp.key 32
[ -f state/postgres.key ] || printf '%s\n' "${SMARTSYNC_DEV_DB_PASSWORD:?}" > state/postgres.key
exec java -cp 'server/smartsync-server.jar:server/lib/*' smartsync.server.Server
