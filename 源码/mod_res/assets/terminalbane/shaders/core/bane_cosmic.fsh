#version 150
#moj_import <fog.glsl>
// 「终端断罪」剑的**星空层**（第32轮修79：仿 ArcaneVortex 的星图渲染）——
// 不再程序化画星星，而是**直接采样它的 10 张星图集**（cosmic_0..9，动画条）：
// 5 层不同缩放/流速叠加 + 轻微闪烁；落在星空层贴图的轮廓内，附加混合。
uniform sampler2D Sampler0;
uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;
uniform float time;
uniform float opacity;
// 【第32轮修79】星图在 atlas 里的 UV 矩形：(umin, umax, vmin, vmax)
// 【第32轮修80】只声明**真正用到**的 5 张：声明了却不用会被 GLSL 优化掉，载入时每帧刷 WARN
uniform vec4 cu0;
uniform vec4 cu2;
uniform vec4 cu4;
uniform vec4 cu6;
uniform vec4 cu8;

in float vertexDistance;
in vec4 vertexColor;
in vec2 texCoord0;
in vec2 luv;
in vec3 fPos;

out vec4 fragColor;

/** 在星图精灵里采样（uv 取 fract → 平铺）。 */
vec3 star(vec4 cu, vec2 uv, float weight) {
    vec2 t = vec2(mix(cu.x, cu.y, fract(uv.x)), mix(cu.z, cu.w, fract(uv.y)));
    return texture(Sampler0, t).rgb * weight;
}

void main() {
    vec4 spr = texture(Sampler0, texCoord0);
    // 【CR85d】mask 兼容两种图：旧图用 alpha 当轮廓；寰宇图是“黑底白剑”不透明图 ⇒ 用亮度。
    float mask = spr.a * max(spr.r, max(spr.g, spr.b));
    // 【CR85q · 2026-10-23 实机】mask 只有 35 个亮像素（16×16 的细剑轮廓）⇒ 原阈值 0.02 会把
    //   “边缘半亮像素”整片丢掉，叠加后肉眼看就是“星空层没画”。阈值降到 0.008。
    if (mask < 0.008) {
        discard; // 只画星空层贴图轮廓内
    }
    float t = time;
    // 【第32轮修80】采样坐标 = 模型本地坐标（0..16 ⇒ /16 = 覆盖整把剑的 0..1），
    // 再各自放大成不同尺度 ⇒ 5 层不同大小的星图互相叠加，才是「星空」而不是一条移动的光。
    // 放大倍数取 6~16：一颗星约 1~2 个贴图像素，星点细小、密集。
    vec2 base = luv * (1.0 / 16.0);
    vec3 c = vec3(0.0);
    c += star(cu0, base *  6.0 + vec2( t * 0.055, -t * 0.040), 1.00);
    c += star(cu2, base *  8.0 + vec2(-t * 0.075,  t * 0.035), 0.85);
    c += star(cu4, base * 10.0 + vec2( t * 0.040,  t * 0.060), 0.70);
    c += star(cu6, base * 13.0 + vec2(-t * 0.095, -t * 0.050), 0.55);
    c += star(cu8, base * 16.0 + vec2( t * 0.110, -t * 0.085), 0.42);
    // 亮度与闪烁（整层轻微呼吸，避免“死星图”）
    float tw = 0.82 + 0.18 * sin(t * 2.1 + base.x * 90.0 + base.y * 70.0);
    // 【CR85q】原来 ×1.15：按实机纹理离线算过，整层平均亮度只有 ~16/255（附加混合后几乎看不见）。
    //   抬到 ×3.4，并把基础 alpha 从 0.80 提到 0.95 —— 目标平均亮度 ~48、峰值打满。
    c *= 3.4 * tw;
    // 偏冷色调（它家星空偏冷紫/蓝白）
    c *= vec3(0.92, 0.97, 1.10);
    float a = mask * opacity * (0.95 + 0.05 * sin(t * 1.6));
    // 附加混合（RenderType = ADDITIVE）：颜色按 alpha 预乘
    fragColor = linear_fog(vec4(c * a * ColorModulator.rgb, a * ColorModulator.a),
                           vertexDistance, FogStart, FogEnd, FogColor);
}