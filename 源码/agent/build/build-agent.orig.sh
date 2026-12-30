#!/usr/bin/env bash

# 【焊死的闸门】编译前先做引号词法预检（这类错误犯过 8 次，不许再靠"记得"）
python3 "$(dirname "$0")/../tools/check-quotes.py" $(find "$(dirname "$0")/../源码/agent" -name "*.java") || {
  echo "❌ 引号词法预检失败 ⇒ 不编译（看上面指出的行）"; exit 1;
}

# 在容器里重建 terminalbane-agent.jar。
#
# 镜像设备端 build.sh 的关键步骤（javac --release 8 + 影子 ASM + manifest），
# 但**裁掉自测**：源码树里没有 test/ 与 build/manifest.txt，本脚本自己写 manifest。
#
# ⚠️ 构建路径一律 ASCII：javac 的 @argfile 吃到中文路径会在 CommandLine.loadCmdFile 崩。
#
# 用法：bash 构建/build-agent.sh
#   ASM_JAR 可覆盖（默认 /tmp/asm.jar，来自 Maven Central org.ow2.asm:asm:9.9.1）
set -euo pipefail

# 【车C-2】构建串行化：共享 build/ 与 build-mod/，并发构建会互删产物。
exec 9>/tmp/tb-build.lock
flock -w 1800 9 || { echo "❌ 等待构建锁超时（另一构建仍在跑）"; exit 3; }

ROOT=/root/dshamc
SRC=$ROOT/源码
BUILD=$ROOT/build
OUT=$ROOT/out
ASM=${ASM_JAR:-/tmp/asm.jar}

[ -f "$ASM" ] || { echo "缺 ASM jar：$ASM"; exit 1; }
[ -d "$SRC/agent" ] || { echo "缺源码目录 $SRC/agent"; exit 1; }

# ⚠️ 只清 agent 自己的产物：**不能 rm -rf "$OUT"** —— 那会把同目录下刚编好的 mod jar 一起删掉
#   （2026-10-11 实测踩到：mod 编译完 3 分钟后被 agent 构建脚本清走）
rm -rf "$BUILD"
rm -f "$OUT/terminalbane-agent.jar" "$OUT/javac.log"
mkdir -p "$BUILD/classes" "$BUILD/src/com/terminalbane/agent" "$BUILD/src/com/terminalbane/core" "$OUT"
cp "$SRC"/agent/*.java "$BUILD/src/com/terminalbane/agent/"
# ⚠️ 只编设备端 build.sh 指定的 mod 侧四件（别的 mod 文件是分析用，很多要 Java 16+：
#    Suppressor.java 用了 instanceof 模式匹配，混进来会把 --release 8 那一趟编崩）
# 【接手轮 · 2026-10-15】注意：这 4 件**从 mod_core 拷**（不是 mod_src）—— 它们是"Java 8 兼容的编译用影子"，
#   而游戏里真正被调用的是 mod jar 里的那份。两份**允许漂移**，但**必须每次构建都看得见**：
#   下面逐件打印 md5 对照；语义级核对（规则指向的桥方法必须在装机 jar 里 public static 存在）
#   由 tools/shadow-sync-audit.py 负责 —— 自检第 ⑪ 阶段。
for f in BaneModRegistry HookBridge NativeProbe HookBridge165 HiddenByteDump ArcaneVortexThreadCompat ArcaneVortexNativeLoadPolicy; do
  cp "$SRC/mod_core/$f.java" "$BUILD/src/com/terminalbane/core/"
  _shadow=$(md5sum "$SRC/mod_core/$f.java" | cut -c1-8)
  _real=$(md5sum "$SRC/mod_src/com/terminalbane/core/$f.java" 2>/dev/null | cut -c1-8)
  if [ -z "$_real" ]; then
    echo "   · 影子 $f：$_shadow（mod 侧无同名真件）"
  elif [ "$_shadow" = "$_real" ]; then
    echo "   · 影子 $f：$_shadow（与 mod 真件一致 ✓）"
  else
    echo "   · 影子 $f：$_shadow ≠ mod 真件 $_real（已分叉，仅编译用；规则正确性看自检 ⑪）"
  fi
done

echo "== 源码：agent $(ls "$BUILD/src/com/terminalbane/agent" | wc -l) 个 + core $(ls "$BUILD/src/com/terminalbane/core" | wc -l) 个"

# ① release 8：agent 全部 + mod 侧三件（与设备端 build.sh 同口径）
find "$BUILD/src" -name '*.java' ! -name 'HookBridge165.java' -print0 \
  | sort -z | xargs -0 javac --release 8 -encoding UTF-8 -cp "$ASM" -d "$BUILD/classes" 2>&1 | tee "$OUT/javac.log"
if grep -q 'error:' "$OUT/javac.log"; then echo "❌ javac 报错（见 $OUT/javac.log）"; exit 2; fi

# ② release 17：HookBridge165（mod 侧用 17 编译的那件）
javac --release 17 -encoding UTF-8 -cp "$BUILD/classes" -d "$BUILD/classes" \
      "$BUILD/src/com/terminalbane/core/HookBridge165.java" 2>&1 | tee -a "$OUT/javac.log"
if grep -q 'error:' "$OUT/javac.log"; then echo "❌ HookBridge165 编译失败"; exit 2; fi

# ③ ASM 处理：**重定位** org/objectweb/asm/** → com/terminalbane/shaded/asm/**
#    为什么（接手轮 2026-10-16）：agent 由系统类加载器加载，而 ASM 之前是**以原名**打进包里的；
#    一旦游戏侧（ModLauncher/Forge）带的 ASM 版本不同，同名类会在类加载器之间打架 ——
#    症状是最难查的那一类（链路错配 / LinkageError）。重定位后两边互不干扰，与版本无关。
#    ⚠️ 字符串形态的 "org/objectweb/asm" **不改写**：那是语义指纹（guardAsm 检测针 + 不碰 ASM 包的前缀排除表），
#       指的是"世界里的 ASM"，不是我们自带那份（见 构建/RelocateAsm.java 的说明）。
#    TB_NO_RELOCATE=1 ⇒ 退回旧行为（原名打包），专用于二分定位"是不是重定位引起的"。
mkdir -p "$BUILD/asm-raw" "$BUILD/relocated" "$BUILD/tools"
if [ "${TB_NO_RELOCATE:-0}" = "1" ]; then
  echo "⚠️ TB_NO_RELOCATE=1 ⇒ 跳过重定位：ASM 原名打包（仅供二分定位，别装机）"
  unzip -oq "$ASM" 'org/objectweb/asm/*' -d "$BUILD/classes"
else
  rm -rf "$BUILD/asm-raw" "$BUILD/relocated"
  mkdir -p "$BUILD/asm-raw" "$BUILD/relocated"
  unzip -oq "$ASM" 'org/objectweb/asm/*' -d "$BUILD/asm-raw"
  # ① 我方类树：只改**类型引用**（保留语义指纹字面量，如 NeverTouch 的 "org/objectweb/asm/"）
  # ② ASM 自身树：类型引用 + 字面量一起改，并**搬包路径**（让 ASM 的 Constants.isWhitelisted 自洽）
  python3 "$ROOT/构建/relocate-asm.py" "$BUILD/classes" "$BUILD/relocated" || { echo "❌ 我方类重定位失败"; exit 2; }
  python3 "$ROOT/构建/relocate-asm.py" "$BUILD/asm-raw" "$BUILD/relocated" --move || { echo "❌ ASM 重定位失败"; exit 2; }

  # ⚠️ 仍然把**原始** ASM 放一份到 build/classes：自检的 ④/④b/④c/④d 阶段一律用 `-cp build/classes`
  #    （历史上 ASM 就装在那儿）。出货的 jar 走 build/relocated —— 两条路径并行，互不影响。
  #    ★重定位后的那份也要被测到：见 selfcheck 阶段 ④e（用 build/relocated 跑同一套自伤回归）。
  unzip -oq "$ASM" 'org/objectweb/asm/*' -d "$BUILD/classes"

  # 断言（不许静默降级）：新包里 org/objectweb 必须为 0，shaded 必须成规模，我方类数不变
  # 注意：build/classes 里现在**含**解包进来的原始 ASM（供测试类路径）⇒ 计数要排除它
  _ours=$(find "$BUILD/classes" -name '*.class' ! -path '*/org/objectweb/asm/*' | wc -l)
  _rel=$(find "$BUILD/relocated" -name '*.class' ! -path '*shaded/asm*' | wc -l)
  _shaded=$(find "$BUILD/relocated/com/terminalbane/shaded/asm" -name '*.class' 2>/dev/null | wc -l)
  echo "== 重定位对账：我方类 $_ours → $_rel ｜ 重定位后的 ASM 类 $_shaded"
  [ "$_ours" = "$_rel" ] || { echo "❌ 我方类数在重定位中变了（$_ours → $_rel）"; exit 2; }
  [ "$_shaded" -ge 30 ] || { echo "❌ 重定位后的 ASM 类太少（$_shaded）"; exit 2; }
fi

# ④ manifest + 打包（设备端 build.sh 第 144/146 行同款）
# 【车C-1】Created-By 必须钉死：jar 工具默认写 JDK 补丁号 ⇒ 换台机器 md5 就变。
printf 'Manifest-Version: 1.0\nCreated-By: TerminalBane\nPremain-Class: com.terminalbane.agent.TBAgent\nAgent-Class: com.terminalbane.agent.TBAgent\nCan-Retransform-Classes: true\nCan-Redefine-Classes: true\nImplementation-Title: TerminalBane-Agent\nImplementation-Version: 1.0.0\n' > "$BUILD/manifest.txt"
# 【2026-10-21 · 评审 P1-2】固定条目时间：同源码两次构建应得到同一份 jar。
#   注意：jar 的短格式 cfm 不能和 --date 同用，这里改成显式长格式。
JAR_DATE=${TB_JAR_DATE:-2026-01-01T00:00:00Z}
if [ "${TB_NO_RELOCATE:-0}" = "1" ]; then
  jar --date="$JAR_DATE" --create --file "$OUT/terminalbane-agent.jar" --manifest "$BUILD/manifest.txt" -C "$BUILD/classes" com -C "$BUILD/classes" org
else
  jar --date="$JAR_DATE" --create --file "$OUT/terminalbane-agent.jar" --manifest "$BUILD/manifest.txt" -C "$BUILD/relocated" com
  # 终检：产物里**不许**再有原名 ASM（这是本次构建改动的验收口径）
  _left=$(unzip -l "$OUT/terminalbane-agent.jar" | grep -c 'org/objectweb/asm/' || true)
  _new=$(unzip -l "$OUT/terminalbane-agent.jar" | grep -c 'com/terminalbane/shaded/asm/' || true)
  echo "== 产物校验：org/objectweb/asm 条目=$_left（必须 0）｜shaded 条目=$_new（必须 >0）"
  [ "$_left" = "0" ] || { echo "❌ 产物里仍有未重定位的 ASM"; exit 2; }
  [ "$_new" -gt 0 ] || { echo "❌ 产物里没有重定位后的 ASM"; exit 2; }
  # 指纹完整性：我方树里的"世界 ASM 指纹"必须还在（NeverTouch:32 等），否则我们会去改别人的 ASM
  _needle=$(unzip -p "$OUT/terminalbane-agent.jar" com/terminalbane/agent/NeverTouch.class 2>/dev/null | grep -c 'org/objectweb/asm/' || true)
  echo "== 指纹完整性：NeverTouch 里的旧包指纹=$_needle（必须 >0）"
  [ "$_needle" -gt 0 ] || { echo "❌ 语义指纹被误改（世界 ASM 会失去'永不触碰'保护）"; exit 2; }
fi

echo "== 产物（容器里刚构建出来的）"
ls -l "$OUT/terminalbane-agent.jar"
md5sum "$OUT/terminalbane-agent.jar"

# ── 刚构建的 vs 已装机的：并排打印，一眼看出"装了没" ──────────────────────────
# ✅ 本 jar 现在**可复现**（2026-10-21）：条目时间固定为 $JAR_DATE、内容不变 ⇒ 同源两次构建 md5 应一致。
#    如果两次 md5 不同，先查"构建时源码是否真的没变 / 文件顺序是否稳定"，不要再用"打包痕迹"解释过去。
#    装机比对仍以 md5 为准（同源码 = 同 md5 = 同一份代码）。
BUILT=$OUT/terminalbane-agent.jar
INSTALLED=/storage/emulated/0/FCL/terminalbane-agent.jar
echo "== 装机比对（agent）"
if [ -f "$BUILT" ]; then
  printf '  %-6s %-34s %12s B\n' '刚构建' "$(md5sum "$BUILT" | awk '{print $1}')" "$(stat -c%s "$BUILT")"
else
  echo "  （未构建出产物，跳过）"
fi
if [ -f "$INSTALLED" ]; then
  printf '  %-6s %-34s %12s B  (%s)\n' '装机版' "$(md5sum "$INSTALLED" | awk '{print $1}')" "$(stat -c%s "$INSTALLED")" "$INSTALLED"
  if [ -f "$BUILT" ] && [ "$(md5sum "$BUILT" | awk '{print $1}')" = "$(md5sum "$INSTALLED" | awk '{print $1}')" ]; then
    echo "  ⇒ ✅ 已装机：装机文件与刚构建的 md5 相同。"
  else
    echo "  ⇒ ⚠️ 装机文件与刚构建的 md5 不同：要么没装机，要么装的是另一份源码。"
    echo "      本 jar 已固定条目时间；先重跑一次构建，若 md5 变了再查源码/顺序。"
  fi
else
  printf '  %-6s %s\n' '装机版' '（未检测到装机文件）'
  echo "  ⇒ 没找到 $INSTALLED（设备存储没挂载 / 还没装机，都长这样）。"
fi
