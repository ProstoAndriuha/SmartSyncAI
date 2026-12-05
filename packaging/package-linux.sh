#!/usr/bin/env bash
set -eu

project=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
source_app=${1:-"$project/build/compose/binaries/main/app/SmartSyncAI"}
java_binary=${2:-$(readlink -f "$(command -v java)")}
out="$project/release"
bundle="$out/SmartSyncAI"
[[ -f "$source_app/lib/runtime/release" ]]
expected=$(sed -n 's/^JAVA_VERSION="\([^"]*\)".*/\1/p' "$source_app/lib/runtime/release")
actual=$("$java_binary" -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java.version = //p')
if [[ "$actual" != "$expected" ]]; then
    printf 'Pachetul cere Java %s, dar executabilul ales este Java %s.\n' "$expected" "$actual" >&2
    exit 1
fi

mkdir -p "$out"
stage=$(mktemp -d "$out/.linux-stage.XXXXXX")
trap 'rm -rf -- "$stage"' EXIT
cp -a "$source_app" "$stage/SmartSyncAI"
install -D -m 755 "$java_binary" "$stage/SmartSyncAI/lib/runtime/bin/java"
install -m 755 "$project/packaging/linux-launcher" "$stage/SmartSyncAI/bin/SmartSyncAI"
"$stage/SmartSyncAI/bin/SmartSyncAI" --smoke
tar -C "$stage" -czf "$stage/SmartSyncAI-Linux-x64.tar.gz" SmartSyncAI
if [[ -d "$bundle" ]]; then
    mv -- "$bundle" "$stage/previous-app"
fi
mv -- "$stage/SmartSyncAI" "$bundle"
mv -- "$stage/SmartSyncAI-Linux-x64.tar.gz" "$out/"
