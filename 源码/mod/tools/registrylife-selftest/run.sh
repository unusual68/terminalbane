#!/usr/bin/env bash
# 【20261227】RegistryLifeProbe 离线自测：假 jar 里的静态登记表 + 生命态对象（不启动游戏）。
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
OUT=$(mktemp -d /tmp/tb-reglife-selftest.XXXXXX)
trap 'rm -rf "$OUT"' EXIT
mkdir -p "$OUT/fix" "$OUT/test" "$OUT/overlay"
find "$HERE/fixture" -name '*.java' -print0 | xargs -0 javac -encoding UTF-8 -nowarn -proc:none -cp "$CP" -d "$OUT/fix"
jar cf "$OUT/fixture.jar" -C "$OUT/fix" .
# 用当前源码覆盖编译被测类（不依赖上一次 build 产物是否最新）
javac -encoding UTF-8 -nowarn -proc:none -cp "$CP" -d "$OUT/overlay" \
  "$MOD/mod_src/com/terminalbane/core/RegistryLifeProbe.java" \
  "$MOD/mod_src/com/terminalbane/core/AttachedStateProbe.java"
find "$HERE/src" -name '*.java' -print0 | xargs -0 javac -encoding UTF-8 -nowarn -proc:none -cp "$OUT/overlay:$OUT/fixture.jar:$CP" -d "$OUT/test"
java -cp "$OUT/test:$OUT/overlay:$OUT/fixture.jar:$CP" com.terminalbane.core.RegistryLifeSelfTest "$OUT/fixture.jar"
