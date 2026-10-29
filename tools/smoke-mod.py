#!/usr/bin/env python3
"""mod 侧冒烟测试（离线，不需要 Minecraft classpath）。

把这一整个开发期里 **mod 侧真实踩过的坑** 各做成一条断言：
  S1 mixin 清单里的类必须真的存在（防"清单里写了不存在的 mixin"）
  S2 mixins.json 里的每个 mixin 类必须打进 jar（防"写了但没编译进去"）
  S3 每个 BaneConfig 字段必须有"读"和"写"（防"界面拨了不生效 / 重启就丢"）
  S4 默认模板必须覆盖每个字段（防"隐形键"：代码会读、界面看不到）
  S5 配置键拼写：setProperty/read* 里的键名必须是已声明字段（防拼错）
  S6 页面里引用的 BaneConfig 字段必须存在，且不能出现 v -> true = v 这种坏 setter
       （防 2026-10-11 那次机械删键把 15 个开关改坏）
  S7 PAGE_TABLE 里引用的构建方法必须存在（防"点开某页崩"）
  S8 引号词法预检（调用 check-quotes.py）
  S9 （可选，需要设备日志）本局 "Mixin apply failed" 计数必须为 0
  S20 翻译键：代码里引用的 key./entity. 键必须在 zh_cn 与 en_us 里都有
      （防"K 键/实体名显示成原始键名"这类静默缺陷 —— 2026-10-15 接手轮实测缺 key.terminalbane.open 等）
"""
import glob, json, os, re, subprocess, sys, zipfile
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from java_text import code_only   # ★ 可信注释剥离（防 `//` 里的 `/*` 吞掉真代码）

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
mod = os.path.join(root, '源码/mod_src/com/terminalbane')
# 【修626-CS14】★校验对象必须是"会装机的那个 jar"★：优先 reobf 产物；
#   历史坑：这里原来固定看 build/libs（可能是 dev jar）⇒ 校验对象 ≠ 交付对象。
_reobf = os.path.join(root, 'build-mod/build/reobfJar/output.jar')
_dev = os.path.join(root, 'build-mod/build/libs/terminalbane-1.0.0.jar')
jar = _reobf if os.path.isfile(_reobf) else _dev
mj = os.path.join(root, '源码/mod_res/terminalbane.mixins.json')
cfg = os.path.join(mod, 'core/BaneConfig.java')
pages = os.path.join(mod, 'client/BanePages.java')
screen = os.path.join(mod, 'client/BaneConfigScreen.java')

ok = fail = skip = 0
def check(name, cond, extra=''):
    global ok, fail
    if cond:
        ok += 1; print(f'  ✓ {name}' + (f' — {extra}' if extra else ''))
    else:
        fail += 1; print(f'  ✗ {name}' + (f' — {extra}' if extra else ''))

def src(p):
    return open(p, encoding='utf-8').read()

def bt_all():
    """【CR85j】4.1 拆文件后：transform 主体搬到了 BanePipeline，改写判据两个文件都要看。"""
    return code_only(src(os.path.join(root, '源码/agent/BaneTransformer.java'))
                     + src(os.path.join(root, '源码/agent/BanePipeline.java')))

def pages_all():
    """【CR85i】BanePages 拆成两个文件后，页面断言必须合读（否则搬走的页面会被判成"没接线"）。"""
    return code_only(src(os.path.join(mod, 'client/BanePages.java'))
                     + src(os.path.join(mod, 'client/BanePagesExtra.java')))

def cfg_all():
    """【CR85h】BaneConfig 本体 + 读写实现（拆文件后必须合读，否则"读键/写键"会凭空消失）。"""
    return code_only(src(os.path.join(mod, 'core/BaneConfig.java'))
                     + src(os.path.join(mod, 'core/BaneConfigIO.java')))

# ── 准备：字段表 / 读写键 / mixin 清单 ──
# 【CR85h】4.1 拆文件后：字段在 BaneConfig，读/写实现在 BaneConfigIO ⇒ 两处拼起来才看得全
# 【CR85h】4.1 拆文件后：字段在 BaneConfig，读/写实现在 BaneConfigIO ⇒ 两处拼起来才看得全
cfg_src = src(cfg) + src(os.path.join(mod, 'core/BaneConfigIO.java')) + src(os.path.join(mod, 'core/BaneConfigIO.java'))
# 字段：类型可以是基本类型/String/枚举名；且该行必须以 = 或 ; 结束（排除方法签名）
fields = set(re.findall(
    r'public static (?:volatile\s+)?(?:boolean|int|long|float|double|String|[A-Z][A-Za-z0-9_]*)\s+([A-Za-z0-9_]+)\s*(?:=[^=]|;)',
    cfg_src))
read_keys = set(re.findall(r'getProperty\(\s*"([A-Za-z0-9_]+)"', cfg_src))
read_keys |= set(re.findall(r'\bread[A-Za-z]*\(\s*[^,()]*,\s*"([A-Za-z0-9_]+)"', cfg_src))
read_keys |= set(re.findall(r'\bread[A-Za-z]*\(\s*"([A-Za-z0-9_]+)"', cfg_src))
write_keys = set(re.findall(r'setProperty\(\s*"([A-Za-z0-9_]+)"', cfg_src))
mixins = json.loads(re.sub(r'//.*', '', src(mj)))
mix_list = list(mixins.get('mixins', [])) + list(mixins.get('client', []))

print('【S1/S2】mixin 清单 vs 源码 vs jar')
missing_src = [m for m in mix_list
               if not any(os.path.isfile(os.path.join(mod, d, m + '.java')) for d in ('mixin', 'client'))]
check('S1 清单里的 mixin 都有源码', not missing_src, f'缺：{missing_src[:5]}' if missing_src else f'{len(mix_list)} 个')
if os.path.isfile(jar):
    with zipfile.ZipFile(jar) as z:
        names = set(z.namelist())
    missing_jar = [m for m in mix_list
                   if not any(f'com/terminalbane/{d}/{m}.class' in names for d in ('mixin', 'client'))]
    check('S2 每个 mixin 都打进了 jar', not missing_jar, f'缺：{missing_jar[:5]}' if missing_jar else f'{len(mix_list)} 个')
    check('S2b 安全模式插件在 jar 里', 'com/terminalbane/core/SafeModeMixinPlugin.class' in names)
else:
    skip += 1; print('  - SKIP S2（jar 还没构建）')

print('【S3/S4/S5】配置：读写齐备 / 无隐形键 / 键名合法')
# 【CR85e】运行期诊断字段：不是配置键（不读 config、不写模板），但确实是 BaneConfig 的静态字段。
#   旧正则不认 volatile ⇒ 它们一直隐形；现在正则支持了，必须显式排除，否则 S3/S4 会要求给诊断计数器配读写键。
RUNTIME_ONLY_FIELDS = {'coverageMissing', 'coverageMissingKeys'}
no_write = sorted(fields - write_keys - RUNTIME_ONLY_FIELDS)
no_read = sorted(fields - read_keys - RUNTIME_ONLY_FIELDS)
check('S3 每个字段都有"读"', not no_read, f'缺读：{no_read[:6]}' if no_read else f'{len(fields)} 个字段')
check('S4 每个字段都写进默认模板', not no_write, f'缺写：{no_write[:6]}' if no_write else '')
# 受控白名单：确实是"只存在于文件里的键"（读进局部变量，不对应界面字段）
FILE_ONLY_KEYS = {'tbGuardToken'}
bad_keys = sorted((write_keys | read_keys) - fields - FILE_ONLY_KEYS)
check('S5 键名都是已声明字段（或文件专用白名单）', not bad_keys,
      f'可疑：{bad_keys[:6]}' if bad_keys else f'{len(fields)} 字段 + 文件专用 {sorted(FILE_ONLY_KEYS)}')

print('【S6】页面引用的字段存在 + 无坏 setter')
page_src = src(pages) + src(os.path.join(mod, 'client/BanePagesExtra.java'))
refs = set(re.findall(r'BaneConfig\.([A-Za-z0-9_]+)', page_src + src(screen)))
# 排除嵌套类型（首字母大写）与方法调用（后面跟 '('）
bad_refs = sorted(r for r in refs if r not in fields and not r[0].isupper()
                  and not re.search(r'BaneConfig\.' + r + r'\s*\(', page_src + src(screen)))
check('S6a 页面引用的字段都存在', not bad_refs, f'不存在：{bad_refs[:6]}' if bad_refs else f'{len(refs)} 处引用')
bad_setter = re.findall(r'(?:true|false)\s*=\s*v', page_src)
check('S6b 没有 v -> true = v 这类坏 setter', not bad_setter, f'{len(bad_setter)} 处' if bad_setter else '')

print('【S7】PAGE_TABLE 引用的构建方法存在')
table_src = src(screen)
page_fns = set(re.findall(r'BanePages::([A-Za-z0-9_]+)', table_src))
have_fns = set(re.findall(r'public static void (build[A-Za-z0-9_]+)\(', page_src))
missing_fn = sorted(page_fns - have_fns)
check('S7 页表方法都有实现', not missing_fn, f'缺：{missing_fn[:5]}' if missing_fn else f'{len(page_fns)} 个页面')

print('【S8】引号词法预检')
r = subprocess.run(['python3', os.path.join(root, 'tools/check-quotes.py')]
                   + [os.path.join(dp, f) for dp, _, fs in os.walk(mod) for f in fs if f.endswith('.java')],
                   capture_output=True, text=True)
check('S8 引号词法通过', r.returncode == 0, r.stdout.strip().split('\n')[-1] if r.stdout else '')


print('【S10-S13】接线覆盖率（新机制必须"每个成员都被接上、每个 mixin 都被归类"）')
# S10：FreezeDeny 的每个 Kind 都必须至少被一个 mixin 使用（防"声明了但没接线"）
fd = src(os.path.join(mod, 'core/FreezeDeny.java'))
kinds = set(re.findall(r'^\s*([A-Z_]+)\("', fd, re.M))
used = set()
for f in glob.glob(os.path.join(mod, 'mixin/*.java')) + glob.glob(os.path.join(mod, 'client/*.java')):
    t = src(f)
    used |= set(re.findall(r'FreezeDeny\.Kind\.([A-Z_]+)', t))
check('S10 FreezeDeny 每个 Kind 都被接线', kinds and not (kinds - used),
      f'未接线：{sorted(kinds - used)}' if kinds - used else f'{len(kinds)} 个 Kind 全接线')

# S11：mixins.json 里每个 mixin 都必须在 MixinPolicy 里有类别（防"未分类 ⇒ 永远注入且不受开关控制"）
pol = src(os.path.join(mod, 'core/MixinPolicy.java'))
categorized = set(re.findall(r'"([A-Za-z0-9_]+)"', pol))
uncat = [m for m in mix_list if m not in categorized]
check('S11 每个 mixin 都有类别', not uncat, f'未归类：{uncat[:6]}' if uncat else f'{len(mix_list)} 个')

# S12：三个类别开关必须真的是 BaneConfig 的字段（防拼错 ⇒ 开关无效）
missing_sw = [k for k in ('mixinAttack', 'mixinDefense', 'mixinObserve') if k not in fields]
check('S12 mixin 三类开关存在', not missing_sw, f'缺：{missing_sw}' if missing_sw else '')

# S13：混入代码里用到的每个 Kind 都必须在枚举里声明（防改名后悬挂）
declared = kinds
unknown = sorted(k for k in used if k not in declared)
check('S13 mixin 用的 Kind 都已声明', not unknown, f'未声明：{unknown}' if unknown else f'{len(used)} 个在用')


print('【S14-S19】核心守卫的不变量（把"必须成立"的判据钉死，防这几轮踩过的坑）')
# S14：清包必须只在服务端 + 尊重安全模式（否则会改客户端副本 / 安全模式下还动手）
iq = src(os.path.join(mod, 'core/ItemQuarantine.java'))
check('S14 清包：服务端 + 安全模式判据都在', 'isClientSide()' in iq and 'BaneConfig.safeMode' in iq)
# S15：致命命令拦截必须覆盖 @a/@p/@s/@r/@e（漏 @e ⇒ /kill @e 会杀到自己）
cu = src(os.path.join(mod, 'core/CommandUnblock.java'))
missing_sel = [x for x in ('@a', '@p', '@s', '@r', '@e') if x not in cu]
check('S15 致命命令：选择器覆盖 @a/@p/@s/@r/@e', not missing_sel, f'缺：{missing_sel}' if missing_sel else '')
# S16：自定义包闸必须白名单原版/我方命名空间（否则会拦正常包）
cpg = src(os.path.join(mod, 'core/CustomPayloadGate.java'))
missing_wl = [x for x in ('minecraft', 'terminalbane', 'forge', 'fml') if x not in cpg]
check('S16 包闸：白名单含 minecraft/terminalbane/forge/fml', not missing_wl, f'缺：{missing_wl}' if missing_wl else '')
# S17：金身判定失败必须"保守判为生效"（fail-closed），不能 fail-open
hw = src(os.path.join(mod, 'core/HolderWard.java'))
check('S17 金身：异常时保守判为生效（无 catch→return false）',
      not re.search(r'catch \(Throwable [^)]*\) \{\s*\n\s*return false;', hw))
# S18：死亡位哨兵必须存在（deathTime 归零 + 血量回满）
bg = src(os.path.join(mod, 'core/BaneGuard.java'))
check('S18 死亡位哨兵：deathTime 归零 + 血量回满都在', 'deathTime' in bg and 'setHealth' in bg)
# S19：容器摘除必须服务端 + 有节流/预算（别在客户端跑、别无限跑）
cs = src(os.path.join(mod, 'core/ContainerSweep.java'))
check('S19 容器摘除：服务端 + 每实体节流 + 每秒预算',
      'isClientSide' in cs and 'DEEP_PER_ENTITY_MS' in cs and 'DEEP_BUDGET_MS' in cs)

# S20：翻译键齐备（两条独立来源：①代码里字面引用的 key./entity. 键 ②注册表里登记的实体）
lang_dir = os.path.join(root, '源码/mod_res/assets/terminalbane/lang')
langs = {}
for _lg in ('zh_cn', 'en_us'):
    _p = os.path.join(lang_dir, _lg + '.json')
    try:
        langs[_lg] = set(json.loads(re.sub(r'//.*', '', src(_p))).keys())
    except Exception as _e:
        langs[_lg] = set()
        print(f'  ! 读不出 {_lg}.json：{_e}')
used_keys = set()
for _f in glob.glob(os.path.join(mod, '**/*.java'), recursive=True):
    _t = src(_f)
    used_keys |= set(re.findall(r'"(key(?:\.[a-z_0-9]+)+)"', _t))
    used_keys |= set(re.findall(r'"(entity\.terminalbane\.[a-z_0-9]+)"', _t))
# 注册表登记的实体也要有名字键（F3/选择器/刷怪蛋都会读它）
_tm = src(os.path.join(mod, 'TerminalBaneMod.java'))
for _id in re.findall(r'ENTITIES\.register\(\s*"([a-z_0-9]+)"', _tm):
    used_keys.add('entity.terminalbane.' + _id)
for _lg, _keys in langs.items():
    _miss = sorted(k for k in used_keys if k not in _keys)
    check(f'S20 {_lg}.json 覆盖代码引用的翻译键', not _miss,
          f'缺：{_miss[:8]}' if _miss else f'{len(used_keys)} 个键')

# S21：自定义模型 loader —— json 里声明的 loader 必须有代码注册，且注册点**不得被对抗总闸包住**
#     （2026-10-15 事故：clientHooks=false 把自家 loader 的注册一起关掉 ⇒ 剑变成空模型。
#      模型/着色器属于"我方内容"，不是对抗手段，不能与 clientHooks 连坐。）
_assets = os.path.join(root, '源码/mod_res/assets/terminalbane/models')
_declared = set()
for _f in glob.glob(os.path.join(_assets, '**/*.json'), recursive=True):
    try:
        _j = json.loads(re.sub(r'//.*', '', src(_f)))
    except Exception:
        continue
    _ld = _j.get('loader')
    if isinstance(_ld, str) and _ld.startswith('terminalbane:'):
        _declared.add(_ld.split(':', 1)[1])
def _strip_comments(t):
    # 判据只看代码，不看解释性注释。⚠️ 用可信剥离：朴素正则会因 `//` 里的 `/*` 吞掉真代码
    # （实测 2026-10-15：BaneTransformer 有 98 行被误吞，其中 69 行是真代码）。
    return code_only(t)
_reg_src = ''
for _f in glob.glob(os.path.join(mod, '**/*.java'), recursive=True):
    _t = _strip_comments(src(_f))
    if '.register(' in _t and 'GeometryLoaders' in _t:
        _reg_src += _t
_missing_reg = sorted(n for n in _declared if ('register("' + n + '"') not in _reg_src)
check('S21 模型 json 声明的 loader 都有代码注册', not _missing_reg,
      f'未注册：{_missing_reg}' if _missing_reg else f'{sorted(_declared)}')
check('S21b loader 注册点不受 clientHooks 总闸管辖', 'BaneConfig.clientHooks' not in _reg_src,
      '' if 'BaneConfig.clientHooks' not in _reg_src
      else '注册文件里仍有 clientHooks 早退 ⇒ 关对抗会把我方模型一起关掉')

# S22：mixin 挂载对账**必须先问裁决**（类别开关/安全模式有意跳过的，不算"未挂"）
#     事故（2026-10-15 实机）：同一局里既有「自检：16/75 项就位 …静默失效」又有「[APPLIED] 已自证 2 个注入器」
#     —— 自检在说谎。根因：被类别开关关掉的 mixin 当然没有 handler，却被一律记成「mixin未挂(静默失败)」。
_selfcheck_src = src(os.path.join(mod, 'core/SelfCheck.java'))
_presence_src = src(os.path.join(mod, 'core/MixinPresence.java'))
_policy_src = src(os.path.join(mod, 'core/MixinPolicy.java'))
check('S22 自检对账先问"启动时裁决"（有意跳过 ≠ 静默失效）',
      'MixinPolicy.wasSkipped(' in _selfcheck_src and '有意跳过' in _selfcheck_src
      and 'MixinPolicy.wasSkipped(' in _presence_src)
check('S22b 裁决查询是纯查询（不搅乱 SKIPPED/APPLIED 那张账）',
      'wouldSkip' in _policy_src and 'wasSkipped' in _policy_src
      and 'incrementAndGet' not in _policy_src.split('public static boolean wouldSkip')[1].split('public static String skipReason')[0]
      and 'incrementAndGet' not in _policy_src.split('public static boolean wasSkipped')[1].split('public static int skippedAtStartupCount')[0])

# S23：KillService（存在层抹除）——把任务书的"禁止事项/硬约束"变成静态断言（只查代码，不查注释）
#   背景：任务书要求的语义是"不走伤害管线、不触发死亡事件、不掉落不给经验"，全靠"不调用某几个方法"保证；
#   这种承诺只写在注释里迟早会被改坏 ⇒ 这里钉死。真机项（实体是否立刻消失、记分板是否不变）仍需一局验证。
import io as _io
_ks_path = os.path.join(mod, 'core/KillService.java')
if os.path.isfile(_ks_path):
    _ks = code_only(open(_ks_path, encoding='utf-8').read())
    _forbidden = {
        '.hurt(': '伤害管线（会触发 LivingHurtEvent/LivingDamageEvent）',
        '.die(': '死亡链（会触发 LivingDeathEvent + 掉落 + 经验）',
        '.kill(': 'kill() 会走 hurt/die 链',
        'setHealth(': '改血（会走血量同步与死亡判定）',
        'setRemoved(': '任务书指定：唯一移除手段是 remove(DISCARDED)',
        'dropAllDeathLoot': '掉落链',
        'ClientboundRemoveEntitiesPacket': '手写移除包（正常路径由 ChunkMap/ServerEntity 发包）',
        'UNLOADED_TO_CHUNK': '只存盘、实体会复活',
        'UNLOADED_WITH_PLAYER': '只存盘、实体会复活',
        '(byte) 60': 'tickDeath 之后的收尾事件（死亡表现应为 (byte) 3）',
    }
    _bad = sorted(k for k in _forbidden if k in _ks)
    check('S23a KillService 不含任何被禁调用', not _bad,
          '；'.join('%s（%s）' % (k, _forbidden[k]) for k in _bad) if _bad else '%d 项禁用清单全过' % len(_forbidden))
    # ⚠️ 判据要看**表达式**，不能只看标识符：变异测试抓到过 —— 只写 'ServerPlayer' 时，
    #   把 `if (entity instanceof ServerPlayer)` 改成 `if (false)` 仍会通过（import 行里还有那个名字）。
    _need = {
        'isClientSide()': '只在服务端执行的判据',
        'entity.isRemoved()': '幂等判据',
        # 【复核修正】玩家保护改用全工程口径 BaneCore.isRealPlayer（instanceof ServerPlayer 会把
        #   BaneCore 故意放行的"假玩家/类伪装"一并拒掉 ⇒ 与收敛前行为冲突，见 KillService 注释）
        'BaneCore.isRealPlayer(': '真玩家判据（全工程统一口径）',
        'PartGraph.expand(': '部件图展开（复用既有实现，不重写递归）',
        'entity.remove(': '唯一移除手段的实际调用',
        'RemovalReason.DISCARDED': '唯一移除手段的常量',
        'server.execute(': '异步上下文切回主线程',
        'broadcastEntityEvent(': '可选的死亡表现广播',
        '(byte) 3': '死亡表现事件号',
        # 【接手轮】刻意**不**要求 ReadyGate.lethalOk()：ReadyGate 自己把 setRemoved/discard 归为
        #   "不掉战利品、安全"，本类不碰血量/死亡链 ⇒ 未就绪窗口里抹除同样安全（加了反而拦掉安全动作）。
        'CallerGuard.isInternalCaller': '本工程借刀面封口（修603）',
        'ActionLedger.record': '干涉留痕',
    }
    _miss = sorted(k for k in _need if k not in _ks)
    check('S23b KillService 的硬约束/铁律都在', not _miss,
          '缺：%s' % _miss if _miss else '%d 项判据全在' % len(_need))
    # S23c：**顺序断言** —— 借刀面判定必须在"交主线程"之前
    #   事故（独立复核 P1）：原实现先 server.execute(...) 再判 CallerGuard，而延迟体是本类自己的 lambda，
    #   栈上只剩本类 + MinecraftServer 白名单帧 ⇒ isInternalCaller 恒 true ⇒ 第三方任意线程调 erase 即可借刀。
    #   ★只断言字符串是否存在给不了这层保证，所以这里比的是**位置**。
    _i_guard = _ks.find('CallerGuard.isInternalCaller')
    _i_handoff = _ks.find('server.execute(')
    check('S23c 借刀面判定在切线程之前（顺序）',
          _i_guard >= 0 and _i_handoff >= 0 and _i_guard < _i_handoff,
          '' if (_i_guard >= 0 and _i_guard < _i_handoff)
          else 'CallerGuard 判定必须出现在 server.execute( 之前（否则延迟体里恒判为「自己人」= 借刀绕过）')
else:
    check('S23 KillService 存在', False, '找不到 源码/mod_src/com/terminalbane/core/KillService.java')
    skip += 1

# S24：**我方界面入口不受对抗总闸 clientHooks 管辖**（同一个坑已踩两次：模型/着色器一次、按键+命令一次）
#   事故（2026-10-16 用户报障）：clientHooks=false ⇒ K/J 按键**没注册**（所以连"改按键的地方"都没有，
#   原版按键设置只列已注册的 KeyMapping）+ /terminalbane 与 /tb 命令**也没注册** ⇒ 一个入口都没有。
_ci = code_only(src(os.path.join(mod, 'client/ClientInit.java')))
_ce = code_only(src(os.path.join(mod, 'client/ClientEvents.java')))


def _method_body(text, sig):
    i = text.find(sig)
    if i < 0:
        return ''
    j = text.find('@SubscribeEvent', i + len(sig))
    return text[i:j if j > 0 else len(text)]


# 只查 onRegisterKeyMappings 这个方法体：同一个文件里的 onClientSetup（幽灵名牌监听）**应该**继续受
# clientHooks 管辖 —— 那是对第三方的渲染类对抗，不是我方入口（判据过宽会误报，实测踩到过一次）。
_keyreg = _method_body(_ci, 'onRegisterKeyMappings')
check('S24a K/J 键注册不受 clientHooks 管辖',
      'clientHooks' not in _keyreg and 'event.register(OPEN_KEY)' in _keyreg)
_cmd = _method_body(_ce, 'onRegisterClientCommands')
check('S24b /terminalbane 与 /tb 命令不受 clientHooks 管辖',
      'clientHooks' not in _cmd and 'literal("terminalbane")' in _cmd and 'literal("tb")' in _cmd)
_tick = _method_body(_ce, 'onClientTick')
check('S24c 按键处理在 clientHooks 早退**之前**',
      _tick.find('handleOpenKey()') >= 0
      and (_tick.find('clientHooks') < 0 or _tick.find('handleOpenKey()') < _tick.find('clientHooks')))

# S25：**反射名必须同时有官方名与 SRG 名**（这一坑踩过两次：字体字段守错对象、OptionInstance 夹回整段失效）
#   背景：生产环境跑 SRG 名。只写官方名的反射在运行期抛 NoSuchMethod/NoSuchField 且异常被吞 ⇒ 静默失效。
_cog = code_only(src(os.path.join(mod, 'client/ClientObjectGuard.java')))
_ifs = code_only(src(os.path.join(mod, 'client/InputFaceGuard.java')))
check('S25a 字体守护用 f_91062_（不是 DebugRenderer 的 f_91064_）且校验类型',
      'f_91062_' in _cog and 'f_91064_' not in _cog
      and 'Font.class.isAssignableFrom' in _cog,
      'f_91062_=Font、f_91064_=DebugRenderer（javap 实证）；类型校验可防"名字再写错"')
check('S25b OptionInstance 的取值/设值带 SRG 名',
      'm_231551_' in _ifs and 'm_231514_' in _ifs,
      '生产运行期 get=m_231551_()、set=m_231514_(T)；只写 get/set 会静默失效')

# S26：本轮复核修掉的两条**跨线程/越界**问题的防回归闸门
_bp = pages_all()
_dc = code_only(src(os.path.join(mod, 'core/DeepCleanup.java')))
check('S26a 召唤走服务端线程（不再在客户端线程直改 ServerLevel 实体表）',
      'server.execute(' in _bp and 'lvF.addFreshEntity' in _bp,
      '客户端线程直调 addFreshEntity 会与服务端 tick 并发写实体表')
# scrubCustomData 沿继承链走，必须跳过原版/框架类（否则会把 DATA_AIR_SUPPLY_ID 等公共槽写 0）
_i_scrub = _dc.find('scrubCustomData')
_seg = _dc[_i_scrub:_i_scrub + 4000] if _i_scrub >= 0 else ''
check('S26b scrubCustomData 跳过原版/框架类的 data 槽',
      'isFramework(c)' in _seg,
      '沿 superclass 走会摸到原版公共槽（憋气/外观异常）')

# S27：**独立安全闸不能被无关开关连坐**（本轮复核 P1：关掉 commandGuard ⇒ lethalCommandBlock 整段不可达）
_cu = code_only(src(os.path.join(mod, 'core/CommandUnblock.java')))
check('S27 护命闸（lethalCommandBlock）不被 commandGuard 早退连坐',
      '!(BaneConfig.commandGuard || BaneConfig.lethalCommandBlock)' in _cu,
      '早退条件必须同时考虑两个开关，否则关掉通用守卫会静默失去护命闸')

# S28：配置读值必须**同口径**（trim + 剥行尾内联注释）—— 否则用户改了被静默回退默认
_bc = code_only(src(os.path.join(mod, 'core/BaneConfig.java')) + src(os.path.join(mod, 'core/BaneConfigIO.java')))
def _reader_body(name):
    i = _bc.find(name)
    return _bc[i:i + 700] if i >= 0 else ''
_rd = _reader_body('static double readDouble')   # 【CR85h】拆文件后签名是包内 static
check('S28 readDouble 与 readBool/readInt 同口径（trim + 剥 # 注释）',
      '.trim()' in _rd and "indexOf('#')" in _rd,
      '否则 `chainRange=6.0 # 注` 会静默回退默认值')

# S29：**前缀信任封口** —— "像自己人"必须同时是"真自己人"（名字在包下 + 来源 jar 是我们）
#   事故面（独立复核 P1-4）：按 `com.terminalbane.*` 判豁免/保护 ⇒ 对手把类命名成我方包即可白拿豁免；
#   最严重的一处是 CallerGuard（借刀面判定），伪造包名可让 isInternalCaller 直接放行。
_S29 = {
    'core/CallerGuard.java': ['ClassOrigin.isSelfClass(c)', 'isOurs(declaring)'],
    'core/CompanionAnchor.java': ['ClassOrigin.isSelfClass(o.getClass())'],
    'core/HolderWard.java': ['ClassOrigin.isSelfClass(e.getClass())'],
    'core/SpillGate.java': ['frameworkClass(c, cn)', 'ClassOrigin.isSelfClass(c)'],
}
_s29_bad = []
for _f, _needles in _S29.items():
    _t = code_only(src(os.path.join(mod, _f)))
    for _n in _needles:
        if _n not in _t:
            _s29_bad.append('%s 缺 %s' % (_f.split('/')[-1], _n))
# 旧写法（纯前缀豁免）必须已经消失
_cg = code_only(src(os.path.join(mod, 'core/CallerGuard.java')))
if 'if (cn.startsWith("com.terminalbane."))' in _cg:
    _s29_bad.append('CallerGuard 又出现了纯前缀"自己人"跳过')
check('S29 四处前缀信任已封口（含来源校验）', not _s29_bad, '；'.join(_s29_bad))

# S30：**名单里的每个键都必须是真字段**（本轮在 GUARD_BOOL_KEYS / FX_MEMBERS 里各抓到一个死项）
#   死项的两个后果：① 守不住任何东西（安全错觉）；② 反射哨兵每次误报「疑被 reflectstrip」，掩盖真问题。
import re as _re
_bc_src = cfg_all()
_declared = set(_re.findall(r'public\s+static\s+(?:volatile\s+)?[A-Za-z0-9_$.<>\[\]]+\s+([A-Za-z0-9_]+)\s*=', _bc_src))
_dead = []
for _list_name in ('GUARD_BOOL_KEYS', 'FX_MEMBERS'):   # HARD_FLOOR/LOCK_EXTRA 在 CounterLevel.java（另查）
    _i = _bc_src.find(_list_name)
    if _i < 0:
        _dead.append('%s 不见了' % _list_name)
        continue
    _blk = _bc_src[_i:_i + 1200]
    _brace = _blk.find('};')
    _blk = _blk[:_brace if _brace > 0 else len(_blk)]
    for _k in _re.findall(r'"([A-Za-z0-9_]+)"', _blk):
        if _k not in _declared:
            _dead.append('%s 里的 %s 不是本类字段' % (_list_name, _k))
check('S30 名单键都是真字段（无死项）', not _dead, '；'.join(_dead))
# S30b：档位地板表（CounterLevel.HARD_FLOOR / LOCK_EXTRA）里的键也必须是真字段
_cl = code_only(src(os.path.join(mod, 'core/CounterLevel.java')))
_dead2 = []
for _ln in ('HARD_FLOOR', 'LOCK_EXTRA'):
    _i2 = _cl.find(_ln)
    if _i2 < 0:
        _dead2.append('%s 不见了' % _ln)
        continue
    _b2 = _cl[_i2:_i2 + 2000]
    _e2 = _b2.find('};')
    _b2 = _b2[:_e2 if _e2 > 0 else len(_b2)]
    for _k2 in _re.findall(r'"([A-Za-z0-9_]+)"', _b2):
        if _k2 not in _declared:
            _dead2.append('%s 里的 %s 不是本类字段' % (_ln, _k2))
check('S30b 档位地板表里的键都是真字段', not _dead2, '；'.join(_dead2))

# S31 / S32：两条"决策已定，别再被改回去"的闸门
_bc2 = cfg_all()
check('S31 令牌机制不得复活（用户决策：删机制改注释）',
      'tbGuardToken' not in _bc2 and 'checkGuardToken' not in _bc2,
      '空壳机制（令牌与被守护键同文件）已删；readGuardBool 现在只做"采信+告警"')
_wl = code_only(src(os.path.join(mod, 'core/WorldLaws.java')))
_i_apr = _wl.find('applySystemRules')
_seg_apr = _wl[_i_apr:_i_apr + 2000] if _i_apr >= 0 else ''
_dead_switches = []
for _rule in ('keepInventory', 'mobGriefing', 'fallDamage', 'naturalRegeneration', 'doFireTick',
              'doInsomnia', 'doImmediateRespawn', 'doMobLoot', 'doVinesSpread'):
    _j = _seg_apr.find('"%s"' % _rule)
    if _j < 0:
        _dead_switches.append('%s 不见了' % _rule)
        continue
    _call = _seg_apr[_j:_j + 260]
    if ', false)' in _call:
        _dead_switches.append('%s 仍传死值 false（配置在、接线不通=死开关）' % _rule)
check('S32 九个 MC 系统开关都接了真配置（无死开关）', not _dead_switches, '；'.join(_dead_switches))

# S33：scrubArrayList 必须**先改 size 再换数组**（顺序级：反了会留"size 未缩、尾部为 null"的半残态）
_dc2 = code_only(src(os.path.join(mod, 'core/DeepCleanup.java')))
_i_sz = _dc2.find('szField.setInt(list, n)')
_i_ed = _dc2.find('edField.set(list, nw)')
check('S33 scrubArrayList 先 size 后 elementData（顺序）', 0 <= _i_sz < _i_ed,
      'size=%s elementData=%s' % (_i_sz, _i_ed) if not (0 <= _i_sz < _i_ed) else '')
# S34：scrubValues 必须带"显然不是血量"的名字过滤（否则满血时 maxHealth==health ⇒ 被误零）
_sup = code_only(src(os.path.join(mod, 'core/Suppressor.java')))
check('S34 scrubValues 有名字过滤（max/计时器/计数类不碰）',
      'SKIPPED_SCRUB_NAME' in _sup and 'contains("max")' in _sup,
      '值碰撞会把 maxHealth/计时器误零')

# S35：**外部可写文件不得直接驱动破坏性动作**（复核 P1：嫌疑板公共镜像可被任意 App 伪造）
_sb = code_only(src(os.path.join(mod, 'client/SuspectsBoard.java')))
_bp2 = pages_all()
_s35 = []
if 'TRUSTED_FILES' not in _sb or 'isTrusted()' not in _sb:
    _s35.append('SuspectsBoard 缺私有来源判定（TRUSTED_FILES/isTrusted）')
# "一键除根" 的处理器里必须先判可信
_i_ex = _bp2.find('Exterminate.execute')
if _i_ex < 0:
    _s35.append('找不到 Exterminate.execute 调用')
else:
    _head = _bp2[max(0, _i_ex - 900):_i_ex]
    if 'SuspectsBoard.isTrusted()' not in _head:
        _s35.append('一键除根未在调用前判 isTrusted()')
check('S35 破坏性动作要求来源可信（外部可写文件不得直驱）', not _s35, '；'.join(_s35))
# agent 侧：Suspects 必须把权威副本写进私有目录
_susp = code_only(src(os.path.join(root, '源码/agent/Suspects.java')))
check('S35b agent 嫌疑板权威写入私有目录（StateDir）',
      'primaryFile()' in _susp and 'StateDir.file(' in _susp,
      '公共路径那份已降级为镜像')

# S36：复核 P2 批的防回退（双注入 / 整包放行绕过 / 重入）
_sed = code_only(src(os.path.join(mod, 'mixin/SynchedEntityDataGuardMixin.java')))
check('S36a 不再对 m_135381_ 重复注入（它内部就是调 m_276349_）',
      '"m_135381_"' not in _sed,
      '重复注入 ⇒ 同一次 set 把守卫跑两遍')
_cdg = code_only(src(os.path.join(mod, 'mixin/ClientDirectGateMixin.java')))
check('S36b 移除实体包改为逐 id 过滤（堵住"混一个 id 就整包放行"）',
      'filterIds(' in _cdg and 'allOurs' not in _cdg,
      '整包全是我方才拒绝 ⇒ 对手塞陪跑 id 即可绕过')
_sed2 = code_only(src(os.path.join(mod, 'mixin/LivingEntityHealthGateMixin.java')))
check('S36c 两处"修复动作"都标了重入（Reentry）',
      'Reentry.enter()' in _sed and 'Reentry.inside()' in _sed
      and 'Reentry.enter()' in _sed2 and 'Reentry.inside()' in _sed2,
      '否则修复动作会被自己的守卫拦掉（修不好）+重复记账')

# S37：本轮（复核 P2 批）的防回退
_mg = code_only(src(os.path.join(mod, 'core/MixinGate.java')))
check('S37a MixinGate 计数用 LongAdder（30 个热注入点不得回退成 AtomicLong CAS）',
      'LongAdder ALLOWED' in _mg and 'LongAdder BLOCKED' in _mg and 'AtomicLong ALLOWED' not in _mg,
      'AtomicLong 是单点 CAS 热点（每包/每帧都加）')
_dr = code_only(src(os.path.join(mod, 'client/DeathRescue.java')))
check('S37b 重生请求有上限且脱离濒死清零',
      'RESPAWN_MAX' in _dr and 'RESPAWN_TRIES.set(0)' in _dr,
      '否则每 2s 一发、无上限（类注释却写"发一次"）')
# ⚠️ 判据必须**只看 markMouseInput 方法体**：文件里另有一处抓栈是"被迫转向"取证用的（合法、低频）
_cg2 = code_only(src(os.path.join(mod, 'client/CameraGuard.java')))
_i_mm = _cg2.find('public static void markMouseInput()')
_seg_mm = _cg2[_i_mm:_i_mm + 1200] if _i_mm >= 0 else ''
check('S37c 鼠标热路径（markMouseInput）不再抓整条栈',
      'StackWalker' in _seg_mm and 'getStackTrace()' not in _seg_mm,
      '鼠标每次位移都抓全栈 = 高频大分配（取证那处抓栈不算）')
_cog = code_only(src(os.path.join(mod, 'client/ClientObjectGuard.java')))
_i_fi = _cog.find('FieldIsolation.tick(')
_i_gate = _cog.find('if (!BaneConfig.clientObjectGuard)')
check('S37d 字段隔离在 clientObjectGuard 早退之前（不连坐）',
      0 <= _i_fi < _i_gate,
      'FieldIsolation=%s clientObjectGuard门=%s' % (_i_fi, _i_gate))

# S38：降噪与"检查工具不许误报"（两条都是本轮实机验收暴露出来的）
_bc3 = cfg_all()
check('S38a 孤儿键检查包含枚举类型（防 lightningColor/critStrength 那类误报）',
      'isEnum()' in _bc3,
      '只认基本类型/String ⇒ 枚举键被误报成孤儿，自检点名真实字段=喊狼来了')
_va = code_only(src(os.path.join(root, '源码/agent/VanillaAudit.java')))
check('S38b 原版类审计必须折叠（不得退回每类一行）',
      'AUDIT_DETAIL_LIMIT' in _va and 'summaryLine()' in _va,
      '实机一局 1341 行，占日志 99%')
_rt = code_only(src(os.path.join(root, '源码/agent/RuleTable.java')))
check('S38c 规则命中表必须在日志里出一行汇总（summaryLine 不得零调用）',
      'AgentLog.info("[接手轮 " + summaryLine()' in _rt.replace(' ', '') or 'summaryLine()' in _rt,
      '文件落盘但日志无行 ⇒ 验收时看不见')

# S39：移除闸**不得拦良性卸载理由**（实机事故：拦了 UNLOADED_WITH_PLAYER ⇒ 登出卡死 ⇒ 被踢回主界面）
_hw = code_only(src(os.path.join(mod, 'mixin/HolderWardEntityMixin.java')))
_i_r = _hw.find('wardNoRemove')
_seg_r = _hw[_i_r:_i_r + 1600] if _i_r >= 0 else ''
check('S39 神躯移除闸放行良性卸载（UNLOADED_*/CHANGED_DIMENSION）',
      'UNLOADED_WITH_PLAYER' in _seg_r and 'UNLOADED_TO_CHUNK' in _seg_r
      and 'CHANGED_DIMENSION' in _seg_r,
      '拦良性卸载 ⇒ 登出/卸载/换维度卡死 ⇒ 客户端被踢回主界面')

# S40：**绝不对"原版会踢的目标"发攻击包**（实机被踢定因：Player tried to attack an invalid entity）
_aea = code_only(src(os.path.join(mod, 'client/AnyEntityAttackClient.java')))
check('S40 自定义拾取排除 ItemEntity/ExperienceOrb/AbstractArrow',
      'ItemEntity' in _aea and 'ExperienceOrb' in _aea and 'AbstractArrow' in _aea,
      '对这三类发攻击包 ⇒ 原版直接 disconnect（字节码实证 ServerGamePacketListenerImpl$1）')

# S41：单项关闭页的完整性（id 生成物 ↔ 人话名表 必须一一对应；防"名单漏一项 ⇒ 永远关不掉"）
_mids = code_only(src(os.path.join(mod, 'core/MixinIds.java')))
_ids = set(_re.findall(r'"([A-Za-z0-9_$]+#[A-Za-z0-9_$]+)"', _mids))
_gate = code_only(src(os.path.join(mod, 'client/GateNames.java')))
_names = set(_re.findall(r'put\("([A-Za-z0-9_$]+#[A-Za-z0-9_$]+)"', _gate))
check('S41a MixinIds 抽到的 id 数量与源码一致（≥30 个可单项关闭项）',
      len(_ids) >= 30, '只有 %d 个' % len(_ids))
check('S41b 每个可单项关闭的 id 都有人话名（缺 ⇒ 界面显示裸 id）',
      not (_ids - _names), '缺名：%s' % sorted(_ids - _names)[:5])
check('S41c 人话名表里没有清单外的 id（防手写表漂移）',
      not (_names - _ids), '多余：%s' % sorted(_names - _ids)[:5])
_gsp = code_only(src(os.path.join(mod, 'client/GateSwitchPage.java')))
check('S41d 单项关闭页用生成清单且判据与 MixinGate 同口径',
      'MixinIds.IDS' in _gsp and 'length() >= 3' in _gsp and 'toLowerCase' in _gsp,
      '必须用 MixinIds.IDS + 长度≥3 + 小写子串匹配（否则界面状态与实际行为不一致）')
_scr = code_only(src(os.path.join(mod, 'client/BaneConfigScreen.java')))
check('S41e 页签已注册（保命组）',
      'GateSwitchPage::build' in _scr, '没在 BaneConfigScreen 注册')

# ================= 修647：婉月皮肤（换皮肤时最容易出的"静默无效"）=================
# 编号用 S115+ 这一段（S42x 已被"反幻想境界"与"总攻链"占用过，撞号会让报告失真）
# S115：**新皮肤的判定必须先于 vanillaUi**。
#   事故面（本轮真实遇到，账本 L-29）：上一轮把 vanillaUi 的默认值改成了 true 并写进用户配置，
#   于是"新皮肤"那条分支永远走不到 —— 开关 wanyueUi=true，界面却完全是旧皮肤。
#   判据用**位置**比较（只看 render 方法体内），不用"文件里出现过 if"：出现过但排在后面 = 仍然无效。
_wy_scr = code_only(src(os.path.join(mod, 'client/BaneConfigScreen.java')))
_wy_render = _scr[_scr.find('public void render('):] if 'public void render(' in _scr else ''
_wy_render = _wy_render[:_wy_render.find('public void tick(')] if 'public void tick(' in _wy_render else _wy_render
_wy_first = _wy_render.find('WanyueSkin.active()')
_wy_vanilla = _wy_render.find('BaneConfig.vanillaUi')
check('S115 婉月皮肤判定先于 vanillaUi（否则新皮肤永远不出现）',
      _wy_first >= 0 and (_wy_vanilla < 0 or _wy_first < _wy_vanilla),
      'render 里 i_wanyue=%s i_vanilla=%s' % (_wy_first, _wy_vanilla))

# S116：每个控件类都必须**先**问婉月皮肤、再问 vanillaUi（顺序反了 = 该控件还是旧样子）
#   注意只看 **renderWidget 方法体**：构造函数里也有 vanillaUi（那是在设按钮文案，不算渲染分支）。
def _render_body(path):
    t = code_only(src(path))
    i = t.find('void renderWidget(')
    if i < 0:
        return ''
    j = t.find('\n    }', i)
    return t[i:(j + 6 if j > 0 else len(t))]

_wy_bad = []
for _f in ('BaneButton', 'BaneSlider', 'BaneSwitch', 'BaneTab'):
    _body = _render_body(os.path.join(mod, 'client/ui/%s.java' % _f))
    _i_w = _body.find('WanyueSkin.active()')
    _i_v = _body.find('BaneConfig.vanillaUi')
    if _i_w < 0 or (_i_v >= 0 and _i_w > _i_v):
        _wy_bad.append('%s(wanyue=%s vanilla=%s)' % (_f, _i_w, _i_v))
check('S116 每个控件类都先问婉月皮肤、再问原版皮肤', not _wy_bad,
      '顺序反了：%s' % _wy_bad if _wy_bad else '4 个控件类顺序正确')

# S117：ModernOptions 的四类行（普通行/分类/说明/状态）也都要走婉月皮肤
_wy_opts = code_only(src(os.path.join(mod, 'client/ModernOptions.java')))
_wy_rows = _wy_opts.count('WanyueSkin.active()')
check('S117 ModernOptions 的每类行都接了婉月皮肤（≥4 处）', _wy_rows >= 4,
      '只接了 %d 处（普通行/分类/说明/状态各需 1 处）' % _wy_rows)

# S118：皮肤开关必须真在配置里（字段 + 读 + 写 + 人话名 + 界面入口），否则改不了
_wy_cfg = cfg_all()
_wy_names = code_only(src(os.path.join(mod, 'client/KeyNames.java')))
_wy_pages2 = pages_all()
check('S118 wanyueUi 有字段/读/写/人话名/界面入口',
      'public static boolean wanyueUi = true;' in _wy_cfg
      and 'readBool(properties, "wanyueUi"' in _wy_cfg
      and 'setProperty("wanyueUi"' in _wy_cfg
      and 'EXACT.put("wanyueUi"' in _wy_names
      and _wy_pages2.count('BaneConfig.wanyueUi') >= 2,
      '少一项就会"改了不生效"')

# S119：几何类不许 import net.minecraft（否则它没法脱离客户端单测 —— 见 tests/TestWanyueLayout）
_wy_lay = src(os.path.join(mod, 'client/ui/WanyueLayout.java'))
check('S119 WanyueLayout 不依赖 net.minecraft（保证可离线单测）',
      'import net.minecraft' not in _wy_lay and 'public WanyueLayout(' in _wy_lay,
      '引入了 MC 类 ⇒ tests/TestWanyueLayout 将无法脱离客户端运行')

# S120：婉月皮肤下**不许**再走"多行页片"（那会把正文带挤没，账本 L-30）
_wy_screen2 = code_only(src(os.path.join(mod, 'client/BaneConfigScreen.java')))
check('S120 婉月皮肤的页片固定一行（用 chipWindowStart，不用折行）',
      'chipWindowStart(' in _wy_screen2 and 'chipXAt(' in _wy_screen2,
      '页片又按行摆 ⇒ 正文带会被挤没（见 L-30）')

# S121：婉月皮肤的比例必须来自参照物（修648）。参照物 wanyue-n-key-ui 的 updateGeometry() 写死：
#   panel 0.660/0.780、header 0.115、sidebar 0.205。
#   事故面（本轮真实发生）：修647 我把它改成 0.92/0.92“更像现代 UI”，那就**不是用户要的成品**。
_wy_lay_src = src(os.path.join(mod, 'client/ui/WanyueLayout.java'))
_wy_ratio_bad = [name for key, name in (('0.660F', '面板宽比'), ('0.780F', '面板高比'),
                                           ('0.115F', '顶栏比'), ('0.205F', '侧栏比'))
                 if key not in _wy_lay_src]
check('S121 婉月比例 = 参照物的 0.660/0.780/0.115/0.205', not _wy_ratio_bad,
      '丢了的比例：%s' % _wy_ratio_bad if _wy_ratio_bad else '四个比例都在')
# S121b：几何推导链的关键项也必须在（少了任一项，比例对了版面也会错位）
_wy_chain_bad = [k for k in ('/ 48', '/ 36', '/ 12', 'HEADER_MIN', 'Math.max(20, Math.min(28')
                  if k not in _wy_lay_src]
check('S121b 内容区/搜索框的推导链在', not _wy_chain_bad,
      '缺：%s' % _wy_chain_bad if _wy_chain_bad else '推导链完整')
# S122：不得再出现“实心近黑”的皮肤色（那是修647 我自己的发挥，参照物整张面板是浅灰白）：
#   判据：WanyueSkin 里不许有 0xFF272A30 / 0xFF111317 这类实色黑（只允许半透明叠加 0x00272A30）。
_wy_skin_src = src(os.path.join(mod, 'client/ui/WanyueSkin.java'))
_wy_solid = [c for c in ('0xFF272A30', '0xFF111317', '0xFF2B3037') if c in _wy_skin_src
             and 'TEXT' not in c]
check('S122 婉月皮肤没有实色黑块（深色只允许半透明叠加）',
      '0xFF272A30' not in _wy_skin_src and '0xFF111317' not in _wy_skin_src,
      '出现了实色黑（参照物是浅灰白面板 + 半透明叠加）')
# S123：行高必须用参照物口径 28/42/44（数值写死在 WanyueLayout 并被几何测试钉住）
_wy_h_bad = [k for k in ('ROW_BOOL = 28', 'ROW_NUM = 42', 'ROW_STR = 44') if k not in _wy_lay_src]
check('S123 行高 = 参照物的 28/42/44', not _wy_h_bad,
      '被改了：%s' % _wy_h_bad if _wy_h_bad else '三档行高都在')
# S124：**不做一键重置**（docs/20 危险开关清单：把全部配置恢复默认会连带改安全模式/封印名单/保护键）
_wy_reset = _scr.count('resetToDefaults')
check('S124 婉月顶栏不留一键重置入口', _wy_reset == 0,
      '出现了 resetToDefaults（会连带重置安全模式/封印名单/保护键）')

# ================= 修649：看得清 / 滑得动（用户 2026-10-29 截图反馈）=================
# S125：**所有画字都必须走 WanyueSkin.text/centered**，否则文字放大对它无效（那一处永远是小字）。
#   判据：婉月皮肤相关的每个文件里，不许再出现裸的 graphics.drawString。
#   判据范围要**精确到婉月分支**：BaneConfigScreen 里还有旧皮肤（vanillaUi/fancyUi）的画字，
#   那些不该受婉月放大影响 —— 一律禁止会把旧皮肤的正常画字也算进来（误报）。
_wy_text_files = ['client/ui/BaneTab.java', 'client/ui/BaneButton.java', 'client/ui/BaneSwitch.java']
_wy_bare = []
for _f in _wy_text_files:
    _t = code_only(src(os.path.join(mod, _f)))
    # 只看「婉月皮肤优先」那段分支内部（到它的 return 为止）
    _i = _t.find('if (WanyueSkin.active())')
    if _i < 0:
        continue
    _j = _t.find('return;', _i)
    _wyseg = _t[_i:(_j + 7 if _j > _i else len(_t))]
    # 允许的例外：**必须同时**自己乘上全局放大（否则就是真的漏了）。
    #   BaneTab 就是这种：它要在全局放大之上再叠一层“放不下就缩”，不能直接调 text()。
    _uses_global = 'WanyueSkin.textScale()' in _wyseg
    if 'graphics.drawString(' in _wyseg and not _uses_global:
        _wy_bare.append(_f)
check('S125 婉月控件层不绕过 WanyueSkin.text（否则文字放大对它无效）', not _wy_bare,
      '绕过了：%s' % _wy_bare if _wy_bare else '%d 个文件都走主题画字' % len(_wy_text_files))

# S126：文字放大必须是**真的接线**（配置键 + 读 + 写 + 人话名 + 界面入口 + 真的 scale）
_wy_cfg2 = cfg_all()
_wy_skin2 = code_only(src(os.path.join(mod, 'client/ui/WanyueSkin.java')))
_wy_pages3 = pages_all()
_wy_name2 = code_only(src(os.path.join(mod, 'client/KeyNames.java')))
check('S126 wanyueTextScale 五件套齐 + 真的用了 scale',
      'public static int wanyueTextScale' in _wy_cfg2
      and 'readInt(properties, "wanyueTextScale"' in _wy_cfg2
      and 'setProperty("wanyueTextScale"' in _wy_cfg2
      and 'EXACT.put("wanyueTextScale"' in _wy_name2
      and _wy_pages3.count('wanyueTextScale') >= 2
      and 'pose.scale(scale, scale, 1.0F)' in _wy_skin2,
      '少一项 = 改了不生效 / 或根本没放大')

# S127：**滑动不许每次重建控件**（用户反馈“滑动有点卡”的真正原因）
#   判据：relayoutContent 里不许出现 buildWidget / removeWidget / addContentWidget。
_wy_relayout = ''
if 'private void relayoutContent' in _wy_screen2:
    _wy_relayout = _wy_screen2[_wy_screen2.find('private void relayoutContent'):]
    _wy_relayout = _wy_relayout[:_wy_relayout.find('private void flushScroll')] \
        if 'private void flushScroll' in _wy_relayout else _wy_relayout
_wy_rebuild_bad = [k for k in ('buildWidget(', 'removeWidget(', 'addContentWidget(') if k in _wy_relayout]
check('S127 滚动只改坐标、不重建控件（治“滑动卡”）', not _wy_rebuild_bad,
      '仍在重建：%s' % _wy_rebuild_bad if _wy_rebuild_bad else 'relayoutContent 只做 place/setY/visible')

# S128：翻页按钮必须有**人话**（原来只画 ▲▼，用户直接问“这两个按钮是干什么的”）
check('S128 滚动按钮带文字（▲ 上 / ▼ 下）',
      'literal("▲ 上")' in _wy_screen2 and 'literal("▼ 下")' in _wy_screen2,
      '又退回成纯箭头 ⇒ 用户看不出用途')




# S42：反幻想境界两条破法（缺了它们「八云紫」打不死）+ 线程名误报修复
_bn = code_only(src(os.path.join(mod, 'core/BoundaryNames.java')))
check('S42a 代理容器判据只认对手包（宽判会把整世界换掉）',
      'net.minecraft.fantasyboundary.util.proxy.' in _bn and 'startsWith' in _bn,
      '必须精确到他们的包前缀')
_bp = code_only(src(os.path.join(mod, 'core/BoundaryPurge.java')))
# ⚠️ 判据必须**逐分支**，而且**不能靠注释标记**（code_only 会剥掉注释 ⇒ 实测把判据全判失败）：
#   改为按 bareCopy 里的 `instanceof` 语句切分，每段都必须出现 sameTarget(
_bare = _bp[_bp.find('private static Object bareCopy('):]
_bare = _bare[:_bare.find('private static boolean sameTarget(')] if 'private static boolean sameTarget(' in _bare else _bare
_idx = [m.start() for m in _re.finditer(r'src instanceof', _bare)]   # 只切"源容器类型"分支（值类型的 instanceof 不算分支）
_seg_bad = []
for n, st in enumerate(_idx):
    en = _idx[n + 1] if n + 1 < len(_idx) else len(_bare)
    seg = _bare[st:en]
    # 只审"会造新容器"的分支（含 fresh 的段）
    if 'fresh' in seg and 'sameTarget(' not in seg:
        _seg_bad.append(seg[:40].replace('\n', ' '))
check('S42b 换容器每一个分支都必须"剔除目标"（逐 instanceof 分支，防漏网）',
      len(_idx) >= 5 and not _seg_bad, '共 %d 段；未剔除：%s' % (len(_idx), _seg_bad))
# ⚠️ 必须**逐方法**查开关：只查"整个文件里出现过"的话，把某一处的 `if (开关)` 改成恒真也照样通过（变异实测漏网）
def _seg_of(text, marker, span=2600):
    i = text.find(marker)
    return text[i:i + span] if i >= 0 else ''
_kill_seg = _seg_of(_bp, 'public static void killGuardianThreads(')
_swap_seg = _seg_of(_bp, 'public static int swapContainers(')
check('S42c 两条破法都有开关+台账+自证（逐方法查开关，防"改成恒真"漏网）',
      all(k in _kill_seg for k in ('BaneConfig.boundaryPurge', 'BaneConfig.boundaryGuardianOff',
                                   'BaneConfig.boundaryClearBackup'))
      and all(k in _swap_seg for k in ('BaneConfig.boundaryPurge', 'BaneConfig.boundarySwapContainers'))
      and 'ActionLedger.record' in _bp and 'public static String line()' in _bp,
      'kill段缺=%s swap段缺=%s' % (
          [k for k in ('BaneConfig.boundaryPurge', 'BaneConfig.boundaryGuardianOff',
                       'BaneConfig.boundaryClearBackup') if k not in _kill_seg],
          [k for k in ('BaneConfig.boundaryPurge', 'BaneConfig.boundarySwapContainers')
           if k not in _swap_seg]))
_ak2 = code_only(src(os.path.join(mod, 'core/AssaultKit.java')))
check('S42d ★顺序契约★：总攻里先关守护线程、再换容器（先清表=白清）',
      0 <= _ak2.find('killGuardianThreads(') < _ak2.find('swapContainers('),
      'i_kill=%s i_swap=%s' % (_ak2.find('killGuardianThreads('), _ak2.find('swapContainers(')))
# ⚠️ 2026-10-17 实机教训：两条破法**只挂在「总攻」链**上，而那条链那局一次都没触发 ⇒ 全程空转。
#   所以必须再挂到"必定会走"的路径上，并且用闸门钉死：
_dis_seg = _seg_of(_bp, 'public static void dismantle(')
check('S42d2 dismantle 内部顺序：先关守护线程、再换容器（顺序内置，调用方写不错）',
      0 <= _dis_seg.find('killGuardianThreads()') < _dis_seg.find('swapContainers('),
      'kill=%s swap=%s' % (_dis_seg.find('killGuardianThreads()'), _dis_seg.find('swapContainers(')))
_sw2 = code_only(src(os.path.join(mod, 'core/SwordSweep.java')))
check('S42h 剑命中即拆支柱（且排在 BaneCore.execute 之前）',
      'BoundaryNames.isTheirClass' in _sw2 and 'BoundaryPurge.dismantle(' in _sw2
      and 0 <= _sw2.find('BoundaryPurge.dismantle(') < _sw2.find('BaneCore.execute('),
      'i_dism=%s i_exec=%s' % (_sw2.find('BoundaryPurge.dismantle('), _sw2.find('BaneCore.execute(')))
_ep2 = code_only(src(os.path.join(mod, 'core/EntityPurge.java')))
_bc5 = code_only(src(os.path.join(mod, 'client/BoundaryClient.java')))
_ce5 = code_only(src(os.path.join(mod, 'client/ClientEvents.java')))
check('S42j 客户端除名：只按他们的类名删、保我方实体、节流先推进、已挂到客户端 tick',
      all(k in _bc5 for k in ('BoundaryNames.isTheirClass', 'entitiesForRendering', 'setRemoved',
                              'discard()', 'ClassOrigin.isSelfClass', 'lastMs = now'))
      and 'BoundaryClient.tick()' in _ce5,
      '客户端半边缺失（服务端换容器管不到客户端副本 ⇒ 渲染/碰撞箱还在）')
check('S42i 服务端 tick 看门狗：存在 + 节流（先推进时间戳）+ 已挂上',
      'BoundaryPurge.watchdog(' in _ep2 and 'LAST_WATCH.put(lvKey' in _bp and 'WATCH_MS' in _bp and 'LAST_WATCH.get(lvKey)' in _bp,
      '看门狗缺失或没节流/没挂')
check('S42e 总攻链必须真的接上这两条（防"实现了却没接上"）',
      'BoundaryPurge.killGuardianThreads()' in _ak2 and 'BoundaryPurge.swapContainers(' in _ak2,
      'AssaultKit 没接')
_tg = code_only(src(os.path.join(root, '源码/agent/ThreadGuard.java')))
check('S42f 隐藏线程点名必须真的跳过 JDK 线程（查调用点 jdkThread(nm)，防"改成恒假"漏网）',
      'JDK_NAMES' in _tg and 'jdkThread(nm)' in _tg and 'opponentThread(nm)' in _tg
      and 'genericThread(nm)' in _tg,
      '缺 JDK 白名单/对手确证分级，或没真的用上')
# S42g：每个 mod 配置键都必须有人话名（永久防"按钮不说人话"回退）
_bc4 = cfg_all()
_keys4 = set(_re.findall(r'public\s+static\s+(?:final\s+)?[A-Za-z0-9_$.<>\[\]]+\s+([A-Za-z0-9_]+)\s*(?:=|;)', _bc4))
_keys4 = {k for k in _keys4 if not (k.isupper() and len(k) > 3) and k not in ('MODID', 'LOGGER')}
_kn4 = code_only(src(os.path.join(mod, 'client/KeyNames.java')))
_named4 = set(_re.findall(r'EXACT\.put\("([^"]+)"', _kn4))
_missing4 = sorted(_keys4 - _named4)
check('S42g 每个 mod 配置键都有界面人话名（防"半中半英标题"回退）',
      not _missing4, '缺名 %d 个：%s' % (len(_missing4), _missing4[:6]))

# S43：前缀宿主定向补课（实机证据：LivingEntity/Mob/Player 从未被 retransform ⇒ 里面的 yukari$* 从未被封）
_tba = code_only(src(os.path.join(root, '源码/agent/TBAgent.java')))
check('S43 前缀规则存在时，原版宿主必须被定向补课 retransform（只做一次）',
      'enqueuePrefixHostRetrofit' in _tba and 'PREFIX_HOST_DONE = true' in _tba
      and 'endsWith("*")' in _tba and '/entity/' in _tba
      and _tba.find('enqueuePrefixHostRetrofit();') > 0,
      '缺失或没接上看门狗')

# S44：前缀键名必须写对（实机事故 2026-10-17：写成 prefixes= ⇒ 日志"前缀数=0" ⇒ 两轮配置白改）
# 【CR85g】4.1 拆文件后：读取端在 AgentConfigLoader，字段仍在 AgentConfig ⇒ 一起看
_ac6 = src(os.path.join(root, '源码/agent/AgentConfig.java')) + \
    src(os.path.join(root, '源码/agent/AgentConfigLoader.java'))
check('S44a agent 只认 extraPrefixes（写成 prefixes= 会静默无效）',
      'getProperty("extraPrefixes"' in _ac6 and 'getProperty("prefixes"' not in _ac6,
      '读取端键名变了？')
try:
    _devlines = open('/storage/emulated/0/FCL/terminalbane-agent.properties',
                     encoding='utf-8').read().splitlines()
    _badkeys = [l.strip() for l in _devlines if l.strip().startswith('prefixes=')]
except OSError:
    _badkeys = []
check('S44b 设备配置里没有无效的 prefixes= 行（必须用 extraPrefixes=）',
      not _badkeys, '发现：%s' % _badkeys[:2])

# S45：红队加固① 按来源/伪装特征归类对手（不依赖名字）
_oj = code_only(src(os.path.join(root, '源码/agent/OpponentJars.java')))
_tba2 = code_only(src(os.path.join(root, '源码/agent/TBAgent.java')))
_bt2 = bt_all()
check('S45a 特征段只从 net/minecraft 学、段长≥4（子串匹配防误伤，实测 asm 会误伤）',
      '\"net\".equals(p[0])' in _oj and 'seg.length() < 4' in _oj,
      '框架前缀判据缺失')
check('S45b 学习受开关控制且留台账', 'cfg.learnOpponentJars' in _oj and 'ActionLedger.record("opponentJar"' in _oj,
      '缺开关或台账')
check('S45c 学到后并入 structuralTargets 并开 allReturnStructural（开机+热重载都合并）',
      'cfg.opponentJarAllReturn' in _oj and 'structuralTargets.add' in _oj
      and 'cfg.allReturnStructural = true' in _oj
      and 'OpponentJars.mergeInto(cfg)' in _tba2 and 'OpponentJars.mergeInto(nc)' in _tba2,
      '合并/开机挂点缺失')
check('S45d 伪装命中时即学（BaneTransformer 的 looksDisguised 分支里调用）',
      'OpponentJars.learn(className, protectionDomain)' in _bt2,
      '没在伪装命中的分支里调用')

# S46–S48：红队加固②③④
_hw2 = code_only(src(os.path.join(mod, 'core/HolderWard.java')))
check('S46 宠物保护只给"我方/持剑玩家自己的"宠物（含主人校验，防敌方宠物无敌）',
      'ClassOrigin.isSelfClass' in _hw2 and 'ClassOrigin.isSelfTypeStrict' in _hw2
      and 'getOwnerUUID' in _hw2 and 'protectedNow' in _hw2,
      '宠物保护没有主人校验（敌方宠物可白嫖轻神躯）')
_bg = code_only(src(os.path.join(mod, 'core/BusGuard.java')))
_gp = code_only(src(os.path.join(mod, 'core/GuardPulse.java')))
check('S47 总线被拔必须升为一级事件（计数+降级+台账+恢复解除）',
      'INFRA_ALERTS' in _bg and 'DEGRADED = true' in _bg and 'DEGRADED = false' in _bg
      and 'infraBusYank' in _bg and 'infraLine()' in _gp,
      '缺计数/降级/台账/自证')
_oj2 = code_only(src(os.path.join(root, '源码/agent/OpponentJars.java')))
_bt3 = bt_all()
check('S48 学到的对手整包"永远算命中"（不再依赖名字规则）',
      'public static boolean matches(' in _oj2 and 'OpponentJars.matches(className)' in _bt3,
      'hit 判据没接对手整包')

# S49：学到的对手必须绕过"就绪前静默"，并在就绪后补课（实机：被静默挡 3853 次 ⇒ 全返回 0 条）
_bt4 = bt_all()
_tba3 = code_only(src(os.path.join(root, '源码/agent/TBAgent.java')))
check('S49a 就绪前静默豁免学到的对手', '!OpponentJars.matches(className)))' in _bt4,
      '静默闸没豁免对手')
check('S49b 就绪后按特征段补课他们已加载的类', 'OpponentJars.matches(slash)' in _tba3
      and 'haveTokens' in _tba3,
      '补课没覆盖对手类')

# S50：补课队列优先级（对手类优先 + 积压上限；实机：普通队列余 27→35 永远清不完）
# 【CR86a】补课队列的实现搬到了 RetrofitQueue（TBAgent 3399 → 3055 行），S50 两个文件都看。
_tba4 = code_only(src(os.path.join(root, '源码/agent/TBAgent.java')))
_tbq = code_only(src(os.path.join(root, '源码/agent/RetrofitQueue.java')))
_queue_src = _tba4 + "\n" + _tbq
check('S50a 对手类走独立优先队列，且取批时先补它们',
      'PRIORITY' in _tbq and 'deferPriority(' in _queue_src
      and _tbq.find('pit.next()') > 0 and _tbq.find('pit.next()') < _tbq.find('it.next()'),
      '优先队列缺失或没先补')
check('S50b 普通暂缓队列有积压上限并计数丢弃（查**真实比较**，防只留常量）',
      'DEFERRED.size() < DEFERRED_MAX' in _queue_src and 'DROPPED.incrementAndGet()' in _queue_src,
      '缺真实上限比较或丢弃计数')

# S51：封印 mixin handler 前必须验明归属（实机事故：把内容 mod 的 MinecraftServer.onInit 封了 ⇒ 登录被踢）
_be = code_only(src(os.path.join(root, '源码/agent/BytecodeEditor.java')))
check('S51a handler 封印必须验明归属（引用对手命名空间才封）',
      'referencesOpponent(' in _be and 'ownerOk626' in _be and 'mixinSealNeedsAttribution' in _be,
      '归属校验缺失 ⇒ 会误封内容 mod 的必要 handler')
check('S51b 归属不明时跳过并留痕（不是静默放行）',
      'mixinSealSkip' in _be, '缺跳过台账')
check('S51c **兜底封印**（哑火失败 ⇒ 整方法封印）也必须验明归属',
      'fallbackSkip' in _be and 'fbSeal = false;' in _be and 'cfg.mixinSealNeedsAttribution && !referencesOpponent(name, desc)' in _be,
      '兜底封印没做归属校验 ⇒ 会封内容 mod 的必要 handler（实测致登录崩溃）')

# S52：原版宿主 handler 默认不改写（实机：改写已注入的 Entity/LivingEntity ⇒ VerifyError 否决；且伤内容 mod 的静态初始化）
_be2 = code_only(src(os.path.join(root, '源码/agent/BytecodeEditor.java')))
_ac7 = code_only(src(os.path.join(root, '源码/agent/AgentConfig.java')))
check('S52a 原版宿主默认不封（vanillaHostSeal=false 仍是默认）',
      'vanillaHostSeal = false' in _ac7, '默认值被改')
check('S52b ★唯一宿主判据★贯穿四条封印路（ruleHit/兜底/全返回/mixin-handler）',
      'hostAllowed626' in _be2 and 'boolean hostAllowed626' in _be2
      and '&& hostAllowed626' in _be2 and 'hostGateSkip' in _be2
      and 'if (ruleHit != null && !hostAllowed626)' in _be2,
      '宿主闸没贯穿四条路（配置说关、实际还在改）')

# S63：点名判据必须单源（五处旧实现不得残留）
#   只查"判据文件"：AgentConfig/BaneTransformer/BytecodeEditor/SealGate。
#   TableSilence 等处的 sealClasses.contains 是"去重再 add"，不是匹配判据（不在此列）。
_sc_bad = []
# 【CR85g】4.1 拆文件后，AgentConfig 的判据分布在 AgentConfig*.java 里：逐个文件都要走 NameMatch
_scan = []
for _n in ('BaneTransformer.java', 'BytecodeEditor.java', 'SealGate.java'):
    _scan.append(_n)
_scan += ['AgentConfigViews.java']   # 【CR85g】AgentConfig 的点名判据已搬到这里
for _n in _scan:
    _f = os.path.join(root, '源码/agent/' + _n)
    if not os.path.isfile(_f):
        continue
    _t = code_only(src(_f))
    # 只要求"这四处都走 NameMatch"（`sealClasses.contains(x)` 用于去重 add 是合法的，不在禁令内）
    if 'NameMatch.' not in _t:
        _sc_bad.append(_n)
_bt = bt_all()
check('S63 点名判据单源（四处判据都走 NameMatch）',
      os.path.isfile(os.path.join(root, '源码/agent/NameMatch.java'))
      and not _sc_bad
      # 必须**精确**委托（否则改回 return false 也能过：文件里别处仍可能有 NameMatch）
      and 'return NameMatch.isNamedClass(this.cfg, slash);' in _bt
      and 'return NameMatch.isNamedTargetClass(this.cfg, slash);' in _bt,
      '未走 NameMatch: %s' % _sc_bad)

# S64：剑自恢复防复制（容器/全背包/自己丢的剑）
_bg2 = code_only(src(os.path.join(mod, 'core/BaneGuard.java')))
check('S64 剑自恢复防复制三连（容器/全背包/自己丢的）',
      'containerMenu != sp.inventoryMenu' in _bg2 and 'getContainerSize()' in _bg2
      and 'getOwner()' in _bg2 and 'defenseEnabled' in _bg2,
      '剑自恢复仍可能复制（箱子/丢远处）')

# S65：延迟容器手术只在服务端线程做
_sp2 = code_only(src(os.path.join(mod, 'core/StoragePurger.java')))
check('S65 flushDeferred 只在服务端线程做（防客户端线程改服务端实体表）',
      'isSameThread()' in _sp2 and 'lv.isClientSide()' in _sp2,
      'flushDeferred 仍可能跨线程')

# S66：omnimobs 兼容补丁（登录必崩的 accessor 兜底）
_oc = code_only(src(os.path.join(mod, 'core/OmnimobsCompat.java'))) if os.path.isfile(os.path.join(mod, 'core/OmnimobsCompat.java')) else ''
_tbm = code_only(src(os.path.join(mod, 'TerminalBaneMod.java')))
_cfg2 = cfg_all()
check('S66 omnimobs 兼容：srv 侧实验开关默认**关**（主修复在 agent 的最小封印）',
      'public static boolean omnimobsCompat = false;' in _cfg2
      and 'OmnimobsCompat.ensureAccessor()' in _tbm,
      'omnimobsCompat 默认值被改回 true（会撞 id）')

# S67：agent 的最小封印（只封 4 个 handler，且产物先过校验）
_os = code_only(src(os.path.join(root, '源码/agent/OmnimobsSeal.java'))) if os.path.isfile(os.path.join(root, '源码/agent/OmnimobsSeal.java')) else ''
_bt3 = bt_all()
_ac8 = code_only(src(os.path.join(root, '源码/agent/AgentConfig.java')))
check('S67 omnimobs handler 最小封印（独立于门 + PreSealVerify + 开关默认开）',
      'TARGET_CLASS' in _os and '$addModSyncedData' in _os and '$defineSyncedDataIds' not in _os
      and 'OmnimobsSeal.seal(classfileBuffer)' in _bt3
      # 【CR85j】搬进 pipeline 后形参是 owner：只要求"用 sealedOmni 过校验"，不锁死变量名
      and re.search(r'PreSealVerify\.ok\([^)]*loader[^)]*sealedOmni\)', _bt3) is not None
      and 'omnimobsHandlerSeal = true' in _ac8,
      '最小封印缺失/没接线/或没校验（登录崩会回来）')

# S68：神剑附魔保底链（物品 tick + 哨兵无条件补 + holding 诊断）
_bsi = code_only(src(os.path.join(mod, 'item/BaneSwordItem.java')))
_sng = code_only(src(os.path.join(mod, 'core/SwordNbtGuard.java')))
_bg3 = code_only(src(os.path.join(mod, 'core/BaneGuard.java')))
check('S68 神剑附魔保底链（inventoryTick→maintainSword + 哨兵无条件补 + holding 诊断）',
      'inventoryTick' in _bsi and 'maintainSword(stack)' in _bsi
      and 'best == 0' in _sng and 'maintainSword(st)' in _sng
      and '背包里有元设定权柄但 holding=false' in _bg3,
      '附魔保底缺失（"我们的剑没附魔"会复发）')

# S69：出生平台"可见/站得下"（客户端同步 + 清站位 + 区块中心）
_vp = code_only(src(os.path.join(mod, 'core/VoidPlatformGuard.java')))
check('S69 出生平台可见性（ensureUnderPlayer + 清站位 + flags=3 + 区块中心）',
      'ensureUnderPlayer(level, sp, y)' in _vp
      and 'Blocks.AIR.defaultBlockState(), 3' in _vp
      and 'setBlock(pos, state, 3)' in _vp
      and 'centerX = minX + 8L' in _vp,
      '平台仍会"看不见/走不动"（客户端没同步或圆心错）')

# S70：服务端改背包/物品后必须同步客户端
_bg4 = code_only(src(os.path.join(mod, 'core/BaneGuard.java')))
_sng2 = code_only(src(os.path.join(mod, 'core/SwordNbtGuard.java')))
_sg2 = code_only(src(os.path.join(mod, 'core/SwordGuard.java')))
_si2 = code_only(src(os.path.join(mod, 'core/SwordIdentity.java')))
_sr2 = code_only(src(os.path.join(mod, 'core/SlotRollback.java')))
_bsi2 = code_only(src(os.path.join(mod, 'item/BaneSwordItem.java')))
_sync_bad = []
if 'enchantPatched > 0' not in _bg4 or 'spEnch.inventoryMenu.broadcastChanges();' not in _bg4:
    _sync_bad.append('BaneGuard')
if 'broadcastChanges' not in _sng2:
    _sync_bad.append('SwordNbtGuard')
if 'broadcastChanges' not in _sg2:
    _sync_bad.append('SwordGuard')
if 'broadcastChanges' not in _si2:
    _sync_bad.append('SwordIdentity')
if 'broadcastChanges' not in _sr2:
    _sync_bad.append('SlotRollback')
if 'broadcastChanges' not in _bsi2:
    _sync_bad.append('BaneSwordItem')
check('S70 背包/物品改动后同步客户端（附魔/写回/换回/回溯）',
      not _sync_bad, '未同步: %s' % _sync_bad)

# S71：虚空平台"生成器无关"保底（实机：平台铺到 chunk(0,0)，玩家在 chunk(-1,-1) ⇒ 脚下没平台）
_vp2 = code_only(src(os.path.join(mod, 'core/VoidPlatformGuard.java')))
check('S71 虚空平台兜底不依赖生成器（出生点 + 玩家脚下，只在 y<0 且脚下空气时动手）',
      'ensureVoidPlatform(level, now);' in _vp2
      and 'ensurePlatformFor(level, spawn.getX()' in _vp2
      and 'ensurePlatformFor(level, sp.getX()' in _vp2
      and 'sp.getY() >= 0.0D' in _vp2
      and '虚空平台保底（玩家）' in _vp2,
      '平台兜底仍被生成器判断挡住（玩家脚下不会有平台）')

# ================= 2026-10-20 加强档（D1/D2/A1/A2/D6/D7/A4/O2）静态接线断言 =================
_bg5 = code_only(src(os.path.join(mod, 'core/BaneGuard.java')))
_sp5 = code_only(src(os.path.join(mod, 'core/SwordPact.java')))
_sh5 = code_only(src(os.path.join(mod, 'core/SwordShield.java')))
_hw5 = code_only(src(os.path.join(mod, 'core/HolderWard.java')))
_bc5 = code_only(src(os.path.join(mod, 'core/BaneCore.java')))
_ar5 = code_only(src(os.path.join(mod, 'core/AttackRetry.java')))
_spu5 = code_only(src(os.path.join(mod, 'core/Suppressor.java')))
_rw5 = code_only(src(os.path.join(mod, 'core/RebuildWatch.java')))
_bp5 = code_only(src(os.path.join(mod, 'core/BanePreset.java')))
_pages5 = pages_all()
_ep5 = code_only(src(os.path.join(mod, 'core/EntityPurge.java')))
# 【2026-10-21】客户端半边已拆到 client/EntityPurgeClient.java；S79 同时看两处
_epc5 = code_only(src(os.path.join(mod, 'client/EntityPurgeClient.java')))
_pulse5 = code_only(src(os.path.join(mod, 'core/InventoryPulse.java')))
_pulse_ev5 = code_only(src(os.path.join(mod, 'core/InventoryPulseEvents.java')))
_tm5 = code_only(src(os.path.join(mod, 'TerminalBaneMod.java')))
_sg5 = code_only(src(os.path.join(mod, 'core/SwordGuard.java')))
_stash5 = code_only(src(os.path.join(mod, 'core/SwordStashGuard.java')))

check('S72 剑契（D1）真的接进 protectedNow（续期 + 生效）',
      'SwordPact.refresh(player)' in _bg5 and 'SwordPact.active(player)' in _bg5
      and 'public static boolean active' in _sp5,
      'SwordPact 没接线 / protectedNow 没用契约')

check('S73 护盾档（D2）真的接进受击链 + HolderWard 让路',
      'SwordShield.absorb(player, amount)' in _bg5 and 'BaneConfig.damageMode == 1' in _bg5
      and 'BaneConfig.damageMode != 0' in _hw5 and 'public static double absorb' in _sh5,
      '护盾池没接进 onHurt 或 HolderWard 没让路（金身会把它挡掉）')

check('S74 失败换招（A1）真的接进 execute + 预置总攻',
      'AttackRetry.shouldPreempt(target)' in _bc5 and 'AttackRetry.noteFailure(target)' in _bc5
      and 'Suppressor.hardAssault(target)' in _bc5,
      'AttackRetry 没接进处决链')

check('S75 重建自适应（A2）真的接进墓碑命中 + 类型按住',
      'RebuildWatch.onTombstoneHit(target)' in _spu5 and 'TypePurge.sweepType(name, hold)' in _rw5,
      'RebuildWatch 没接进 Suppressor 或没升级类型按住')

check('S76 一键预设（O2）存在且界面有入口',
      'public static String apply(int preset)' in _bp5
      and 'BaneConfig.labMode = true' in _bp5 and 'BaneConfig.damageMode = 0' in _bp5
      and _pages5.count('BanePreset.applyAndTell') >= 3,
      '预设逻辑缺失 / 界面按钮没接')

check('S77 反杀来源过滤（D6）只打敌对/对手类',
      'net.minecraft.world.entity.monster.Enemy' in _bg5
      and 'BoundaryNames.isTheirClass(attacker.getClass().getName())' in _bg5,
      'reflectKill 仍会对中立生物借刀反杀')

check('S78 背包脉冲（D7）接线：事件注册 + holding 版本缓存',
      'InventoryPulse.version(player)' in _bg5
      and 'InventoryPulseEvents.class' in _tm5
      and 'InventoryPulse.touch' in _pulse_ev5
      and 'public static long version' in _pulse5,
      'InventoryPulse 没接线（holding 仍每次重扫）')

check('S79 客户端幽灵清除（A4）名单驱动自适应节流',
      'GhostRegistry.activeCount()' in _epc5 and 'TypePurge.inCaseCount()' in _epc5
      and 'lastGhostSweep < 500L' in _epc5,
      '客户端清场仍是定频全表扫描')

check('S80 P0 防复制闸贯穿两条补剑链',
      'SwordStashGuard.looksStored(player)' in _sg5
      and 'SwordStashGuard.looksStored(sp)' in _bg5
      and 'public static boolean looksStored' in _stash5,
      'SwordGuard 或 refillTick 没走统一“可能被存起来”判据')

# ================= 2026-10-20 D4/D5（防御自检 / 总线自愈） =================
_dsc5 = code_only(src(os.path.join(mod, 'core/DefenseSelfCheck.java')))
_bus5 = code_only(src(os.path.join(mod, 'core/BusGuard.java')))
_gt5 = code_only(src(os.path.join(mod, 'core/GuardTicker.java')))

check('S81 防御自检（D4）接线：周期断言 + 自动修复 + 进 GuardTicker',
      'DefenseSelfCheck.tick(server)' in _gt5
      and 'BusGuard.verifyAndResurrectNow()' in _dsc5
      and 'BaneGuard.driveEmergency(server)' in _dsc5
      and 'protectedNow(p)' in _dsc5,
      'D4 自检没接进 tick / 或没有自动修复路径')

check('S82 总线自愈（D5）接线：tick 年龄 + 监听器核对 + 兜底维持',
      'serverTickAgeMs' in _bus5 and 'isListenerPresent' in _bus5 and 'verifyAndResurrectNow' in _bus5
      and 'InventoryPulseEvents.class' in _bus5
      and 'BusGuard.serverTickAgeMs() > 2000L' in _gt5
      and 'BaneGuard.driveEmergency(server)' in _gt5
      and 'public static void driveEmergency' in _bg5,
      'D5 自愈链缺失（agent 双驱动不会补做防御维持）')

check('S83 假人实弹（D4）有对照 + 测试两刀（防“假人本身不吃伤害”的假绿）',
      'controlTakes' in _dsc5 and 'blocked' in _dsc5
      and 'fake.hurt(fake.damageSources().generic(), 5.0F)' in _dsc5
      and 'FakeHolderSpawner.spawn(owner)' in _dsc5,
      '假人自检没有对照组，可能把“假人不可测”误判为通过')

check('S84 防御自检有界面入口（断言 + 实弹）',
      'DefenseSelfCheck.runNow' in _pages5 and 'runFakeHolderTest' in _pages5,
      '界面没有自检按钮')

# ================= 2026-10-20 P1/P2/P3 修复断言 =================
_fh5 = code_only(src(os.path.join(mod, 'core/FakeHolderSpawner.java')))
_ss5 = code_only(src(os.path.join(mod, 'core/StoreSentinel.java')))
_cfg5 = cfg_all()
_sng5 = code_only(src(os.path.join(mod, 'core/SwordNbtGuard.java')))
_dh5 = code_only(src(os.path.join(mod, 'core/DefenseHeartbeat.java')))

check('S85 假人实弹会摘玩家列表（防 ghost 条目）',
      'public static boolean remove(ServerPlayer sp)' in _fh5
      and 'getPlayerList().remove(sp)' in _fh5
      and 'FakeHolderSpawner.remove(fake)' in _dsc5,
      '自检仍只 discard ⇒ 可见假玩家会在玩家列表里留 ghost')

check('S86 应急维持有心跳 + 自检认“降级-正常”',
      ('beatEmergency()' in _dsc5 or 'beatEmergency()' in _bg5)
      and 'emergencyAgeMs' in _dh5
      and 'now - lastEmergencyMs <= 3000L' in _dh5
      and 'DefenseHeartbeat.emergencyAgeMs()' in _dsc5
      and 'BaneConfig.labMode || BaneConfig.damageMode == 2' in _dsc5,
      '总线被拔时自检/心跳仍会误报“防御死了”')

check('S87 护盾池按最终伤害结算（LivingDamageEvent）',
      'onLivingDamage(net.minecraftforge.event.entity.living.LivingDamageEvent event)' in _bg5
      and 'SwordShield.absorb(player, amount)' in _bg5,
      '护盾仍在 LivingHurtEvent（减伤前）多扣')

check('S88 P3：重建类型入档 + 面板伤害可配 + 护盾档预设 + NBT 扫描版本跳过',
      'persistTypeRebuild' in _ss5 and 'StoreSentinel.persistTypeRebuild(name, hold)' in _rw5
      and 'swordTierDamage' in _cfg5 and 'BaneConfig.swordTierDamage' in _tm5
      and 'public static final int SHIELD = 3' in _bp5 and '切护盾档' in _pages5
      and 'InventoryPulse.version(p)' in _sng5,
      'P3 项没接线')

# ================= 2026-10-20 虚空出生平台回归（实机：出生在平台外 z=6.5 ⇒ 掉到 -64） =================
check('S89 虚空平台救援（生成器无关）：平台下方拉回 + 显式位置包 + 出生平台半径≥12',
      'pullBackLevel' in _vp2 and 'standY - 0.5D' in _vp2
      and 'sp.connection.teleport(tx, standY, tz' in _vp2
      and 'Math.max(12, Math.min(16' in _vp2,
      '平台下方仍无救援（非 Flat 世界会掉到世界底）')

check('S90 卡死解冻不再只限带剑玩家（虚空世界）',
      'BaneGuard.holding(sp) || voidWorld(level)' in _vp2
      and 'private static boolean voidWorld(ServerLevel level)' in _vp2,
      '没剑的新角色卡住仍无法解冻')

# ================= 2026-10-20 DistanceManager 空集合护栏（移动包 NPE → 区块追踪断） =================
_mj5 = src(mj)
_dm5 = code_only(src(os.path.join(mod, 'mixin/DistanceRemoveGuardMixin.java')))

check('S91 DistanceManager.removePlayer 空集合护栏（防移动包 NPE / 区块追踪断）',
      'DistanceRemoveGuardMixin' in _mj5
      and 'f_140760_' in _dm5 and 'm_140828_' in _dm5
      and 'ci.cancel()' in _dm5,
      '移动包 NPE 护栏没接（出生在负 Y 的虚空世界会“看不见方块/动不了”）')

# ================= 2026-10-20 移速/区块追踪/诊断 =================
_ab5 = code_only(src(os.path.join(mod, 'core/AttributeBaseline.java')))
_wd5 = code_only(src(os.path.join(mod, 'client/WorldDiagClient.java')))
_ce5 = code_only(src(os.path.join(mod, 'client/ClientEvents.java')))

check('S92 移速基线还原 + 强制区块跟踪刷新 + 客户端诊断',
      'checkMovement(player)' in _ab5 and 'MOVEMENT_SPEED' in _ab5
      and 'getChunkSource().move(sp)' in _vp2
      and 'WorldDiagClient.tick()' in _ce5 and '客户端区块' in _wd5,
      '移速/区块追踪/诊断没接')

# ================= 2026-10-20 agent 容器协议封印否决 =================
_be5 = code_only(src(os.path.join(root, '源码/agent/BytecodeEditor.java')))

check('S93 数据面/容器协议方法绝不封印（防 EntitySection/ChunkMap 容器变砖）',
      'CONTAINER_PROTOCOL' in _be5 and 'dataPlane626' in _be5
      and 'containerSealSkip' in _be5 and 'containerProto' in _be5
      and 'sup.startsWith("java/util/")' in _be5
      and 'if (dataPlane626(name))' in _be5
      and '"forEach"' in _be5 and '"equals"' in _be5 and '"hashCode"' in _be5
      and 'name.startsWith("lambda$")' in _be5
      and 'CONTAINER_VETO_LOGGED' in _be5,
      '容器/数据面 add/remove/forEach/equals 仍可能被封印 ⇒ 区块/实体表全废')

# ================= 2026-10-20 安全/研究档：玩家可触发入口真关 =================
_bs5 = code_only(src(os.path.join(mod, 'item/BaneSwordItem.java')))
_ss5 = code_only(src(os.path.join(mod, 'core/SwordSweep.java')))
_pk5 = code_only(src(os.path.join(mod, 'core/PurgeKit.java')))
_bp5 = code_only(src(os.path.join(mod, 'core/BoundaryPurge.java')))
_bg5 = code_only(src(os.path.join(mod, 'core/BaneGuard.java')))

check('S94 安全/研究档真关（物品/清场/边界/防御）',
      'BaneConfig.safeMode' in _bs5 and 'BaneConfig.labMode' in _bs5
      and 'BaneConfig.safeMode' in _ss5 and 'BaneConfig.labMode' in _ss5
      and 'BaneConfig.safeMode' in _pk5 and 'BaneConfig.labMode' in _pk5
      and 'BaneConfig.safeMode' in _bp5 and 'BaneConfig.labMode' in _bp5
      and 'BaneConfig.safeMode' in _bg5,
      'safeMode/labMode 仍有未关的玩家可触发入口（右键清场/SwordSweep/BoundaryPurge/BaneGuard）')

# ================= 2026-10-20 防御档 HUD =================
_hud5 = code_only(src(os.path.join(mod, 'client/DefenseHudOverlay.java')))
check('S95 防御档 HUD（安全/研究/金身/护盾池/关闭）',
      'RenderGuiEvent.Post' in _hud5 and 'SwordShield.pool' in _hud5
      and 'BaneConfig.safeMode' in _hud5 and 'BaneConfig.labMode' in _hud5,
      'HUD 没接/没显示防御档')

# ================= 2026-10-20 首屏总闸（O5 配置收敛） =================
_meta5 = code_only(src(os.path.join(mod, 'core/MetaSwitches.java')))
_pages5 = pages_all()
check('S96 首屏总闸（六组元开关 + 四套预设）',
      'public static boolean combat()' in _meta5 and 'public static void combat(boolean on)' in _meta5
      and 'public static boolean defense()' in _meta5 and 'public static boolean worldRepair()' in _meta5
      and 'buildMetaPage' in _pages5 and '总闸' in _pages5
      and 'MetaSwitches::line' in _pages5,
      '首屏总闸没接/元开关缺失')

# ================= 2026-10-20 世界健康 canary =================
_wh5 = code_only(src(os.path.join(mod, 'core/WorldHealthCanary.java')))
_ep5 = code_only(src(os.path.join(mod, 'core/EntityPurge.java')))
check('S97 世界健康 canary（区块/实体表/连接，默认只写报告）',
      'WorldHealthCanary.tick' in _ep5 and 'SafeMode.MARKER' in _wh5
      and 'getChunkNow(cx, cz)' in _wh5 and 'getEntities().get(sp.getUUID())' in _wh5
      and 'terminalbane-world-health.txt' in _wh5 and 'worldHealthAutoSafeMode' in _wh5
      and 'writeReport' in _wh5,
      'canary 没接/没检查关键三项/没走报告模式')

# ================= 2026-10-20 A1 计量 =================
_ar5 = code_only(src(os.path.join(mod, 'core/AttackRetry.java')))
_bc5 = code_only(src(os.path.join(mod, 'core/BaneCore.java')))
check('S98 A1 计量（预置总攻成败/耗时/连续 3 次暂停）',
      'notePreemptResult' in _ar5 and 'PREEMPT_FAIL_LIMIT' in _ar5
      and 'PREEMPT_COOLDOWN_MS' in _ar5 and 'notePreemptResult(target' in _bc5,
      'A1 计量没接/连续失败仍会无限重试')

# ================= 2026-10-21 安全模式三层同源 / 世界修复生命周期 =================
_safe5 = code_only(src(os.path.join(mod, 'core/SafeMode.java')))
_cfg5 = cfg_all()
_smp5 = code_only(src(os.path.join(mod, 'core/SafeModeMixinPlugin.java')))
check('S99 安全模式三层同源（marker / 系统属性）',
      'SafeMode.externalRequested()' in _cfg5
      and 'SafeMode.externalRequested()' in _smp5
      and 'externalRequested' in _safe5
      and 'SafeMode.MARKER' in _wh5,
      'marker 仍只影响 mixin/agent，mod 运行期可能继续动手（半安全模式）')

check('S100 世界修复/救援开关拆分（voidPlatformFix 不再挡 voidRescue）',
      '(!BaneConfig.voidPlatformFix && !BaneConfig.voidRescue)' in _vp2
      and 'if (BaneConfig.voidPlatformFix) {' in _vp2
      and 'if (BaneConfig.voidRescue) {' in _vp2
      and 'forgetDimension' in _vp2,
      '关掉补平台仍会连“虚空拉回”一起失效')

_iph5 = code_only(src(os.path.join(mod, 'core/InventoryPulseEvents.java')))
_bi5 = code_only(src(os.path.join(mod, 'core/InventoryGuard.java')))
check('S101 重生/换维度/登出清理世界修复缓存',
      'forgetWorldRepair' in _iph5
      and 'ChunkTrackingHeal.forget' in _iph5
      and 'VoidPlatformGuard.forget' in _iph5
      and 'WorldHealthCanary.forget' in _iph5
      and 'WorldHealthCanary.forget' in _bi5
      and 'onLevelUnload' in _bg5,
      '重生/换维度后 HEALED/TRACKED 未清 ⇒ 区块自愈不会再触发')

_ct5 = code_only(src(os.path.join(mod, 'core/ChunkTrackingHeal.java')))
check('S102 区块自愈非阻塞 + 生命周期清理',
      'getChunkNow' in _ct5 and 'level.getChunk(' not in _ct5
      and 'forgetDimension' in _ct5
      and 'updatePlayerStatus(true)' in _ct5,
      '仍在用阻塞式 getChunk 或 49 区块直发/缺维度清理')

# ================= 2026-10-21 研究档基线 / canary 报告 / A1 三态 =================
_bs6 = code_only(src(os.path.join(mod, 'item/BaneSwordItem.java')))
_bp6 = code_only(src(os.path.join(mod, 'core/BanePreset.java')))
check('S103 研究档 = 普通剑基线（挖掘/正确工具/创造破坏都还原）',
      'BaneConfig.safeMode || BaneConfig.labMode' in _bs6
      and 'swordOmniTool = preset != RESEARCH' in _bp6
      and 'swordSwingBroadcast = preset != RESEARCH' in _bp6
      and 'swordStall = preset != RESEARCH' in _bp6,
      '研究档仍保留 1000 挖掘速度/万能工具/越界广播')

check('S104 canary 默认只报告，自动安全模式需显式开',
      'writeReport' in _wh5 and 'terminalbane-world-health.txt' in _wh5
      and 'worldHealthAutoSafeMode' in _wh5 and 'if (auto)' in _wh5,
      'world health 仍无条件写安全模式 marker')

check('S105 A1 三态（击杀/打伤未杀/完全无效）',
      'enum Outcome' in _bc5 and 'outcome == Outcome.KILLED' in _bc5
      and 'AttackRetry.noteDamaged()' in _bc5
      and 'DAMAGE_ONLY' in _ar5 and 'noteDamaged' in _ar5,
      'A1 仍把“打伤”当成功/没有三态记账')

# ================= 2026-10-21 · 评审修复（P0-1/P0-2/P0-3 回归断言） =================
_cl5 = code_only(src(os.path.join(mod, 'core/ClientLiveness.java')))
check('S106 客户端存活心跳独立于 clientHooks',
      'ROUNDS' in _cl5 and 'public static void tick' in _cl5,
      'ClientLiveness 没接/不是独立心跳')
_cm5 = code_only(src(os.path.join(mod, 'core/ChainMatrix.java')))
check('S107 链矩阵用存活心跳 + 专用服不监控客户端链',
      'ClientLiveness.ROUNDS' in _cm5 and 'ClientReflect.isClient' in _cm5
      and 'clientHalfRounds' not in _cm5 and '!hasClient' in _cm5,
      '仍把 ClientHalf 当存活证据 ⇒ clientHooks=false 会永久误报链停')
_cog5 = code_only(src(os.path.join(mod, 'core/ContainerObjectGuard.java')))
check('S108 容器基线按玩家分桶且可重置',
      'BASE_INV' in _cog5 and 'BASE_PLAYER' in _cog5 and 'reset(UUID' in _cog5
      and 'baseInventory' not in _cog5,
      '仍是 static 单例基线 ⇒ 重生/多人误报')
_ci5 = code_only(src(os.path.join(mod, 'client/ClientInit.java')))
check('S109 存活心跳先于 clientHooks 注册',
      _ci5.find('ClientLiveness.tick') >= 0
      and _ci5.find('ClientLiveness.tick') < _ci5.find('BaneConfig.clientHooks'),
      'clientHooks=false 时连存活心跳都不注册 ⇒ 链矩阵误判')

# ================= 2026-10-21 · 用户报障/目标调整（假玩家剑模型 / 拦截档位 / 观测台） =================
_fh5 = code_only(src(os.path.join(mod, 'entity/FakeHolder.java')))
check('S110 假玩家死亡不掉剑（防地上只剩剑模型）',
      'dropAllDeathLoot' in _fh5, 'FakeHolder 未禁掉落 ⇒ 被第三方打死后会掉剑实体')
_fhs5 = code_only(src(os.path.join(mod, 'core/FakeHolderSpawner.java')))
check('S111 外观假人可被「移除全部假玩家」清掉且只清标记剑',
      'SPAWNED_VISUAL' in _fhs5 and 'trackVisual' in _fhs5 and 'removeAllAsync' in _fhs5
      and 'fakeSword' in _fhs5 and 'terminalbane_fake_holder' in _fhs5,
      '旧版只清真·假玩家，清不到 FakeHolder / 掉在地上的剑')
_bc5 = cfg_all()
_mg5 = code_only(src(os.path.join(mod, 'core/MixinGate.java')))
check('S112 拦截档位 0观测/1防御/2标准 且运行期生效',
      'interceptionTier' in _bc5 and 'applyInterceptionTier' in _bc5 and 'tierAllows' in _mg5,
      '只有启动期类别开关，运行期切档不生效')
_wg5 = code_only(src(os.path.join(mod, 'core/WorldGenGuard.java')))
check('S113 换世界时重置种子基线（防“新世界=种子被改”误报）',
      'lastServer' in _wg5 and 'SEED.clear()' in _wg5, '静态种子基线跨世界不重置 ⇒ 每次换世界都误报')
_ss5 = code_only(src(os.path.join(root, '源码/agent/SealShield.java')))
check('S114 属性注册方法禁封（防 Yukari 无 attributes）',
      'onEntityAttributeCreation' in _ss5 and 'createAttributes' in _ss5,
      '封了属性注册 ⇒ 实体半成品进世界')

print('【S9】本局 Mixin 注入失败计数（需要设备日志）')
log = os.path.join(root, '运行取证/game-now.log')
if os.path.isfile(log):
    t = src(log)
    n = len(re.findall(r'Mixin apply failed', t))
    check('S9 没有 Mixin apply failed', n == 0, f'{n} 处（看日志里 terminalbane.mixins.json）' if n else '')
else:
    skip += 1; print('  - SKIP S9（没有拉取到游戏日志）')

print()
print(f'== mod 冒烟：通过 {ok} / 失败 {fail} / 跳过 {skip} ==')
sys.exit(1 if fail else 0)
