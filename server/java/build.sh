#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")"
mkdir -p build/lib build/classes
download() {
    local coordinate=$1 archive=$2 version=$3
    local file="$archive-$version.jar"
    if [[ ! -s build/lib/$file ]]; then
        curl -fsSL --retry 2 "https://repo.maven.apache.org/maven2/$coordinate/$archive/$version/$file" -o "build/lib/$file.part"
        mv "build/lib/$file.part" "build/lib/$file"
    fi
}
download org/postgresql postgresql 42.7.8
download com/zaxxer HikariCP 6.3.3
download org/flywaydb flyway-core 11.20.3
download org/flywaydb flyway-database-postgresql 11.20.3
download com/fasterxml/jackson/core jackson-core 2.19.2
download com/fasterxml/jackson/core jackson-annotations 2.19.2
download com/fasterxml/jackson/core jackson-databind 2.19.2
download org/bouncycastle bcprov-jdk18on 1.83
download org/slf4j slf4j-api 2.0.17
download org/slf4j slf4j-simple 2.0.17
javac_path=${JAVA25_HOME:+$JAVA25_HOME/bin/}javac
jar_path=${JAVA25_HOME:+$JAVA25_HOME/bin/}jar
"$javac_path" --release 25 -cp 'build/lib/*' -d build/classes src/smartsync/server/*.java
"$jar_path" --create --file build/smartsync-server.jar --main-class smartsync.server.Server \
    -C build/classes . -C resources .
