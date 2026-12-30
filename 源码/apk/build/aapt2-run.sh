#!/usr/bin/env bash
# TerminalBane aapt2 统一入口（2026-12-15 增加 · ARM64 容器支持）
#
# 包内 apk/third_party/aapt2 是 Google 官方 build-tools 34.0.0 的 **linux-x86_64** 二进制
# （sha256 由 fetch-deps.sh 钉死）。在 aarch64 机器/容器上无法直接 exec，
# 这里在 aarch64 上自动改用 qemu-x86_64 透明执行（需要 qemu-user + amd64 运行库，见 README）。
#
# 用法：与 aapt2 完全相同，所有参数原样转发。
#       AAPT2=/path/to/本机原生aapt2 环境变量仍然优先（build-apk.sh / verify-apk.py 先认它）。
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
BIN=$HERE/../third_party/aapt2
if [ ! -f "$BIN" ]; then
  echo "❌ 包内 aapt2 不存在：$BIN（先跑 bash fetch-deps.sh）" >&2
  exit 1
fi
if [ ! -x "$BIN" ]; then
  # unzip 一般会还原可执行位；python zipfile 解包不会 ⇒ 这里兜底补上
  chmod +x "$BIN" 2>/dev/null || true
fi
if [ ! -x "$BIN" ]; then
  echo "❌ 包内 aapt2 不可执行：$BIN" >&2
  exit 1
fi
case "$(uname -m)" in
  x86_64|amd64)
    exec "$BIN" "$@"
    ;;
  aarch64|arm64)
    if command -v qemu-x86_64 >/dev/null 2>&1; then
      exec qemu-x86_64 "$BIN" "$@"
    fi
    echo "❌ 当前架构 $(uname -m)，包内 aapt2 只有 x86_64。" >&2
    echo "   方案一：apt-get install -y qemu-user 并补齐 amd64 运行库（README 的 ARM64 一节）" >&2
    echo "   方案二：AAPT2=/path/to/本机原生aapt2 指定原生工具" >&2
    exit 127
    ;;
  *)
    exec "$BIN" "$@"
    ;;
esac
