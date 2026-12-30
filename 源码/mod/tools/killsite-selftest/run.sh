#!/usr/bin/env bash
# 【20261227】KillSiteSealTable 纯表离线自测（无 MC 依赖、不启动游戏）。
set -euo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8
HERE=$(cd "$(dirname "$0")" && pwd)
MOD=$(cd "$HERE/../.." && pwd)
OUT=$(mktemp -d /tmp/tb-killsite-selftest.XXXXXX)
trap 'rm -rf "$OUT"' EXIT
javac -encoding UTF-8 --release 17 -proc:none -d "$OUT" \
    "$MOD/mod_src/com/terminalbane/core/KillSiteSealTable.java" \
    "$HERE/src/com/terminalbane/core/KillSiteSealSelfTest.java"
java -ea -cp "$OUT" com.terminalbane.core.KillSiteSealSelfTest
