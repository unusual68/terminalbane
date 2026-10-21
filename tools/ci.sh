#!/bin/bash
# 【2026-10-21 · 评审 P1-1】CI 入口：先跑现有全量门禁，再跑 GameTest。
#   自托管 Android 容器/设备上可直接跑；GitHub Actions 用 self-hosted runner（见 .github/workflows/ci.yml）。
set -euo pipefail
cd "$(dirname "$0")/.."
export TB_TEST=1

echo "════ CI ① 全量自检（编译/自伤/冒烟/mixin/产物/配置真相等） ════"
bash tools/selfcheck.sh

echo "════ CI ② 模式闸覆盖（safeMode/labMode 入口） ════"
python3 tools/handler-gate-audit.py

echo "════ CI ③ 六条核心行为 GameTest ════"
bash tools/gametest.sh

echo "✅ CI 全部通过"
