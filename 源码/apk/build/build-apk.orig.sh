#!/usr/bin/env bash
# TerminalBane Console APK 构建（无 Gradle / 无 AGP）
#
# 链路：aapt2 compile + link（资源/manifest）→ javac → D8（r8.jar）→ 塞 classes.dex →
#       jarsigner（v1 签名；targetSdk 28 够用）→ 结构校验
#
# 依赖（都在 tools/android/ 下，已随仓库带上）：
#   - android-34/android.jar   （API34 framework + 资源表；manifest 里的新属性靠它解析）
#   - r8.jar                   （D8 8.5.x，dex 编译器；来自 Google Maven）
#   - 系统 aapt2（/usr/bin/aapt2）、JDK 的 javac/jarsigner/keytool
#
# 用法：bash tools/build-apk.sh
set -euo pipefail

ROOT=/root/dshamc
APK=$ROOT/apk
OUT=$ROOT/out
TD=$ROOT/tools/android
AJ=$TD/android-34/android.jar
R8=$TD/r8.jar
KS=$TD/tb-console.keystore
WORK=$OUT/apkwork
NAME=terminalbane-console-1.8.12.apk
AAPT2=${AAPT2:-/usr/bin/aapt2}

[ -f "$AJ" ] || AJ=$TD/android.jar
[ -f "$AJ" ] || { echo "❌ 缺 android.jar"; exit 1; }
[ -f "$R8" ] || { echo "❌ 缺 r8.jar（D8）"; exit 1; }
[ -x "$AAPT2" ] || { echo "❌ 缺 aapt2"; exit 1; }

echo "== android.jar: $AJ"
echo "== aapt2: $AAPT2 ｜ d8: $R8"

rm -rf "$WORK"
mkdir -p "$WORK"/{gen,classes,dex,pkg}

echo "== 1/7 编译资源"
"$AAPT2" compile --dir "$APK/res" -o "$WORK/res.zip"

# 版本号只由 apk/AndroidManifest.xml 决定（aapt2 link 的 --version-code/--version-name
# 只在清单"没有"对应属性时才注入；旧脚本写的 53/1.7.9 是死参数，且与清单不一致会误导）。
# 需要改版本时只改 AndroidManifest.xml 一个地方，verify-apk.py 会断言产物与清单一致。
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
find "$APK/src" "$WORK/gen" -name '*.java' > "$WORK/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -nowarn \
  -bootclasspath "$AJ" \
  -d "$WORK/classes" \
  @"$WORK/sources.txt"

echo "== 4/7 D8（dex）"
java -cp "$R8" com.android.tools.r8.D8 \
  --release \
  --min-api 21 \
  --lib "$AJ" \
  --output "$WORK/dex" \
  $(find "$WORK/classes" -name '*.class')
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
  keytool -genkeypair -v -keystore "$KS" -alias tbconsole \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass tbconsole -keypass tbconsole \
    -dname "CN=TerminalBane Console, OU=tb, O=tb, L=local, ST=local, C=CN" >/dev/null 2>&1
fi
jarsigner -keystore "$KS" -storepass tbconsole -keypass tbconsole \
  -sigalg SHA256withRSA -digestalg SHA-256 \
  -signedjar "$OUT/$NAME" "$WORK/pkg/unsigned.apk" tbconsole >/dev/null

echo "== 7/7 校验"
"$AAPT2" dump badging "$OUT/$NAME" | head -10
unzip -l "$OUT/$NAME" | grep -E "classes.dex|META-INF" | head -6
ls -l "$OUT/$NAME"
echo
echo "✅ 产物：$OUT/$NAME"
