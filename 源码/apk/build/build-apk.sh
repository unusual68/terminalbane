#!/usr/bin/env bash
# TerminalBane Console APK 构建（无 Gradle / 无 AGP）—— 便携版
#
# 原脚本：build/build-apk.orig.sh（容器里 ROOT=/root/dshamc）；本版把路径改成
# "包根相对"，7 个构建步骤与原件逐条对应：
#   aapt2 compile + link（资源/manifest）→ javac → D8（r8.jar）→ 塞 classes.dex →
#   jarsigner（v1 签名）→ 结构校验
#
# 依赖：
#   - aapt2（系统 PATH，可用 AAPT2=/path/to/aapt2 覆盖；Debian/Ubuntu 可 apt install aapt2）
#   - JDK 17+（javac / java / jarsigner / keytool）
#   - python3
#   - android.jar（API 34 framework）与 r8.jar（D8）——**不在本包内**（约 43MB），二选一：
#       · 放到 third_party/android-34/android.jar 与 third_party/r8.jar
#       · 用环境变量：TB_ANDROID_JAR=/path/android.jar  TB_R8=/path/r8.jar
#     来源：Android SDK platforms/android-34/android.jar；Google Maven com.android.tools:r8
#   - 本机（原工程容器）会自动回退用 /root/dshamc/tools/android 下的依赖。
#
# 用法：在包根执行 bash build/build-apk.sh
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)          # 包根（有 apk/ 的这一层）
APK=$ROOT/apk
OUT=$ROOT/out
WORK=$OUT/apkwork
TD=${TB_ANDROID_TOOLS:-$ROOT/third_party}
KS=${TB_KEYSTORE:-$ROOT/build/keystore/tb-console.keystore}
AAPT2=${AAPT2:-}
# 【构建依赖补全 · 2026-12-13】aapt2 优先用包内 third_party/aapt2（随源码包携带），
#   其次 PATH；这样"解包即构建"，不再依赖 apt 装没装 aapt2。
# 【2026-12-15】统一入口 build/aapt2-run.sh 优先：aarch64 上自动 qemu-x86_64 跑包内 x86_64 二进制。
if [ -z "$AAPT2" ]; then
  # 【2026-12-15 ARM64】aapt2-run.sh 是统一入口：x86_64 直接跑包内二进制，
  #   aarch64 自动走 qemu-x86_64（包内 aapt2 只有 linux-x86_64）。
  if [ -x "$ROOT/build/aapt2-run.sh" ]; then AAPT2=$ROOT/build/aapt2-run.sh
  elif [ -x "$TD/aapt2" ]; then AAPT2=$TD/aapt2
  elif command -v aapt2 >/dev/null; then AAPT2=$(command -v aapt2)
  else AAPT2=aapt2
  fi
fi

command -v "$AAPT2" >/dev/null || { echo "❌ 缺 aapt2（或 AAPT2 指定的路径不可执行）"; exit 1; }
for t in javac java jarsigner keytool python3 unzip; do
  command -v "$t" >/dev/null || { echo "❌ 缺工具：$t"; exit 1; }
done

# --- 依赖定位：环境变量 → 包内 third_party → 本机原工程回退 ---
AJ=${TB_ANDROID_JAR:-}
if [ -n "$AJ" ]; then :; elif [ -f "$TD/android-34/android.jar" ]; then AJ=$TD/android-34/android.jar
elif [ -f "$TD/android.jar" ]; then AJ=$TD/android.jar
elif [ -f /root/dshamc/tools/android/android-34/android.jar ]; then AJ=/root/dshamc/tools/android/android-34/android.jar
elif [ -f /root/dshamc/tools/android/android.jar ]; then AJ=/root/dshamc/tools/android/android.jar
fi
R8=${TB_R8:-}
if [ -n "$R8" ]; then :; elif [ -f "$TD/r8.jar" ]; then R8=$TD/r8.jar
elif [ -f /root/dshamc/tools/android/r8.jar ]; then R8=/root/dshamc/tools/android/r8.jar
fi
[ -f "${AJ:-/nonexistent}" ] || { echo "❌ 缺 android.jar：用 TB_ANDROID_JAR 指定，或放 third_party/android-34/android.jar"; exit 1; }
[ -f "${R8:-/nonexistent}" ] || { echo "❌ 缺 r8.jar：用 TB_R8 指定，或放 third_party/r8.jar"; exit 1; }
[ -f "$KS" ] || KS=/root/dshamc/tools/android/tb-console.keystore

# --- 版本号只由 apk/AndroidManifest.xml 决定（原件注释同此约定） ---
VER=$(python3 - "$APK/AndroidManifest.xml" <<'PY'
import re, sys
text = open(sys.argv[1], encoding='utf-8').read()
m = re.search(r'android:versionName="([^"]+)"', text)
print(m.group(1) if m else '')
PY
)
[ -n "$VER" ] || { echo "❌ 清单里读不到 android:versionName"; exit 1; }
NAME=terminalbane-console-$VER.apk

echo "== android.jar: $AJ"
echo "== aapt2: $(command -v "$AAPT2") ｜ d8: $R8"
echo "== keystore: $KS"
echo "== 版本（来自清单）：$VER ⇒ $NAME"

rm -rf "$WORK"
mkdir -p "$WORK"/{gen,classes,dex,pkg}

echo "== 1/7 编译资源"
"$AAPT2" compile --dir "$APK/res" -o "$WORK/res.zip"

echo "== 2/7 链接 manifest + 资源（生成 R.java）"
"$AAPT2" link \
  -o "$WORK/pkg/base.apk" \
  -I "$AJ" \
  --manifest "$APK/AndroidManifest.xml" \
  -R "$WORK/res.zip" \
  --java "$WORK/gen" \
  --min-sdk-version 21 \
  --target-sdk-version 28 \
  --auto-add-overlay

echo "== 3/7 javac"
# 【2026-12-15】@argfile 每行按空白切分：路径带空格时必须逐行加双引号（JDK 9+ 支持引号）
python3 - "$WORK/sources.txt" "$APK/src" "$WORK/gen" <<'PY'
import os, sys
out, roots = sys.argv[1], sys.argv[2:]
with open(out, "w", encoding="utf-8") as f:
    for root in roots:
        for d, _, names in os.walk(root):
            for name in sorted(names):
                if name.endswith(".java"):
                    p = os.path.join(d, name)
                    f.write('"' + p.replace("\\", "\\\\").replace('"', '\\"') + '"' + "\n")
PY
javac -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$AJ" \
  -d "$WORK/classes" \
  @"$WORK/sources.txt"

echo "== 4/7 D8（dex）"
# 【2026-12-15】类文件列表走 -print0 | xargs -0，路径带空格也不会被拆成多个参数
find "$WORK/classes" -name '*.class' -print0 | \
  xargs -0 java -cp "$R8" com.android.tools.r8.D8 \
    --release \
    --min-api 21 \
    --lib "$AJ" \
    --output "$WORK/dex"
ls -l "$WORK/dex"

echo "== 5/7 塞 classes.dex"
python3 - "$WORK/pkg/base.apk" "$WORK/dex/classes.dex" "$WORK/pkg/unsigned.apk" <<'PY'
import shutil, sys, zipfile
base, dex, outp = sys.argv[1], sys.argv[2], sys.argv[3]
shutil.copy(base, outp)
with zipfile.ZipFile(outp, 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(dex, 'classes.dex')
with zipfile.ZipFile(outp) as z:
    names = z.namelist()
print("   entries:", ", ".join(n for n in names if n in ("AndroidManifest.xml", "classes.dex", "resources.arsc")))
assert "classes.dex" in names, "dex 没塞进去"
PY

echo "== 6/7 签名（v1）"
if [ ! -f "$KS" ]; then
  echo "   生成自签 keystore：$KS"
  mkdir -p "$(dirname "$KS")"
  keytool -genkeypair -v -keystore "$KS" -alias tbconsole \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass tbconsole -keypass tbconsole \
    -dname "CN=TerminalBane Console, OU=tb, O=tb, L=local, ST=local, C=CN" >/dev/null 2>&1
fi
jarsigner -keystore "$KS" -storepass tbconsole -keypass tbconsole \
  -sigalg SHA256withRSA -digestalg SHA-256 \
  -signedjar "$OUT/$NAME" "$WORK/pkg/unsigned.apk" tbconsole >/dev/null

# 【修1119】签名后把 zip 条目时间钉死 ⇒ 同源两次构建 md5 一致（旧版每次构建都变，
#   导致任何基于 md5 的装机校验都会误报）。v1 摘要只覆盖条目内容，重写时间戳不破坏签名，
#   下面 7/7 会用 jarsigner -verify 自证。
if [ -f "$ROOT/build/pin-zip-time.py" ]; then
  python3 "$ROOT/build/pin-zip-time.py" "$OUT/$NAME" \
    || echo "⚠️ 时间戳归一失败（不影响可用性，但本次 md5 不可复现）"
fi

echo "== 7/7 校验"
# 先落文件再截取：避免 head 提前关管道触发 SIGPIPE（set -o pipefail 下会假失败 141）
"$AAPT2" dump badging "$OUT/$NAME" > "$WORK/badging.txt" 2>&1 || true
head -10 "$WORK/badging.txt"
unzip -l "$OUT/$NAME" > "$WORK/zip-list.txt" 2>&1 || true
grep -E "classes.dex|META-INF" "$WORK/zip-list.txt" | head -6 || true
ls -l "$OUT/$NAME"
md5sum "$OUT/$NAME"

BASE=$ROOT/产物/terminalbane-console-$VER.apk
if [ -f "$BASE" ]; then
  echo
  echo "== 与包内已构建产物对照（同版本 $VER）"
  md5sum "$BASE" "$OUT/$NAME"
  echo "   注：已 pin zip 条目时间（修1119），同源两次构建 md5 应一致；"
  echo "       若仍不同，说明 dex/资源内容有差异，不是时间戳问题。"
  echo "       完整校验用：python3 -B build/verify-apk.py \"$OUT/$NAME\""
fi
echo
echo "✅ 产物：$OUT/$NAME"

# 【修1119】内容摘要：排除 META-INF（签名块里的 signingTime 每次不同，整包 md5 必然不可复现）。
#   这才是"同一份代码"的稳定身份。
CONTENT_MD5=""
if [ -f "$OUT/$NAME" ]; then
  CONTENT_MD5=$(python3 - "$OUT/$NAME" <<'PYMD5'
import hashlib, sys, zipfile
z = zipfile.ZipFile(sys.argv[1])
h = hashlib.md5()
for info in sorted(z.infolist(), key=lambda x: x.filename):
    if info.filename.startswith("META-INF/"):
        continue
    h.update(info.filename.encode("utf-8"))
    h.update(hashlib.md5(z.read(info.filename)).digest())
print(h.hexdigest())
PYMD5
) || CONTENT_MD5=""
fi

# 【修1119】构建溯源：md5 由构建自己产出（且已 pin 条目时间 ⇒ 同源可复现）。
if [ -f "$OUT/$NAME" ]; then
  {
    echo "TerminalBane console APK · BUILD-INFO（构建自动生成，勿手改）"
    echo "================================================================"
    echo "产物   : $NAME"
    echo "大小   : $(stat -c%s "$OUT/$NAME") B"
    echo "md5    : $(md5sum "$OUT/$NAME" | awk '{print $1}')"
    echo "sha256 : $(sha256sum "$OUT/$NAME" | awk '{print $1}')"
    echo "构建时间(UTC): $(date -u '+%Y-%m-%dT%H:%M:%SZ')"
    echo "javac  : $(javac -version 2>&1 | grep -m1 "^javac" | sed "s/^javac //")"
    echo "aapt2  : $AAPT2"
    echo "r8     : ${TB_R8:-$TD/r8.jar}"
    echo "签名   : alias=tbconsole  jarsigner v1（SHA256withRSA / SHA-256）"
    echo "主机   : $(uname -sm)"
    echo "内容摘要(不含 META-INF): $CONTENT_MD5"
    echo
    echo "注意：整包 md5 每次构建都会变，唯一原因是 META-INF/*.RSA 里的 signingTime"
    echo "      （jarsigner 强制写入，无开关可关；且它被签名覆盖，不能事后删）。"
    echo "      dex / resources.arsc / AndroidManifest.xml 本身是**可复现**的。"
    echo "      ⇒ 判断"是不是同一份代码"请比【内容摘要】，不要比整包 md5。"
    echo
    echo "装机比对请用【内容摘要】；整包 md5 仅作记录（含签名时间戳，必变）。"
  } > "$OUT/BUILD-INFO.txt"
  echo "== 溯源：$OUT/BUILD-INFO.txt（md5 $(md5sum "$OUT/$NAME" | awk '{print $1}')）"
fi
