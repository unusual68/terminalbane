#!/usr/bin/env bash
# Java 17；使用 Forge 缓存中的真实 Vec3/AABB。可传旧版 SwordSweep.java 和 SwordEntry.java 所在目录做对照。
set -euo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8
here=$(cd "$(dirname "$0")" && pwd)
core="$here/../../mod_src/com/terminalbane/core"
cache=${GRADLE_USER_HOME:-$HOME/.gradle}/caches/forge_gradle
ver=1.20.1-47.4.20_mapped_official_1.20.1
forge=${FORGE_JAR:-$cache/minecraft_user_repo/net/minecraftforge/forge/$ver/forge-$ver.jar}
[[ -f "$forge" ]] || { echo "Missing: $forge" >&2; exit 1; }
cp=$forge
for jar in "$cache/maven_downloader"/{com/google/guava/guava/31.1-jre,com/google/guava/failureaccess/1.0.1,com/mojang/datafixerupper/6.0.8,com/mojang/logging/1.1.1,com/mojang/authlib/4.0.43,com/mojang/brigadier/1.1.8,com/google/code/gson/gson/2.10,org/joml/joml/1.10.5,org/slf4j/slf4j-api/2.0.1,org/apache/commons/commons-lang3/3.12.0,it/unimi/dsi/fastutil/8.5.9}/*.jar; do
    [[ -f "$jar" ]] || { echo "Missing: $jar" >&2; exit 1; }
    cp="$cp:$jar"
done
out=$(mktemp -d /tmp/tb-sweep-test.XXXXXXXX)
cleanup() {
    [[ "$out" =~ ^/tmp/tb-sweep-test\.[[:alnum:]]{8}$ && "$(realpath "$out")" = "$out" ]] || return 1
    rm -rf -- "${out:?}"
}
trap cleanup EXIT
check() {
    local src=$1 label=$2
    javac -encoding UTF-8 --release 17 -proc:none -cp "$cp" -d "$out/$label" \
        "$here"/sweep/*.java "$core/AttackGeometry.java" "$src/SwordSweep.java" "$src/SwordEntry.java"
    java -ea -cp "$out/$label:$cp" com.terminalbane.core.SweepTest "$label"
}
if [[ $# == 1 ]]; then check "$1" baseline; fi
check "$core" current
