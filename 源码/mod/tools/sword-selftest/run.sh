#!/usr/bin/env bash
# Java 17 + Forge 1.20.1 已缓存的 Guava，可选参数：旧 SwordEntry.java 文件。
set -euo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8
here=$(cd "$(dirname "$0")" && pwd)
src="$here/../../mod_src/com/terminalbane/core/SwordEntry.java"
cache=${GRADLE_USER_HOME:-$HOME/.gradle}/caches/forge_gradle/maven_downloader/com/google/guava
guava=${GUAVA:-$cache/guava/31.1-jre/guava-31.1-jre.jar}
failure=${FAILUREACCESS:-$cache/failureaccess/1.0.1/failureaccess-1.0.1.jar}
for jar in "$guava" "$failure"; do
    [[ -f "$jar" ]] || { echo "Missing: $jar" >&2; exit 1; }
done
out=$(mktemp -d /tmp/tb-sword-test.XXXXXXXX)
cleanup() {
    [[ "$out" =~ ^/tmp/tb-sword-test\.[[:alnum:]]{8}$ && "$(realpath "$out")" = "$out" ]] || return 1
    rm -rf -- "${out:?}"
}
trap cleanup EXIT
cp="$guava:$failure"
compile() {
    local dest=$1; shift
    javac -encoding UTF-8 --release 17 -proc:none -cp "$cp" -d "$dest" \
        "$here"/stubs/*.java "$here/EntryProbe.java" "$@"
}
if [[ $# == 1 ]]; then
    compile "$out/old" "$1"
    printf 'baseline: '
    java -ea -cp "$out/old:$cp" com.terminalbane.core.EntryProbe baseline
fi
compile "$out/new" "$src" "$here/SwordSelfTest.java"
printf 'current:  '
java -ea -cp "$out/new:$cp" com.terminalbane.core.EntryProbe
java -ea -cp "$out/new:$cp" com.terminalbane.core.SwordSelfTest
