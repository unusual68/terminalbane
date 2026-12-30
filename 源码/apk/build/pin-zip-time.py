#!/usr/bin/env python3
"""【修1119】把 **zip/apk** 里所有条目时间钉死，保证同源两次构建 md5 一致。

本文件与 agent 侧的 build/pin-jar-time.py 是同一份逻辑（两个源码包各自独立，不跨包引用）。
在 jarsigner 之后调用：v1 签名摘要只覆盖条目**内容**，不覆盖 zip 时间戳，
所以无损重写时间戳不会破坏签名（构建脚本末尾会用 jarsigner -verify 自证）。

原 jar 场景说明：

背景：JDK17 的 `jar` 工具不支持 --date，且 **META-INF/ 与 META-INF/MANIFEST.MF**
两个条目强制用"当前时间"写入（实测只这两个条目在两次构建间变化）。
build-agent.sh 里 `_touch_jar` 只能改文件/目录 mtime，改不了 jar 工具写 manifest 的行为，
所以在打包后做一次无损重写：内容与顺序完全不变，只把 date_time 统一。
"""
import os
import sys
import zipfile

PIN = (2026, 1, 1, 0, 0, 0)


def main() -> int:
    if len(sys.argv) < 2:
        print("usage: pin-jar-time.py <jar>")
        return 2
    path = sys.argv[1]
    tmp = path + ".pintime"
    try:
        zin = zipfile.ZipFile(path, "r")
        zout = zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED)
        try:
            for info in zin.infolist():
                data = zin.read(info.filename)
                zi = zipfile.ZipInfo(info.filename, date_time=PIN)
                zi.compress_type = info.compress_type
                zi.external_attr = info.external_attr
                zi.internal_attr = info.internal_attr
                zi.create_system = info.create_system
                zout.writestr(zi, data)
        finally:
            zout.close()
            zin.close()
        os.replace(tmp, path)
        return 0
    except Exception as e:  # noqa: BLE001
        try:
            if os.path.exists(tmp):
                os.remove(tmp)
        except OSError:
            pass
        print("pin-jar-time failed: %s" % e)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
