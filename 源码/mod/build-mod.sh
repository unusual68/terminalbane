#!/usr/bin/env bash

# 【焊死的闸门】编译前先做引号词法预检（这类错误犯过 8 次，不许再靠"记得"）
#   【2026-12-09 打包修复】原写法写死设备树布局（../tools、../源码/mod_src），
#   在源码包布局（tools/、mod_src/ 与脚本同级）下会直接 "can't open file" 退出。
#   这里两种布局都试；只有**两处都找不到**才跳过（并明确告警，不静默放行）。
HERE=$(cd "$(dirname "$0")" && pwd)
CHK=$HERE/tools/check-quotes.py
[ -f "$CHK" ] || CHK=$HERE/../tools/check-quotes.py
CONS=$HERE/tools/check-consistency.py
[ -f "$CONS" ] || CONS=$HERE/../tools/check-consistency.py
PRE_SRC=$HERE/mod_src
[ -d "$PRE_SRC" ] || PRE_SRC=$HERE/../源码/mod_src
if [ -f "$CHK" ] && [ -d "$PRE_SRC" ]; then
  python3 "$CHK" $(find "$PRE_SRC" -name "*.java") || {
    echo "❌ 引号词法预检失败 ⇒ 不编译（看上面指出的行）"; exit 1;
  }
else
  echo "⚠️ 跳过引号预检：缺 $CHK 或 $PRE_SRC（源码包应含 tools/check-quotes.py）"
fi

# 【审查门禁 · 2026-12-09】一致性门禁：mixin 登记 / load-save 对齐 / 事件表新鲜度 /
#   留痕覆盖率棘轮 / 硬编码路径与超长方法棘轮。FAIL 或环境错(退出码 2)一律不编译。
#   这是审查报告"一句话结论"里唯一的核心待办：门禁不进构建，修一条还会再漏一条。
if [ -f "$CONS" ]; then
  python3 "$CONS" || {
    echo "❌ 一致性门禁未通过（exit=$?）⇒ 不编译。看上面 FAIL 行逐项修。"; exit 1;
  }
else
  echo "⚠️ 跳过一致性门禁：缺 $CONS（源码包应含 tools/check-consistency.py）"
fi

# 在容器里重建 terminalbane-1.0.0.jar（Forge 1.20.1 / ForgeGradle 6）。
#
# 设备树的布局是 mod_src/main/{java,resources}，Gradle 默认期望 src/main/{java,resources}
# ⇒ 本脚本做一次 staging，不改设备上的任何东西。
#
# 前置：
#   1) /root/gradle-8.7/bin/gradle 可用（官方 bin.zip 解出来的）
#   2) 源码已搬全：源码/mod_src/com/**（.java）、源码/mod_res/**（文本资源）
#   3) 63 个 PNG 纹理放在 源码/mod_tex/（**容器搬不了二进制**，从装机 jar 里取——见 §6.6）
#      没有 mod_tex 也能编译，但产出的 jar 会缺纹理（只适合当"编译验证"，不适合装机）。
#
# 用法：bash 构建/build-mod.sh [额外 gradle 参数]
set -euo pipefail

# 【车C-2】构建串行化：与 build-agent.sh 共用一把锁（共享 build-mod/ 与 out/）。
exec 9>/tmp/tb-build.lock
flock -w 1800 9 || { echo "❌ 等待构建锁超时（另一构建仍在跑）"; exit 3; }

# 【审查修复 P2-7 · 2026-12-01】不再写死 /root/dshamc：
#   优先 TB_ROOT 环境变量；否则按脚本位置推断（设备树：<root>/构建/build-mod.sh；源码包：根目录）。
ROOT=${TB_ROOT:-$(cd "$(dirname "$0")" && pwd)}
if [ ! -d "$ROOT/源码/mod_src/com" ] && [ -d "$ROOT/../源码/mod_src/com" ]; then
  ROOT=$(cd "$ROOT/.." && pwd)
fi
# 源码包布局（mod_src 与脚本同级）与设备树布局（源码/mod_src）都要能跑
if [ -d "$ROOT/mod_src/com" ]; then
  SRC=$ROOT
else
  SRC=$ROOT/源码
fi
PROJ=$ROOT/build-mod
# 【20261227】通用化门禁（C12）：运行时代码/默认资源不得重新引入具体第三方身份。
GEN=$HERE/tools/check-rule-generic.py
[ -f "$GEN" ] || GEN=$HERE/../tools/check-rule-generic.py
if [ -f "$GEN" ]; then
  python3 "$GEN" "$SRC/mod_src" "$SRC/mod_res" || {
    echo "❌ 通用化门禁（C12）未通过 ⇒ 不编译"; exit 1;
  }
fi
OUT=$ROOT/out
mkdir -p "$OUT"   # 【2026-12-09 打包修复】源码包不带 out/，tee 到不存在的目录会直接中断构建
GRADLE=${GRADLE:-$(command -v gradle || echo /root/gradle-8.7/bin/gradle)}

[ -x "$GRADLE" ] || { echo "缺 Gradle：$GRADLE（下 https://services.gradle.org/distributions/gradle-8.7-bin.zip）"; exit 1; }
[ -d "$SRC/mod_src/com" ] || { echo "缺源码：$SRC/mod_src/com"; exit 1; }

rm -rf "$PROJ"
mkdir -p "$PROJ/src/main/java" "$PROJ/src/main/resources"
cp "$SRC/build.gradle" "$SRC/settings.gradle" "$SRC/gradle.properties" "$PROJ/"
# 【构建依赖补全 · 2026-12-13】把 wrapper 一起 stage：README「方式 B」要求 ./gradlew 可用，
#   旧脚本只拷了 build.gradle/gradle.properties，staging 出来的工程没有 gradlew ⇒ 只能靠系统 gradle。
{ [ -f "$SRC/gradlew" ] && cp "$SRC/gradlew" "$PROJ/"; } || true
{ [ -f "$SRC/gradlew.bat" ] && cp "$SRC/gradlew.bat" "$PROJ/"; } || true
{ [ -d "$SRC/gradle/wrapper" ] && cp -r "$SRC/gradle" "$PROJ/"; } || true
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
  echo "⚠️ 没有 源码/mod_tex（63 个 PNG）⇒ 产出的 jar 会缺纹理，只当编译验证用"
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
# 【修1219】reobf 产物只要存在就优先用：-nt 在两个 jar 时间戳相同时会退回 dev jar
if [ -f "$REOBF" ]; then
  BUILT=$REOBF
fi
INSTALLED=/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/terminalbane-1.0.0.jar

# ── 刚构建的 vs 已装机的：并排打印，一眼看出"装了没" ──────────────────────────
# ✅ 本 jar 现在**可复现**（2026-10-21）：Gradle 侧 preserveFileTimestamps=false + reproducibleFileOrder=true。
#    同源两次构建的 md5 应一致；若不同，先查"构建时源码是否真的没变"，不要再用"打包痕迹"解释过去。
# ── 【修626-CS14】reobf 校验：产物里必须出现运行时名（SRG），出现 mojmap 名 = 发错包 ──
if [ -f "$BUILT" ]; then
  # 【修1140】竞态兜底：reobf 任务刚写完时 unzip 偶尔读到半截（实测两次构建里一次"读不到
  #   TerminalBaneMod.class"、同一文件手测又完全正常）⇒ 重试 3 次，别让工具链抖动冒充"产物坏了"。
  # 【修1150】探针改成**管道直读 + grep -a**：
  #   旧写法把整个 class 塞进 bash 变量（二进制里的 NUL 会被 shell 静默丢掉），
  #   实测出现过"同一文件手测能读到、脚本里连试 3 次都读不到"的假故障 ⇒ 拒绝交付。
  #   现在不经过变量，也不做 tr 过滤，grep -a 直接把二进制当文本扫。
  _srg=0
  for _try in 1 2 3; do
    if unzip -p "$BUILT" com/terminalbane/TerminalBaneMod.class 2>/dev/null | grep -qa 'f_279569_'; then
      _srg=1
      break
    fi
    if unzip -p "$BUILT" com/terminalbane/TerminalBaneMod.class 2>/dev/null | grep -qa 'CREATIVE_MODE_TAB'; then
      _srg=2
      break
    fi
    sleep 1
  done
  if [ "$_srg" = "1" ]; then
    : # ✅ 运行时名（SRG）
  elif [ "$_srg" = "2" ]; then
    echo "❌ 产物是 **dev jar（未 reobf）**：$BUILT 里是 mojmap 名 CREATIVE_MODE_TAB（运行时不存在）"
    echo "   ⇒ 拒绝把它当产物（装上去会 NoSuchFieldError 进不去）。请跑 gradle 的 reobfJar，或用 build/reobfJar/output.jar。"
    exit 1
  else
    echo "❌ 产物 $BUILT 里读不到 TerminalBaneMod.class，无法验证 SRG 名 ⇒ 拒绝交付"
    exit 1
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
    echo "  ⇒ ⚠️ 装机文件与刚构建的 md5 不同：要么没装机，要么装的是另一份源码。"
    echo "      本 jar 已固定条目时间/顺序；先重跑一次构建，若 md5 变了再查源码。"
  fi
else
  printf '  %-6s %s\n' '装机版' '（未检测到装机文件）'
  echo "  ⇒ 没找到 $INSTALLED（设备存储没挂载 / 还没装机，都长这样）。"
fi

# 【修1119】构建溯源：md5 由构建自己产出（说明文档里手写的 fc8ceb1f 与源码构建结果 1ba93047 不符）。
if [ -f "$BUILT" ]; then
  {
    echo "TerminalBane mod · BUILD-INFO（构建自动生成，勿手改）"
    echo "================================================================"
    echo "产物   : $(basename "$BUILT")"
    echo "大小   : $(stat -c%s "$BUILT") B"
    echo "md5    : $(md5sum "$BUILT" | awk '{print $1}')"
    echo "sha256 : $(sha256sum "$BUILT" | awk '{print $1}')"
    echo "构建时间(UTC): $(date -u '+%Y-%m-%dT%H:%M:%SZ')"
    echo "javac  : $(javac -version 2>&1 | grep -m1 "^javac" | sed "s/^javac //")"
    echo "gradle : $("$GRADLE" --version 2>/dev/null | grep -m1 '^Gradle')"
    echo "主机   : $(uname -sm)"
    echo
    echo "装机比对请用本文件的 md5，不要用源码说明文档里手写的 md5。"
  } > "$(dirname "$BUILT")/BUILD-INFO.txt"
  echo "== 溯源：$(dirname "$BUILT")/BUILD-INFO.txt（md5 $(md5sum "$BUILT" | awk '{print $1}')）"
fi
