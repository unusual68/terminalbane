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
        ok = total_opaque > 0 and magenta == total_opaque
        print(f"   {'✓' if ok else '✗'} T1 mask 品红标记协议：非透明 {total_opaque}，品红 {magenta}（{w}x{h}）")
        if not ok:
            bad += 1
            print("        ⇒ 不是品红标记协议 ⇒ cosmicMarkerType() 恒返回 -1 ⇒ 星空永远不显示。")
            print("          旧图（灰度遮罩+不透明底）就是这个形状；改图时别把底留成不透明。")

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
