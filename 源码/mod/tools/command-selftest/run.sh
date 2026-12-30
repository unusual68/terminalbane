#!/usr/bin/env bash
# 【20261227 · C-C】外部命令护栏离线自测（纯函数矩阵，不启动游戏）
# 编译当前工作区里的 BaneConfig/ExternalCommandGuard/CommandUnblock/ExternalCommandGuardMixin
# 与测试源码（其余依赖取 build-mod/build/classes/java/main 的上一次构建产物），再跑纯逻辑断言。
set -euo pipefail
export LANG=C.UTF-8 LC_ALL=C.UTF-8 JAVA_TOOL_OPTIONS='-Dfile.encoding=UTF-8'

HERE=$(cd "$(dirname "$0")" && pwd)
MOD=$(cd "$HERE/../.." && pwd)
BUILD_CLASSES="$MOD/build-mod/build/classes/java/main"
if [[ ! -d "$BUILD_CLASSES" ]]; then
    echo "缺少 $BUILD_CLASSES：请先由 Lead 完成一次 mod 构建（或至少 javac 产出依赖类）" >&2
    exit 2
fi

MC='/root/.gradle/caches/forge_gradle/minecraft_user_repo/net/minecraftforge/forge/1.20.1-47.4.20_mapped_official_1.20.1/forge-1.20.1-47.4.20_mapped_official_1.20.1.jar'
FORGE='/root/.gradle/caches/forge_gradle/maven_downloader/net/minecraftforge/forge/1.20.1-47.4.20/forge-1.20.1-47.4.20-universal.jar'
CLIENT='/root/.gradle/caches/forge_gradle/minecraft_repo/versions/1.20.1/client.jar'
for jar in "$MC" "$FORGE" "$CLIENT"; do
    [[ -f "$jar" ]] || { echo "Missing: $jar" >&2; exit 1; }
done
LIBS=$(find /root/.gradle/caches/modules-2/files-2.1 -name '*.jar' | grep -v -E 'fastutil/8\.3\.1|gson/2\.10/|slf4j-api/1\.7\.30|slf4j-simple/1\.7\.30' | tr '\n' ':')
CP="$BUILD_CLASSES:$MC:$FORGE:$CLIENT:$LIBS"

# ── 静态接线核对（与任务描述的 Gate id / SRG 名 / 三键读取 / 事件层调用一致）──
MIXIN="$MOD/mod_src/com/terminalbane/mixin/ExternalCommandGuardMixin.java"
GUARD="$MOD/mod_src/com/terminalbane/core/ExternalCommandGuard.java"
UNBLOCK="$MOD/mod_src/com/terminalbane/core/CommandUnblock.java"
grep -q 'ExternalCommandGuardMixin#guardPrefixed' "$MIXIN" || { echo "FAIL 静态：mixin 缺 Gate id"; exit 1; }
grep -q 'm_230957_' "$MIXIN" || { echo "FAIL 静态：mixin 缺 SRG 方法名 m_230957_"; exit 1; }
grep -q 'BaneConfig\.externalCommandGuard\b' "$GUARD" || { echo "FAIL 静态：未读 externalCommandGuard"; exit 1; }
grep -q 'BaneConfig\.externalCommandRoots\b' "$GUARD" || { echo "FAIL 静态：未读 externalCommandRoots"; exit 1; }
grep -q 'BaneConfig\.externalCommandGuardAllow\b' "$GUARD" || { echo "FAIL 静态：未读 externalCommandGuardAllow"; exit 1; }
grep -q 'ExternalCommandGuard.shouldBlock' "$UNBLOCK" || { echo "FAIL 静态：CommandUnblock 未接外部护栏"; exit 1; }
grep -q 'ExternalCommandGuard.shouldBlock(source, command)' "$MIXIN" || { echo "FAIL 静态：mixin 未调 shouldBlock"; exit 1; }

OUT=$(mktemp -d /tmp/tb-command-selftest.XXXXXX)
trap 'rm -rf "$OUT"' EXIT

# BaneConfig 当前源码里含 Lead 新加的 externalCommand* 三键，必须一起编（build 产物可能还没更新）。
javac -encoding UTF-8 -nowarn -proc:none -cp "$CP" -d "$OUT" \
    "$MOD/mod_src/com/terminalbane/core/BaneConfig.java" \
    "$GUARD" \
    "$UNBLOCK" \
    "$MIXIN" \
    "$HERE/src/com/terminalbane/core/CommandGuardSelfTest.java"

java -cp "$OUT:$CP" com.terminalbane.core.CommandGuardSelfTest
