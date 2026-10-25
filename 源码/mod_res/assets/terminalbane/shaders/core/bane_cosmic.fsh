#version 150
#moj_import <fog.glsl>
#moj_import <cosmic.glsl>
// 「终端断罪」剑的**星空层** —— 2026-10-25 改为**无尽混沌 cosmic.glsl 的程序化星空**。
//
// 为什么换：旧实现是「采样 cosmic_0..9 十张星图 + 五层叠加」，实机看起来只有一条移动的光，
// 用户反馈「无尽混沌里剑的星空渲染没在我方剑身上」。无尽混沌的星空不是贴图采样，而是
// cosmic.glsl 里用 16 层旋转/分块/符号表现场算出来的；这里直接复用它的 cosmicSample /
// cosmicStar / cosmicMaskAlpha，只把方向改为**物品模型本地坐标**（luv），让星空贴在剑身上。
uniform sampler2D Sampler0;
uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;
uniform float time;
uniform float opacity;

in float vertexDistance;
in vec4 vertexColor;
in vec2 texCoord0;
in vec2 luv;
in vec3 fPos;

out vec4 fragColor;

void main() {
    vec4 spr = texture(Sampler0, texCoord0);
    // mask 兼容两种图：旧图用 alpha 当轮廓；寰宇图是“黑底白剑”不透明图 ⇒ 用亮度。
    float mask = spr.a * max(spr.r, max(spr.g, spr.b));
    if (mask < 0.008) {
        discard; // 只画星空层贴图轮廓内（剑身）
    }
    // 无尽混沌的 GameTime 是 tick 量级；我们这里的 time 是秒 ⇒ ×20 得到 tick，
    // 与 cosmic.glsl 里 `GameTime * 24000` 的动画速度同一量级（cosmicSample 内部再乘 0.0002）。
    float t = time * 20.0;
    // 方向取物品模型本地坐标（0..16），和它家 GUI/正交分支同一套；星空贴在剑身上，不随镜头漂移。
    vec3 dir = normalize(vec3((luv * (1.0 / 16.0) - vec2(0.5)) * 0.8, 1.0));
    dir = cm_rotate(dir, vec3(0.0, 1.0, 0.0), t * 0.0016);
    vec3 cosmic = clamp(cosmicSample(dir, t, 1, 1.0), 0.0, 1.0);
    float star = cosmicStar(cosmic, 1, t, 1.0);
    float a = cosmicMaskAlpha(mask, star) * opacity * vertexColor.a * ColorModulator.a;
    fragColor = linear_fog(vec4(cosmic * a * ColorModulator.rgb, a),
                           vertexDistance, FogStart, FogEnd, FogColor);
}
