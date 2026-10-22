#!/bin/bash
# 生产映射夹具对局：真 Forge 服务端 + reobf terminalbane jar + tb-fixture jar。
# 前置：integration-server 已用 Forge installer 装好（run.sh 存在）。
# 用法：bash tools/production-fixture.sh
set -euo pipefail
cd "$(dirname "$0")/.."

SERVER=integration-server
[ -x "$SERVER/run.sh" ] || { echo "❌ 缺 $SERVER/run.sh：先跑 java -jar forge-installer.jar --installServer"; exit 1; }
[ -f build-mod/build/reobfJar/output.jar ] || { echo "❌ 缺 reobf 产物：先跑 bash 构建/build-mod.sh"; exit 1; }
[ -f integration-fixture/build/libs/tb-fixture-1.0.0.jar ] || { echo "❌ 缺夹具 jar：先跑 (cd integration-fixture && gradle build)"; exit 1; }

mkdir -p "$SERVER/mods"
cp -f build-mod/build/reobfJar/output.jar "$SERVER/mods/terminalbane-1.0.0.jar"
cp -f integration-fixture/build/libs/tb-fixture-1.0.0.jar "$SERVER/mods/tb-fixture-1.0.0.jar"
rm -rf "$SERVER/world" "$SERVER/logs" "$SERVER/crash-reports" /tmp/tb-fixture-result.txt

( cd "$SERVER" && bash run.sh nogui > /tmp/tb-production-fixture.log 2>&1 ) || true

RES=/tmp/tb-fixture-result.txt
[ -f "$RES" ] || { echo "❌ 没拿到 $RES（看 /tmp/tb-production-fixture.log）"; exit 1; }
cat "$RES"

fail=0
check() { grep -q "$1" "$RES" || { echo "❌ 期望：$1"; fail=1; }; }
check 'execute_external_blocked=true'
check 'safe_suppressed=false'
check 'mixin_blocked_add=true'
check 'safe_mixin_allows_add=true'
if [ "$fail" -ne 0 ]; then echo "❌ 生产夹具断言失败"; exit 1; fi
echo "✅ 生产夹具通过：CallerGuard / safeMode / EntityAddGuardMixin 三链均符合预期"
