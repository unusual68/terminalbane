#!/bin/bash
# 一键自检：改完代码先跑这个（引号预检 → 编 agent → 编 mod → 自伤回归）
set -o pipefail
cd "$(dirname "$0")/.."
# ── 【修626-CS14】测试资产准备：**缺资产 = 失败**（不再静默跳过）────────────────
#   历史：④e 依赖 /tmp/mods/x.jar（临时文件）、⑥ 依赖 /tmp/asm.jar ⇒ 资产没了就 exit 0 跳过，
#   自检照样"全绿"。现在资产入库到 测试资产/，每次自检从那里拷到 /tmp（JVM 不吃中文路径）。
mkdir -p /tmp/mods
for pair in "fsb.jar:/tmp/fsb.jar" "asm.jar:/tmp/asm.jar" "mods-x.jar:/tmp/mods/x.jar"; do
  src="测试资产/${pair%%:*}"; dst="${pair##*:}"
  if [ ! -f "$src" ]; then
    echo "❌ 缺测试资产 $src ⇒ 回归会被跳过（这是不允许的：跳过=假绿）。请把它放进 测试资产/。"
    exit 1
  fi
  cp -f "$src" "$dst"
done

# ── 【接手轮 · 2026-10-15】测试态隔离：**单测绝不写手机上的取证文件** ─────────────
#   事故：容器把 /storage/emulated/0 以 rw 挂进来，而 AgentLog/ActionLedger 默认就写那里
#   ⇒ 自检的噪声行（自伤测试噪声行 / (test) / 拿真 LivingEntity 造的假封印）混进实机日志与台账，
#   且单测用的类名与真对手一字不差 ⇒ 内容上不可区分，已造成一条归档定因站在污染证据上
#   （见 交接材料/事故-证据污染-容器自检写进设备取证文件.md）。
#   两道保险：①这里显式传参 ②AgentLog/ActionLedger 的 TestMode 兜底（带 tb.test 就强制改道 /tmp）。
export TB_TEST=1
TB_ISO="-Dtb.test=1 -Dtb.logFile=/tmp/tb-test/FCL/terminalbane-agent.log -Dtb.ledgerDir=/tmp/tb-test/FCL"
mkdir -p /tmp/tb-test/FCL
echo "════ ⓪ 测试态隔离已装（TB_TEST=1 ⇒ 取证输出改道 /tmp/tb-test）════"
python3 tools/pollution-audit.py --snapshot

echo "════ ① 引号预检（我踩过 7 次的坑）════"
python3 tools/check-quotes.py $(find 源码 -name '*.java') | tail -1 || { echo "❌ 引号词法预检失败 ⇒ 看上面"; exit 1; }
echo "════ ①b 描述符/死分支预检（治"静默失效的保护条件"）════"
python3 tools/scan-descriptor.py | tail -1 || { echo "❌ 描述符预检失败 ⇒ 看上面"; exit 1; }
echo "════ ①b2 资源影子冲突（治「改了 A 目录、构建却用 B 目录」：修641）════"
python3 tools/asset-conflict-audit.py | tail -3 || { echo "❌ 资源目录里有同名不同内容的文件，或注册了不存在的着色器 ⇒ 见上面明细（修法见 tools/asset-conflict-audit.py 顶部注释）"; exit 1; }
echo "════ ①c 默认值一致性预检（字段默认 vs 模板写出）════"
python3 tools/check-defaults.py | tail -1 || { echo "❌ 默认值不一致 ⇒ 新配置会把危险默认写回去"; exit 1; }
echo "════ ①f 裸空 catch 门禁（治「防线没生效但一声不响」：新增静默吞异常直接拦）════"
python3 tools/catch-audit.py | tail -1 || { echo "❌ 新增了裸空 catch ⇒ 请在空体里写理由注释，或在提交说明里解释后跑 --update"; exit 1; }
echo "════ ①d 代码地图一致性（docs/40 由 tools/gen-codemap.py 生成）════"
python3 tools/gen-codemap.py --check | tail -1 || { echo "❌ docs/40-代码地图.md 与源码不一致 ⇒ 跑 python3 tools/gen-codemap.py 重新生成（别手改）"; exit 1; }
echo "════ ①e 危险开关清单一致性（docs/20 由 tools/gen-dangerous.py 生成）════"
python3 tools/gen-dangerous.py --check | tail -1 || { echo "❌ docs/20-危险开关清单.md 与实机配置/代码默认不一致 ⇒ 跑 python3 tools/gen-dangerous.py 重新生成（注意：手写正文会被原样保留）"; exit 1; }
echo "════ ①t 复杂度棘轮（键跨度 / 单文件规模 / 空 catch，只许变好不许变差）════"
python3 tools/complexity-report.py --check | tail -4 || { echo "❌ 复杂度比基线变差（最大文件变大 / 键跨度中位上升 / 空 catch 增加）⇒ 拆或者加 SilentWatch，别靠注释凑数"; exit 1; }
echo "════ ①s 仓库卫生（大文件/二进制入库；只提示，不判红）════"
python3 tools/repo-hygiene.py | tail -6
echo "════ ①r CHANGELOG 段落 ↔ tag 对齐（治"回滚到 CRxx"无法执行）════"
python3 tools/tag-align.py | tail -3 || { echo "❌ 有 CHANGELOG 段落没有对应 tag ⇒ git tag <CR号> <该段提交>，或在 tools/tag-align-ignore.txt 写理由"; exit 1; }
echo "════ ①q 手写文档点名的键必须真的存在（docs/21·45·70，治"改了不生效"的文档成因）════"
python3 tools/doc-key-audit.py | tail -1 || { echo "❌ 文档点名了源码里查无此名的键 ⇒ 改文档，或在 tools/doc-key-allowlist.txt 写理由（别放宽正则）"; exit 1; }
echo "════ ①p 声称核查（CHANGELOG 里"已修"的话，拿最新一局实机日志对账）════"
python3 tools/verify-claims.py --selftest | tail -1 || { echo "❌ verify-claims 自身解析口径坏了"; exit 1; }
python3 tools/verify-claims.py | tail -12
echo "════ ①v 经验账本体检（治「教训写了没人看 / 写着写着散了」：修637）════"
python3 tools/lessons-audit.py --gate | tail -1 || { echo "❌ 经验与教训.md 结构坏了（编号重复 / 索引与正文不一致 / 某条没有出处）⇒ 跑 python3 tools/lessons-audit.py 看明细"; exit 1; }
echo "════ ①u 禁封名单 SRG 体检（治「铁律常量写错 ⇒ 静默失效」：修634）════"
python3 tools/seal-shield-audit.py --gate | tail -1 || { echo "❌ SealShield 禁封名单里的 SRG 名与映射表不符 ⇒ 那一项的铁律当前是失效的（跑 python3 tools/seal-shield-audit.py 看明细）"; exit 1; }
echo "════ ①o Mixin 清单一致性（docs/50 / docs/60 由 gen-mixin-*.py 生成）════"
python3 tools/gen-mixin-doc.py --check | tail -1 || { echo "❌ docs/50-Mixin 分类清单.md 与源码不一致（新加 mixin 忘了重生成）⇒ 跑 python3 tools/gen-mixin-doc.py"; exit 1; }
python3 tools/gen-mixin-targets.py --check | tail -1 || { echo "❌ docs/60-Mixin 目标与配对表.md 与源码不一致 ⇒ 跑 python3 tools/gen-mixin-targets.py"; exit 1; }
echo "════ ①n 配置键总表一致性（docs/30 由 tools/gen-config-doc.py 生成）════"
python3 tools/gen-config-doc.py --check | tail -1 || { echo "❌ docs/30-配置键总表.md 与源码不一致（拆文件后字面量搬家，扫描源也要跟着改）⇒ 跑 python3 tools/gen-config-doc.py 重新生成（别手改）"; exit 1; }
echo "════ ①g 安全模式解析一致性（marker / 系统属性；治“半安全模式”）════"
rm -rf /tmp/smtest && mkdir -p /tmp/smtest/src/com/terminalbane/core /tmp/smtest/classes
cp 源码/mod_src/com/terminalbane/core/SafeMode.java /tmp/smtest/src/com/terminalbane/core/
cp tests/TestSafeMode.java /tmp/smtest/src/com/terminalbane/core/
javac --release 8 -encoding UTF-8 -d /tmp/smtest/classes /tmp/smtest/src/com/terminalbane/core/*.java 2>/dev/null || { echo "❌ SafeMode/TestSafeMode 编译失败"; exit 1; }
java -Dfile.encoding=UTF-8 -cp /tmp/smtest/classes com.terminalbane.core.TestSafeMode | tail -2 || { echo "❌ 安全模式 marker/系统属性解析回归失败"; exit 1; }
echo "════ ①k HMB 写血方向性放行（治「按包名前缀全放」＝把秒杀钥匙给对手）════"
rm -rf /tmp/phwtest && mkdir -p /tmp/phwtest/src/com/terminalbane/core /tmp/phwtest/classes
cp 源码/mod_src/com/terminalbane/core/PlayerHealthWrite.java /tmp/phwtest/src/com/terminalbane/core/
cp tests/TestPlayerHealthWrite.java /tmp/phwtest/src/com/terminalbane/core/
javac --release 8 -encoding UTF-8 -d /tmp/phwtest/classes /tmp/phwtest/src/com/terminalbane/core/*.java 2>/dev/null || { echo "❌ PlayerHealthWrite/TestPlayerHealthWrite 编译失败"; exit 1; }
java -Dfile.encoding=UTF-8 -cp /tmp/phwtest/classes com.terminalbane.core.TestPlayerHealthWrite | tail -2 || { echo "❌ HMB 写血方向性放行回归失败（伪装类 setHealth(0) 会漏过）"; exit 1; }
echo "════ ①l 静默异常带因门禁（治「只知道某个桶抛了 439 次、不知道抛什么」）════"
python3 tools/silent-attr-audit.py | tail -3 || { echo "❌ catch 里的 SilentWatch.count 没带异常 ⇒ 实机只能看桶名，无法定因"; exit 1; }
echo "════ ①m 会话报告口径（一条命令出结论，不靠人 grep 三份日志）════"
python3 tools/session-report.py --selftest | tail -2 || { echo "❌ session-report 解析口径坏了（实机会报错数字）"; exit 1; }
echo "════ ①h 模式闸覆盖（会改世界/实体/背包/战斗的入口必须先过 ModeGate）════"
python3 tools/handler-gate-audit.py || { echo "❌ 模式闸覆盖不足 ⇒ 会改世界的入口在 safeMode/labMode 下仍会动手；看上面列出的入口"; exit 1; }
echo "════ ①i 行为型 mixin 运行期闸门（每个 cancel/setReturnValue handler 必须有 safeMode/labMode 闸）════"
python3 tools/mixin-gate-audit.py || { echo "❌ 有行为型 handler 缺运行期闸门 ⇒ 运行中切 safeMode 仍会动手；给 handler 加 MixinGate.allow"; exit 1; }
echo "════ ② 编译 agent ════"
bash 构建/build-agent.sh 2>&1 | tail -2 || { echo "❌ agent 编译失败 ⇒ 看 out/javac.log"; exit 1; }
echo "════ ③ 编译 mod ════"
bash 构建/build-mod.sh 2>&1 | tail -2 || { echo "❌ mod 编译失败 ⇒ 看 out/mod-gradle.log"; exit 1; }
echo "# 【审查 P1-5】编译前清空测试 class 目录，防「旧 .class 假装绿」"
rm -rf /tmp/ltest/classes
mkdir -p /tmp/ltest/classes
echo "════ ④ 自伤回归（离线，覆盖我们亲手踩过的 7 类崩溃）════"
SRG=/root/.gradle/caches/forge_gradle/mcp_repo/net/minecraft/joined/1.20.1-20230612.114412/joined-1.20.1-20230612.114412-srg.jar
# 【CR88h】TestSelfHarm 依赖 TestWardSealHelper —— 以前它靠 /tmp/ltest/classes 里的旧 class 蒙混，
# 引号 bug 修好（真的清空目录）后立刻暴露：这里必须把 helper 一起编进来。
javac --release 17 -encoding UTF-8 -cp build/classes:/tmp/ltest/classes -d /tmp/ltest/classes tests/TestSelfHarm.java tests/TestWardSealHelper.java 2>/dev/null || { echo "❌ javac 编译失败：TestSelfHarm/TestWardSealHelper"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestSelfHarm "$SRG" | tail -2 || { echo "❌ 自伤回归失败（该阶段此前**没有守卫**，失败会被吞掉）"; exit 1; }
echo "════ ⑯ 封印记录不跨类泄漏（顺序级：每个 process 调用点前必须先 take）════"
python3 tools/preseal-veto-audit.py || { echo "❌ 封印记录会跨类泄漏 ⇒ SealGate/Fingerprints/SealAudit 会记错类"; exit 1; }
echo "════ ④f 原版类审计折叠（治本局 1341 行日志噪音；钉住阈值与汇总口径）════"
javac --release 8 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestVanillaAuditFold.java 2>/dev/null || { echo "❌ javac 编译失败：javac --release 8 -encoding UTF-8 -cp bu…"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestVanillaAuditFold | tail -1 \
  || { echo "❌ 原版类审计折叠测试失败（阈值/汇总口径被改坏）"; exit 1; }
echo "════ ⑱ 单项关闭 id 清单与源码一致（改了 mixin 却忘重生成 ⇒ 红）════"
python3 tools/gen-mixin-ids.py --check || { echo "❌ MixinIds 与源码漂移"; exit 1; }
echo "════ ⑰ 实机配置无重复键（Properties 后写覆盖先写 ⇒ 前面那行不生效）════"
python3 tools/config-truth-report.py --dup-only || { echo "❌ 实机配置有重复键 ⇒ 有键「改了却无效」"; exit 1; }
echo "════ ④e 自伤回归·**出货版**（重定位后的 build/relocated：ASM 已搬到 com/terminalbane/shaded/asm）════"
#   为什么要这一条：jar 是从 build/relocated 打的，而 ④ 用的是 build/classes（含原始 ASM）。
#   没有这一条，重定位一旦把 ASM 改坏，**出货产物不会被任何测试摸到**。
if [ -d build/relocated ]; then
  # 类路径要**同时**给两份 ASM：agent 类走 build/relocated 里的重定位版（com.terminalbane.shaded.asm），
  # 而测试脚本自身是按原名 org.objectweb.asm 编译的 ⇒ 再从 /tmp/asm.jar 取一份。两者互不冲突。
  java $TB_ISO -Dfile.encoding=UTF-8 -cp build/relocated:/tmp/asm.jar:/tmp/ltest/classes com.terminalbane.agent.TestSelfHarm "$SRG" | tail -1 || { echo "❌ 出货版（重定位后）自伤回归失败 ⇒ 重定位把 agent 改坏了"; exit 1; }
else
  echo "❌ 缺 build/relocated（重定位没跑？）⇒ 出货产物无法被验证"; exit 1
fi
echo "════ ④b 封印 opcode 正确性（逐种返回类型；治 iconst_0/ireturn 非法字节码）════"
javac --release 17 -encoding UTF-8 -cp build/classes:/tmp/ltest/classes -d /tmp/ltest/classes tests/TestSealOpcodes.java 2>/dev/null || { echo "❌ javac 编译失败：javac --release 17 -encoding UTF-8 -cp b…"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestSealOpcodes "$SRG" | tail -1 || { echo "❌ 封印 opcode 测试失败"; exit 1; }
echo "════ ④c 重封节流（正常/边界/异常/恶意 四组）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestResealThrottle.java 2>/dev/null || { echo "❌ javac 编译失败：javac --release 17 -encoding UTF-8 -cp b…"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestResealThrottle | tail -1 || { echo "FAIL reseal throttle"; exit 1; }
echo "════ ④p A2 字段写重定向（第三方直写丢弃 + 点名对手反射写拒绝）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestFieldWriteGuard.java 2>/dev/null || { echo "❌ javac 编译失败：TestFieldWriteGuard"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes tbtest.TestFieldWriteGuard | tail -1 || { echo "❌ A2 字段写重定向回归失败（直写/反射写仍能改我方开关）"; exit 1; }
echo "════ ①n 读不到就放行（治「判据拿不到信息⇒沉默放行」：修630/631/632 的共性）════"
python3 tools/silent-pass-audit.py --gate || { echo "❌ 新增了「读不到就放行」的静默分支（防线失效会没人知道）"; exit 1; }
echo "════ ④p6 agent 侧自我基线（治修629 漏改：agent 侧仍用字节比对⇒每局误判1~2次）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestAgentSelfBaseline.java 2>/dev/null || { echo "❌ javac 编译失败：TestAgentSelfBaseline"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes tbtest.TestAgentSelfBaseline | tail -1 || { echo "❌ agent 侧自我基线回归失败（语义等价失效 / 真差异漏判）"; exit 1; }
echo "════ ④p5 transformer 归属判定（治「我方是动态代理⇒类名判不出⇒每局误报被摘除70次」）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestTransformerOwnership.java 2>/dev/null || { echo "❌ javac 编译失败：TestTransformerOwnership"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes tbtest.TestTransformerOwnership | tail -1 || { echo "❌ transformer 归属判定回归失败（代理认不出 / 陌生对象误认）"; exit 1; }
echo "════ ④p4 transformer 名录形态（治「名单读不到⇒未定」盲区：mTransformerList 是数组不是 Collection）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestTransformerListShape.java 2>/dev/null || { echo "❌ javac 编译失败：TestTransformerListShape"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes tbtest.TestTransformerListShape | tail -1 || { echo "❌ transformer 名录形态回归失败（数组形态读不到 / JDK 假设变了）"; exit 1; }
echo "════ ④p3 自我基线语义等价（治我方类每局被误判「被改写」+ 属性长度 u4）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestSemanticSame.java 2>/dev/null || { echo "❌ javac 编译失败：TestSemanticSame"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes tbtest.TestSemanticSame | tail -1 || { echo "❌ 自我基线语义等价回归失败（结构指纹解析错 / 判据失效）"; exit 1; }
echo "════ ④p2 A1 补口 实体存储写拦截（第三方换 byId/byUuid/entityMap/position 引用 → 丢弃）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestEntityStoreGuard.java 2>/dev/null || { echo "❌ javac 编译失败：TestEntityStoreGuard"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes tbtest.TestEntityStoreGuard | tail -1 || { echo "❌ A1 实体存储写拦截回归失败（清单/框架豁免/owner双判 有问题）"; exit 1; }
echo "════ ④q8 批准名单可撤销（治「批准只增不减 ⇒ 实体永久被封」：修645）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestApprovalRevoke.java 2>/dev/null || { echo "❌ javac 编译失败：TestApprovalRevoke"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestApprovalRevoke | tail -1 || { echo "❌ 批准撤销回归失败（从批准文件删掉的类仍会被封 ⇒ 生物继续隐形）"; exit 1; }
echo "════ ④q7 实体类护栏·全路径（治「修639 只补了一条路 ⇒ 复发」：修642）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestEntityGuard.java 2>/dev/null || { echo "❌ javac 编译失败：TestEntityGuard"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestEntityGuard | tail -1 || { echo "❌ 实体类护栏回归失败（实体类又被整类封印 ⇒ 生物隐形 + /say @e 搜不到 + 剑打不死）"; exit 1; }
echo "════ ④q6 修330 判据不得封实体类（治「生物放出来看不见」：修639）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestPurgeSilenceEntity.java 2>/dev/null || { echo "❌ javac 编译失败：TestPurgeSilenceEntity"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestPurgeSilenceEntity | tail -1 || { echo "❌ 修330 判据回归失败（实体类又被整类封印 ⇒ 生物会隐形且 /say @e 搜不到）"; exit 1; }
echo "════ ④q5 retransform 统一闸门（治「同一道防护只写了一条路」：修638）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestRetransformGate.java 2>/dev/null || { echo "❌ javac 编译失败：TestRetransformGate"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestRetransformGate | tail -1 || { echo "❌ retransform 闸门回归失败（父类解析不到仍会被 retransform ⇒ Could not find parent 会回来）"; exit 1; }
echo "════ ④q4 渲染回调判据（治「命中 237 > 阈值 48 ⇒ 整条防线放弃」：修636）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestRenderCriteria.java 2>/dev/null || { echo "❌ javac 编译失败：TestRenderCriteria"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestRenderCriteria | tail -1 || { echo "❌ 渲染回调判据回归失败（lambda 宿主还原 / 注册类护栏 / 正常渲染实现 / 事件回调反面对照）"; exit 1; }
echo "════ ④q2 A1 自伤回归（我方 mixin handler 的读点不得被改成默认值：修635）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestFieldReadSelfHarm.java 2>/dev/null || { echo "❌ javac 编译失败：TestFieldReadSelfHarm"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes tbtest.TestFieldReadSelfHarm | tail -1 || { echo "❌ A1 打到了我方 handler（守卫会把自己关掉）⇒ 看 docs/61 §2.4"; exit 1; }
echo "════ ④q3 禁封名单 SRG 回归（治「铁律常量写错 ⇒ 静默失效」：修634）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestSealShieldSrg.java 2>/dev/null || { echo "❌ javac 编译失败：TestSealShieldSrg"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestSealShieldSrg | tail -1 || { echo "❌ 禁封名单回归失败（同步数据/属性注册面可能又漏挡了）"; exit 1; }
echo "════ ④q A1 字段读重定向（永爱 FieldHandler 真实读 + 配置读默认值）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestFieldReadGuard.java 2>/dev/null || { echo "❌ javac 编译失败：TestFieldReadGuard"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.wzz.forever_love_sword.core.hook.TestFieldReadGuard | tail -1 || { echo "❌ A1 字段读重定向回归失败（FieldHandler 伪装读/配置读仍生效）"; exit 1; }
echo "════ ④d 引用返回/容器类返回封印回归（治「封了对方拿 null ⇒ 消费方 NPE」：YukariList.getTrackedBackup 事故）════"
# 资产：真实对手 class（测试资产/fsb.jar=幻想境界）+ 设备当前配置（拷成 ASCII 名，JVM 不吃中文路径）
if true; then   # 【修626-CS14】资产已在开头统一校验过，这里不允许再"缺了就跳过"
  cp -f 运行取证/cfg-live.properties /tmp/cfg_live.properties 2>/dev/null
  javac --release 17 -encoding UTF-8 -cp build/classes:/tmp/asm.jar:/tmp/ltest/classes -d /tmp/ltest/classes tests/TestYukariRepro.java 2>/dev/null || { echo "❌ javac 编译失败：javac --release 17 -encoding UTF-8 -cp b…"; exit 1; }
  java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/asm.jar:/tmp/ltest/classes com.terminalbane.agent.TestYukariRepro /tmp/cfg_live.properties /tmp/fsb.jar | tail -1 || { echo "❌ 引用返回封印回归失败（sealed getter 会 NPE 崩游戏）"; exit 1; }
fi

echo "════ ④m 封印前校验覆盖全部方法（治只解析第一个方法 ⇒ 后面的坏方法漏过）════"
if true; then
  javac --release 17 -encoding UTF-8 -cp build/classes:/tmp/asm.jar:/tmp/ltest/classes -d /tmp/ltest/classes tests/TestPreSealVerify.java tests/TestWardSealHelper.java 2>/dev/null || { echo "❌ javac 编译失败：TestPreSealVerify"; exit 1; }
  java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/asm.jar:/tmp/ltest/classes com.terminalbane.agent.TestPreSealVerify "$SRG" | tail -2 || { echo "❌ 封印前校验多方法回归失败（坏方法不在第一个就会漏过）"; exit 1; }
fi

echo "════ ④o 隔离校验副本：登记/过滤/反面对照（治「我们自己造的假类被当成真的」）════"
if true; then
  javac --release 17 -encoding UTF-8 -cp build/classes:/tmp/asm.jar -d /tmp/ltest/classes tests/TestIsolationCopies.java 2>/dev/null || { echo "❌ javac 编译失败：TestIsolationCopies"; exit 1; }
  java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/asm.jar:/tmp/ltest/classes com.terminalbane.agent.TestIsolationCopies | tail -2 || { echo "❌ 隔离校验副本回归失败（登记了但认不出 / 或把真类也过滤掉了）"; exit 1; }
fi
python3 tools/isolation-copy-audit.py | tail -1 || { echo "❌ 有 getAllLoadedClasses 消费者绕过了隔离副本过滤（新代码请加 isCopy 或 ISOLATION-COPY-OK 理由）"; exit 1; }

echo "════ ④n 配置自救：列表值行内注释拆分 + UTF-8（治 heldNsExtra 乱码 token）════"
if true; then
  javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestConfigSanitize.java 2>/dev/null || { echo "❌ javac 编译失败：TestConfigSanitize"; exit 1; }
  java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestConfigSanitize | tail -2 || { echo "❌ 配置自救回归失败（列表值行内注释/UTF-8）"; exit 1; }
fi

echo "════ ④n3 统一渲染哑火名单（治「幽灵链与在案类型两套名单互不相通 ⇒ 残影」）════"
if true; then
  # 【CR88p · 2026-10-27】实机事故：泰坦被处决后只进幽灵链（按 UUID），
  #   而渲染哑火判据只读 TypePurge（按类名）⇒ 主通道拦下 0 次、模型继续画。
  #   本测试钉住：登记生效 / 我方永不收录 / 斜杠归一 / clear / 到期自摘 / 时长下限。
  javac --release 17 -encoding UTF-8 -cp build-mod/build/classes/java/main -d /tmp/ltest/classes tests/TestRenderMuteRegistry.java 2>/dev/null || { echo "❌ javac 编译失败：TestRenderMuteRegistry"; exit 1; }
  java $TB_ISO -Dfile.encoding=UTF-8 -cp build-mod/build/classes/java/main:/tmp/ltest/classes com.terminalbane.core.TestRenderMuteRegistry | tail -2 || { echo "❌ 统一渲染哑火名单回归失败（幽灵链可能又和渲染判据脱节）"; exit 1; }
fi

echo "════ ④n2 档位块清理（治「切一次档位就往配置文件堆一套重复键」）════"
if true; then
  # 【CR88n · 2026-10-27】实机事故：10-26 21:19–21:20 切了 6 次档位 ⇒
  #   terminalbane-agent.properties 里 safeMode 出现 7 次（自检 ⑰ 抓到的就是它）。
  #   Properties 后写覆盖先写 ⇒ 前面那些块是噪声；用户手改极易改到早先那块 ⇒「改了却无效」。
  javac --release 17 -encoding UTF-8 -cp build-mod/build/classes/java/main -d /tmp/ltest/classes tests/TestPresetBlocks.java 2>/dev/null || { echo "❌ javac 编译失败：TestPresetBlocks"; exit 1; }
  java $TB_ISO -Dfile.encoding=UTF-8 -cp build-mod/build/classes/java/main:/tmp/ltest/classes com.terminalbane.client.TestPresetBlocks | tail -2 || { echo "❌ 档位块清理回归失败（旧块未删/手写键被误删/仍有重复键）"; exit 1; }
fi

echo "════ ④e 自动封印过提议制（治「audit-first 承诺在自动链路上不成立」）════"
if true; then   # 【修626-CS14】同上：资产已入库，禁止静默跳过
  javac --release 17 -encoding UTF-8 -cp build/classes:/tmp/asm.jar:/tmp/ltest/classes -d /tmp/ltest/classes tests/TestReverseGate.java 2>/dev/null || { echo "❌ javac 编译失败：javac --release 17 -encoding UTF-8 -cp b…"; exit 1; }
  java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/asm.jar:/tmp/ltest/classes com.terminalbane.agent.TestReverseGate "$SRG" | tail -1 || { echo "❌ 提议制闸门回归失败"; exit 1; }
fi

echo "════ ④g 反境界纯判据（代理容器/守护线程名；复制到 ASCII 路径编译，本机 javac 不认中文路径）════"
rm -rf /tmp/bntest && mkdir -p /tmp/bntest/src/com/terminalbane/core /tmp/bntest/out
cp 源码/mod_src/com/terminalbane/core/BoundaryNames.java /tmp/bntest/src/com/terminalbane/core/ 2>/dev/null
cp tests/TestBoundaryNames.java /tmp/bntest/src/com/terminalbane/core/ 2>/dev/null
javac -encoding UTF-8 -d /tmp/bntest/out /tmp/bntest/src/com/terminalbane/core/*.java 2>/dev/null
java -Dfile.encoding=UTF-8 -cp /tmp/bntest/out com.terminalbane.core.TestBoundaryNames | tail -1 \
  || { echo "❌ 反境界纯判据测试失败（代理容器/守护线程名判据被改坏）"; exit 1; }
echo "════ ④h 线程名三档判据（JDK/通用/对手；治"把 JDK 线程当对手"的误报）════"
javac --release 8 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestThreadNaming.java 2>/dev/null || { echo "❌ javac 编译失败：javac --release 8 -encoding UTF-8 -cp bu…"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestThreadNaming | tail -1 \
  || { echo "❌ 线程名判据测试失败"; exit 1; }
echo "════ ④i 目标1 离线证明：yukari$* 前缀封印真的会中性化原版宿主里的 handler（含反面对照）════"
cp -f 运行取证/cfg-live.properties /tmp/cfg_live.properties 2>/dev/null || cp /storage/emulated/0/FCL/terminalbane-agent.properties /tmp/cfg_live.properties
javac --release 17 -encoding UTF-8 -cp build/classes:/tmp/asm.jar:/tmp/ltest/classes -d /tmp/ltest/classes tests/TestYukariPrefixSeal.java 2>/dev/null || { echo "❌ javac 编译失败：javac --release 17 -encoding UTF-8 -cp b…"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/asm.jar:/tmp/ltest/classes com.terminalbane.agent.TestYukariPrefixSeal "$SRG" /tmp/cfg_live.properties | tail -1 \
  || { echo "❌ yukari\$* 前缀封印离线证明失败（任务1 的机制被改坏）"; exit 1; }
echo "════ ④j 前缀键名（extraPrefixes；键名写错=静默无效，2026-10-17 血泪）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestExtraPrefixesKey.java 2>/dev/null || { echo "❌ javac 编译失败：javac --release 17 -encoding UTF-8 -cp b…"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestExtraPrefixesKey | tail -1 \
  || { echo "❌ 前缀键名测试失败（键名被改坏 ⇒ 配置会静默无效）"; exit 1; }
echo "════ ④k 对手特征段抽取（按来源归类；绝不能把原版当对手）════"
javac --release 17 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestOpponentTokens.java 2>/dev/null || { echo "❌ javac 编译失败：javac --release 17 -encoding UTF-8 -cp b…"; exit 1; }
java $TB_ISO -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestOpponentTokens | tail -1 \
  || { echo "❌ 对手特征段测试失败（归类判据被改坏）"; exit 1; }
echo "════ ④l 点名判据真值表（五处判据必须共用 NameMatch）════"
javac --release 8 -encoding UTF-8 -cp build/classes -d /tmp/ltest/classes tests/TestNameMatch.java 2>/dev/null || { echo "❌ javac 编译失败：TestNameMatch"; exit 1; }
java -Dfile.encoding=UTF-8 -cp build/classes:/tmp/ltest/classes com.terminalbane.agent.TestNameMatch | tail -1 || { echo "❌ 点名判据不一致（五处判据必须共用 NameMatch）"; exit 1; }
echo "════ ④w 婉月皮肤几何（版面不许重叠 / 正文带必须有高度 / 页片只占一行：修647）════"
# 【修647】为什么放在"编译 mod"之后：这个几何类刻意不 import net.minecraft（见 L-29/L-30），
#   所以可以脱离客户端单测 —— 但它编的是**源码**，不是 jar；必须确认源码本身没问题。
#   判据带反面对照（手工造"页片折行"的坏值，判据必须能判出有害），并在 CHANGELOG 里记录了变异测试。
rm -rf /tmp/wytest && mkdir -p /tmp/wytest/src/com/terminalbane/client/ui /tmp/wytest/out
cp 源码/mod_src/com/terminalbane/client/ui/WanyueLayout.java /tmp/wytest/src/com/terminalbane/client/ui/
cp tests/TestWanyueLayout.java /tmp/wytest/src/com/terminalbane/client/ui/
(cd /tmp/wytest && javac -encoding UTF-8 -d out src/com/terminalbane/client/ui/WanyueLayout.java src/com/terminalbane/client/ui/TestWanyueLayout.java) \
  || { echo "❌ javac 编译失败：WanyueLayout/TestWanyueLayout"; exit 1; }
java -Dfile.encoding=UTF-8 -cp /tmp/wytest/out com.terminalbane.client.ui.TestWanyueLayout | tail -2 \
  || { echo "❌ 婉月皮肤几何回归失败（版面重叠 / 正文带被挤没 / 页片折行回退）"; exit 1; }
echo "════ ⑤ mod 侧冒烟（离线静态断言，治"界面拨了不生效/静默失效"）════"
python3 tools/smoke-mod.py | tail -3 || { echo "❌ mod 冒烟失败 ⇒ 看上面指出的断言"; exit 1; }
echo "════ ⑥ mixin 注入点审计（治 SRG 写错导致的功能静默失效）════"
bash tools/mixin-audit.sh | tail -2 || { echo "❌ mixin 审计失败 ⇒ 有注入点在目标类里不存在"; exit 1; }
echo "════ 7 full-tree audit (resource leaks / dead injections) ════"
python3 tools/audit-tree.py | tail -1 || { echo "FAIL full-tree audit"; exit 1; }
echo "════ ⑨ 「改了却无效」审计（治「开关写了没人读」：如 mixinAttack/Defense 只读一个键那种）════"
python3 tools/effective-switch-audit.py | tail -4 || { echo "❌ 有白名单外的死键 ⇒ 接线它，或在 tools/inert-switch-whitelist.txt 写明理由"; exit 1; }

echo "════ ⑧ 产物审计（治「装错包」：dev jar / 产物 vs 已装机）════"
python3 tools/artifact-audit.py | tail -3 || { echo "❌ 产物审计失败（例如装的是未 reobf 的 dev jar ⇒ 一启动就 NoSuchFieldError）"; exit 1; }
echo "════ ⑧b reobf 产物里的运行期闸门（源码有 allow ≠ jar 里有）════"
python3 tools/mixin-gate-bytecode-audit.py | tail -3 || { echo "❌ reobf jar 缺运行期闸门 ⇒ 装上去运行中切 safeMode 仍可能动手"; exit 1; }

echo "════ ⑧c 着色器协议回归（治「改了图/改了 shader 但装机 jar 里是旧的」：修641）════"
python3 tools/shader-protocol-audit.py | tail -14 || { echo "❌ 着色器协议不对 ⇒ 见上面 T1~T4 明细（mask 品红协议 / CosmicEnabled 双处登记 / 非目标分支原版等价 / blend 与 samplers 保留）"; exit 1; }

echo "════ ⑩ 取证污染审计（治「容器自检写进手机的实机日志/台账」：污染行与实机行内容不可区分）════"
python3 tools/pollution-audit.py | tail -6 || { echo "❌ 本次自检往实机取证文件里写了测试内容 ⇒ 见上方行；修法与背景见 tools/pollution-audit.py 与 交接材料/事故-证据污染-容器自检写进设备取证文件.md"; exit 1; }

echo "════ ⑪ 影子副本同步审计（治「agent 写进第三方字节码的桥方法，在装机 jar 里根本不存在」）════"
python3 tools/shadow-sync-audit.py | tail -12 || { echo "❌ 影子同步审计失败 ⇒ 见上方行；改法见 源码/mod_core/README-勿改.md（别只改注释）"; exit 1; }

echo "════ ⑫ 文档数字审计（治「文档里的关键数字与代码不一致」：读错数字 = 照错的推理）════"
python3 tools/doc-number-audit.py | tail -4 || { echo "❌ 文档数字漂移 ⇒ 改成实际值；若那句在讲"当时"，加「当时/曾」字样（历史叙述免检）"; exit 1; }

echo "════ ⑬ 规则表体检（(f1) 规则命中表的离线闸门：元数据齐、ID 唯一、恰好接线一次）════"
python3 tools/rule-table-audit.py | tail -4 || { echo "❌ 规则表体检失败 ⇒ 见上方行；模板见 BaneTransformer 顶部的 RuleTable.rule(...) 区块"; exit 1; }

echo "════ ⑭ 审计工具自测（java_text 可信注释剥离：闸门自己必须先可信）════"
python3 tools/java_text.py | tail -2 || { echo "❌ java_text 自测失败 ⇒ 审计工具的"只看代码"不可信，先修它（否则会误报/漏报）"; exit 1; }

echo "════ ⑮ 配置真相报表（(h)：文件值到底生效了没有——地板/孤儿键/死键）════"
python3 tools/config-truth-report.py | grep -E "⚠|✓ ②|✓ ③|· ④|读法" | head -12 || true

echo "════════════════════════════════════════════════════════════════════"
echo "✅ 全部阶段通过 —— ⚠️ 覆盖边界（别把它当"整机验证"）："
echo "   已覆盖：源码词法/死分支、配置默认、裸空 catch、文档一致性、两侧编译、"
echo "           agent 离线回归、mixin 注入点、产物 reobf 与装机一致性、取证污染增量、桥规则可解析性、文档数字、规则表体检。"
echo "   未覆盖：真机启动、世界加载、渲染与帧率、对手交互、运行期闸门是否真的动手。"
echo "           （这些只能靠实机 + terminalbane-lag-ledger.txt / lowfps-dump / 台账来看）"
echo "════════════════════════════════════════════════════════════════════"
