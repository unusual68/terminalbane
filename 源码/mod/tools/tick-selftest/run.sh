#!/usr/bin/env bash
# JDK 17；只编译实际调度/巡检源码和小桩，不启动游戏。FASTUTIL 可指定本地依赖。
set -euo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8
here=$(cd "$(dirname "$0")" && pwd)
src="$here/../../mod_src/com/terminalbane/core"
cache=${GRADLE_USER_HOME:-$HOME/.gradle}/caches
jar=${FASTUTIL:-$cache/forge_gradle/maven_downloader/it/unimi/dsi/fastutil/8.5.9/fastutil-8.5.9.jar}
if [[ ! -f "$jar" ]]; then
    echo '缺 fastutil 8.5.9；请设 FASTUTIL=/path/to/fastutil-8.5.9.jar' >&2
    exit 1
fi
out=$(mktemp -d /tmp/tb-tick-test.XXXXXXXX)
cleanup() {
    [[ "$out" =~ ^/tmp/tb-tick-test\.[[:alnum:]]{8}$ && "$(realpath "$out")" = "$out" ]] || return 1
    rm -rf -- "${out:?}"
}
trap cleanup EXIT
javac -encoding UTF-8 --release 17 -proc:none -cp "$jar" -d "$out" \
    "$src"/{TimeBudget,TickSegments,TickListNullGuard,NativeWatcher,Prof}.java \
    "$here"/stubs/*.java "$here"/TickSelfTest.java
java -Xmx96m -ea -cp "$out:$jar" com.terminalbane.core.TickSelfTest

# 可选：传入上一版 TickListNullGuard.java，在同一 JVM 交替测量相同输入。
if [[ $# == 1 ]]; then
    sed 's/\bTickListNullGuard\b/OldTickListNullGuard/g' "$1" > "$out/OldTickListNullGuard.java"
    javac -encoding UTF-8 --release 17 -proc:none -cp "$out:$jar" -d "$out" \
        "$out/OldTickListNullGuard.java" "$here/TickListBench.java"
    java -Xmx96m -ea -cp "$out:$jar" com.terminalbane.core.TickListBench
fi
