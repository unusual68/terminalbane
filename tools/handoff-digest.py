#!/usr/bin/env python3
"""交接卡三件套（(j)）：**索引 + 事故档案 + 实时现状**。

背景：`terminalbane_交接卡.md` 有 **1.9 MB / 一万多行**，是几百个"交接快照"块堆起来的**逐车日志**，
而且**不按时间排**（顶部是 10-04，中段才是 09-20~09-23 的大批快照）。作者自己也承认"读不完 = 等于没有"。

**为什么不硬拆原文**：那是唯一的历史现场，拆散/删减会丢证据。所以本工具**只读原文**，产出三件派生物：

  · `交接材料/交接卡-索引.md`   —— 每个快照块的 **行号 + 标题**（按行号排 + 按轮次倒排两套），
                                    外加"块内小节"清单 ⇒ 想找哪一车，直接跳行号；
  · `交接材料/事故档案.md`       —— 扫**事故/定因类**标题与"根因/真凶/定因"行，做成时间线表（带 `文件:行` 指针）
                                    ⇒ 事故不用再靠翻 1.9MB；
  · `交接材料/当前状态.md`       —— **实时**生成：设备上两个 jar 的 md5 + 逐 class 审计结论 +
                                    配置真相摘要（关键键现值）+ 自检阶段数 ⇒ 这一页永远是真的"现在"。

用法：
    python3 tools/handoff-digest.py            # 三件都生成
    python3 tools/handoff-digest.py --index    # 只生成索引
    python3 tools/handoff-digest.py --accident # 只生成事故档案
    python3 tools/handoff-digest.py --current  # 只生成当前状态
"""
import os
import re
import subprocess
import sys
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CARD = os.path.join(ROOT, 'terminalbane_交接卡.md')
OUT_DIR = os.path.join(ROOT, '交接材料')
IDX = os.path.join(OUT_DIR, '交接卡-索引.md')
ACC = os.path.join(OUT_DIR, '事故档案.md')
CUR = os.path.join(OUT_DIR, '当前状态.md')
DEV = '/root/dsh-bin/adb-shell'
AGENT_JAR = '/storage/emulated/0/FCL/terminalbane-agent.jar'
MOD_JAR = '/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/terminalbane-1.0.0.jar'
AGENT_CFG = '/storage/emulated/0/FCL/terminalbane-agent.properties'
MOD_CFG = '/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties'

# 快照块标题：`# 🚩 交接快照（…）` / `【交接快照 · 第32轮修NNN 后（日期 · 主题）】` / `TerminalBane 交接卡（…）`
BLOCK = re.compile(r'^(?:#{1,3}\s*)?(?:【)?\s*(?:🚩\s*)?'
                   r'(?:交接快照|交接卡|补记)')
ROUND = re.compile(r'修(\d+[a-z]?)')
DATE = re.compile(r'(20\d\d-\d\d-\d\d)')
ACCIDENT_WORDS = ('崩', '闪退', '事故', 'VerifyError', '突死', '死循环', '定因', '真凶', '根因', '回滚', '回滚点')
ROOT_CAUSE_LINE = re.compile(r'(根因|真凶|定因|事故链|崩因)')


def read_card():
    if not os.path.isfile(CARD):
        raise SystemExit('缺少 %s' % CARD)
    with open(CARD, encoding='utf-8', errors='replace') as f:
        return f.read().splitlines()


def blocks_of(lines):
    """返回 [(起始行号, 标题)]。"""
    out = []
    for i, ln in enumerate(lines, 1):
        s = ln.strip()
        m = re.match(r'^(#{1,3})\s+(.*)$', s)
        title = None
        if m:
            title = m.group(2).strip()
        elif s.startswith('【') and '】' in s:
            title = s[s.index('【') + 1:s.index('】')]
            if not BLOCK.match(s):
                title = None
        if title and (BLOCK.match(title) or ('快照' in title) or ('交接卡' in title)):
            out.append((i, title))
    return out


def gen_index(lines, blocks):
    with open(IDX, 'w', encoding='utf-8') as w:
        w.write('# 交接卡索引（自动生成，勿手改）\n\n')
        w.write('> 生成时间 %s ｜ 源文件 `terminalbane_交接卡.md`（%d 行 / %.1f MB）\n'
                % (time.strftime('%Y-%m-%d %H:%M'), len(lines), os.path.getsize(CARD) / 1048576.0))
        w.write('> 由 `tools/handoff-digest.py --index` 生成。**原文不动**（历史现场唯一，拆了会丢）。\n\n')
        # 按轮次倒排（取每块的"修NNN"，大的在前）
        rev = []
        for ln, t in blocks:
            m = ROUND.search(t)
            n = 0
            if m:
                digits = re.match(r'\d+', m.group(1)).group(0)
                n = int(digits)
            rev.append((n, ln, t))
        rev.sort(key=lambda x: (-x[0], x[1]))
        w.write('## 一、按轮次倒排（最新在前的 60 条）\n\n| 轮次 | 行号 | 标题（截断） |\n|---|---|---|\n')
        for n, ln, t in rev[:60]:
            w.write('| %s | %d | %s |\n' % (('修%d' % n) if n else '—', ln, t[:70].replace('|', '/')))
        w.write('\n## 二、全部块（按文件顺序，共 %d 个）\n\n| 行号 | 日期 | 标题（截断） |\n|---|---|---|\n' % len(blocks))
        for ln, t in blocks:
            d = DATE.search(t)
            w.write('| %d | %s | %s |\n' % (ln, d.group(1) if d else '—', t[:84].replace('|', '/')))
        w.write('\n## 三、怎么用\n\n')
        w.write('- 找某一车：在上面表里搜 `修NNN` ⇒ 拿到行号 ⇒ `sed -n \'<行号>,+80p\' terminalbane_交接卡.md`；\n')
        w.write('- 想知道**现在**是什么状态：看 `交接材料/当前状态.md`（实时生成），不要从卡里推；\n')
        w.write('- 想查事故：看 `交接材料/事故档案.md`（按行号可回原文）。\n')
    return len(blocks)


def gen_accident(lines, blocks):
    rows = []
    # ① 事故类**标题**
    for ln, t in blocks:
        if any(k in t for k in ACCIDENT_WORDS):
            rows.append((ln, '块标题', t[:110]))
    # ② 正文里的"根因/真凶/定因"行（每行一条，带指针）
    for i, ln in enumerate(lines, 1):
        if len(ln) > 400 or not ROOT_CAUSE_LINE.search(ln):
            continue
        s = ln.strip().lstrip('-*>#  ')
        if len(s) < 8:
            continue
        rows.append((i, '正文', s[:150]))
    rows.sort(key=lambda r: r[0])
    with open(ACC, 'w', encoding='utf-8') as w:
        w.write('# 事故档案（自动生成，勿手改）\n\n')
        w.write('> 由 `tools/handoff-digest.py --accident` 生成；**只摘不删**，每条都能按行号回原文。\n')
        w.write('> 生成时间 %s ｜ 共 %d 条（块标题 %d / 正文根因行 %d）\n\n'
                % (time.strftime('%Y-%m-%d %H:%M'), len(rows),
                   sum(1 for r in rows if r[1] == '块标题'), sum(1 for r in rows if r[1] == '正文')))
        w.write('| 行号 | 类型 | 内容（截断） |\n|---|---|---|\n')
        for ln, kind, txt in rows:
            w.write('| %d | %s | %s |\n' % (ln, kind, txt.replace('|', '/')))
        w.write('\n> 另见（本轮新增、非卡内）：`事故-1957-Entity重复定义.md`、`事故-2218-dev-jar.md`、\n')
        w.write('> `事故-证据污染-容器自检写进设备取证文件.md`、`重审-1013启动崩-接手轮.md`。\n')
    return len(rows)


def dev(cmd):
    try:
        r = subprocess.run([DEV, cmd], capture_output=True, text=True, timeout=30)
        return (r.stdout or '').strip()
    except Exception as e:
        return '（读取失败：%s）' % e


def read_props(path):
    out = {}
    try:
        for ln in open(path, encoding='utf-8', errors='replace'):
            s = ln.strip()
            if s and not s.startswith('#') and '=' in s:
                k, v = s.split('=', 1)
                out[k.strip()] = v.strip()
    except OSError:
        pass
    return out


def gen_current(lines, blocks):
    ag = dev('md5sum %s' % AGENT_JAR)
    md = dev('md5sum %s' % MOD_JAR)
    aud = ''
    try:
        r = subprocess.run([sys.executable, os.path.join(ROOT, 'tools/artifact-audit.py')],
                           capture_output=True, text=True, timeout=180)
        aud = '\n'.join(l for l in (r.stdout or '').splitlines() if '产物 vs 装机' in l or l.startswith('== 产物审计'))
    except Exception as e:
        aud = '（审计失败：%s）' % e
    acfg, mcfg = read_props(AGENT_CFG), read_props(MOD_CFG)
    newest = sorted(blocks, key=lambda b: -int(re.match(r'\d+', ROUND.search(b[1]).group(1)).group(0))
                    if ROUND.search(b[1]) else 0)[:3]
    with open(CUR, 'w', encoding='utf-8') as w:
        w.write('# 当前状态（自动生成 · 只写**实测**，不写推测）\n\n')
        w.write('> 生成时间 %s ｜ 由 `tools/handoff-digest.py --current` 生成。\n' % time.strftime('%Y-%m-%d %H:%M'))
        w.write('> 本页与 `terminalbane_交接卡.md` 的分工：**卡是历史，这页是现在**。\n\n')
        w.write('## 一、装机锚点（设备实测 md5）\n\n| 件 | md5 | 路径 |\n|---|---|---|\n')
        w.write('| agent | `%s` | `%s` |\n' % (ag.split()[0] if ag.split() else '?', AGENT_JAR))
        w.write('| mod | `%s` | `%s` |\n\n' % (md.split()[0] if md.split() else '?', MOD_JAR))
        w.write('> ⚠️ 本工程 jar **不可复现**（同源码两次构建 md5 不同）⇒ md5 只用于"是否同一份"，'
                '**代码一致性看逐 class 审计**：\n\n```\n%s\n```\n\n' % (aud or '（未跑）'))
        w.write('## 二、配置关键键（文件现值）\n\n| 侧 | 键 | 值 |\n|---|---|---|\n')
        for k in ('enabled', 'safeMode', 'heldExempt', 'manualEditTrust', 'preReadyDefense',
                  'vanillaHostSeal', 'onlyDrillScope', 'callFixOff', 'sealClasses', 'drillTargets'):
            if k in acfg:
                w.write('| agent | `%s` | `%s` |\n' % (k, acfg[k][:60]))
        for k in ('safeMode', 'counterLevel', 'counterFloorOff', 'clientHooks',
                  'mixinAttack', 'mixinDefense', 'mixinObserve', 'lagLedger'):
            if k in mcfg:
                w.write('| mod | `%s` | `%s` |\n' % (k, mcfg[k][:60]))
        w.write('\n> 「文件值 ≠ 生效值」的坑（地板/守卫回写/孤儿键）用 '
                '`python3 tools/config-truth-report.py` 查 —— 那是**唯一**能给出"实际生效"的地方。\n\n')
        w.write('## 三、自检与闸门\n\n')
        sc = os.path.join(ROOT, 'tools/selfcheck.sh')
        try:
            n = len(re.findall(r'^echo "════ [^"]*', open(sc, encoding='utf-8').read(), re.M))
        except OSError:
            n = -1
        w.write('- 一键自检阶段数：**%d**（`bash tools/selfcheck.sh`；跑完看末尾"全部阶段通过"与"覆盖边界"）\n' % n)
        w.write('- 详细闸门清单与纪律：`docs/10-运维手册.md`\n\n')
        w.write('## 四、卡里最新的三块（历史指针）\n\n| 行号 | 标题 |\n|---|---|\n')
        for ln, t in newest:
            w.write('| %d | %s |\n' % (ln, t[:90].replace('|', '/')))
        w.write('\n> 完整索引见 `交接材料/交接卡-索引.md`；事故见 `交接材料/事故档案.md`。\n')


def main():
    argv = sys.argv[1:]
    lines = read_card()
    blocks = blocks_of(lines)
    do_all = not (set(argv) & {'--index', '--accident', '--current'})
    if do_all or '--index' in argv:
        print('索引：%d 个块 ⇒ %s' % (gen_index(lines, blocks), os.path.relpath(IDX, ROOT)))
    if do_all or '--accident' in argv:
        print('事故档案：%d 条 ⇒ %s' % (gen_accident(lines, blocks), os.path.relpath(ACC, ROOT)))
    if do_all or '--current' in argv:
        gen_current(lines, blocks)
        print('当前状态 ⇒ %s' % os.path.relpath(CUR, ROOT))
    return 0


if __name__ == '__main__':
    sys.exit(main())
