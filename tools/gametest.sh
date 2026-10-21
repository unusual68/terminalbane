#!/bin/bash
# 【2026-10-21 · 评审 P1-1】六条核心行为的 GameTest（headless Forge 服务端）。
#   用法：bash tools/gametest.sh
#   前置：能跑 Gradle（默认 /root/gradle-8.7）；首次会下载 MC assets。
set -euo pipefail
cd "$(dirname "$0")/.."
GRADLE=${GRADLE:-/root/gradle-8.7/bin/gradle}
[ -x "$GRADLE" ] || { echo "❌ 缺 Gradle：$GRADLE（可用 GRADLE=... 覆盖）"; exit 1; }

echo "════ GameTest ① 重新 staging + 编译 ════"
bash 构建/build-mod.sh

echo "════ GameTest ② 准备结构模板 + 启动 headless 服务端 ════"
# vanilla GameTest 的 fallback 路径是 <gameDir>/gameteststructures/*.snbt（不是 resources）
mkdir -p build-mod/run/gameteststructures
cp 源码/mod_res/data/terminalbane/gameteststructures/*.snbt build-mod/run/gameteststructures/ 2>/dev/null || true
cd build-mod
exec "$GRADLE" runGameTestServer --no-daemon --console=plain
