#!/bin/sh
# Runs the checks of every extension that has a test/ folder with a SelfTest class:
#   OSERT_SUITE_JAR=/path/to/osertsuite.jar tools/test.sh [id ...]
set -eu
cd "$(dirname "$0")/.."
: "${OSERT_SUITE_JAR:?set OSERT_SUITE_JAR to the OSERT Suite jar}"
BIN="${JAVA_HOME:+$JAVA_HOME/bin/}"
for dir in extensions/*/; do
    id="$(basename "$dir")"
    [ -d "$dir/test" ] || continue
    if [ "$#" -gt 0 ]; then case " $* " in *" $id "*) ;; *) continue ;; esac; fi
    work="$(mktemp -d)"
    find "$dir/src" "$dir/test" -name '*.java' | sort > "$work/sources"
    "${BIN}javac" --release 21 -cp "$OSERT_SUITE_JAR" -d "$work/classes" @"$work/sources"
    main="$(cd "$dir/test" && find . -name SelfTest.java | sed 's|^\./||; s|\.java$||; s|/|.|g')"
    echo "$id:"
    "${BIN}java" -Djava.awt.headless=true -cp "$work/classes:$OSERT_SUITE_JAR" "$main"
    rm -rf "$work"
done
