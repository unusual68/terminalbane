#!/usr/bin/env python3
"""预检：**字段默认值 vs 默认模板写出值**必须一致。

事故（2026-10-12）：`fingerprintSeal` / `rebuildSilence` 的字段默认改成了 false，
但默认模板里仍写 `=true` ⇒ **新生成的配置文件会把危险默认写回去** ✗
（用户看到的是"我明明关了它"，实际下次启动又是开的）。
"""
import re, sys

# 【CR85g】4.1 拆文件后：字段在 AgentConfig，默认模板写出搬到 AgentConfigTemplate（读端在 Loader）。
#   三者拼起来看，才能同时校验「字段默认」与「模板写出」——少拼一个就会把整批键误报成「未进模板」。
src = ""
for _p in ('源码/agent/AgentConfig.java', '源码/agent/AgentConfigLoader.java',
           '源码/agent/AgentConfigTemplate.java'):
    try:
        src += open(_p, encoding='utf-8').read() + "\n"
    except OSError:
        pass
skipped = []
keys = set(re.findall(r'public (?:boolean|int|long|float|double|String)\s+([A-Za-z0-9_]+)\s*=', src))
bad = 0
for k in sorted(keys):
    m = re.search(r'\n\s*public (?:boolean|int|long|float|double|String)\s+' + re.escape(k) + r'\s*=\s*([^;]+);', src)
    t = re.search(r'w\.println\("' + re.escape(k) + r'=([^"]*)"[^\n]*', src)
    if not m or not t:
        skipped.append(k)             # not in the default template: reported, not silently ignored
        continue
    if '+' in t.group(0):
        continue                      # 模板值是拼接出来的（如 "logFile=" + DEFAULT_LOG）⇒ 无法静态比较
    def norm(v):
        v = v.strip().replace(" ", "")
        # 去掉数字后缀与引号（15000L == 15000；"x" == x）
        v = re.sub(r'([0-9])[LlFfDd]$', r'\1', v)
        if len(v) >= 2 and v[0] == '"' and v[-1] == '"':
            v = v[1:-1]
        return v
    field = norm(m.group(1))
    tmpl = norm(t.group(1))
    if field != tmpl:
        print(f"{k}：字段默认={field} 但模板写={tmpl} ⇒ 新配置会把 {tmpl} 写回去 ✗")
        bad += 1
print(f"== 默认值一致性预检：{'通过' if bad == 0 else str(bad) + ' 处不一致'}"
      f"（未进默认模板 {len(skipped)} 个键：{', '.join(sorted(skipped)[:8])}{' ...' if len(skipped) > 8 else ''}）")
sys.exit(1 if bad else 0)
