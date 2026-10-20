#!/usr/bin/env python3
"""把 Android 设备上的文本文件完整搬进容器。

背景：容器对 /sdcard 的视图是 DSHA 过滤挂载，open() 一律 EACCES；
只有设备 shell 能被信任地读设备文件，但它 ① 单次输出上限约 256KB，
② 会把输出按 UTF-8 解码（二进制会被替换字符毁掉，所以本工具只用于文本）。

做法：用允许的 `tail -c +偏移` 分片取，逐片对齐 UTF-8 边界，最后按 stat 的字节数校验。

用法：python3 pull_device_text.py <设备路径> <本地路径>
"""
import re
import subprocess
import sys

DEV = "/root/dsh-bin/adb-shell"
CHUNK = 150_000
MARKER = b"\n[EXIT=0]\n"


def dev(args: str) -> bytes:
    r = subprocess.run([DEV, args], capture_output=True)
    out = r.stdout
    if out.endswith(MARKER):
        out = out[: -len(MARKER)]
    return out


def remote_size(path: str) -> int:
    out = dev(f"stat -c %s {path}").decode("utf-8", "replace")
    m = re.search(r"\d+", out)
    if not m:
        raise SystemExit(f"拿不到远端大小：{out!r}")
    return int(m.group())


def pull(remote: str, local: str) -> int:
    expected = remote_size(remote)
    data = bytearray()
    offset = 1
    rounds = 0
    while len(data) < expected and rounds < 200:
        rounds += 1
        out = dev(f"tail -c +{offset} {remote}")
        if not out:
            break
        piece = out[:CHUNK]
        for trim in range(4):  # 对齐 UTF-8 边界
            try:
                piece[: len(piece) - trim].decode("utf-8")
                piece = piece[: len(piece) - trim]
                break
            except UnicodeDecodeError:
                continue
        data += piece
        offset += len(piece)
    open(local, "wb").write(bytes(data))
    ok = len(data) == expected
    print(f"{'OK ' if ok else 'BAD'} {local}: {len(data)}/{expected} bytes, {rounds} 片")
    return 0 if ok else 1


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    sys.exit(pull(sys.argv[1], sys.argv[2]))
