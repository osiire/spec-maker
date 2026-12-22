#!/usr/bin/env bash
# Runs the built jar, with the JDK in .tools/ if there is one.
dir="$(cd "$(dirname "$0")" && pwd)"
java="$dir/.tools/jdk/bin/java"
[ -x "$java" ] || java=java
exec "$java" -jar "$dir/target/scala-3.10.1/spec-maker.jar" "$@"
