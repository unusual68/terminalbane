#!/usr/bin/env bash
# 事故排查纪律自动化：自伤优先 / 时间线 / 装机 jar 核对 / 下一步建议。
# 用法：bash tools/triage.sh
# 说明：只有当“装机 agent jar 比最近一局日志新”时，才会把本局判为“装机后还没开局”，
#       避免拿上一局的旧封印行误报本局自伤。
set -uo pipefail
FCL="/storage/emulated/0/FCL"
GAME="$FCL/log/latest_game.log"
AGENT="$FCL/terminalbane-agent.log"
JAR="$FCL/terminalbane-agent.jar"
OUT_JAR="/root/dshamc/out/terminalbane-agent.jar"

echo "==================== 1. 会话与日志时间 ===================="
date
GAME_MT=$(stat -c %Y "$GAME" 2>/dev/null || echo 0)
AGENT_MT=$(stat -c %Y "$AGENT" 2>/dev/null || echo 0)
JAR_MT=$(stat -c %Y "$JAR" 2>/dev/null || echo 0)
echo "游戏日志=$(date -d @$GAME_MT '+%F %T' 2>/dev/null)  agent日志=$(date -d @$AGENT_MT '+%F %T' 2>/dev/null)  agent jar=$(date -d @$JAR_MT '+%F %T' 2>/dev/null)"
if [ "$GAME_MT" -lt "$JAR_MT" ]; then
  echo "[!] 最近一局日志早于当前 agent jar ⇒ **装机后还没有新会话**；下面第 2/3 节是上一局数据，不能判 CR59。"
  STALE=1
else
  echo "[OK] 最近一局日志晚于 agent jar ⇒ 本局是装机后的新会话。"
  STALE=0
fi

echo
echo "==================== 2. 自伤优先：agent 改了什么 ===================="
echo "-- 结构全返回 / 前缀封印（末尾 25 条）--"
grep -aE '结构全返回|前缀封印|封 [0-9]+ 个|containerSealSkip' "$AGENT" 2>/dev/null | tail -25
echo "-- 写入点铁律告警（出现=兜底已生效）--"
if grep -aqF '[铁律告警]' "$AGENT" 2>/dev/null; then
  grep -aF '[铁律告警]' "$AGENT" | tail -4
  echo "[OK] 写入点兜底已生效（容器协议方法被拒绝改写）"
else
  echo "[i] 本局还没有出现铁律告警（可能没命中，也可能已在前面的类判断里跳过）"
fi
echo "-- 实际封印清单里是否含容器写方法（以“封 N 个”为准，不看决策日志）--"
if grep -aqE '前缀封印.*封 [0-9]+ 个.*全返回:[^]]*(add|addAll|remove|removeAll|retainAll|clear|removeIf|put|putAll)' "$AGENT" 2>/dev/null; then
  grep -aE '前缀封印.*封 [0-9]+ 个.*全返回:[^]]*(add|addAll|remove|removeAll|retainAll|clear|removeIf|put|putAll)' "$AGENT" | tail -6
  if [ "$STALE" = "1" ]; then
    echo "[!] 上面是上一局的旧行；当前 agent 装机后还没开局 ⇒ 先重启再判。"
  else
    echo "[!!] 本局实际封印清单仍含容器写方法 ⇒ 优先怀疑自伤（检查容器否决是否生效/是否旧 jar）。"
  fi
else
  echo "[OK] 实际封印清单不含容器写方法。"
fi
echo "-- 结构全返回候选（仅决策日志；真正是否写入以“实际封印清单/铁律告警”为准）--"
grep -aE '结构全返回：.*#(add|addAll|remove|removeAll|retainAll|clear|removeIf|put|putAll)\(' "$AGENT" 2>/dev/null | tail -6

echo
echo "==================== 3. 首个异常（已滤掉 yukari has no attributes 噪声）===================="
grep -anE 'Failed to handle packet|NullPointerException|ObjectSet.remove|区块哨兵|\[诊断\] 客户端区块|卡住|ERROR' "$GAME" 2>/dev/null \
  | grep -av 'has no attributes' | head -20

echo
echo "==================== 4. 装机 jar 是否含容器否决 ===================="
if [ -f "$JAR" ]; then
  if unzip -p "$JAR" com/terminalbane/agent/BytecodeEditor.class 2>/dev/null | grep -aqE 'containerLike626|containerSealSkip|CONTAINER_PROTOCOL'; then
    echo "[OK] 装机 agent 已含容器否决（containerLike626 / containerSealSkip）"
  else
    echo "[!!] 装机 agent 里没有容器否决 ⇒ 可能装的是旧 jar"
  fi
  echo -n "装机 md5："; md5sum "$JAR" 2>/dev/null | awk '{print $1}'
  [ -f "$OUT_JAR" ] && { echo -n "本地 md5："; md5sum "$OUT_JAR" 2>/dev/null | awk '{print $1}'; }
else
  echo "[!] 找不到 $JAR"
fi

echo
echo "==================== 5. 下一步建议 ===================="
cat <<'EOF'
1) 第 1 节显示“装机后还没有新会话” ⇒ 先完整退出 FCL 再进一局，否则所有结论都是上一局的。
2) 新局里第 2 节若仍有 “#add/remove/clear → 恒返回默认值” ⇒ 先修 agent（容器协议方法不封），不要查区块。
3) 若第 3 节有 “Failed to handle packet … ObjectSet.remove” ⇒ 查 DistanceManager 记录为何为空（上游是分区/追踪）。
4) 若客户端 “[诊断] 客户端区块=空” 而服务端平台已铺 ⇒ 服务端没发/客户端没收，按 docs/05 第 3 条往上追。
5) 做一次 A/B：agent 关/开各进一局；先证明是不是自己。
EOF
