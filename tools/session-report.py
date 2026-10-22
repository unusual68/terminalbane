#!/usr/bin/env python3
"""【CR85e · roadmap 5.2】一条命令出一份「本局到底发生了什么」。

为什么要它：实机排障现在是「人 grep 三份日志」——agent / game / actions 各看一遍，
数字散在不同前缀里（守卫异常、属性写回、写血拦截、section 警告、tick 尖峰），
而且每次都要重新判断"这次比上次好了还是坏了"。这里把这三件事固化：

  ① 解析：agent（可带 «会话id»）+ game + actions，只看最新一次会话；
  ② 统计：section 警告 / 静默定因 / 守卫异常热点 / 属性守护写回 / 第三方写血 /
          崩溃 / tick 尖峰 / 封印前校验否决 / Mixin apply failed；
  ③ 对比：与上一份报告 diff，标出「新出现 / 消失了 / 变多 / 变少」；
  ④ 落盘：运行取证/sessions/<时间戳>/report.{md,json} + sha256（数字可追责）。

用法：
    python3 tools/session-report.py                      # 用 运行取证/ 下最新的日志
    python3 tools/session-report.py --game X --agent Y --actions Z
    python3 tools/session-report.py --prev 运行取证/sessions/<旧>/report.json
"""
import argparse
import glob
import hashlib
import json
import os
import re
import sys
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
F = os.path.join(ROOT, "运行取证")


def newest(patterns):
    best, best_t = None, -1.0
    for pat in patterns:
        for p in glob.glob(os.path.join(F, pat)):
            if not os.path.isfile(p):
                continue
            t = os.path.getmtime(p)
            if t > best_t:
                best, best_t = p, t
    return best


def read(p):
    if not p or not os.path.isfile(p):
        return ""
    with open(p, encoding="utf-8", errors="replace") as fh:
        return fh.read()


def latest_session(text):
    """agent 日志每行带 «xxxx»：只留最后一个 id 的行（同 health-report 口径）。"""
    ids = re.findall(r"«([0-9a-f]{4})»", text)
    if not ids:
        return text, None
    cur = ids[-1]
    return "\n".join(ln for ln in text.split("\n") if ("«" + cur + "»") in ln), cur


# 统计项：(键, 人话, 正则, 好坏方向)  direction: -1 越少越好 / 0 中性
METRICS = [
    ("silent_total", "静默异常（总计数里的最大值）", r"静默异常=(\d+)", -1),
    ("hotspot_warn", "守卫异常热点告警条数", r"\[修365-W31 守卫异常\]", -1),
    ("silent_attrib", "静默定因行（CR85e 新增）", r"\[CR85e 静默定因\]", 0),
    ("attr_writeback", "属性守护已写回次数", r"属性守护[^\n]*已写回", -1),
    ("player_write_block", "第三方写玩家血量被拦", r"玩家写血守卫：拦截", 0),
    ("hmb_allow", "HMB 写血放行（方向性兼容生效）", r"HMB写血·放行", 0),
    ("preseal_veto", "封印前校验否决", r"封印前校验[^\n]*(?:否决|过不了 JVM 校验)", -1),
    ("mixin_apply_failed", "Mixin apply failed", r"Mixin apply failed", -1),
    ("section_warn", "LocalPlayer section 警告", r"LocalPlayer[^\n]*section", -1),
    ("crash", "崩溃报告/致命错误", r"(?:Crash report|A fatal error|Exception in server tick loop)", -1),
    ("tick_spike", "tick 尖峰告警", r"(?:\[LagLedger\]|tick 用时|MSPT)", -1),
    ("entity_purge", "EntityPurge 桶计数（实机基线四项之一）",
     r"EntityPurge[#A-Za-z0-9_]*(?:×|=)(\d+)", -1),
]


def stats(texts):
    blob = "\n".join(t for t in texts.values() if t)
    out = {}
    for key, label, pat, direction in METRICS:
        m = re.findall(pat, blob)
        if direction == -1 and key in ("silent_total", "entity_purge"):
            out[key] = max([int(x) for x in m if str(x).isdigit()] or [0])
        else:
            out[key] = len(m)
    out["hotspot_lines"] = re.findall(r"\[CR85e 静默定因\][^\n]*", blob)[:8]
    out["w31_lines"] = re.findall(r"\[修365-W31 守卫异常\][^\n]*", blob)[:4]
    out["pulse_lines"] = re.findall(r"\[修262 防线自证\][^\n]*", blob)[-4:]
    return out


def compare(cur, prev):
    rows = []
    if not prev:
        return rows
    for key, label, _pat, direction in METRICS:
        a, b = prev.get(key), cur.get(key)
        if a is None or b is None or a == b:
            continue
        delta = b - a
        if direction < 0:
            tag = "✅ 变少" if delta < 0 else "🔴 变多"
        elif direction > 0:
            tag = "✅ 变多" if delta > 0 else "🔴 变少"
        else:
            tag = "🔸 变化"
        if a == 0 and b > 0:
            tag = "🆕 新出现"
        elif a > 0 and b == 0:
            tag = "🎉 消失了"
        rows.append((label, a, b, tag))
    return rows


SYNTH = """[12:00:01] [Render thread/INFO] 静默异常=439（最近：EntityPurge#onServerTick · NullPointerException）
[12:00:02] [Server thread/WARN] [修365-W31 守卫异常] 30 秒内热点点位：{EntityPurge#onServerTick=439}；定因：EntityPurge#onServerTick×439 → NullPointerException: null @ com.terminalbane.core.EntityPurge.onServerTick:228
[12:00:03] [Server thread/WARN] [CR85e 静默定因] EntityPurge#onServerTick 首次：NullPointerException @ com.terminalbane.core.EntityPurge.onServerTick:228（此后同类只计数）
[12:00:04] [Server thread/INFO] 属性守护：攻击力被写成 2048.0 ⇒ 已写回 20.0
[12:00:05] [Server thread/WARN] 玩家写血守卫：拦截一次第三方写玩家血量 HMB写血·拦截（调用者=com.hnhn.hmb.evil.Kill 当前=20.0 请求=0.0）
[12:00:06] [Server thread/INFO] HMB写血·放行（调用者=com.hnhn.hmb.Sword 当前=10.0 请求=20.0）
[12:00:07] [Render thread/ERROR] LocalPlayer section 重建异常：已跳过
[12:00:08] [Server thread/ERROR] Mixin apply failed terminalbane.mixins.json:foo -> bar
[12:00:09] [Server thread/ERROR] Exception in server tick loop
[12:00:10] [Server thread/INFO] [修262 防线自证]【变】【1/6 自证】模式闸=ok
"""


def selftest():
    """合成日志 ⇒ 断言每个计数口径；再跑一次"对比"看 diff 行算得对不对。"""
    texts = {"agent": SYNTH, "game": "", "actions": ""}
    cur = stats(texts)
    want = {
        "silent_total": 439,
        "entity_purge": 439,  # 点位已按方法细分：EntityPurge#onServerTick=439 也要认
        "hotspot_warn": 1,
        "silent_attrib": 1,
        "attr_writeback": 1,
        "player_write_block": 1,
        "hmb_allow": 1,
        "mixin_apply_failed": 1,
        "section_warn": 1,
        "crash": 1,
    }
    bad = []
    for k, v in want.items():
        if cur.get(k) != v:
            bad.append("%s 期望 %s 实际 %s" % (k, v, cur.get(k)))
    if not cur.get("hotspot_lines") or "NullPointerException" not in cur["hotspot_lines"][0]:
        bad.append("静默定因行没抓到异常类")
    prev = dict(cur)
    prev["silent_total"] = 500
    prev["section_warn"] = 0
    rows = compare(cur, prev)
    tags = {(r[0], r[3]) for r in rows}
    if not any(t[1] == "✅ 变少" for t in tags if "静默异常" in t[0]):
        bad.append("对比没识别出「静默异常变少」")
    if not any(t[1] == "🆕 新出现" for t in tags if "section" in t[0]):
        bad.append("对比没识别出「section 警告新出现」")
    if bad:
        print("FAIL: session-report 解析口径")
        for b in bad:
            print("   " + b)
        return 1
    print("OK: session-report 解析口径自检通过（%d 项指标 + 对比 2 项）" % len(want))
    return 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--agent", default=None)
    ap.add_argument("--game", default=None)
    ap.add_argument("--actions", default=None)
    ap.add_argument("--prev", default=None, help="上一份 report.json（不给则自动取最近一份）")
    ap.add_argument("--out", default=os.path.join(F, "sessions"))
    ap.add_argument("--note", default="", help="这份报告对应哪次实机（写进标题）")
    ap.add_argument("--selftest", action="store_true",
                    help="用合成日志自检解析口径（不读实机日志、不写 sessions/）")
    args = ap.parse_args()

    if args.selftest:
        return selftest()

    agent_p = args.agent or newest(["agent-*.log", "*agent*.log"])
    game_p = args.game or newest(["game-*.log", "L-game.log"])
    act_p = args.actions or newest(["*actions*.log", "L-actions.txt"])

    raw_agent = read(agent_p)
    agent_txt, sess = latest_session(raw_agent)
    texts = {"agent": agent_txt, "game": read(game_p), "actions": read(act_p)}
    if not any(texts.values()):
        print("❌ 没找到任何日志：先 tools/pull_device_text.py 拉日志，或用 --agent/--game/--actions 指定。")
        return 2

    cur = stats(texts)
    prev = None
    prev_path = args.prev
    if not prev_path:
        cands = sorted(glob.glob(os.path.join(args.out, "*", "report.json")))
        prev_path = cands[-1] if cands else None
    if prev_path and os.path.isfile(prev_path):
        try:
            prev = json.load(open(prev_path, encoding="utf-8")).get("metrics")
        except Exception:
            prev = None
    rows = compare(cur, prev)

    ts = time.strftime("%Y%m%d-%H%M%S")
    outdir = os.path.join(args.out, ts)
    os.makedirs(outdir, exist_ok=True)

    meta = {
        "generated_at": time.strftime("%Y-%m-%d %H:%M:%S%z"),
        "session_id": sess,
        "note": args.note,
        "sources": {"agent": agent_p or "", "game": game_p or "", "actions": act_p or ""},
        "bytes": {k: len(v.encode("utf-8")) for k, v in texts.items()},
    }
    payload = {"meta": meta, "metrics": cur,
               "compare": [{"label": r[0], "prev": r[1], "now": r[2], "tag": r[3]} for r in rows]}
    jpath = os.path.join(outdir, "report.json")
    with open(jpath, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, ensure_ascii=False, indent=1)

    bt = chr(96)
    md = []
    md.append("# 会话报告 %s%s" % (ts, ("（%s）" % args.note) if args.note else ""))
    md.append("")
    md.append("- 会话 id：%s" % (sess or "（agent 日志无 «id»，按全文件统计）"))
    md.append("- 来源：agent=%s ｜ game=%s ｜ actions=%s"
              % tuple(os.path.basename(p) if p else "-" for p in (agent_p, game_p, act_p)))
    md.append("")
    md.append("## 指标")
    md.append("")
    md.append("| 指标 | 数值 |")
    md.append("|---|---:|")
    for key, label, _p, _d in METRICS:
        md.append("| %s | %s |" % (label, cur.get(key, 0)))
    if rows:
        md.append("")
        md.append("## 与上一份对比（%s）" % os.path.basename(os.path.dirname(prev_path)))
        md.append("")
        md.append("| 指标 | 上次 | 本次 | 判定 |")
        md.append("|---|---:|---:|---|")
        for label, a, b, tag in rows:
            md.append("| %s | %s | %s | %s |" % (label, a, b, tag))
    for key, title in (("hotspot_lines", "静默定因（异常类 + 栈顶）"),
                       ("w31_lines", "守卫异常热点告警"),
                       ("pulse_lines", "防线自证（最近 4 条）")):
        if cur.get(key):
            md.append("")
            md.append("## " + title)
            md.append("")
            for ln in cur[key]:
                md.append("- " + bt + ln.strip()[:300] + bt)
    mpath = os.path.join(outdir, "report.md")
    with open(mpath, "w", encoding="utf-8") as fh:
        fh.write("\n".join(md) + "\n")

    h = hashlib.sha256(open(mpath, "rb").read()).hexdigest()
    with open(os.path.join(outdir, "SHA256SUMS"), "w", encoding="utf-8") as fh:
        fh.write("%s  report.md\n" % h)

    print("✅ 报告：%s" % mpath)
    print("   JSON：%s" % jpath)
    print("   sha256：%s..." % h[:16])
    for key, label, _p, _d in METRICS:
        print("   %-26s %s" % (label, cur.get(key, 0)))
    for label, a, b, tag in rows:
        print("   %s %s：%s → %s" % (tag, label, a, b))
    return 0


if __name__ == "__main__":
    sys.exit(main())
