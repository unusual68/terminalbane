#version 150

#moj_import <fog.glsl>

// 「终端断罪」剑身的**深空底**（第31轮修75，照 ArcaneVortex 的 cosmic_neo loader 思路：
// 在“剑身 mask”区域内把剑体本身画成**星空**——深空渐层 + 漂移星云带 + 细碎星尘。
// 贴图依旧只当轮廓 mask（tex.a 决定形状），剑体原本的金属色被这层暗色盖住 ⇒ 整把剑 = 一片星空。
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

out vec4 fragColor;

float hash(float n) {
    return fract(sin(n) * 43758.5453123);
}

void main() {
    vec4 tex = texture(Sampler0, texCoord0);
    if (tex.a < 0.02) {
        discard; // 只在剑身轮廓内画
    }

    float v = texCoord0.y;          // 剑身长度方向
    float u = texCoord0.x;
    float t = time * 0.06;

    // ---------- 1) 深空渐层：剑根偏蓝黑、剑尖偏紫 ----------
    vec3 topCol = vec3(0.030, 0.045, 0.110);
    vec3 tipCol = vec3(0.095, 0.050, 0.200);
    vec3 col = mix(topCol, tipCol, smoothstep(0.0, 1.0, v));

    // ---------- 2) 两条缓慢漂移的星云带（青 / 紫） ----------
    float band1 = smoothstep(0.38, 0.0, abs(fract(v * 1.7 + t) - 0.5));
    float band2 = smoothstep(0.32, 0.0, abs(fract(v * 2.3 - t * 1.3) - 0.5));
    col += vec3(0.09, 0.20, 0.30) * band1;
    col += vec3(0.17, 0.09, 0.29) * band2;
    // 横向也带一点明暗，免得整条像纯色
    col *= 0.82 + 0.18 * (0.5 + 0.5 * sin(u * 12.0 + t * 3.0));

    // ---------- 3) 细碎星尘（随剑身固定、随时间轻闪） ----------
    float cell = floor(u * 42.0) * 7.13 + floor(v * 96.0) * 3.31;
    float dust = step(0.982, hash(cell + floor(time * 2.0)));
    col += vec3(0.85, 0.92, 1.00) * dust * 0.85;

    // 深空底要“压住”原贴图 ⇒ 接近不透明（留 4% 透出原贴图细节）
    float a = tex.a * 0.96 * opacity * vertexColor.a;
    fragColor = linear_fog(vec4(col * ColorModulator.rgb, a * ColorModulator.a),
                           vertexDistance, FogStart, FogEnd, FogColor);
}