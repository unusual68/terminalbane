#!/usr/bin/env bash
# 【接手轮 · 2026-10-17】把"当前这套组合"打成一个快照：mod jar + agent jar + 两份配置 + 环境摘要。
#   ./tools/snapshot-good.sh            生成快照（交接材料/snapshots/<时间戳>/）
#   ./tools/snapshot-good.sh restore <名>  把该快照的 jar/配置装回设备与工作区
set -euo pipefail
cd "$(dirname "$0")/.."
TS=$(date +%Y%m%d-%H%M%S)
BASE=交接材料/snapshots
CFG_AG=/storage/emulated/0/FCL/terminalbane-agent.properties
CFG_MOD=/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties
MOD_JAR=build-mod/build/libs/terminalbane-1.0.0.jar
AG_JAR=out/terminalbane-agent.jar
DEV_DIR=/storage/emulated/0/FCL
DEV_MOD=/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/terminalbane-1.0.0.jar
DEV_AG=/storage/emulated/0/FCL/terminalbane-agent.jar

if [ "${1:-}" = "restore" ]; then
  S="${2:?用法: snapshot-good.sh restore <快照名>}"
  D="$BASE/$S"
  [ -d "$D" ] || { echo "❌ 快照不存在: $D"; exit 1; }
  # 【审查 P1-10】逐文件校验（存在 + 可读），任一失败**不得**报"已恢复"；
  #   旧实现每步 `|| true` 后无条件打印 ✅ ⇒ 用户以为回滚了，实际什么都没换。
  _need="terminalbane-1.0.0.jar terminalbane-agent.jar terminalbane-agent.properties terminalbane.properties"
  _miss=""
  for _f in $_need; do
    [ -r "$D/$_f" ] || _miss="$_miss $_f"
  done
  if [ -n "$_miss" ]; then
    echo "❌ 快照缺文件（无法完整恢复）：$_miss"
    exit 1
  fi
  _fail=0
  for _pair in "$D/terminalbane-1.0.0.jar:$DEV_MOD" "$D/terminalbane-agent.jar:$DEV_AG"                "$D/terminalbane-agent.properties:$CFG_AG" "$D/terminalbane.properties:$CFG_MOD"; do
    _src="${_pair%%:*}"; _dst="${_pair#*:}"
    if ! cp -f "$_src" "$_dst.tmp-restore" 2>/dev/null || ! mv -f "$_dst.tmp-restore" "$_dst" 2>/dev/null; then
      echo "❌ 恢复失败：$_src → $_dst"
      _fail=1
    fi
  done
  if [ "$_fail" -ne 0 ]; then
    echo "❌ 快照恢复**未完成**（见上），请不要重启，先修路径/权限"
    exit 1
  fi
  echo "✅ 已恢复快照 $S（4 件全部写入并替换）⇒ 重启游戏生效"
  exit 0
fi

DEST="$BASE/$TS"
mkdir -p "$DEST"
cp "$MOD_JAR" "$DEST/" 2>/dev/null && echo "  ✓ mod jar" || echo "  ⚠️ 缺 $MOD_JAR（先构建）"
cp "$AG_JAR"  "$DEST/" 2>/dev/null && echo "  ✓ agent jar" || echo "  ⚠️ 缺 $AG_JAR（先构建）"
cp "$CFG_AG"  "$DEST/" 2>/dev/null && echo "  ✓ agent 配置" || echo "  ⚠️ 读不到 agent 配置"
cp "$CFG_MOD" "$DEST/" 2>/dev/null && echo "  ✓ mod 配置"  || echo "  ⚠️ 读不到 mod 配置"

{
  echo "# 快照 $TS"
  echo
  echo "生成时间：$(date '+%Y-%m-%d %H:%M:%S %Z')"
  echo
  echo "## 恢复（全部）"
  echo '```'
  echo "./tools/snapshot-good.sh restore $TS"
  echo '```'
  echo
  echo "## 恢复（只回配置，不换 jar）"
  echo '```'
  echo "adb-shell cp '$DEST/terminalbane-agent.properties' $CFG_AG"
  echo "adb-shell cp '$DEST/terminalbane.properties'       $CFG_MOD"
  echo '```'
  echo
  echo "## 文件与校验"
  echo
  echo '| 文件 | 字节 | md5 |'
  echo '|---|---|---|'
  for f in "$DEST"/*; do
    [ -f "$f" ] || continue
    printf '| `%s` | %s | %s |\n' "$(basename "$f")" "$(stat -c%s "$f")" "$(md5sum "$f" | cut -d' ' -f1)"
  done
  echo
  echo "## 现场摘要（生成时）"
  echo '```'
  python3 tools/acceptance.py 2>/dev/null | head -20 || echo '（acceptance.py 不可用）'
  echo '```'
} > "$DEST/RESTORE.md"
echo "✅ 快照已生成：$DEST（含 RESTORE.md）"
