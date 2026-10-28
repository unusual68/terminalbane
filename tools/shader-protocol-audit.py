#!/usr/bin/env python3
"""着色器协议回归（走**主入口**：真 jar 里的真资源，而不是辅助函数）。

为什么必须有它（L-02/L-13）：
  修640 的"验证"是**手写 python 数了一下 mask 里的品红像素**，然后说"270 个，比例一致"。
  那次验证是假绿的 —— 因为它数的是 源码/mod_res 里的新图，而**构建真正取的是 源码/mod_tex 里的旧图**。
  装机 jar 里最终是 0 个品红像素，星空一次都没显示过。

判据（全部从**装机/构建产出的 jar** 里读，不看源码目录）：
  T1 mask 必须是品红标记协议：非透明像素里，品红(r>0.94,b>0.94,g<0.60)占比 100%，
     且数量 > 0。灰度遮罩（旧图）会在这里判红。
  T2 三个替换式 shader 必须都有 CosmicEnabled uniform：
     glsl 里有声明 + json 里有登记。**只在 glsl 里声明、json 里没登记 = 永远不会被上传**
     （ShaderInstance 按 json 的 uniforms 名单建立 Uniform 对象），开关静默无效。
  T3 非目标分支必须与原版等价（L-15 的机器化）：
     fsh 里必须出现原版那三行（乘法在 discard 之前、不混 overlayColor）；
     vsh 里雾距离必须与原版同式（item/entity 用 IViewRotMat * Position，armor 用 Position）。
  T4 三个 shader 的 json 必须保留原版的 blend 段与 samplers 名单
     （缺 blend ⇒ BlendMode 默认 disableBlend ⇒ 半透明物品边缘变硬）。

用法：
    python3 tools/shader-protocol-audit.py            # 审计构建产物（默认 build-mod 的 reobf jar）
    python3 tools/shader-protocol-audit.py --jar <路径>
"""
import json
import re
import struct
import sys
import zipfile
import zlib
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULT_JAR = os.path.join(ROOT, "build-mod", "build", "reobfJar", "output.jar")

SHADERS = [
    "rendertype_item_entity_translucent_cull",
    "rendertype_entity_translucent_cull",
    "rendertype_armor_cutout_no_cull",
]
# 原版雾距离表达式：item/entity 用 IViewRotMat * Position，armor 直接 Position
FOG_EXPR = {
    "rendertype_item_entity_translucent_cull": "IViewRotMat * Position",
    "rendertype_entity_translucent_cull": "IViewRotMat * Position",
    "rendertype_armor_cutout_no_cull": "Position",
}
# 原版 blend 段（三个 shader 的 vanilla json 都有这一段）
VANILLA_BLEND = {"func": "add", "srcrgb": "srcalpha", "dstrgb": "1-srcalpha"}


def strip_comments(src):
    """剥掉 // 行注释与 /* */ 块注释（GLSL 没有行内字符串字面量的坑，够用）。"""
    out = []
    i = 0
    n = len(src)
    while i < n:
        if src.startswith("//", i):
            j = src.find("\n", i)
            i = n if j < 0 else j
        elif src.startswith("/*", i):
            j = src.find("*/", i + 2)
            i = n if j < 0 else j + 2
        else:
            out.append(src[i])
            i += 1
    return "".join(out)


def decode_png_rgba(data):
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError("不是 PNG")
    i = 8
    idat = b""
    w = h = ct = None
    while i < len(data):
        ln = struct.unpack(">I", data[i:i + 4])[0]
        typ = data[i + 4:i + 8]
        chunk = data[i + 8:i + 8 + ln]
        i += 12 + ln
        if typ == b"IHDR":
            w, h, _bd, ct = struct.unpack(">IIBB", chunk[:10])
        elif typ == b"IDAT":
            idat += chunk
        elif typ == b"IEND":
            break
    raw = zlib.decompress(idat)
    bpp = 4 if ct == 6 else 3
    stride = w * bpp
    prev = bytearray(stride)
    rows = []
    p = 0
    for _y in range(h):
        f = raw[p]
        p += 1
        line = bytearray(raw[p:p + stride])
        p += stride
        if f == 1:
            for k in range(bpp, stride):
                line[k] = (line[k] + line[k - bpp]) & 0xFF
        elif f == 2:
            for k in range(stride):
                line[k] = (line[k] + prev[k]) & 0xFF
        elif f == 3:
            for k in range(stride):
                a = line[k - bpp] if k >= bpp else 0
                line[k] = (line[k] + ((a + prev[k]) >> 1)) & 0xFF
        elif f == 4:
            for k in range(stride):
                a = line[k - bpp] if k >= bpp else 0
                b = prev[k]
                c = prev[k - bpp] if k >= bpp else 0
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[k] = (line[k] + pr) & 0xFF
        rows.append(bytes(line))
        prev = line
    return w, h, bpp, rows


def main():
    jar = DEFAULT_JAR
    if "--jar" in sys.argv:
        jar = sys.argv[sys.argv.index("--jar") + 1]
    if not os.path.isfile(jar):
        print(f"== 着色器协议审计：跳过（找不到产物 {jar}，先构建）")
        return 0

    z = zipfile.ZipFile(jar)
    names = set(z.namelist())
    bad = 0

    # ---- T1 mask 品红协议 ----
    mask_path = "assets/terminalbane/textures/item/bane_sword_2d_mask.png"
    if mask_path not in names:
        print(f"   ✗ T1 jar 里没有 {mask_path}")
        bad += 1
    else:
        w, h, bpp, rows = decode_png_rgba(z.read(mask_path))
        total_opaque = 0
        magenta = 0
        for row in rows:
            for x in range(w):
                px = row[x * bpp:(x + 1) * bpp]
                if px[3] > 0:
                    total_opaque += 1
                    if px[0] > 240 and px[2] > 240 and px[1] < 10:
                        magenta += 1
        # ---- T1a：星空颜色的 rgb 必须按 mask alpha 衰减 ----
        #   事故（用户截图）：剑上出现大片灰白方块。
        #   根因：shader 写的是 vec4(cosmic, maskA) —— rgb 是**完整星空色**，只有 a 变小。
        #        半透明混合下 = "用很小权重叠一层完整亮色"，剑身多层 quad + 多帧动画叠加 ⇒ 累积成灰白。
        #   判据：fsh 的标记分支里，写进 fragColor 的 rgb 必须是 cosmic * maskA（含衰减），
        #        不能是裸 cosmic。
        #   ★逐文件判定、逐文件报结论★
        #   上一版用全局 faded_ok：只要有一个文件通过，整体就标"通过"，
        #   于是变异测试里同时出现"✗ 失败"和"✓ 通过"两条自相矛盾的行（记录说谎）。
        checked_any = False
        all_faded = True
        for nm in names:
            if not nm.endswith(".fsh") or "rendertype_" not in nm:
                continue
            try:
                txt = z.read(nm).decode("utf-8", "replace")
            except Exception:
                continue
            if "cosmicMarkerType" not in txt:
                continue
            checked_any = True
            stripped = strip_comments(txt)
            short = nm.split("/")[-1]
            if re.search(r"vec3\s+\w*[Ff]aded\s*=\s*cosmic\s*\*\s*\w*[Mm]askA", stripped):
                print(f"   ✓ T1a {short}：星空 rgb 按 mask alpha 衰减")
            else:
                all_faded = False
                bad += 1
                print(f"   ✗ T1a {short}：星空 rgb 未按 alpha 衰减（会出灰白块）")
                print("        ⇒ 低 alpha 处仍以完整亮度叠色，多层 quad + 多帧累积 = 灰白块。")
                print("          正确写法：vec3 cosmicFaded = cosmic * maskA;")
        if checked_any and all_faded:
            print("   ✓ T1a 全部星空 shader 都按 alpha 衰减（低 alpha 处自然消失）")

        ok = total_opaque > 0 and magenta == total_opaque
        print(f"   {'✓' if ok else '✗'} T1 mask 品红标记协议：非透明 {total_opaque}，品红 {magenta}（{w}x{h}）")
        if not ok:
            bad += 1
            print("        ⇒ 不是品红标记协议 ⇒ cosmicMarkerType() 恒返回 -1 ⇒ 星空永远不显示。")
            print("          旧图（灰度遮罩+不透明底）就是这个形状；改图时别把底留成不透明。")

        # ---- T1b：mask 必须"边缘留白 + alpha 渐变"，否则剑身会出现硬边框 ----
        #   实测（10-28 18:27 局，用户报"剑的边框有问题"）：
        #     · 参照物 mask 388 个品红像素 / 剑身 756 ⇒ 覆盖率 51%，**边缘 1px 留原贴图**
        #     · alpha 有 124 种取值（2..182，**没有一个是 255**）⇒ 中心浓、边缘渐隐
        #     · 我们第一版：756 个全铺（100%）、alpha 全是 255 ⇒ 整把剑糊成一片、
        #       连剑柄/护手/quad 边界都被画出来 ⇒ 看起来就是"有边框"
        #   判据（三条都要满足）：
        #     ① 覆盖率 35%~70%（铺满 = 硬边；太少 = 星空看不见）
        #     ② alpha 不许全是 255（必须至少有 2 种取值）
        #     ③ 必须存在"剑身不透明但 mask 透明"的像素（= 边缘留白）
        blade = set()
        mask_on = set()
        # 剑身贴图（layer0）用来算覆盖率与边缘留白
        blade_path = "assets/terminalbane/textures/item/bane_sword_2d.png"
        if blade_path in names:
            bw, bh, bbpp, brows = decode_png_rgba(z.read(blade_path))
            for yy in range(bh):
                for xx in range(bw):
                    if brows[yy][xx * bbpp + 3] > 0:
                        blade.add((xx, yy))
            for yy in range(h):
                for xx in range(w):
                    if rows[yy][xx * bpp + 3] > 0:
                        mask_on.add((xx, yy))
            cover = (len(mask_on) / len(blade) * 100.0) if blade else 0.0
            alphas = {rows[yy][xx * bpp + 3] for (xx, yy) in mask_on}
            no_255 = not (len(alphas) == 1 and 255 in alphas)
            edge_kept = len(blade - mask_on) > 0
            # ③ 细装饰块不得被星空占据（用户实测："剑的边框有一格被星空占据"）
            #   判据：mask 的每个连通段，其宽度必须 >=3 —— 宽度 1~2 的孤立块被铺星空 =
            #   看起来就是"边框里嵌了一块星空"。参照物同样不铺这些细段。
            thin_hits = 0
            for yy in range(h):
                row = [(xx, yy) for xx in range(w) if rows[yy][xx * bpp + 3] > 0]
                if not row:
                    continue
                seg = [row[0][0]]
                for (xx, _y) in row[1:]:
                    if xx == seg[-1] + 1:
                        seg.append(xx)
                    else:
                        if len(seg) <= 2:
                            thin_hits += len(seg)
                        seg = [xx]
                if len(seg) <= 2:
                    thin_hits += len(seg)
            no_thin = thin_hits == 0
            # 【修646】用户要求"护手也要有星空" ⇒ 覆盖率上限放开到 95%。
            #   下限保持 35%（太少 = 星空看不见）；细段与 alpha 判据不变。
            ok1b = (35.0 <= cover <= 95.0) and no_255 and edge_kept and no_thin
            print(f"   {'✓' if ok1b else '✗'} T1b mask 覆盖与渐变：覆盖率 {cover:.0f}%（35~95%）"
                  f"｜alpha 种类 {len(alphas)}（不许全是255）｜边缘留白 {len(blade - mask_on)} px"
                  f"｜细段被铺 {thin_hits} px（必须 0）")
            if not ok1b:
                bad += 1
                print("        ⇒ 铺满/纯255/不留边缘 = 剑身糊成一片 + 硬边框（用户实测报过「剑的边框有问题」）。")
                print("          正确做法：每行只铺剑身**中间**那段（两侧各留 1px 给原贴图），alpha 按离中心距离分档。")
        else:
            print(f"   · T1b 跳过：jar 里没有 {blade_path}（无法算覆盖率）")

    # ---- T2/T3/T4 shader ----
    for n in SHADERS:
        fsh_p = f"assets/minecraft/shaders/core/{n}.fsh"
        vsh_p = f"assets/minecraft/shaders/core/{n}.vsh"
        json_p = f"assets/minecraft/shaders/core/{n}.json"
        if not (fsh_p in names and vsh_p in names and json_p in names):
            print(f"   ✗ {n}: jar 里缺文件")
            bad += 1
            continue
        fsh = z.read(fsh_p).decode("utf-8", "replace")
        vsh = z.read(vsh_p).decode("utf-8", "replace")
        js = json.loads(z.read(json_p).decode("utf-8", "replace"))

        # T2 CosmicEnabled 双处登记
        glsl_has = "uniform float CosmicEnabled;" in fsh
        json_has = any(u.get("name") == "CosmicEnabled" for u in js.get("uniforms", []))
        ok2 = glsl_has and json_has
        print(f"   {'✓' if ok2 else '✗'} T2 {n}: CosmicEnabled glsl={glsl_has} json={json_has}")
        if not ok2:
            bad += 1
            print("        ⇒ glsl 声明了但 json 没登记 = 永远不会被上传（ShaderInstance 按 json 名单建 Uniform）。")

        # T3 非目标分支与原版等价
        #   ★只看**代码**：注释里提到 overlayColor 是在解释"为什么不能混"，不是真的用了。
        #   ★只看**非目标分支**：标记分支自己会 discard / 用 overlayColor，那是我们自己的逻辑。
        code = strip_comments(fsh)
        marker_at = code.find("if (ctype >= 0)")
        if marker_at < 0:
            print(f"   ✗ T3 {n}: fsh 里找不到标记分支 if (ctype >= 0)")
            bad += 1
            continue
        # 非目标分支 = 标记分支之后（标记分支以 return 结尾）
        ret_at = code.find("return;", marker_at)
        fallback = code[ret_at + len("return;"):] if ret_at > 0 else ""
        mul_before_discard = ("color *= vertexColor * ColorModulator;" in fallback
                              and fallback.index("color *= vertexColor * ColorModulator;")
                              < fallback.index("if (color.a < 0.1)"))
        no_overlay = "overlayColor" not in fallback
        fog_ok = f"fog_distance(ModelViewMat, {FOG_EXPR[n]}, FogShape)" in strip_comments(vsh)
        ok3 = mul_before_discard and no_overlay and fog_ok
        print(f"   {'✓' if ok3 else '✗'} T3 {n}: 非标记分支原版等价 "
              f"(乘法在discard前={mul_before_discard} 不混overlay={no_overlay} 雾距离={fog_ok})")
        if not ok3:
            bad += 1
            print("        ⇒ 替换原版 shader 是全局改动，非目标分支必须与 1.20.1 原版逐字等价（账本 L-15）。")

        # T4 blend / samplers 保留
        blend_ok = js.get("blend") == VANILLA_BLEND
        samplers = [s.get("name") for s in js.get("samplers", [])]
        samp_ok = samplers == ["Sampler0", "Sampler2"]
        ok4 = blend_ok and samp_ok
        print(f"   {'✓' if ok4 else '✗'} T4 {n}: blend 保留={blend_ok} samplers 与原版一致={samp_ok}（{samplers}）")
        if not ok4:
            bad += 1
            print("        ⇒ 缺 blend ⇒ BlendMode 默认走 disableBlend ⇒ 半透明物品边缘变硬；"
                  "多声明 Sampler1 ⇒ 多占一个纹理单元且没有对应 uniform 可用。")

    print(f"== 着色器协议审计：{'通过' if bad == 0 else str(bad) + ' 处'}")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
