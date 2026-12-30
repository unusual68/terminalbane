#!/usr/bin/env python3
"""APK 结构/契约校验（容器内可跑；不需要 Android 运行时）。

检查项（【修1025-APK】扩充，补上旧版盲区）：
  1) zip 里必须有 AndroidManifest.xml / classes.dex / resources.arsc / META-INF 签名(≥2 件)
  2) **版本一致性**：apk/AndroidManifest.xml 的 versionCode/versionName 必须与产物
     aapt2 badging 完全一致（旧版完全不校验版本 ⇒ 脚本写 53/1.7.9 也没人发现）
  3) manifest 的 package / minSdk / targetSdk / 关键权限
  4) **组件暴露面**：只允许 1 个 activity（MainActivity exported=true）+ 1 个 service
     （OverlayService exported=false）；不允许 receiver/provider；不允许 debuggable
  5) **v1 签名有效性**：jarsigner -verify 必须 `jar verified.`
  6) dex 反汇编（baksmali）后：关键类齐全（含新类 BridgeSign/GuardKeys/BridgeTrust）、
     协议串齐全（含 proto2 的 X-TB-Ts/X-TB-Sig/tb/agent-cmd），且没有引用 API21 不存在的符号
     （黑名单含旧版漏掉的 java.nio.file.Files，minSdk 21 上会 NoClassDefFoundError）
  7) 悬浮窗类型常量必须按版本分流（2038 / 2002 都要出现）

用法：python3 -B tools/verify-apk.py [apk路径]（缺省取 out/ 下最新的 console APK）
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "apk/AndroidManifest.xml"
TD = Path(os.environ.get("TB_ANDROID_TOOLS", ROOT / "third_party"))
# 【构建依赖补全 · 2026-12-13】baksmali 也随包携带（third_party/baksmali.jar，smali 2.5.2
#   + 依赖合并的可执行 jar）。旧默认只认 /usr/share/apktool/baksmali.jar ⇒ 校验整段 SKIP。
BAKSMALI = Path(os.environ.get("BAKSMALI")
                or (TD / "baksmali.jar" if (TD / "baksmali.jar").is_file()
                    else "/usr/share/apktool/baksmali.jar"))
# 【修1119】先认 AAPT2 环境变量（与 build-apk.sh 同口径）。旧写法只查 PATH，
#   于是"用 AAPT2=/path 构建成功、校验却挂"——同一套环境变量两套解释。
# 【2026-12-15 ARM64】与 build-apk.sh 一致优先走 build/aapt2-run.sh 统一入口
#   （x86_64 直跑包内二进制；aarch64 自动 qemu-x86_64）。
AAPT2_RUN = Path(__file__).resolve().parent / "aapt2-run.sh"
AAPT2 = (os.environ.get("AAPT2")
         or (str(AAPT2_RUN) if AAPT2_RUN.is_file() else None)
         or (str(TD / "aapt2") if (TD / "aapt2").is_file() else None)
         or shutil.which("aapt2") or "/usr/bin/aapt2")
JARSIGNER = shutil.which("jarsigner") or "jarsigner"
JAVA = shutil.which("java") or "java"

FAILS = []
# 【修1119】有"未校验项"时置真：缺 baksmali 之类，不能算通过也不能算失败
SKIPPED = []


def finish(skipped=False):
    """统一出口：0=全过；1=有 FAIL；3=有未校验项（不算过，但也别伪装成失败）。"""
    if skipped:
        SKIPPED.append("dex 类级检查")
    if FAILS:
        print("\n❌ APK 校验失败（%d 项）" % len(FAILS))
        return 1
    if SKIPPED:
        print("\n⚠️ APK 校验**未完成**：%s 未执行（PASS 项只覆盖包结构/清单/签名）"
              % "、".join(SKIPPED))
        return 3
    print("\nAPK_VERIFY_OK")
    return 0


def need(cond, msg):
    print(("  PASS " if cond else "  FAIL ") + msg)
    if not cond:
        FAILS.append(msg)


def pick_apk():
    if len(sys.argv) > 1:
        return Path(sys.argv[1])
    cands = sorted((ROOT / "out").glob("terminalbane-console-*.apk"),
                   key=lambda p: p.stat().st_mtime, reverse=True)
    return cands[0] if cands else ROOT / "out/terminalbane-console-1.8.10.apk"


def expected_version():
    text = MANIFEST.read_text(encoding="utf-8")
    code = re.search(r'android:versionCode="(\d+)"', text)
    name = re.search(r'android:versionName="([^"]+)"', text)
    return (code.group(1) if code else None), (name.group(1) if name else None)


def preflight() -> bool:
    """【修1119】外部工具缺失要给**人话**，不要甩 subprocess 的 traceback。"""
    ok = True
    if not (os.path.isabs(AAPT2) and Path(AAPT2).is_file()) and not shutil.which(AAPT2):
        print("❌ 缺 aapt2：%s\n   装 aapt2，或设 AAPT2=/path/to/aapt2（build-apk.sh 认同一个变量）" % AAPT2)
        ok = False
    if not (shutil.which(JAVA) or os.path.isabs(JAVA)):
        print("❌ 缺 java：%s" % JAVA)
        ok = False
    if not (shutil.which(JARSIGNER) or os.path.isabs(JARSIGNER)):
        print("❌ 缺 jarsigner：%s" % JARSIGNER)
        ok = False
    return ok


def main():
    if not preflight():
        return 2
    apk = pick_apk()
    if not apk.is_file():
        print("❌ 找不到 APK：" + str(apk))
        return 1
    print("== 校验产物：" + str(apk))

    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        dex = z.read("classes.dex")
        need("AndroidManifest.xml" in names, "有 AndroidManifest.xml")
        need("res/xml/network_security_config.xml" in names,
             "有 network_security_config（明文只放行回环）")
        need("resources.arsc" in names, "有 resources.arsc")
        need("classes.dex" in names, "有 classes.dex")
        sig = [n for n in names if n.startswith("META-INF/") and n.endswith((".SF", ".RSA", ".DSA"))]
        need(len(sig) >= 2, "有 v1 签名文件（%d 件）" % len(sig))
        need(len(dex) > 10240, "classes.dex 非空（%d B）" % len(dex))

    # ---- 版本一致性（清单 vs 产物）----
    want_code, want_name = expected_version()
    need(want_code is not None and want_name is not None,
         "源码清单能解析出 versionCode/versionName")
    badging = subprocess.run([AAPT2, "dump", "badging", str(apk)],
                             capture_output=True, text=True).stdout
    need("package: name='com.terminalbane.console'" in badging, "包名 com.terminalbane.console")
    if want_code and want_name:
        need(("versionCode='%s'" % want_code) in badging and ("versionName='%s'" % want_name) in badging,
             "产物版本 == 清单（%s / %s）" % (want_code, want_name))
    need(("sdkVersion:'21'" in badging) or ("minSdkVersion:'21'" in badging),
         "minSdk 21")  # aapt2 8.x 输出 minSdkVersion，旧 2.19 输出 sdkVersion
    need("targetSdkVersion:'28'" in badging, "targetSdk 28（走 legacy 存储）")
    for perm in ("INTERNET", "SYSTEM_ALERT_WINDOW", "FOREGROUND_SERVICE",
                 "WRITE_EXTERNAL_STORAGE", "POST_NOTIFICATIONS"):
        need("android.permission." + perm in badging, "权限 " + perm)
    need("launchable-activity: name='com.terminalbane.console.MainActivity'" in badging,
         "有启动 Activity")

    # ---- 组件暴露面 ----
    tree = subprocess.run([AAPT2, "dump", "xmltree", "--file", "AndroidManifest.xml", str(apk)],
                          capture_output=True, text=True).stdout
    need(tree.count("E: activity ") == 1, "只有 1 个 activity")
    need(tree.count("E: service ") == 1, "只有 1 个 service")
    need("E: receiver " not in tree, "没有 receiver")
    need("E: provider " not in tree, "没有 provider")
    need("debuggable" not in tree, "没有 android:debuggable")
    need("allowBackup(0x01010280)=false" in tree, "allowBackup=false")
    need("networkSecurityConfig" in tree, "manifest 引用 networkSecurityConfig")
    # 唯一 activity 必须 exported=true（LAUNCHER）；service 必须 exported=false
    act = tree[tree.index("E: activity "):tree.index("E: service ")] if "E: service " in tree else tree
    svc = tree[tree.index("E: service "):] if "E: service " in tree else ""
    need("exported(0x01010010)=true" in act, "MainActivity exported=true（LAUNCHER）")
    need("exported(0x01010010)=false" in svc, "OverlayService exported=false")

    # ---- v1 签名有效性 ----
    js = subprocess.run([JARSIGNER, "-verify", str(apk)], capture_output=True, text=True)
    need("jar verified." in (js.stdout + js.stderr), "v1 签名通过 jarsigner -verify")

    with tempfile.TemporaryDirectory() as td:
        td = Path(td)
        apk_copy = td / "a.apk"
        shutil.copy(apk, apk_copy)
        # 【修1119】baksmali 是**包外依赖**（不在 build-deps 里）。缺它时旧实现直接 return 1，
        #   看起来像"APK 不合格"，实际是"这一层根本没校验"。现在区分两种情况：
        #   缺 jar ⇒ 记为 SKIP 并在退出码里体现（退出码 3 = 有未校验项），不伪装成 PASS/FAIL。
        skipped = False
        if not BAKSMALI.is_file():
            print("  SKIP 缺 baksmali（%s）⇒ **dex 类级检查未执行**；"
                  "装上 apktool 或设 BAKSMALI=<baksmali.jar> 后重跑" % BAKSMALI)
            skipped = True
            smali = None
        else:
            subprocess.run([JAVA, "-jar", str(BAKSMALI), "d", str(apk_copy), "-o", str(td / "out")],
                           capture_output=True, text=True)
            smali = td / "out"
            if not smali.is_dir():
                print("  SKIP baksmali 反汇编失败（jar 在但跑不起来）⇒ dex 类级检查未执行")
                skipped = True
                smali = None
        if smali is None:
            return finish(skipped=True)
        files = {str(p.relative_to(smali)): p.read_text(encoding="utf-8", errors="ignore")
                 for p in smali.rglob("*.smali")}

        for cls in ("com/terminalbane/console/MainActivity.smali",
                    "com/terminalbane/console/OverlayService.smali",
                    "com/terminalbane/console/BridgeClient.smali",
                    "com/terminalbane/console/BridgeSign.smali",
                    "com/terminalbane/console/BridgeTrust.smali",
                    "com/terminalbane/console/BridgeReply.smali",
                    "com/terminalbane/console/GuardKeys.smali",
                    "com/terminalbane/console/FclInjector.smali",
                    "com/terminalbane/console/AgentProps.smali",
                    "com/terminalbane/console/LogReader.smali",
                    "com/terminalbane/console/NotifCompat.smali"):
            need(cls in files, "类 " + cls)
        need(len(files) >= 30, "dex 类数量 ≥30（实际 %d）" % len(files))

        all_smali = "\n".join(files.values())
        # 悬浮窗类型：2038 = TYPE_APPLICATION_OVERLAY（API26+），2002 = TYPE_PHONE（旧）
        need(("2038" in all_smali) or ("0x7f6" in all_smali),
             "悬浮窗用 TYPE_APPLICATION_OVERLAY(2038/0x7f6)")
        need(("2002" in all_smali) or ("0x7d2" in all_smali),
             "旧系统回退 TYPE_PHONE(2002/0x7d2)")
        # 桥协议字符串（proto2 写面签名 + agent-cmd）
        for token in ("/tb/ping", "/tb/state", "/tb/exec", "/tb/ledger", "X-TB-Token",
                      "X-TB-Ts", "X-TB-Sig", "/tb/agent-cmd", "/tb/toggle",
                      "X-TB-RTs", "X-TB-RSig", "toggleAllowed", "resp-sig-invalid"):
            need(token in all_smali, "协议串 " + token)
        # 注入参数字面量
        need("-javaagent:" in all_smali, "注入参数 -javaagent:")
        # 【修1031-APK】K5 footgun 防回归：APK 不得再引用私有 bridge-secret 覆盖
        #   （mod 读不到 APK 私有目录；provision 后会单方面换钥 ⇒ 写面 sigWarn/403 + 响应验签失败）
        need("bridge-secret" not in all_smali, "没有私有 bridge-secret 覆盖（K5 防自伤）")
        need("secretOverride" not in all_smali, "没有 secretOverride 残留")
        # API21 黑名单：这些是 API26+ 才有的类/方法，targetSdk 28 + minSdk 21 下出现即崩
        for bad in ("Ljava/nio/file/Paths;", "Ljava/nio/file/Files;",
                    "Ljava/time/Instant;", "Ljava/util/Optional;",
                    "Landroid/app/NotificationChannel;"):
            need(bad not in all_smali, "没有直接引用高版本 API：" + bad)

    return finish()


if __name__ == "__main__":
    sys.exit(main())
