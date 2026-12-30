#!/usr/bin/env bash
# 【20261227 · C-E】RemovalReplay 运行时离线烟测（MC/核心依赖全部用本地桩，不启动游戏、不用 MC jar）。
# 覆盖：客户端/真玩家/无服务端/关开关跳过、多部位 id 去重、ERASED/幽灵名单判定、节拍重播、
# 每 tick 包预算与 128 分片、广播异常 fail-safe 重试、换服务端/tick 回退/停服/非服务端线程清空或跳过、
# RemovalPacket.broadcast 确认发出后登记重播。纯表逐项断言见上一层 run.sh。
set -euo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8 JAVA_TOOL_OPTIONS='-Dfile.encoding=UTF-8'
HERE=$(cd "$(dirname "$0")" && pwd)
MOD=$(cd "$HERE/../../.." && pwd)
OUT=$(mktemp -d /tmp/tb-replay-runtime.XXXXXX)
trap 'rm -rf "$OUT"' EXIT
find "$HERE/stubs" -name '*.java' -print0 | xargs -0 javac -encoding UTF-8 -nowarn -d "$OUT" \
  "$HERE/RuntimeSmokeTest.java" \
  "$MOD/mod_src/com/terminalbane/core/RemovalReplayTable.java" \
  "$MOD/mod_src/com/terminalbane/core/RemovalReplay.java" \
  "$MOD/mod_src/com/terminalbane/core/RemovalPacket.java"
java -cp "$OUT" com.terminalbane.core.RuntimeSmokeTest
