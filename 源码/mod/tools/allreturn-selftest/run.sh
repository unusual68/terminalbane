#!/usr/bin/env bash
# 「全返回」离线自测：不需要启动游戏、不需要 MC/Forge 依赖，只读已编译的 mod 类。
#
#   前置：先跑过一次 mod 构建（build-mod/build/classes/java/main 里有 com/terminalbane/core）
#   用法：bash tools/allreturn-selftest/run.sh
#   覆盖：strip 后是否合法且哑火 / silence↔unsilence 是否成对 / 字段布局闸是否 fail-closed /
#         KlassPtr：MethodHandle 快速路径、对象头宽度探针、严格降级 vs 恢复方向布局闸
set -euo pipefail

HERE=$(cd "$(dirname "$0")" && pwd)
MOD=$(cd "$HERE/../.." && pwd)
CLASSES=${TB_CLASSES:-$MOD/build-mod/build/classes/java/main}

if [ ! -d "$CLASSES/com/terminalbane/core" ]; then
  echo "❌ 缺编译产物：$CLASSES/com/terminalbane/core"
  echo "   先跑一次 mod 构建（bash build-mod.sh），或用 TB_CLASSES=<classes 目录> 指定。"
  exit 2
fi

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

export LANG=C.UTF-8
export LC_ALL=C.UTF-8
javac -encoding UTF-8 -d "$TMP/v1" "$HERE/src-v1/demo/"*.java
javac -encoding UTF-8 -d "$TMP/v2" "$HERE/src-v2/demo/"*.java
javac -encoding UTF-8 -d "$TMP/test" "$HERE/SelfTest.java"
# 空壳只为一个用途：getMethod() 解析 AllReturn 的全部签名时会碰到 MC 类型（自测不执行那条路径）
# 注意：本工程路径带空格 ⇒ 用数组传文件，不能裸 $(find)
mapfile -d '' STUB_FILES < <(find "$HERE/stubs" -name "*.java" -print0)
javac -encoding UTF-8 -d "$TMP/stubs" "${STUB_FILES[@]}"

# 路径里可能带中文（本工程就是），固定 jnu 编码，否则参数会被截成 '?'
java -Dsun.jnu.encoding=UTF-8 -Dfile.encoding=UTF-8 -cp "$TMP/test:$TMP/stubs" \
  SelfTest "$CLASSES" "$TMP/v1" "$TMP/v2"
