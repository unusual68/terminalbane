#!/bin/bash
# 【2026-10-21 · 评审 P1-1】CI 入口。
# 【CR86a · 2026-10-24】拆成 **fast / full** 两档（docs/53 §3.3 的要求）：
#   原来只有一条路径（selfcheck + GameTest），全量跑一次好几分钟，
#   实际结果是「改一行也懒得跑」—— 门禁再全，不跑就等于没有。
#
#   用法：
#     bash tools/ci.sh            # 默认 fast（静态门禁 + 两侧编译，不跑 GameTest）
#     bash tools/ci.sh --full     # 全量（再加 GameTest + 生产夹具）
#     bash tools/ci.sh --fast     # 显式 fast
set -euo pipefail
cd "$(dirname "$0")/.."
export TB_TEST=1

MODE=fast
for a in "$@"; do
  case "$a" in
    --full) MODE=full ;;
    --fast) MODE=fast ;;
    *) echo "未知参数：$a（只认 --fast / --full）"; exit 2 ;;
  esac
done

echo "════ CI ① 全量自检（编译/自伤/冒烟/mixin/产物/配置真相/复杂度棘轮…） ════"
bash tools/selfcheck.sh

echo "════ CI ② 模式闸覆盖（safeMode/labMode 入口） ════"
python3 tools/handler-gate-audit.py

echo "════ CI ②b 隔离副本过滤覆盖（每个 getAllLoadedClasses 消费者） ════"
python3 tools/isolation-copy-audit.py

echo "════ CI ②c 声称核查（CHANGELOG 里「已修」的话 vs 最新一局实机日志） ════"
python3 tools/verify-claims.py | tail -12

if [ "$MODE" = "fast" ]; then
  echo ""
  echo "✅ CI(fast) 通过 —— 未跑 GameTest / 生产夹具（全量：bash tools/ci.sh --full）"
  exit 0
fi

echo "════ CI ③ GameTest（headless Forge 服务端） ════"
bash tools/gametest.sh

echo "════ CI ④ 生产映射夹具（真 Forge 服务端 + reobf jar；8 链断言） ════"
bash tools/production-fixture.sh

echo ""
echo "✅ CI(full) 全部通过"
