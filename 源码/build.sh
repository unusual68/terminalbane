#!/bin/bash
# TerminalBane agent 构建 + 测试
cd /root/projects/tb_agent || exit 1

echo '==== 1. 编译 agent ===='
rm -rf build/classes build/testclasses build/edited build/jar
mkdir -p build/classes build/testclasses build/edited
javac --release 8 -encoding UTF-8 -cp '/storage/emulated/0/FCL/.minecraft/libraries/org/ow2/asm/asm/9.9.1/asm-9.9.1.jar' -d build/classes \
  src/com/terminalbane/agent/AgentLog.java \
  src/com/terminalbane/agent/AgentConfig.java \
  src/com/terminalbane/agent/TableSilence.java \
  src/com/terminalbane/agent/RenderSilence.java \
  src/com/terminalbane/agent/SealGate.java \
  src/com/terminalbane/agent/HeldExempt.java \
  src/com/terminalbane/agent/AntiPurge.java \
  src/com/terminalbane/agent/ThreadGuard.java \
  src/com/terminalbane/agent/TickWatchdog.java \
  src/com/terminalbane/agent/Neutralizer.java \
  src/com/terminalbane/agent/CounterLevel.java \
  src/com/terminalbane/agent/ServiceWatch.java \
  src/com/terminalbane/agent/ReflectSentry.java \
  src/com/terminalbane/agent/JvmtiProbe.java \
  src/com/terminalbane/agent/PremainGuard.java \
  src/com/terminalbane/agent/BootLedger.java \
  src/com/terminalbane/agent/BootQuiet.java \
  src/com/terminalbane/agent/LwjglFrameFixer.java \
  src/com/terminalbane/agent/BootStallDump.java \
  src/com/terminalbane/agent/StallRescue.java \
  src/com/terminalbane/agent/ThreadMask.java \
  src/com/terminalbane/agent/LogNoiseFilter.java \
  src/com/terminalbane/agent/HbReviver.java \
  src/com/terminalbane/agent/StormGate.java \
  src/com/terminalbane/agent/ModuleWatch.java \
  src/com/terminalbane/agent/SealReassert.java \
  src/com/terminalbane/agent/LoadShed.java \
  src/com/terminalbane/agent/SealVerify.java \
  src/com/terminalbane/agent/TrustedClock.java \
  src/com/terminalbane/agent/CoremodRegistry.java \
  src/com/terminalbane/agent/SuperShape.java \
  src/com/terminalbane/agent/TakeoverReverse.java \
  src/com/terminalbane/agent/ByteSelfProof.java \
  src/com/terminalbane/agent/AgentStrings.java \
  src/com/terminalbane/agent/Suspects.java \
  src/com/terminalbane/agent/RenderChainAudit.java \
  src/com/terminalbane/agent/RenderChainSeal.java \
  src/com/terminalbane/agent/NativeFormAudit.java \
  src/com/terminalbane/agent/BootHeal.java \
  src/com/terminalbane/agent/FfmDowngrade.java \
  src/com/terminalbane/agent/SelfLedger.java \
  src/com/terminalbane/agent/JarFingerprint.java \
  src/com/terminalbane/agent/HiddenClassAudit.java \
  src/com/terminalbane/agent/AllReturnShape.java \
  src/com/terminalbane/agent/DrillTargets.java \
  src/com/terminalbane/agent/ChurnGuard.java \
  src/com/terminalbane/agent/InjectorFingerprint.java \
  src/com/terminalbane/agent/LoopSentinel.java \
  src/com/terminalbane/agent/LoopWeaver.java \
  src/com/terminalbane/agent/FreezeLink.java \
  src/com/terminalbane/agent/OppLoopWatch.java \
  src/com/terminalbane/agent/TransformerProxy.java \
  src/com/terminalbane/agent/InjectAttribution.java \
  src/com/terminalbane/agent/PatcherSilence.java \
  src/com/terminalbane/agent/BridgePrecheck.java \
src/com/terminalbane/agent/LateSweep.java \
src/com/terminalbane/agent/PurgeSilence.java \
 src/com/terminalbane/agent/JvmArgAudit.java \
  src/com/terminalbane/agent/RebuildSilence.java \
  src/com/terminalbane/agent/OwnerWhitelist.java \
  src/com/terminalbane/agent/RulesDigest.java \
  src/com/terminalbane/agent/CallFix.java \
  src/com/terminalbane/agent/Hooks.java \
  src/com/terminalbane/agent/BytecodeEditor.java \
  src/com/terminalbane/agent/LoopBreaker.java \
  src/com/terminalbane/agent/ReflectGuard.java \
  src/com/terminalbane/agent/VanillaAudit.java \
  src/com/terminalbane/agent/BaneTransformer.java \
  src/com/terminalbane/agent/TransformerEvictor.java \
  src/com/terminalbane/agent/TBAgent.java \
  src/com/terminalbane/agent/Heartbeat.java \
  src/com/terminalbane/agent/Integrity.java \
  src/com/terminalbane/agent/NativeAudit.java \
  src/com/terminalbane/agent/ClassOrigin.java \
  src/com/terminalbane/agent/DynamicAudit.java \
  src/com/terminalbane/agent/MixinShapeAudit.java \
  src/com/terminalbane/agent/BootstrapDistrust.java \
  src/com/terminalbane/agent/LifeSourceTargets.java \
  src/com/terminalbane/agent/ProbeAudit.java \
  src/com/terminalbane/agent/NativeGuard.java \
  src/com/terminalbane/agent/OverwriteSeal.java \
  src/com/terminalbane/agent/StateDir.java \
  src/com/terminalbane/agent/ErrWatch.java \
  src/com/terminalbane/agent/UnregisterAudit.java \
  src/com/terminalbane/agent/TBKey.java \
  src/com/terminalbane/agent/OursOnly.java \
  src/com/terminalbane/agent/GuardDog.java \
  src/com/terminalbane/agent/Tripwire.java \
  src/com/terminalbane/agent/JarPin.java \
  src/com/terminalbane/agent/SelfJump.java \
  src/com/terminalbane/agent/LastGasp.java \
  src/com/terminalbane/agent/InjectSweep.java \
  src/com/terminalbane/agent/OffsetProbe.java \
  src/com/terminalbane/agent/SelfAttach.java \
  src/com/terminalbane/agent/PathTrace.java \
  src/com/terminalbane/agent/KeepAlive.java \
  src/com/terminalbane/agent/LaunchPipeGuard.java 2>&1 | tee /tmp/tb_agent_javac.log
rc=${PIPESTATUS[0]}
# 【车45AH · 铁律15】构建必须查错误数：rc≠0 **或** 日志里出现 'error:' ⇒ 立即中止，绝不打包
#  （45AD 惊魂：javac 报了 1 个错却照样打包装机 ⇒ 错版 agent 缺类不可用）
if [ $rc -ne 0 ]; then echo "AGENT 编译失败（rc=$rc）"; exit 1; fi
ERRS=$(grep -c 'error:' /tmp/tb_agent_javac.log || true)
if [ "$ERRS" != "0" ]; then
  echo "!!! AGENT 编译有 $ERRS 个错误 ⇒ 中止且不打包（铁律15）"
  grep 'error:' /tmp/tb_agent_javac.log | head -20
  exit 1
fi

echo '==== 2. 编译测试 ===='
javac --release 8 -encoding UTF-8 -d build/classes /root/projects/terminalbane/src/main/java/com/terminalbane/core/BaneModRegistry.java /root/projects/terminalbane/src/main/java/com/terminalbane/core/HookBridge.java /root/projects/terminalbane/src/main/java/com/terminalbane/core/NativeProbe.java
javac --release 17 -encoding UTF-8 -cp build/classes -d build/classes /root/projects/terminalbane/src/main/java/com/terminalbane/core/HookBridge165.java
rc=$?
if [ $rc -ne 0 ]; then echo 'HookBridge165 编译失败'; exit 1; fi
javac --release 8 -encoding UTF-8 -d build/testclasses test/EvilBot.java test/SvcBot.java
rc=$?
if [ $rc -ne 0 ]; then echo 'EvilBot 编译失败'; exit 1; fi
echo '==== 2b. 编译修18 测试替身（dx2d 覆盖层 + 被注入方）===='
javac --release 8 -encoding UTF-8 -d build/testclasses test/stub/com/wzz/api/dx2d/OverlayRenderer.java test/OverlayCaller.java test/stub/com/wzz/api/ClassBytecodeRestorer.java test/stub/com/wzz/api/RestoreSnoop.java test/stub/com/wzz/api/WzzNative.java test/WzzCaller.java test/NioCaller.java test/PoolSnoop.java test/PoolTask.java test/ThreadSnoop.java test/ReflSnoop.java test/NioSnoop2.java test/UrlSnoop.java test/DefSnoop.java test/ScanSnoop.java test/LoadSnoop.java test/NioSnoop3.java test/TpeSnoop.java test/FindSnoop.java test/OurProbe.java test/UnrefSnoop.java test/ClassLitSnoop.java test/stub2/com/terminalbane/fake/FakeGuard.java
rc=$?
if [ $rc -ne 0 ]; then echo '修18 测试替身编译失败'; exit 1; fi
javac --release 17 -encoding UTF-8 -d build/testclasses test/ExecSnoop.java test/HiddenCaller.java test/HiddenDataCaller.java test/InvSnoop.java test/HandleSnoop.java test/TankSnoop.java test/CtorSnoop.java test/OwnSnoop.java test/CtorLitSnoop.java test/MiniPlz2.java
rc=$?
if [ $rc -ne 0 ]; then echo '修165 替身编译失败'; exit 1; fi
javac --release 8 -encoding UTF-8 -cp build/classes -d build/classes test/TestRunner.java test/RealJarTest.java
rc=$?
if [ $rc -ne 0 ]; then echo '测试编译失败'; exit 1; fi
echo '==== 2c. 编译审计工具（ScanAllYA / ScanYA22 / ScanOne / ScanCallFixes）===='
javac --release 8 -encoding UTF-8 -cp build/classes -d build/classes \
  test/ScanAllYA.java test/ScanYA22.java test/ScanOne.java test/ScanCallFixes.java
rc=$?
if [ $rc -ne 0 ]; then echo '审计工具编译失败'; exit 1; fi

echo '==== 2d. 并入 ASM 核心类（修477 帧救援用）===='
unzip -oq '/storage/emulated/0/FCL/.minecraft/libraries/org/ow2/asm/asm/9.9.1/asm-9.9.1.jar' 'org/objectweb/asm/*' -d build/classes
echo '==== 3. 打包 agent jar ===='
printf 'Manifest-Version: 1.0\nPremain-Class: com.terminalbane.agent.TBAgent\nAgent-Class: com.terminalbane.agent.TBAgent\nCan-Retransform-Classes: true\nCan-Redefine-Classes: true\nImplementation-Title: TerminalBane-Agent\nImplementation-Version: 1.0.0\n' > build/manifest.txt
mkdir -p build/jar
jar cfm build/jar/terminalbane-agent.jar build/manifest.txt -C build/classes com -C build/classes org
ls -l build/jar/terminalbane-agent.jar
md5sum build/jar/terminalbane-agent.jar

echo '==== 4. 单元测试 ===='
# 【修469 · 车6】单元测试必须关掉「启动期静默门」：测试 JVM 里没有游戏类标记/就绪文件，
# BootQuiet 会一直静默 ⇒ BaneTransformer.transform 直接放行 ⇒ 改写类相关用例全假失败。
export JAVA_TOOL_OPTIONS=-Dtb.bootQuiet=0
java -Dtb.logFile=build/test-agent.log -cp build/classes TestRunner
echo "unit_rc=$?"

echo '==== 4b. 修159~165 专项（封印/反旁路/军火库/防伪装/挖掘/能拦则拦）===='
javac --release 8 -encoding UTF-8 -cp build/classes -d build/classes test/TestFix159.java test/TestFix160.java test/TestFix161.java test/TestFix162.java test/TestFix163.java test/TestFix166.java test/TestFix167.java test/TestFix168.java test/TestFix169.java test/TestFix170.java test/TestFix172.java test/TestFix173.java test/TestFix174.java test/TestFix177.java test/TestFix178.java test/TestFix180.java test/TestFix181.java test/TestFix182.java test/TestFix197.java
rc=$?
if [ $rc -ne 0 ]; then echo '修159/160 测试编译失败'; exit 1; fi
javac --release 17 -encoding UTF-8 -cp build/classes -d build/classes test/TestFix165.java test/TestFix175.java test/TestFix176.java
rc=$?
if [ $rc -ne 0 ]; then echo '修165 测试编译失败'; exit 1; fi
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix159
echo "fix159_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix160
echo "fix160_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix161
echo "fix161_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix162
echo "fix162_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix163
echo "fix163_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix165
echo "fix165_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix166
echo "fix166_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix167
echo "fix167_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix168
echo "fix168_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix169
echo "fix169_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix170
echo "fix170_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix172
echo "fix172_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix173
echo "fix173_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix174
echo "fix174_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix175
echo "fix175_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix176
echo "fix176_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix177
echo "fix177_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix178
echo "fix178_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix180
echo "fix180_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix181
echo "fix181_rc=$?"
cp -f build/test-cfg179_none.properties build/test-cfg182_none.properties
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix182
echo "fix182_rc=$?"
java -Dtb.logFile=build/test-agent.log -cp build/classes:build/testclasses TestFix197
echo "fix197_rc=$?"

echo '==== 5. 真实 jar 批量处理 ===='
java -Dtb.logFile=build/test-agent.log -cp build/classes RealJarTest
echo "real_rc=$?"

echo '==== 6. javap 结构校验（抽样 120 个输出类）===='
find build/real_out -name '*.class' 2>/dev/null | head -120 > /tmp/tb_javap_list.txt
cnt=0
bad=0
while read -r f; do
  cnt=$((cnt + 1))
  if ! javap -v "$f" > /dev/null 2>/tmp/tb_jerr.txt; then
    # 【第32轮修170】偶发误报防护：重试一次再判定
    if ! javap -v "$f" > /dev/null 2>/tmp/tb_jerr.txt; then
      bad=$((bad + 1))
      echo "BAD: $f"
      head -3 /tmp/tb_jerr.txt
    fi
  fi
done < /tmp/tb_javap_list.txt
echo "javap 校验: 共 $cnt 个, 失败 $bad 个"
echo '==== DONE ===='