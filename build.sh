#!/bin/sh
# Builds every extension under extensions/ into dist/<id>-<version>.jar.
# Needs a JDK (JAVA_HOME or java on the path) and the OSERT Suite jar to compile against:
#   OSERT_SUITE_JAR=/path/to/osertsuite.jar ./build.sh [id ...]
# The same source gives the same jar, byte for byte: file times inside it are fixed.
set -eu
cd "$(dirname "$0")"
: "${OSERT_SUITE_JAR:?set OSERT_SUITE_JAR to the OSERT Suite jar}"
BIN="${JAVA_HOME:+$JAVA_HOME/bin/}"
mkdir -p dist
for dir in extensions/*/; do
    id="$(basename "$dir")"
    if [ "$#" -gt 0 ]; then case " $* " in *" $id "*) ;; *) continue ;; esac; fi
    version="$(sed -n 's/^ *"version": *"\([0-9.]*\)".*/\1/p' "$dir/extension.json")"
    [ -n "$version" ] || { echo "$id has no version" >&2; exit 1; }
    work="$(mktemp -d)"
    find "$dir/src" -name '*.java' | sort > "$work/sources"
    "${BIN}javac" --release 21 -Xlint:all -Werror -cp "$OSERT_SUITE_JAR" -d "$work/classes" @"$work/sources"
    [ -d "$dir/resources" ] && cp -r "$dir/resources/." "$work/classes/"
    rm -f "dist/$id-$version.jar"
    "${BIN}jar" --create --file "dist/$id-$version.jar" --date=2027-01-01T00:00:00Z -C "$work/classes" .
    rm -rf "$work"
    echo "built dist/$id-$version.jar"
done
