#!/usr/bin/env bash
# C-F 附近活体类型扫描 + 随身禁生场 离线自测（纯逻辑，不启动游戏）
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
OUT=$(mktemp -d /tmp/tb-spawnfield-selftest.XXXXXX)
trap 'rm -rf "$OUT"' EXIT
mkdir -p "$OUT/classes" "$OUT/work"
javac -encoding UTF-8 -nowarn -proc:none -sourcepath "$MOD/mod_src" -cp "$CP" -d "$OUT/classes" \
  "$MOD/mod_src/com/terminalbane/core/SpawnField.java" \
  "$MOD/mod_src/com/terminalbane/core/NearbyTypeField.java" \
  "$MOD/mod_src/com/terminalbane/core/ExtinctionStore.java" \
  "$HERE/src/com/terminalbane/core/SpawnFieldSelfTest.java"
java -Duser.dir="$OUT/work" -cp "$OUT/classes:$CP" com.terminalbane.core.SpawnFieldSelfTest
