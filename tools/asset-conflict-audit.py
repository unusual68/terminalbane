#!/usr/bin/env python3
"""资源影子冲突审计（治「改了 A 目录、构建却用 B 目录」——修641 的真实事故）。

背景（2026-10-28，修640 之后第一轮验收）：
  修640 把 mask 图改成了「品红标记协议」，新图写进 源码/mod_res/assets/.../bane_sword_2d_mask.png。
  但构建脚本 构建/build-mod.sh 的复制顺序是：
      1) cp -r 源码/mod_res/.  ->  build-mod/src/main/resources/
      2) cp -r 源码/mod_tex/.  ->  build-mod/src/main/resources/     <-- 后写覆盖先写
  而 bane_sword_2d_mask.png 在 mod_tex 里**也有一份旧的灰度图** ⇒ 新图被旧图覆盖。
  结果：装机 jar 里的 mask 仍然是灰度遮罩（0 个品红标记像素），
        替换式 shader 的 cosmicMarkerType() 永远返回 -1 ⇒ **星空效果一次都没显示过**。
  selfcheck 当时全绿：因为没有任何门禁比对「两个资源目录里同名文件的内容」。

判据（两条，都只判"确定错"的）：
  A) **同名不同内容**：mod_res 与 mod_tex 里相对路径相同的文件，内容必须一致。
     不一致 = 谁赢取决于复制顺序 = 迟早静默失效。修法是只留一份（删掉重复的那份）。
  B) **注册的着色器没有资源**：代码里 new ResourceLocation(MODID, "<id>") 注册的 shader，
     assets/terminalbane/shaders/core/<id>.json 必须存在。
     缺失 = 每次启动都会在日志里刷一条注册失败（且用户以为"特效只是没开"）。

用法：
    python3 tools/asset-conflict-audit.py            # 报告 + 退出码
    python3 tools/asset-conflict-audit.py --list     # 只列重叠文件（诊断用）
"""
import hashlib
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MOD_RES = os.path.join(ROOT, "源码", "mod_res")
MOD_TEX = os.path.join(ROOT, "源码", "mod_tex")
MOD_SRC = os.path.join(ROOT, "源码", "mod_src")


def walk_hashes(root):
    out = {}
    if not os.path.isdir(root):
        return out
    for dirpath, _dirs, files in os.walk(root):
        for f in files:
            p = os.path.join(dirpath, f)
            rel = os.path.relpath(p, root).replace(os.sep, "/")
            try:
                out[rel] = hashlib.md5(open(p, "rb").read()).hexdigest()
            except OSError:
                pass
    return out


def registered_shader_ids():
    """从 mod_src 里找 new ResourceLocation(MODID, "<id>") 且同一行/附近提到 registerShader 的。"""
    ids = set()
    if not os.path.isdir(MOD_SRC):
        return ids
    pat = re.compile(r'new\s+ResourceLocation\s*\(\s*TerminalBaneMod\.MODID\s*,\s*"([A-Za-z0-9_/]+)"\s*\)')
    for dirpath, _dirs, files in os.walk(MOD_SRC):
        for f in files:
            if not f.endswith(".java"):
                continue
            p = os.path.join(dirpath, f)
            try:
                s = open(p, encoding="utf-8").read()
            except OSError:
                continue
            for m in pat.finditer(s):
                # 只看确实喂给 registerShader 的（同一个文件里出现 registerShader 即认为相关）
                if "registerShader" in s:
                    ids.add(m.group(1))
    return ids


def main():
    list_only = "--list" in sys.argv
    a = walk_hashes(MOD_RES)
    b = walk_hashes(MOD_TEX)
    overlap = sorted(set(a) & set(b))

    if list_only:
        print(f"mod_res 文件 {len(a)} 个 ｜ mod_tex 文件 {len(b)} 个 ｜ 重叠 {len(overlap)} 个")
        for rel in overlap:
            same = "相同" if a[rel] == b[rel] else "★冲突"
            print(f"  {same} {rel}")
        return 0

    bad = 0
    print(f"== 资源目录重叠：{len(overlap)} 个同名文件")
    for rel in overlap:
        if a[rel] != b[rel]:
            bad += 1
            print(f"   ✗ 同名不同内容：{rel}")
            print(f"       mod_res={a[rel][:8]}  mod_tex={b[rel][:8]}")
            print(f"       ⇒ 构建按 mod_res → mod_tex 顺序覆盖，实际生效的是 mod_tex；"
                  f"改 mod_res 那份**不会**进 jar。只留一份（通常留 mod_tex，因为二进制只放那里）。")

    shader_dir = os.path.join(MOD_RES, "assets", "terminalbane", "shaders", "core")
    ids = sorted(registered_shader_ids())
    missing = [i for i in ids if not os.path.isfile(os.path.join(shader_dir, i + ".json"))]
    print(f"== 代码注册的着色器 {len(ids)} 个：{', '.join(ids) if ids else '(无)'}")
    for i in missing:
        bad += 1
        print(f"   ✗ 注册了 terminalbane:{i}，但 assets/terminalbane/shaders/core/{i}.json 不存在")
        print(f"       ⇒ 每次启动都会打一条「着色器注册失败」，用户会以为只是没开特效。"
              f"要么补资源，要么把注册代码删掉。")

    print(f"== 资源影子冲突审计：{'通过' if bad == 0 else str(bad) + ' 处'}")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
