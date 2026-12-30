#!/usr/bin/env bash
# 【20261227】SwordLockGate 离线自测（纯逻辑矩阵 + 桩集成；不启动游戏，不依赖 mod 先构建）
set -euo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8 JAVA_TOOL_OPTIONS='-Dfile.encoding=UTF-8'
HERE=$(cd "$(dirname "$0")" && pwd)
MOD=$(cd "$HERE/../.." && pwd)
SRC="$MOD/mod_src/com/terminalbane/core/SwordLockGate.java"
OUT=$(mktemp -d /tmp/tb-swordlock-selftest.XXXXXX)
trap 'rm -rf "$OUT"' EXIT

# 1) 纯判定 + 桩集成：只编译 SwordLockGate.java 与本目录桩/自测
find "$HERE/stubs" "$HERE/src" -name '*.java' -print0 \
    | xargs -0 javac -encoding UTF-8 --release 17 -proc:none -nowarn -d "$OUT" "$SRC"
java -ea -cp "$OUT" com.terminalbane.core.SwordLockSelfTest

# 2) 真实 MC/Forge/Mixin API 编译检查（环境有缓存且 mod 已构建过时跑；不启动游戏）
MC='/root/.gradle/caches/forge_gradle/minecraft_user_repo/net/minecraftforge/forge/1.20.1-47.4.20_mapped_official_1.20.1/forge-1.20.1-47.4.20_mapped_official_1.20.1.jar'
FORGE='/root/.gradle/caches/forge_gradle/maven_downloader/net/minecraftforge/forge/1.20.1-47.4.20/forge-1.20.1-47.4.20-universal.jar'
CLIENT='/root/.gradle/caches/forge_gradle/minecraft_repo/versions/1.20.1/client.jar'
BUILD="$MOD/build-mod/build/classes/java/main"
if [[ -f "$MC" && -f "$FORGE" && -f "$CLIENT" && -d "$BUILD" ]]; then
    REAL=$(mktemp -d /tmp/tb-swordlock-realcheck.XXXXXX)
    trap 'rm -rf "$OUT" "$REAL"' EXIT
    # build-mod 产物可能早于本次新增的 BaneConfig.swordLock：显式带源码编译 BaneConfig.java
    LIBS=$(find /root/.gradle/caches/modules-2/files-2.1 -name '*.jar' \
        | grep -v -E 'fastutil/8\.3\.1|gson/2\.10/|slf4j-api/1\.7\.30|slf4j-simple/1\.7\.30' | tr '\n' ':')
    CP="$BUILD:$MC:$FORGE:$CLIENT:$LIBS"
    if javac -encoding UTF-8 -nowarn -proc:none -cp "$CP" -d "$REAL" \
        "$MOD/mod_src/com/terminalbane/core/BaneConfig.java" \
        "$SRC" \
        "$MOD/mod_src/com/terminalbane/mixin/SwordLockClickMixin.java" \
        "$MOD/mod_src/com/terminalbane/mixin/SwordLockSlotMixin.java" \
        "$MOD/mod_src/com/terminalbane/mixin/PlayerSetItemSlotGuardMixin.java"; then
        echo '[swordlock-selftest] real-classpath compile OK'
    else
        echo '[swordlock-selftest] real-classpath compile FAILED (需 Lead 构建/修正依赖)' >&2
        exit 1
    fi
else
    echo '[swordlock-selftest] skip real-classpath compile (MC 缓存或 build-mod 产物不存在)'
fi
