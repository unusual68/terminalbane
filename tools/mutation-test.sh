#!/bin/bash
# 【修626-BY】**变异测试**：故意破坏 3 处，验证我们的断言真能抓住（证明测试不是摆设）。
# 每处：备份 → 注入破坏 → 跑对应检查 → 必须失败 → 还原。
set -uo pipefail
cd "$(dirname "$0")/.."
# 【接手轮 · 2026-10-15】测试态隔离：变异测试会反复跑单测，绝不能写手机的取证文件
#   （背景：交接材料/事故-证据污染-容器自检写进设备取证文件.md）
export TB_TEST=1
TB_ISO="-Dtb.test=1 -Dtb.logFile=/tmp/tb-test/FCL/terminalbane-agent.log -Dtb.ledgerDir=/tmp/tb-test/FCL"
mkdir -p /tmp/tb-test/FCL
SRG=/root/.gradle/caches/forge_gradle/mcp_repo/net/minecraft/joined/1.20.1-20230612.114412/joined-1.20.1-20230612.114412-srg.jar
pass=0; fail=0
run_selfharm() { java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestSelfHarm "$SRG" 2>&1; }

echo "── M1：让「永不触碰」失效（装载器类可被封印）⇒ 事故① 必须失败"
cp 源码/agent/NeverTouch.java /tmp/m1.bak
python3 - <<'PY'
p='源码/agent/NeverTouch.java'; s=open(p,encoding='utf-8').read()
s=s.replace('    static boolean isProtected(String slash) {\n        try {','    static boolean isProtected(String slash) {\n        if (true) { return false; }   // MUTATION\n        try {',1)
open(p,'w',encoding='utf-8').write(s)
PY
bash 构建/build-agent.sh >/dev/null 2>&1
out=$(run_selfharm); if echo "$out" | grep -q "✗ .*不碰"; then echo "   ✓ 被抓住（断言失败，符合预期）"; pass=$((pass+1)); else echo "   ✗ 没抓住 ⇒ 该断言是摆设"; fail=$((fail+1)); fi
cp /tmp/m1.bak 源码/agent/NeverTouch.java

echo "── M2：把 refRet 改回 equals(\"L\") ⇒ 事故⑨/⑩ 必须失败"
cp 源码/agent/InterventionPolicy.java /tmp/m2.bak
python3 - <<'PY'
p='源码/agent/InterventionPolicy.java'; s=open(p,encoding='utf-8').read()
s=s.replace('boolean refRet = ret != null && (ret.startsWith("L") || ret.startsWith("["));',
            'boolean refRet = ret != null && ("L".equals(ret) || "[".equals(ret));   // MUTATION',1)
open(p,'w',encoding='utf-8').write(s)
PY
bash 构建/build-agent.sh >/dev/null 2>&1
out=$(run_selfharm); if echo "$out" | grep -q "✗ .*Component 返回值"; then echo "   ✓ 被抓住"; pass=$((pass+1)); else echo "   ✗ 没抓住"; fail=$((fail+1)); fi
cp /tmp/m2.bak 源码/agent/InterventionPolicy.java

echo "── M3：删掉一个配置读取（safeMode）⇒ mod 冒烟 S3 必须失败"
cp 源码/mod_src/com/terminalbane/core/BaneConfig.java /tmp/m3.bak
python3 - <<'PY'
p='源码/mod_src/com/terminalbane/core/BaneConfig.java'; s=open(p,encoding='utf-8').read()
s=s.replace('        safeMode = readBool(properties, "safeMode", safeMode);','        // MUTATION: 删掉读取',1)
open(p,'w',encoding='utf-8').write(s)
PY
out=$(python3 tools/smoke-mod.py 2>&1); if echo "$out" | grep -q "✗ S3"; then echo "   ✓ 被抓住"; pass=$((pass+1)); else echo "   ✗ 没抓住"; fail=$((fail+1)); fi
cp /tmp/m3.bak 源码/mod_src/com/terminalbane/core/BaneConfig.java


echo "── M4：拆掉一个 FreezeDeny 接线（ENTITY_MANAGER_ADD）⇒ mod 冒烟 S10 必须失败"
cp 源码/mod_src/com/terminalbane/mixin/EntityManagerAddGuardMixin.java /tmp/m4.bak
python3 - <<'PYX'
p='源码/mod_src/com/terminalbane/mixin/EntityManagerAddGuardMixin.java'; s=open(p,encoding='utf-8').read()
s=s.replace('com.terminalbane.core.FreezeDeny.Kind.ENTITY_MANAGER_ADD','com.terminalbane.core.FreezeDeny.Kind.TRANSIENT_ADD',1)
open(p,'w',encoding='utf-8').write(s)
PYX
out=$(python3 tools/smoke-mod.py 2>&1); if echo "$out" | grep -q "✗ S10"; then echo "   ✓ 被抓住"; pass=$((pass+1)); else echo "   ✗ 没抓住"; fail=$((fail+1)); fi
cp /tmp/m4.bak 源码/mod_src/com/terminalbane/mixin/EntityManagerAddGuardMixin.java


echo "── M5：把"引用返回不封"关掉（模拟 refSealOpponents=true）⇒ 事故⑨/⑩ 必须失败"
cp 源码/agent/RefSeal.java /tmp/m5.bak
python3 - <<'PYX'
p='源码/agent/RefSeal.java'; s=open(p,encoding='utf-8').read()
s=s.replace('if (!cfg.refSealOpponents) {','if (false) {   // MUTATION',1)
open(p,'w',encoding='utf-8').write(s)
PYX
bash 构建/build-agent.sh >/dev/null 2>&1
out=$(run_selfharm); if echo "$out" | grep -qE "✗ .*(引用|容器)"; then echo "   ✓ 被抓住"; pass=$((pass+1)); else echo "   ✗ 没抓住"; fail=$((fail+1)); fi
cp /tmp/m5.bak 源码/agent/RefSeal.java

bash 构建/build-agent.sh >/dev/null 2>&1
echo
echo "== 变异测试：抓住 $pass / 漏掉 $fail（漏掉=对应断言是摆设，必须修）=="
[ "$fail" -eq 0 ] || exit 1
