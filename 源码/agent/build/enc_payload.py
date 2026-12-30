#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""【P2-11】把关键类编译产物加密成 jar 内资源，并移除明文 .class。

用法：enc_payload.py <classes_dir> <enc-list.txt>

密文写到 <classes_dir>/com/terminalbane/enc/e<idx>.enc；
算法必须与 agent/agent/EncPayload.java 的 decrypt() 一致：
    enc[i] = data[i] ^ KEY[(i + idx * 7) % len(KEY)] ^ ((idx * 0x3B + 0xA5) & 0xFF)
"""
import os
import sys

KEY = bytes([
    0x5D, 0xA3, 0x17, 0xE9,
    0x6B, 0x2F, 0xC4, 0x8E,
    0x39, 0xF1, 0x74, 0xA8,
    0x0E, 0xB6, 0xD2, 0x4C
])


def encrypt(data: bytes, idx: int) -> bytes:
    out = bytearray(len(data))
    mask = (idx * 0x3B + 0xA5) & 0xFF
    for i, b in enumerate(data):
        out[i] = b ^ KEY[(i + idx * 7) % len(KEY)] ^ mask
    return bytes(out)


def main() -> int:
    if len(sys.argv) < 3:
        print("用法: enc_payload.py <classes_dir> <enc-list.txt>")
        return 2
    classes_dir = sys.argv[1]
    list_file = sys.argv[2]
    try:
        names = []
        with open(list_file, encoding="utf-8") as f:
            for line in f:
                s = line.strip()
                if s and not s.startswith("#"):
                    names.append(s)
        if not names:
            print("❌ 加密清单为空：" + list_file)
            return 1
        out_dir = os.path.join(classes_dir, "com", "terminalbane", "enc")
        os.makedirs(out_dir, exist_ok=True)
        total = 0
        for idx, cn in enumerate(names):
            src = os.path.join(classes_dir, cn.replace(".", os.sep) + ".class")
            if not os.path.isfile(src):
                print("❌ 找不到类文件：" + src)
                return 1
            with open(src, "rb") as f:
                data = f.read()
            if len(data) < 8 or data[:4] != b"\xca\xfe\xba\xbe":
                print("❌ 不是合法 class 文件：" + src)
                return 1
            enc = encrypt(data, idx)
            dst = os.path.join(out_dir, "e%d.enc" % idx)
            with open(dst, "wb") as f:
                f.write(enc)
            os.remove(src)
            print("  · 加密类载荷 e%d.enc ← %s（%d B）" % (idx, cn, len(data)))
            total += len(data)
        print("== P2-11 加密载荷：%d 类已加密（明文类文件已移除，明文合计 %d B）" % (len(names), total))
        return 0
    except Exception as e:
        print("❌ 加密载荷失败：" + repr(e))
        return 1


if __name__ == "__main__":
    sys.exit(main())
