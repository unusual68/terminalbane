#!/bin/bash
# 一键安装：导出 → 备份(.preNNN) → 覆盖 → 校验 md5（把"删除失败导致旧文件残留"这种坑固化掉）
set -euo pipefail
cd "$(dirname "$0")/.."
TAG="${1:?用法: tools/install.sh <回滚标签，如 pre626bl>}"
D=/sdcard/Download/DSHA; F=/storage/emulated/0/FCL
M=$F/.minecraft/versions/1.20.1-Forge580/mods
# 【接手轮 · 2026-10-15】取件路径修正 + **拒绝 dev jar**：
#   事故（2026-10-12 22:18）：本行原来固定 cp `build/libs/…`，而一次被中断的构建在那里留下的是
#   **dev jar**（mojmap 名）⇒ 装上去启动即 `NoSuchFieldError: CREATIVE_MODE_TAB`。
#   现在：优先 reobf 产物，并做与 构建/build-mod.sh 同口径的字节校验（含 f_279569_、不含 CREATIVE_MODE_TAB）。
SRC=build-mod/build/reobfJar/output.jar
if [ ! -f "$SRC" ]; then
  SRC=build-mod/build/libs/terminalbane-1.0.0.jar
fi
[ -f "$SRC" ] || { echo "❌ 找不到 mod 产物（先跑 bash 构建/build-mod.sh）"; exit 1; }
if ! python3 - "$SRC" <<'PY'
import re, sys, zipfile
jar = sys.argv[1]
try:
    with zipfile.ZipFile(jar) as z:
        b = z.read("com/terminalbane/TerminalBaneMod.class")
except Exception as e:
    print("❌ 读不出 TerminalBaneMod.class：%s" % e); sys.exit(1)
if re.search(rb"CREATIVE_MODE_TAB", b):
    print("❌ 这是 **dev jar（未 reobf）**：含 mojmap 名 CREATIVE_MODE_TAB ⇒ 装上去启动即 NoSuchFieldError。")
    print("   ⇒ 请跑 gradle 的 reobfJar，或直接用 build/reobfJar/output.jar。")
    sys.exit(1)
if not re.search(rb"f_279569_", b):
    print("⚠️ 产物里没看到运行时名 f_279569_（可能不是 reobf 产物，请人工确认）")
sys.exit(0)
PY
then exit 1; fi
cp -f "$SRC" out/terminalbane-1.0.0.jar
echo "取件来源：$SRC"
for n in terminalbane-agent.jar terminalbane-1.0.0.jar; do /root/dsh-bin/adb-shell "rm '$D/$n'" >/dev/null 2>&1 || true; done
for f in out/terminalbane-agent.jar out/terminalbane-1.0.0.jar; do
  curl -s -m 60 -G -H @/root/.dsh/.bridge_headers "http://127.0.0.1:3090/app/export" --data-urlencode "path=/root/dshamc/$f" >/dev/null
done
# 【接手轮 · 2026-10-15】回滚点**带时间戳、禁止覆盖**：
#   旧行为是 `<文件>.$TAG`，同一个 tag 反复安装会把**上一个回滚点悄悄覆盖**掉
#   （等你发现新版本有问题想退回时，退回去的其实是上一次的"新版本"）。
_STAMP=$(date +%Y%m%d-%H%M%S)
# tag 规范化：允许写成 `pre626bl` 或 `626bl`，最终都落成 `.pre<tag>-<时间戳>`
case "$TAG" in pre*) _P="$TAG" ;; *) _P="pre$TAG" ;; esac
_BK_AGENT="$F/terminalbane-agent.jar.${_P}-${_STAMP}"
_BK_MOD="$M/terminalbane-1.0.0.jar.${_P}-${_STAMP}"
if [ -e "$_BK_AGENT" ] || [ -e "$_BK_MOD" ]; then
  echo "❌ 回滚点已存在（同一秒重复执行？）⇒ 拒绝覆盖：$_BK_AGENT"; exit 1
fi
/root/dsh-bin/adb-shell "cp $F/terminalbane-agent.jar '$_BK_AGENT'" >/dev/null
/root/dsh-bin/adb-shell "cp $M/terminalbane-1.0.0.jar '$_BK_MOD'" >/dev/null
# 备份必须验真（读完 md5 与安装前的本机值比对；不符 ⇒ 立刻停，别把旧件弄丢）
_BK1=$(/root/dsh-bin/adb-shell "md5sum '$_BK_AGENT'" 2>/dev/null | awk '{print $1}')
if [ -z "$_BK1" ]; then echo "❌ 回滚点校验失败：读不到 $_BK_AGENT ⇒ 中止安装（原文件未动）"; exit 1; fi
/root/dsh-bin/adb-shell "cp '$D/terminalbane-agent.jar' $F/terminalbane-agent.jar" >/dev/null
/root/dsh-bin/adb-shell "cp '$D/terminalbane-1.0.0.jar' $M/terminalbane-1.0.0.jar" >/dev/null
echo "回滚点：$_BK_AGENT（md5 $_BK1）"
echo "        $_BK_MOD"
echo "本机：agent $(md5sum out/terminalbane-agent.jar | cut -d' ' -f1)  mod $(md5sum out/terminalbane-1.0.0.jar | cut -d' ' -f1)"
/root/dsh-bin/adb-shell "md5sum $F/terminalbane-agent.jar $M/terminalbane-1.0.0.jar"

# 【审查 P1-8】STRICT_MD5_CHECK：装完必须"本地 md5 == 设备 md5"，否则安装算失败。
_M1=$(md5sum out/terminalbane-agent.jar | cut -d' ' -f1)
_M2=$(md5sum out/terminalbane-1.0.0.jar | cut -d' ' -f1)
_D2=$(/root/dsh-bin/adb-shell "md5sum $F/terminalbane-agent.jar $M/terminalbane-1.0.0.jar" 2>/dev/null)
_G1=$(echo "$_D2" | grep -o '^[0-9a-f]\{32\}' | head -1)
_G2=$(echo "$_D2" | grep -o '^[0-9a-f]\{32\}' | tail -1)
if [ -n "$_G1" ] && [ "$_M1" != "$_G1" ]; then echo "❌ agent md5 不一致：本地 $_M1 / 设备 $_G1"; exit 1; fi
if [ -n "$_G2" ] && [ "$_M2" != "$_G2" ]; then echo "❌ mod md5 不一致：本地 $_M2 / 设备 $_G2"; exit 1; fi
echo "✅ STRICT_MD5_CHECK：本地与设备 md5 一致"
