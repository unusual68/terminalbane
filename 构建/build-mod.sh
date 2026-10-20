#!/usr/bin/env bash

# 【焊死的闸门】编译前先做引号词法预检（这类错误犯过 8 次，不许再靠"记得"）
python3 "$(dirname "$0")/../tools/check-quotes.py" $(find "$(dirname "$0")/../源码/mod_src" -name "*.java") || {
  echo "❌ 引号词法预检失败 ⇒ 不编译（看上面指出的行）"; exit 1;
}

# 在容器里重建 terminalbane-1.0.0.jar（Forge 1.20.1 / ForgeGradle 6）。
#
# 设备树的布局是 mod_src/main/{java,resources}，Gradle 默认期望 src/main/{java,resources}
# ⇒ 本脚本做一次 staging，不改设备上的任何东西。
#
# 前置：
#   1) /root/gradle-8.7/bin/gradle 可用（官方 bin.zip 解出来的）
#   2) 源码已搬全：源码/mod_src/com/**（.java）、源码/mod_res/**（文本资源）
#   3) 18 个 PNG 纹理放在 源码/mod_tex/（**容器搬不了二进制**，从装机 jar 里取——见 §6.6）
#      没有 mod_tex 也能编译，但产出的 jar 会缺纹理（只适合当"编译验证"，不适合装机）。
#
# 用法：bash 构建/build-mod.sh [额外 gradle 参数]
set -euo pipefail

ROOT=/root/dshamc
SRC=$ROOT/源码
PROJ=$ROOT/build-mod
OUT=$ROOT/out
GRADLE=${GRADLE:-/root/gradle-8.7/bin/gradle}

[ -x "$GRADLE" ] || { echo "缺 Gradle：$GRADLE（下 https://services.gradle.org/distributions/gradle-8.7-bin.zip）"; exit 1; }
[ -d "$SRC/mod_src/com" ] || { echo "缺源码：$SRC/mod_src/com"; exit 1; }

rm -rf "$PROJ"
mkdir -p "$PROJ/src/main/java" "$PROJ/src/main/resources"
cp "$SRC/build.gradle" "$SRC/settings.gradle" "$SRC/gradle.properties" "$PROJ/"
cp -r "$SRC/mod_src/com" "$PROJ/src/main/java/com"

n_res=0
if [ -d "$SRC/mod_res" ]; then
  cp -r "$SRC/mod_res/." "$PROJ/src/main/resources/"
  # 【审查 P2-21】把 *.pre* 备份从 staging 里剔掉（实测 output.jar 带出 6 个 terminalbane.mixins.json.preNNN）
  find "$PROJ/src/main/resources" -name '*.pre*' -type f -delete 2>/dev/null || true
  n_res=$(find "$SRC/mod_res" -type f | wc -l)
fi
n_tex=0
if [ -d "$SRC/mod_tex" ]; then
  cp -r "$SRC/mod_tex/." "$PROJ/src/main/resources/"
  n_tex=$(find "$SRC/mod_tex" -type f | wc -l)
else
  echo "⚠️ 没有 源码/mod_tex（18 个 PNG）⇒ 产出的 jar 会缺纹理，只当编译验证用"
fi

echo "== staging：java $(find "$PROJ/src/main/java" -name '*.java' | wc -l) 个 ｜ 文本资源 $n_res 个 ｜ 纹理 $n_tex 个"

# 【2026-10-11 实机教训】容器 locale 不是 UTF-8 时，javac 按默认字符集读源码 ⇒
#   源码里的全角字符（如 `'｜'`）被拆成替换字符 ⇒「unclosed character literal」35 连错。
#   这里只给 **staging 出来的** build.gradle 补一段编码设置，不动设备上的原文件。
cat >> "$PROJ/build.gradle" <<'GRADLE_ENC'

// 【容器构建补丁】固定源码编码为 UTF-8（官方 MDK 模板本来就有这段）
tasks.withType(JavaCompile).configureEach {
    options.encoding = 'UTF-8'
}
GRADLE_ENC

cd "$PROJ"
export LANG=C.UTF-8
export JAVA_TOOL_OPTIONS="-Dfile.encoding=UTF-8"
"$GRADLE" build --no-daemon --console=plain "$@" 2>&1 | tee "$OUT/mod-gradle.log"

echo "== 产物（容器里刚构建出来的）"
ls -l "$PROJ/build/libs/" || true
# 【修626-CS14 · 2026-10-12】★产物必须是 **reobf 之后**的那个★
#   事故：2026-10-12 22:18 启动崩 `NoSuchFieldError: CREATIVE_MODE_TAB` ——
#   因为一次**被中断的构建**把 **dev jar**（mojmap 名，如 Registries.CREATIVE_MODE_TAB）
#   留在 build/libs，而脚本照旧从那里取产物 ⇒ 装到设备上，运行时找不到该字段 ⇒ 进不去。
#   ForgeGradle 的 reobf 产物恒在 build/reobfJar/output.jar；下面还加了**字节级校验**兜底。
REOBF=$PROJ/build/reobfJar/output.jar
BUILT=$PROJ/build/libs/terminalbane-1.0.0.jar
if [ -f "$REOBF" ] && { [ ! -f "$BUILT" ] || [ "$REOBF" -nt "$BUILT" ]; }; then
  BUILT=$REOBF
fi
INSTALLED=/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/terminalbane-1.0.0.jar

# ── 刚构建的 vs 已装机的：并排打印，一眼看出"装了没" ──────────────────────────
# ⚠️ 本项目的 jar **不可复现**：同源两次构建字节数相同、但 md5 不同（已实测）。
#    所以 md5 只用于确认"这份是不是已经装机的那份"；
#    **不能**用它比对两轮构建的代码差异 —— 跨构建比对请按 class 条目逐条比（unzip -l / CRC）。
# ── 【修626-CS14】reobf 校验：产物里必须出现运行时名（SRG），出现 mojmap 名 = 发错包 ──
if [ -f "$BUILT" ]; then
  _probe=$(unzip -p "$BUILT" com/terminalbane/TerminalBaneMod.class 2>/dev/null | tr -c '[:print:]' '\n')
  if printf '%s' "$_probe" | grep -q 'f_279569_'; then
    : # ✅ 运行时名（SRG）
  elif printf '%s' "$_probe" | grep -q 'CREATIVE_MODE_TAB'; then
    echo "❌ 产物是 **dev jar（未 reobf）**：$BUILT 里是 mojmap 名 CREATIVE_MODE_TAB（运行时不存在）"
    echo "   ⇒ 拒绝把它当产物（装上去会 NoSuchFieldError 进不去）。请跑 gradle 的 reobfJar，或用 build/reobfJar/output.jar。"
    exit 1
  else
    echo "⚠️ 无法从 $BUILT 读到 TerminalBaneMod.class（跳过 reobf 校验）"
  fi
fi

echo "== 装机比对（mod）"
if [ -f "$BUILT" ]; then
  md5sum "$BUILT"
  cp "$BUILT" "$OUT/terminalbane-1.0.0.jar"
  printf '  %-6s %-34s %12s B\n' '刚构建' "$(md5sum "$BUILT" | awk '{print $1}')" "$(stat -c%s "$BUILT")"
else
  echo "  （没产出 $BUILT，跳过比对）"
fi
if [ -f "$INSTALLED" ]; then
  printf '  %-6s %-34s %12s B  (%s)\n' '装机版' "$(md5sum "$INSTALLED" | awk '{print $1}')" "$(stat -c%s "$INSTALLED")" "$INSTALLED"
  if [ -f "$BUILT" ] && [ "$(md5sum "$BUILT" | awk '{print $1}')" = "$(md5sum "$INSTALLED" | awk '{print $1}')" ]; then
    echo "  ⇒ ✅ 已装机：装机文件与刚构建的 md5 相同。"
  else
    echo "  ⇒ ⚠️ 装机文件与刚构建的 md5 不同：可能是没装机，也可能只是打包痕迹差异。"
    echo "      本 jar 不可复现，md5 不同**不代表代码不同**；要比代码请按 class 条目逐条比。"
  fi
else
  printf '  %-6s %s\n' '装机版' '（未检测到装机文件）'
  echo "  ⇒ 没找到 $INSTALLED（设备存储没挂载 / 还没装机，都长这样）。"
fi
