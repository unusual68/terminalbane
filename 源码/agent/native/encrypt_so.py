#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""【修1293】把 native 桥 .so 做一层轻量载荷加密（XOR），jar 里只放 .enc。

为什么：.so 直接放 jar 里，对手 `unzip -p ... | strings` 就能看到 JNI 符号名/字符串
（等于把"我们用原生 CFLH 抓对手类字节"这件事直接告诉对方）。加密后至少要先知道密钥才能看。

密钥必须和 Java 侧 NativeBridge.KEY 一致；这里只是"提高阅读成本"，不是密码学级别。
"""
import sys

KEY = bytes([0x3B, 0x91, 0x6E, 0xC4, 0x27, 0xDA, 0x58, 0xF3,
             0x0C, 0x76, 0xB5, 0x4A, 0xE9, 0x13, 0x8D, 0x62])


def xor(data: bytes) -> bytes:
    out = bytearray(len(data))
    for i, b in enumerate(data):
        out[i] = b ^ KEY[i % len(KEY)]
    return bytes(out)


def main() -> int:
    if len(sys.argv) < 3:
        print("用法: encrypt_so.py <in.so> <out.enc>")
        return 2
    src = open(sys.argv[1], "rb").read()
    if len(src) < 1024 or src[:4] != b"\x7fELF":
        print("❌ 输入不是 ELF: " + sys.argv[1])
        return 1
    enc = xor(src)
    open(sys.argv[2], "wb").write(enc)
    print("  · 载荷加密: %s (%d B) → %s (%d B)" % (sys.argv[1], len(src), sys.argv[2], len(enc)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
