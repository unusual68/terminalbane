#!/usr/bin/env bash
# TerminalBane 三端一键构建（mod / agent / APK）—— 2026-12-13 依赖补全版
#
# 用法：
#   bash build-all.sh                 # 全部构建
#   bash build-all.sh mod agent       # 只构建指定组件
#
# 环境变量（都可省略）：
#   JAVA_HOME  JDK 17（必须 17；18+ 会因 ForgeGradle 6 失败）
#   GRADLE     Gradle 8.x 可执行文件（省略则用 mod/gradlew，需要联网拉 distribution）
#   GRADLE_USER_HOME  依赖缓存目录（默认 ~/.gradle）
#
# 说明：mod 首次构建要从 maven.minecraftforge.net / libraries.minecraft.net 拉
#   ForgeGradle + MC 1.20.1 依赖（约 1–2 GB）；之后走缓存，第二次约 25 秒。
set -euo pipefail

ROOT=$(cd "$(dirname "$0")" && pwd)
# 【2026-12-15】中文路径 + POSIX locale 时，JVM 的 sun.jnu.encoding=US-ASCII 会读不了带中文的
#   jar/路径（报 java.nio.file.NoSuchFileException），Gradle wrapper 直接起不来。
#   统一强制 UTF-8 locale，和 build-mod.sh 里的 LANG=C.UTF-8 保持一致。
export LANG=C.UTF-8 LC_ALL=C.UTF-8
TARGETS=("$@")
[ ${#TARGETS[@]} -eq 0 ] && TARGETS=(mod agent apk)
OUT=$ROOT/out
mkdir -p "$OUT"

say() { printf '\n\033[1m== %s\033[0m\n' "$*"; }

# ── JDK 17 ──────────────────────────────────────────────────────────────────
jv_of() { [ -x "$1/bin/javac" ] && "$1/bin/javac" -version 2>&1 | awk '{print $2}'; }
JDK17=""
if [ -n "${JAVA_HOME:-}" ]; then
  case "$(jv_of "$JAVA_HOME")" in 17*) JDK17=$JAVA_HOME;; esac
fi
if [ -z "$JDK17" ]; then
  # 环境里的 JAVA_HOME 可能是 20/21（本机默认），仍要去找 17：mod 的 ForgeGradle 6 只吃 17
  for c in "$ROOT"/tools/jdk-17* "$ROOT"/jdk-17* /root/tools/jdk-17* /usr/lib/jvm/java-17-openjdk* /usr/lib/jvm/jdk-17* "$HOME"/.sdkman/candidates/java/17*; do
    case "$(jv_of "$c")" in 17*) JDK17=$c; break;; esac
  done
fi
[ -n "$JDK17" ] || {
  echo "❌ 找不到 JDK 17：请设 JAVA_HOME=/path/to/jdk-17（ForgeGradle 6 不支持 18+）"
  echo "   下载：https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse"
  exit 1; }
JAVA_HOME=$JDK17
JV=$(jv_of "$JAVA_HOME")
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"

# ── Gradle 8.x ──────────────────────────────────────────────────────────────
# 【2026-12-15】失败时不再让 set -e 静默退出：返回空由下面给出明确提示
gver() { { "$1" --version 2>/dev/null || true; } | awk '/^Gradle /{print $2; exit}'; }
if [ -z "${GRADLE:-}" ]; then
  # 系统 gradle 可能是 9.x（ForgeGradle 6 不兼容）⇒ 只认 8.x，否则退回 wrapper（8.7）
  if command -v gradle >/dev/null && case "$(gver "$(command -v gradle)")" in 8.*) true;; *) false;; esac; then
    GRADLE=$(command -v gradle)
  elif [ -x /root/tools/gradle-8.7/bin/gradle ]; then
    GRADLE=/root/tools/gradle-8.7/bin/gradle
  else
    GRADLE=$ROOT/mod/gradlew
  fi
fi
[ -x "$GRADLE" ] || { echo "❌ Gradle 不可执行：$GRADLE"; exit 1; }
GV=$(gver "$GRADLE")
[ -n "$GV" ] || echo "⚠️ Gradle 无法执行：$GRADLE（检查 JAVA_HOME=JDK17、网络可下载 8.7 distribution、目录不能带空格）"
case "$GV" in 8.*) ;; *) echo "⚠️ 当前 Gradle=${GV:-?}；ForgeGradle 6 只验证过 8.x（推荐 8.7）";; esac

say "环境：javac $JV ｜ Gradle ${GV:-?} ｜ JAVA_HOME=$JAVA_HOME"

# ── 依赖自检（不自动下载，缺了给出提示）─────────────────────────────────────
if ! bash "$ROOT/fetch-deps.sh" --check >/dev/null 2>&1; then
  echo "⚠️ 包内依赖不齐（APK 的 android.jar/r8/aapt2 或 agent 的 ASM 缺失）"
  echo "   先跑：bash $ROOT/fetch-deps.sh"
fi

for t in "${TARGETS[@]}"; do
  case "$t" in
    mod)
      say "构建 mod（Forge 1.20.1 / JDK 17）"
      ( cd "$ROOT/mod" && TB_ROOT="$ROOT/mod" GRADLE="$GRADLE" bash build-mod.sh )
      cp -f "$ROOT/mod/out/terminalbane-1.0.0.jar" "$OUT/"
      cp -f "$ROOT/mod/build-mod/build/reobfJar/BUILD-INFO.txt" "$OUT/BUILD-INFO-mod.txt" 2>/dev/null || true
      ;;
    agent)
      say "构建 agent（javaagent / --release 8）"
      ( cd "$ROOT/agent" && bash build/build-agent.sh )
      cp -f "$ROOT/agent/out/terminalbane-agent.jar" "$OUT/"
      cp -f "$ROOT/agent/out/BUILD-INFO.txt" "$OUT/BUILD-INFO-agent.txt" 2>/dev/null || true
      ;;
    apk)
      say "构建 APK（aapt2 + javac + D8 + jarsigner）"
      ( cd "$ROOT/apk" && bash build/build-apk.sh )
      cp -f "$ROOT/apk/out/terminalbane-console-"*.apk "$OUT/"
      cp -f "$ROOT/apk/out/BUILD-INFO.txt" "$OUT/BUILD-INFO-apk.txt" 2>/dev/null || true
      say "校验 APK（结构/版本/签名/dex 契约）"
      ( cd "$ROOT/apk" && python3 -B build/verify-apk.py )
      ;;
    *) echo "⚠️ 未知组件：$t（可选 mod / agent / apk）" ;;
  esac
done

say "产物（$OUT）"
ls -l "$OUT" | sed 's/^/  /'
echo
echo "  md5："
( cd "$OUT" && md5sum * 2>/dev/null | sed 's/^/    /' ) || true
