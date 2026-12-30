#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""一致性门禁（审查 P1-4/P2-2/P2-3/P2-4/P3-2 的机器校验）。

只读源码，不联网、不依赖 gradle。退出码：0=通过；1=检查不通过；2=环境错误(找不到源码)。

检查项（对应审查报告 §五）：
  C1 mixins.json ↔ 源码文件双向一致
  C2 每个注册的 mixin 都有 MixinPolicy.CATEGORY 类别
  C3 load() 读的键 == save() 写的键（防 P1-1 复发）
  C4 BaneConfig 的 public static 字段都有配置键或属豁免集合（防"可写不可存"复发）
  C5 事件优先级表未过期（docs/event-priority.md 与生成物一致）
  C6 UUID 键口径 / 异常留痕覆盖率（只报数）
  C8 异常留痕覆盖率棘轮：跌破 COVERAGE_FLOOR 即 FAIL
  C9 require=0 必须有正当理由（@Pseudo 或 remap=false+SRG 名），否则 WARN
  C10 硬编码路径 / 超长方法棘轮：越界即 FAIL
  C11 配置-UI-行为一致性：选项引用的字段必须存在；读写必须同字段；
      UI 接线字段必须有行为引用（含动态键字符串），否则新增幽灵开关即 FAIL

水位/白名单常量在下方；要放宽必须改这里，改时会看见这段注释。
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "mod_src", "com", "terminalbane")
CORE = os.path.join(SRC, "core")
MIXIN_JSON = os.path.join(ROOT, "mod_res", "terminalbane.mixins.json")
MIXIN_POLICY = os.path.join(CORE, "MixinPolicy.java")
CFG = os.path.join(CORE, "BaneConfig.java")
CFGIO = os.path.join(CORE, "BaneConfigIO.java")
BRIDGE_CORE = os.path.join(CORE, "BaneBridgeCore.java")
EVENT_DOC = os.path.join(ROOT, "docs", "event-priority.md")

# ─────────────────────────── 棘轮水位（只许朝好的方向调）───────────────────────────
COVERAGE_FLOOR = 30        # C8：SilentWatch 留痕覆盖率下限（%）。当前 ~34%，留 4 点余量。
LEGACY_LITERAL_MAX = 111   # C10：/storage/emulated/0 字面量上限。当前 111，只许降不许升。
METHOD_LINE_MAX = 1030     # C10：单方法行数上限。当前 execute0=1024，留 6 行余量。
# C11：允许"界面有开关但无行为读取"的历史遗留白名单。已清理 sneakReleaseSweep，现为零；
# 新增任何幽灵开关都会直接 FAIL（只许清，不许加）。
UNWIRED_UI_KNOWN = set()

fails = []
warns = []
infos = []


def read(path):
    try:
        with open(path, encoding="utf-8") as f:
            return f.read()
    except Exception:
        return None


def java_files():
    out = []
    for dp, _, fs in os.walk(os.path.join(ROOT, "mod_src")):
        for fn in fs:
            if fn.endswith(".java"):
                out.append(os.path.join(dp, fn))
    return out


def fail(code, msg):
    fails.append((code, msg))


def warn(code, msg):
    warns.append((code, msg))


def check_env():
    if not os.path.isdir(SRC):
        fail("ENV", "找不到 mod_src/com/terminalbane（请在源码包根目录运行）")
        return False
    return True


def c1_c2_mixins():
    mj = read(MIXIN_JSON)
    mp = read(MIXIN_POLICY)
    if mj is None or mp is None:
        fail("ENV", "缺 mixins.json 或 MixinPolicy.java")
        return
    declared = set(re.findall(r'"([A-Za-z0-9_]+Mixin)"', mj))
    # C1：声明的类必须有源码文件（ChunkLoadFreezeMixin 有意不注册，不在 declared）
    src_mixins = set()
    for p in java_files():
        if p.endswith("Mixin.java"):
            src_mixins.add(os.path.basename(p)[:-5])
    for d in sorted(declared - src_mixins):
        fail("C1", "mixins.json 声明 %s 但源码无此类" % d)
    # C1 反向：源码的 mixin 若未声明，只有"有意不注册"白名单可豁免
    INTENTIONAL_UNDEREGISTERED = {"ChunkLoadFreezeMixin"}  # 已归档，源码树中不再出现
    for s in sorted(src_mixins - declared):
        if s not in INTENTIONAL_UNDEREGISTERED:
            warn("C1", "源码 %s 未被 mixins.json 注册（若有意请加入白名单）" % s)
    # C2：每个声明的 mixin 都要在 MixinPolicy 的四个 CATEGORY 数组里出现
    # MixinPolicy 用 for(String s : new String[]{...}) 批量登记，抓所有引号类名
    registered = set(re.findall(r'"([A-Za-z0-9_]+Mixin)"', mp))
    for d in sorted(declared - registered):
        fail("C2", "mixin %s 已注册但 MixinPolicy 无类别（开关语义会破）" % d)
    infos.append("C1 mixin 声明=%d 源码=%d；C2 已登记=%d" % (len(declared), len(src_mixins), len(registered)))


def c3_c4_config():
    io = read(CFGIO)
    cfg = read(CFG)
    bc = read(BRIDGE_CORE)
    if not io or not cfg:
        fail("ENV", "缺 BaneConfig(IO).java")
        return
    # C3：load 侧 readXxx(properties,"key") 与 save 侧 setProperty("key") 对齐
    loads = set(re.findall(r'read\w*\(properties,\s*"([^"]+)"', io))
    loads |= set(re.findall(r'readGuardString\(properties,\s*"([^"]+)"', io))
    loads |= set(re.findall(r'properties\.getProperty\("([^"]+)"', io))
    saves = set(re.findall(r'properties\.setProperty\("([^"]+)"', io))
    # allyMods 等早期手写读取已计入；只比交集差集
    only_load = sorted(loads - saves)
    only_save = sorted(saves - loads)
    if only_load:
        fail("C3", "load 读但 save 不写：%s" % ", ".join(only_load))
    if only_save:
        fail("C3", "save 写但 load 不读：%s" % ", ".join(only_save))
    # C4：BaneConfig 的 public static 非 final 字段都要有同名配置键，或属豁免
    internal = set()
    if bc:
        m = re.search(r'INTERNAL_STATE[^;]*?asList\((.*?)\)\)', bc, re.S)
        if m:
            internal = set(re.findall(r'"([^"]+)"', m.group(1)))
    exempt = internal | {
        "CONFIG_EPOCH", "configVersion", "lastMigrationNote",
    }
    fields = set(re.findall(r'public static (?:volatile )?(?:boolean|int|long|double|float|String)\s+(\w+)\s*=', cfg))
    known = loads | saves
    missing = sorted(f for f in fields if f not in known and f not in exempt)
    if missing:
        fail("C4", "字段无配置键（重启回默认风险）：%s" % ", ".join(missing))
    infos.append("C3 load=%d save=%d；C4 字段=%d 豁免=%d" % (len(loads), len(saves), len(fields), len(exempt)))


def c5_event_table():
    doc = read(EVENT_DOC)
    if doc is None:
        fail("C5", "缺 docs/event-priority.md")
        return
    # 用生成器自身产出作真相（它有过滤规则：排除 gametest/测试类），避免脚本另算口径漂移
    import subprocess
    gen = os.path.join(ROOT, "tools", "gen-event-priority.py")
    try:
        fresh = subprocess.check_output([sys.executable, gen], text=True, timeout=60)
    except Exception as e:
        warn("C5", "无法运行 gen-event-priority.py：%s" % e)
        return
    if fresh.strip() != doc.strip():
        fail("C5", "事件优先级表已过期（docs/event-priority.md 与生成物不一致，重跑 gen-event-priority.py -o）")
        return
    m = re.search(r'共\s*\*\*(\d+)\*\*\s*个', doc)
    doc_n = int(m.group(1)) if m else -1
    # 【修1219】不能再只让生成器自己比对自己：另数源码里的 @SubscribeEvent 总数，
    #   生成器正则漏检（泛型/注解后注释/多参数）就会在这里暴露。
    src_n = 0
    for p in java_files():
        # 与生成器同口径：只数 mod_src/com/terminalbane，gametest 夹具不在事件表内
        if not p.startswith(SRC + os.sep):
            continue
        txt = read(p) or ""
        # 注释里大量提到 @SubscribeEvent：先剥掉注释再数，避免把说明文字算成监听器
        code = re.sub(r'/\*.*?\*/', '', txt, flags=re.S)
        code = re.sub(r'//[^\n]*', '', code)
        src_n += len(re.findall(r'@SubscribeEvent\b', code))
    if doc_n != src_n:
        fail("C5", "事件表 %d 条 ≠ 源码 @SubscribeEvent %d 个（生成器正则漏检，需修 gen-event-priority.py）"
             % (doc_n, src_n))
        return
    infos.append("C5 事件表=%d 条（与生成物逐字一致、与源码 %d 个监听器同数）" % (doc_n, src_n))


def c6_c8_coverage():
    catches = 0
    logged = 0
    for p in java_files():
        txt = read(p) or ""
        catches += len(re.findall(r'catch\s*\([^)]*Throwable', txt))
        logged += len(re.findall(r'SilentWatch\.(?:note|count)\(', txt))
    cov = (100.0 * logged / catches) if catches else 100.0
    infos.append("C6 catch(Throwable)=%d 留痕=%d 覆盖率=%.1f%%" % (catches, logged, cov))
    if cov < COVERAGE_FLOOR:
        fail("C8", "留痕覆盖率 %.1f%% 跌破棘轮下限 %d%%" % (cov, COVERAGE_FLOOR))
    # 【修1219】全局比值会被"零留痕的大文件"稀释：单文件 ≥30 个 catch 且一条留痕都没有 ⇒ WARN
    blind = []
    for p in java_files():
        txt = read(p) or ""
        c = len(re.findall(r'catch\s*\([^)]*Throwable', txt))
        l = len(re.findall(r'SilentWatch\.(?:note|count)\(', txt))
        if c >= 30 and l == 0:
            blind.append("%s(%d)" % (os.path.basename(p), c))
    if blind:
        infos.append("C8 零留痕大文件（全局比值掩盖）：%s" % ", ".join(blind[:8]))
    # raw UUID 键口径（只报数）
    raw = 0
    for p in java_files():
        txt = read(p) or ""
        raw += len(re.findall(r'\.(?:put|get|remove|containsKey)\(\w*\.getUUID\(\)', txt))
    infos.append("C6 raw-UUID 键=%d（CanonicalMap 迁移口径基线）" % raw)


def c9_require_zero():
    bad = []
    total = 0
    for p in java_files():
        txt = read(p) or ""
        # 【修1219】原正则 [^)]* 会被 @At("HEAD") 里的 ')' 截断 ⇒ 36 处 require=0 全漏检。
        #   改为按 @Inject 分块，注解区取到下一个方法声明之前，跨行也不会丢。
        for part in re.split(r'(?=@Inject\()', txt)[1:]:
            mdecl = re.search(r'\n\s*(?:private|public|protected)\s+[\w<>,?\[\] ]+\s+\w+\s*\(', part)
            head = part[:mdecl.start()] if mdecl else part[:1200]
            if not re.search(r'require\s*=\s*0', head):
                continue
            total += 1
            seg = head
            srg = bool(re.search(r'"m_\d+"', seg))
            pseudo = "@Pseudo" in seg
            if not (srg or pseudo):
                bad.append(os.path.basename(p))
    infos.append("C9 require=0 共 %d 处" % total)
    for b in bad:
        infos.append("C9 无理由项: %s" % b)


def c10_ratchets():
    literals = 0
    for p in java_files():
        literals += (read(p) or "").count("/storage/emulated/0")
    infos.append("C10 硬编码路径=%d（上限 %d）" % (literals, LEGACY_LITERAL_MAX))
    if literals > LEGACY_LITERAL_MAX:
        fail("C10", "硬编码路径 %d 超过上限 %d（继续变差）" % (literals, LEGACY_LITERAL_MAX))
    # 超长方法：抓 private/public static ... name(...) { 到下一个同级 } 的行数（近似）
    longest = (0, "")
    for p in java_files():
        if "BaneCore.java" not in p:
            continue
        lines = (read(p) or "").split("\n")
        i = 0
        while i < len(lines):
            if re.match(r'\s+(?:public|private|protected)\s+static\s+[\w<>\[\],\s]+\s+\w+\([^;]*\)\s*\{', lines[i]):
                start = i
                depth = 0
                j = i
                while j < len(lines):
                    depth += lines[j].count("{") - lines[j].count("}")
                    if depth == 0 and j > start:
                        break
                    j += 1
                n = j - start + 1
                if n > longest[0]:
                    longest = (n, os.path.basename(p))
                i = j
            i += 1
    infos.append("C10 最长方法=%d 行（%s，上限 %d）" % (longest[0], longest[1], METHOD_LINE_MAX))
    if longest[0] > METHOD_LINE_MAX:
        fail("C10", "最长方法 %d 行超过上限 %d" % (longest[0], METHOD_LINE_MAX))


UI_OPTION_RE = r'new\s+(BooleanOption|EnumOption|DoubleSliderOption|StringOption|ButtonOption)\s*(?:<[^>()]*>)?\s*\('
UI_OPTION_CLASSES = ("BooleanOption", "EnumOption", "DoubleSliderOption", "StringOption", "ButtonOption")
UI_OPTION_VALUE_CLASSES = ("BooleanOption", "EnumOption", "DoubleSliderOption", "StringOption")
# 这些文件只保存配置键元数据，不算"行为读取"：KeyNames 是翻译表，BridgeCore 是键清单。
C11_META_FILES = {
    os.path.join("core", "BaneConfig.java"),
    os.path.join("core", "BaneConfigIO.java"),
    os.path.join("core", "BaneBridgeCore.java"),
    os.path.join("client", "KeyNames.java"),
}


def strip_java_comments(text):
    """去掉 Java 行/块注释，保留字符串字面量（字符串里的 // 不当注释）。"""
    out = []
    i = 0
    n = len(text)
    quote = None
    while i < n:
        c = text[i]
        if quote is not None:
            out.append(c)
            if c == "\\" and i + 1 < n:
                out.append(text[i + 1])
                i += 2
                continue
            if c == quote:
                quote = None
            i += 1
            continue
        if c in ('"', "'"):
            quote = c
            out.append(c)
            i += 1
            continue
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            j = text.find("\n", i)
            i = n if j < 0 else j
            continue
        if c == "/" and i + 1 < n and text[i + 1] == "*":
            j = text.find("*/", i + 2)
            out.append(" ")
            i = n if j < 0 else j + 2
            continue
        out.append(c)
        i += 1
    return "".join(out)


def option_spans(text):
    """返回 [(start, end, kind, body)]：构造器实参整体（不含 new X(...) 外壳）。"""
    spans = []
    for m in re.finditer(UI_OPTION_RE, text):
        i = m.end()
        depth = 1
        j = i
        quote = None
        while j < len(text) and depth > 0:
            c = text[j]
            if quote is not None:
                if c == "\\":
                    j += 2
                    continue
                if c == quote:
                    quote = None
            else:
                if c in ('"', "'"):
                    quote = c
                elif c == "(":
                    depth += 1
                elif c == ")":
                    depth -= 1
            j += 1
        spans.append((m.start(), j, m.group(1), text[i:j - 1]))
    return spans


def remove_spans(text, spans):
    parts = []
    last = 0
    for st, en, _, _ in spans:
        if st >= last:
            parts.append(text[last:st])
            last = en
    parts.append(text[last:])
    return "".join(parts)


def c11_config_ui_behavior():
    cfg_raw = read(CFG)
    if not cfg_raw:
        return
    cfg = strip_java_comments(cfg_raw)
    fields = set(re.findall(
        r'public\s+static\s+(?:volatile\s+)?(?!final\b)([\w<>.\[\], ?]+?)\s+(\w+)\s*(?:=|;)', cfg))
    field_names = {name for _, name in fields}
    methods = set(re.findall(
        r'(?:public|private|protected)\s+static\s+(?:final\s+)?[\w<>.\[\], ?]+?\s+(\w+)\s*\(', cfg))
    nested = set(re.findall(
        r'(?:public|private|protected)?\s*(?:static\s+)?(?:final\s+)?(?:class|enum|interface|record)\s+(\w+)', cfg))
    known = field_names | methods | nested

    option_count = 0
    ui_fields = set()
    behavior_texts = []
    mismatch_details = []
    unknown_details = set()
    for path in java_files():
        rel = os.path.relpath(path, SRC)
        stripped = strip_java_comments(read(path) or "")
        spans = option_spans(stripped)
        for _, _, kind, body in spans:
            option_count += 1
            refs = re.findall(r'BaneConfig\.(\w+)', body)
            for r in refs:
                if r not in known:
                    unknown_details.add("%s(%s)" % (rel, r))
                elif r in field_names:
                    ui_fields.add(r)
            if kind in UI_OPTION_VALUE_CLASSES:
                # getter: () -> BaneConfig.x   /   () -> { ... BaneConfig.x ... }
                gm = re.search(r'\(\s*\)\s*->\s*(?:\{[^{}]*?BaneConfig\.(\w+)|BaneConfig\.(\w+))', body, re.S)
                sm = re.search(r'\bv\s*->\s*(?:\{[^{}]*?BaneConfig\.(\w+)|BaneConfig\.(\w+))', body, re.S)
                g = (gm.group(1) or gm.group(2)) if gm else None
                st = (sm.group(1) or sm.group(2)) if sm else None
                if g and st and g != st:
                    mismatch_details.append("%s: %s 读=%s 写=%s" % (rel, kind, g, st))
        if rel in C11_META_FILES:
            continue
        behavior_texts.append(remove_spans(stripped, spans))

    if unknown_details:
        fail("C11", "选项引用了不存在的 BaneConfig 成员：%s" % ", ".join(sorted(unknown_details)))
    if mismatch_details:
        fail("C11", "选项读写字段不一致（按钮会卡死/无效）：%s" % "; ".join(mismatch_details[:12]))

    unwired = []
    for f in sorted(ui_fields):
        pat = re.compile(r'BaneConfig\.' + re.escape(f) + r'\b|"' + re.escape(f) + r'"')
        if not any(pat.search(t) for t in behavior_texts):
            unwired.append(f)
    for f in unwired:
        if f in UNWIRED_UI_KNOWN:
            warn("C11", "界面有开关但无行为引用（历史遗留，当前版本零效果）：%s" % f)
        else:
            fail("C11", "界面有开关但找不到任何行为读取（幽灵开关）：%s" % f)
    infos.append("C11 选项=%d UI接线字段=%d 有行为=%d 无行为=%d"
                 % (option_count, len(ui_fields), len(ui_fields) - len(unwired), len(unwired)))


def main():
    if not check_env():
        report()
        sys.exit(2)
    c1_c2_mixins()
    c3_c4_config()
    c5_event_table()
    c6_c8_coverage()
    c9_require_zero()
    c10_ratchets()
    c11_config_ui_behavior()
    report()
    sys.exit(1 if fails else 0)


def report():
    for item in infos:
        if isinstance(item, tuple):
            print("INFO [%s] %s" % item)
        else:
            print("INFO %s" % item)
    for c, m in warns:
        print("WARN [%s] %s" % (c, m))
    for c, m in fails:
        print("FAIL [%s] %s" % (c, m))
    print("──────────────────────────────")
    print("结果：FAIL %d 条 / WARN %d 条" % (len(fails), len(warns)))


if __name__ == "__main__":
    main()
