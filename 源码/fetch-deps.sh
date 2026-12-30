#!/usr/bin/env bash
# TerminalBane 构建依赖补全：一键拉取/校验三端的第三方构建依赖（2026-12-13）
#
# 本脚本做的事：
#   1) 校验包内已带的依赖（sha256 对照 DEPS.lock）
#   2) 缺失的按钉死版本下载（Google Maven / Maven Central / Android SDK 仓库）
#   3) baksmali 需要合并成可执行 jar，脚本会用钉死的 5 个 jar 现拼一份
#
# 用法：
#   bash fetch-deps.sh            # 缺什么补什么（mod 的 Forge 依赖交给 Gradle 首构建）
#   bash fetch-deps.sh --check     # 只校验，不下载（CI/离线检查用）
#   bash fetch-deps.sh --jdk       # 额外把 Temurin JDK 17 补到 ./tools/jdk-17*（mod 必需）
#                                   （按 uname -m 自动选 linux-x64 / linux-aarch64）
#
# 依赖：curl、unzip、jar（JDK）、sha256sum
# ARM64：包内 aapt2 是 linux-x86_64，需要 qemu-user + amd64 运行库（apt 装 libc6:amd64 等）；
#        已随包提供 apk/build/aapt2-run.sh 自动改用 qemu-x86_64。
set -euo pipefail

ROOT=$(cd "$(dirname "$0")" && pwd)
TD_APK=$ROOT/apk/third_party
TD_AGENT=$ROOT/agent/third_party
CHECK_ONLY=0
WANT_JDK=0
for a in "$@"; do
  case "$a" in
    --check) CHECK_ONLY=1 ;;
    --jdk) WANT_JDK=1 ;;
    *) echo "未知参数：$a（可用 --check / --jdk）"; exit 2 ;;
  esac
done

need() { command -v "$1" >/dev/null || { echo "❌ 缺工具：$1"; exit 1; }; }
need curl; need unzip; need sha256sum
command -v jar >/dev/null || echo "⚠️ 未找到 jar（JDK 17+ 自带）；只有拼 baksmali 时需要"

TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
FAIL=0

sha_of() { sha256sum "$1" | awk '{print $1}'; }

# verify <path> <sha256> <说明>
verify() {
  local p=$1 want=$2 name=$3
  if [ ! -f "$p" ]; then echo "  MISS  $name"; return 1; fi
  local got; got=$(sha_of "$p")
  if [ "$got" = "$want" ]; then echo "  OK    $name"; return 0; fi
  echo "  BAD   $name（sha256=$got 期望=$want）"; return 1
}

# get <url> <dest>
get() { curl -fL --retry 3 --connect-timeout 20 -o "$2" "$1"; }

echo "== 1/5 ASM 9.9.1（agent 的字节码编辑依赖）"
ASM_SHA=6f3828a215c920059a5efa2fb55c233d6c54ec5cadca99ce1b1bdd10077c7ddd
mkdir -p "$TD_AGENT"
if ! verify "$TD_AGENT/asm-9.9.1.jar" "$ASM_SHA" asm-9.9.1.jar; then
  [ $CHECK_ONLY = 1 ] && FAIL=1 || {
    get https://repo1.maven.org/maven2/org/ow2/asm/asm/9.9.1/asm-9.9.1.jar "$TMP/asm.jar"
    [ "$(sha_of "$TMP/asm.jar")" = "$ASM_SHA" ] || { echo "❌ ASM sha256 不符"; exit 1; }
    cp "$TMP/asm.jar" "$TD_AGENT/asm-9.9.1.jar"; echo "  -> 已补 asm-9.9.1.jar"
  }
fi

echo "== 2/5 Android framework android.jar（API 34，APK 的 javac/D8 -lib）"
AJ_SHA=cacbe3424c397500d0061159c61302dbfd83c7e2585474b99d3a3e4c71a7133f
mkdir -p "$TD_APK/android-34"
if ! verify "$TD_APK/android-34/android.jar" "$AJ_SHA" android-34/android.jar; then
  [ $CHECK_ONLY = 1 ] && FAIL=1 || {
    # platform-34-ext12_r01.zip 里就是 platforms/android-34-ext12/android.jar
    get https://dl.google.com/android/repository/platform-34-ext12_r01.zip "$TMP/plat.zip"
    unzip -q -o "$TMP/plat.zip" -d "$TMP/plat"
    AJ=$(find "$TMP/plat" -name android.jar | head -1)
    [ -n "$AJ" ] || { echo "❌ 平台包里没有 android.jar"; exit 1; }
    [ "$(sha_of "$AJ")" = "$AJ_SHA" ] || { echo "❌ android.jar sha256 不符（平台包版本变了？）"; exit 1; }
    cp "$AJ" "$TD_APK/android-34/android.jar"; echo "  -> 已补 android-34/android.jar"
  }
fi

echo "== 3/5 R8/D8 8.5.35（dex 编译器；此版本与包内 1.8.27 产物的 dex 逐字节一致）"
R8_SHA=4733945987ee0a840fafc34080b135259e01678412e07212b23f706334290294
if ! verify "$TD_APK/r8.jar" "$R8_SHA" r8.jar; then
  [ $CHECK_ONLY = 1 ] && FAIL=1 || {
    get https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.5.35/r8-8.5.35.jar "$TMP/r8.jar"
    [ "$(sha_of "$TMP/r8.jar")" = "$R8_SHA" ] || { echo "❌ r8.jar sha256 不符"; exit 1; }
    cp "$TMP/r8.jar" "$TD_APK/r8.jar"; echo "  -> 已补 r8.jar"
  }
fi

echo "== 4/5 aapt2 34.0.0（资源编译/链接）"
AAPT2_SHA=760aa057e89e3940c3e944e6bec61eda864ade42fd9c0a3113735e329657705f
if ! verify "$TD_APK/aapt2" "$AAPT2_SHA" aapt2; then
  [ $CHECK_ONLY = 1 ] && FAIL=1 || {
    get https://dl.google.com/android/repository/build-tools_r34-linux.zip "$TMP/bt.zip"
    unzip -q -o "$TMP/bt.zip" -d "$TMP/bt"
    A2=$(find "$TMP/bt" -type f -name aapt2 | head -1)
    [ -n "$A2" ] || { echo "❌ build-tools 包里没有 aapt2"; exit 1; }
    [ "$(sha_of "$A2")" = "$AAPT2_SHA" ] || { echo "❌ aapt2 sha256 不符（build-tools 版本变了？）"; exit 1; }
    cp "$A2" "$TD_APK/aapt2"; echo "  -> 已补 aapt2"
  }
fi
# 【2026-12-15】python zipfile 解包不会还原可执行位；统一补上（x86_64 直跑 / aarch64 经 qemu 都需要）
if [ -f "$TD_APK/aapt2" ] && [ ! -x "$TD_APK/aapt2" ]; then chmod +x "$TD_APK/aapt2"; echo "  -> 已补 aapt2 可执行位"; fi

# 【2026-12-15】aapt2 是 linux-x86_64 二进制；在 aarch64 上需要 qemu-x86_64 + amd64 运行库
case "$(uname -m)" in
  aarch64|arm64)
    if command -v qemu-x86_64 >/dev/null 2>&1 && [ -e /lib64/ld-linux-x86-64.so.2 ]; then
      echo "  OK    aapt2 运行环境：qemu-x86_64 + amd64 运行库（包内 aapt2 为 linux-x86_64）"
    else
      echo "  ⚠️  本机 $(uname -m)：包内 aapt2 为 linux-x86_64，需要 qemu-x86_64 + amd64 运行库"
      echo "      （apt-get install qemu-user libc6:amd64 libstdc++6:amd64 zlib1g:amd64；详见 README-构建依赖补全.md 的 ARM64 一节）"
      echo "      或设 AAPT2=/path/to/本机原生aapt2 绕过包内二进制"
      [ $CHECK_ONLY = 1 ] && FAIL=1
    fi
    ;;
esac

echo "== 5/5 baksmali 2.5.2（APK 结构校验用，需合并成可执行 jar）"
# 【2026-12-13 修】baksmali 是 5 个 jar 现拼的，zip 条目时间每次不同 ⇒ **整包 sha256 天然不可复现**，
#   原来拿 sha256 当判据会让"补过一次之后 --check 永远 BAD"（build-all 每次都告警依赖不齐）。
#   改用"内容指纹"：只对条目名 + 条目内容算哈希（忽略 zip 元数据/时间/顺序），重拼前后完全一致。
BAK_FP=7f0173549f0bf5013ee432f664a40d261a818adc8a4d3fd93880e02c8d0e75b4
BAK_SHA=79dd50a15b7e691cb17f87e066b589bd61e87868687dcf79d71bcf4d1e9b8237  # 仅作记录，不作判据
bak_fp() {
  python3 - "$1" <<'PY'
import hashlib, sys, zipfile
try:
    z = zipfile.ZipFile(sys.argv[1])
except Exception:
    print(""); raise SystemExit(0)
h = hashlib.sha256()
ents = [i for i in z.infolist() if not i.filename.endswith('/') and not i.filename.startswith('META-INF/')]
for i in sorted(ents, key=lambda x: x.filename):
    h.update(i.filename.encode()); h.update(b'\0')
    h.update(hashlib.sha256(z.read(i.filename)).digest())
print(h.hexdigest())
PY
}
BAKJAR=$TD_APK/baksmali.jar
BAK_GOT=""
if [ -f "$BAKJAR" ]; then BAK_GOT=$(bak_fp "$BAKJAR"); fi
if [ "$BAK_GOT" = "$BAK_FP" ]; then
  echo "  OK    baksmali.jar（内容指纹 $BAK_FP，sha256=$(sha_of "$BAKJAR") 随拼装时间变，正常）"
elif [ $CHECK_ONLY = 1 ]; then
  if [ -f "$BAKJAR" ]; then echo "  BAD   baksmali.jar（内容指纹 $BAK_GOT 期望=$BAK_FP）"
  else echo "  MISS  baksmali.jar"; fi
  FAIL=1
else
  if [ -f "$BAKJAR" ]; then echo "  BAD   baksmali.jar（内容指纹 $BAK_GOT 期望=$BAK_FP）"
  else echo "  MISS  baksmali.jar"; fi
  {
    M=https://repo1.maven.org/maven2
    BAK_JARS="baksmali-2.5.2.jar dexlib2-2.5.2.jar util-2.5.2.jar guava-27.1-android.jar jcommander-1.64.jar"
    for u in org/smali/baksmali/2.5.2/baksmali-2.5.2.jar \
             org/smali/dexlib2/2.5.2/dexlib2-2.5.2.jar \
             org/smali/util/2.5.2/util-2.5.2.jar \
             com/google/guava/guava/27.1-android/guava-27.1-android.jar \
             com/beust/jcommander/1.64/jcommander-1.64.jar; do
      get "$M/$u" "$TMP/$(basename "$u")"
    done
    mkdir -p "$TMP/bak"; ( cd "$TMP/bak"
      for n in $BAK_JARS; do unzip -qo "$TMP/$n" -x 'META-INF/*'; done
      mkdir -p META-INF
      printf 'Manifest-Version: 1.0\nMain-Class: org.jf.baksmali.Main\n' > META-INF/MANIFEST.MF
      jar cfm "$TMP/baksmali.jar" META-INF/MANIFEST.MF . )
    cp "$TMP/baksmali.jar" "$TD_APK/baksmali.jar"
    BAK_GOT=$(bak_fp "$TD_APK/baksmali.jar")
    [ "$BAK_GOT" = "$BAK_FP" ] || { echo "❌ 拼出来的 baksmali 内容指纹不符：$BAK_GOT（上游包变了？）"; exit 1; }
    echo "  -> 已拼 baksmali.jar（内容指纹 OK；整包 sha256=$(sha_of "$TD_APK/baksmali.jar") 随拼装时间变，属正常）"
  }
fi

if [ $WANT_JDK = 1 ]; then
  echo "== 附加：JDK 17（mod 的 ForgeGradle 6 必需，18+ 不行）"
  jv_of() { [ -x "$1/bin/javac" ] && "$1/bin/javac" -version 2>&1 | awk '{print $2}'; }
  JDK17=""
  if [ -n "${JAVA_HOME:-}" ]; then
    case "$(jv_of "$JAVA_HOME")" in 17*) JDK17=$JAVA_HOME;; esac
  fi
  if [ -z "$JDK17" ]; then
    for c in "$ROOT"/tools/jdk-17* "$ROOT"/jdk-17* /root/tools/jdk-17* /usr/lib/jvm/java-17-openjdk*; do
      case "$(jv_of "$c")" in 17*) JDK17=$c; break;; esac
    done
  fi
  if [ -n "$JDK17" ]; then
    echo "  OK    JDK $(jv_of "$JDK17")  $JDK17"
  elif [ $CHECK_ONLY = 1 ]; then
    echo "  MISS  JDK 17（用 --jdk 不带 --check 自动下载到 ./tools/）"; FAIL=1
  else
    mkdir -p "$ROOT/tools"
    case "$(uname -m)" in
      x86_64|amd64) JDK_ARCH=x64 ;;
      aarch64|arm64) JDK_ARCH=aarch64 ;;
      *) echo "❌ 不支持的 CPU 架构：$(uname -m)（Temurin 只给了 x64/aarch64 两种地址）"; exit 1 ;;
    esac
    echo "  -> 下载 Temurin JDK 17 / linux-$JDK_ARCH（约 190 MB）到 ./tools/ ..."
    get "https://api.adoptium.net/v3/binary/latest/17/ga/linux/$JDK_ARCH/jdk/hotspot/normal/eclipse" "$TMP/jdk17.tar.gz"
    tar xzf "$TMP/jdk17.tar.gz" -C "$ROOT/tools"
    for c in "$ROOT"/tools/jdk-17*; do
      case "$(jv_of "$c")" in 17*) JDK17=$c; break;; esac
    done
    [ -n "$JDK17" ] || { echo "❌ JDK 解压后找不到 17"; exit 1; }
    echo "  -> 已补 JDK $(jv_of "$JDK17")  $JDK17"
  fi
fi

echo
if [ $CHECK_ONLY = 1 ] && [ $FAIL = 1 ]; then
  echo "❌ 有依赖缺失（--check 模式不下载）"; exit 1
fi
echo "✅ 构建依赖齐备（APK：$TD_APK ｜ agent：$TD_AGENT）"
echo "   注意：mod 侧 ForgeGradle 依赖由 Gradle 首次构建时下载（约 1–2 GB），不在本脚本范围。"
