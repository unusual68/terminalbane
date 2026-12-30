#!/usr/bin/env bash
# 【20261227】RegistrySelfHeal 离线自测（不启动游戏）：原有 32 项 + 多条目/自有实体类型/开关/自愈/回退计数
# 前置：存在一次 mod 构建产物（build-mod/build/classes/java/main）。本脚本会用当前源码覆盖编译
# 本任务涉及的类，确保不依赖上一次构建是否最新；不跑完整 gradle。
set -euo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8 JAVA_TOOL_OPTIONS='-Dfile.encoding=UTF-8'
HERE=$(cd "$(dirname "$0")" && pwd)
MOD=$(cd "$HERE/../.." && pwd)
CLASSES="$MOD/build-mod/build/classes/java/main"
if [ ! -d "$CLASSES/com/terminalbane/core" ]; then
  echo "❌ 缺编译产物：$CLASSES/com/terminalbane/core"
  echo "   先跑一次 mod 构建（bash build-mod.sh）"
  exit 2
fi
MC='/root/.gradle/caches/forge_gradle/minecraft_user_repo/net/minecraftforge/forge/1.20.1-47.4.20_mapped_official_1.20.1/forge-1.20.1-47.4.20_mapped_official_1.20.1.jar'
FORGE='/root/.gradle/caches/forge_gradle/maven_downloader/net/minecraftforge/forge/1.20.1-47.4.20/forge-1.20.1-47.4.20-universal.jar'
CLIENT='/root/.gradle/caches/forge_gradle/minecraft_repo/versions/1.20.1/client.jar'
LIBS=$(find /root/.gradle/caches/modules-2/files-2.1 -name '*.jar' | grep -v -E 'fastutil/8\.3\.1|gson/2\.10/|slf4j-api/1\.7\.30|slf4j-simple/1\.7\.30' | tr '\n' ':')
CP="$CLASSES:$MC:$FORGE:$CLIENT:$LIBS"
OUT=$(mktemp -d /tmp/tb-registry-selftest.XXXXXX)
trap 'rm -rf "$OUT"' EXIT
mkdir -p "$OUT/overlay"
javac -encoding UTF-8 -nowarn -proc:none -cp "$CP" -d "$OUT/overlay" \
  "$MOD/mod_src/com/terminalbane/core/BaneConfig.java" \
  "$MOD/mod_src/com/terminalbane/core/RegistrySelfHeal.java" \
  "$MOD/mod_src/com/terminalbane/core/RegistryGuard.java" \
  "$MOD/mod_src/com/terminalbane/mixin/OwnRegistryFallbackMixin.java" \
  "$MOD/mod_src/com/terminalbane/mixin/ForgeRegistryFallbackMixin.java"
find "$HERE/src" -name '*.java' -print0 | xargs -0 javac -encoding UTF-8 -nowarn -cp "$OUT/overlay:$CP" -d "$OUT/test"
java -cp "$OUT/test:$OUT/overlay:$CP" com.terminalbane.core.RegistryFallbackSelfTest
