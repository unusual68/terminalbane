#!/usr/bin/env bash
# 【20261227 · C-E】RemovalReplayTable 纯调度表离线自测（不启动游戏）
# 需先完成一次 mod 构建（build-mod/build/classes/java/main 里的 SilentWatch 等基础类）。
set -euo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8 JAVA_TOOL_OPTIONS='-Dfile.encoding=UTF-8'
HERE=$(cd "$(dirname "$0")" && pwd)
MOD=$(cd "$HERE/../.." && pwd)
CP="$MOD/build-mod/build/classes/java/main"
MC='/root/.gradle/caches/forge_gradle/minecraft_user_repo/net/minecraftforge/forge/1.20.1-47.4.20_mapped_official_1.20.1/forge-1.20.1-47.4.20_mapped_official_1.20.1.jar'
FORGE='/root/.gradle/caches/forge_gradle/maven_downloader/net/minecraftforge/forge/1.20.1-47.4.20/forge-1.20.1-47.4.20-universal.jar'
CLIENT='/root/.gradle/caches/forge_gradle/minecraft_repo/versions/1.20.1/client.jar'
LIBS=$(find /root/.gradle/caches/modules-2/files-2.1 -name '*.jar' | grep -v -E 'fastutil/8\.3\.1|gson/2\.10/|slf4j-api/1\.7\.30|slf4j-simple/1\.7\.30' | tr '\n' ':')
CP="$CP:$MC:$FORGE:$CLIENT:$LIBS"
OUT=$(mktemp -d /tmp/tb-replay-selftest.XXXXXX)
trap 'rm -rf "$OUT"' EXIT
# 从源码编译被测纯表 + 自测（不依赖旧构建里的同名类）
find "$HERE/src" -name '*.java' -print0 | xargs -0 javac -encoding UTF-8 -nowarn -cp "$CP" -d "$OUT" \
  "$MOD/mod_src/com/terminalbane/core/RemovalReplayTable.java"
java -cp "$OUT:$CP" com.terminalbane.core.ReplaySelfTest
