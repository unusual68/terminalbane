#!/bin/bash
# 【修626-BX】mixin 注入点 + @Shadow 字段审计：验证我方 56 个 mixin 的 109 个注入点/3 个 shadow 字段在目标类里真实存在。
# 治"SRG 名写错 ⇒ Mixin 只在运行时 warn ⇒ 功能静默失效"（历史事故：m_141965_ 应为 m_6771_）。
set -uo pipefail
cd "$(dirname "$0")/.."
SRG=/root/.gradle/caches/forge_gradle/mcp_repo/net/minecraft/joined/1.20.1-20230612.114412/joined-1.20.1-20230612.114412-srg.jar
FJ=/root/.gradle/caches/forge_gradle/maven_downloader/net/minecraftforge/forge/1.20.1-47.2.0/forge-1.20.1-47.2.0-userdev.jar
[ -f /tmp/asm.jar ] || { echo "  - ❌ 缺 /tmp/asm.jar（测试资产已入库到 测试资产/asm.jar，selfcheck 会先拷好；单独跑本脚本前请自行拷）"; exit 1; }
STAGE=/tmp/mixaudit
rm -rf "$STAGE"; mkdir -p "$STAGE/mixin" "$STAGE/client"
cp 源码/mod_src/com/terminalbane/mixin/*.java "$STAGE/mixin/" 2>/dev/null
cp 源码/mod_src/com/terminalbane/client/*Mixin*.java "$STAGE/client/" 2>/dev/null
cp 源码/mod_res/terminalbane.mixins.json "$STAGE/mixins.json"
javac --release 17 -encoding UTF-8 -cp /tmp/asm.jar -d /tmp/ltest/classes tests/MixinTargetAudit.java 2>/dev/null
java -Dfile.encoding=UTF-8 -cp /tmp/asm.jar:/tmp/ltest/classes com.terminalbane.agent.MixinTargetAudit \
     "$STAGE/mixins.json" "$STAGE/mixin" "$STAGE/client" "$SRG" "$FJ"
