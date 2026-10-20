#version 150

#moj_import <fog.glsl>

// 「终端断罪」剑身闪电层（第31轮修70，仿 ArcaneVortex 的剑闪电做法：
// 贴图只当“剑身轮廓 mask”，真正的电弧是着色器程序化算出来的 ⇒ 不用新贴图、手机上零成本）。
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

// 手机友好的 hash（不用 texture lookup）
float hash(float n) {
    return fract(sin(n) * 43758.5453123);
}

void main() {
    vec4 tex = texture(Sampler0, texCoord0);
    if (tex.a < 0.02) {
        discard; // 只在剑身轮廓内画
    }

    // 沿剑身长度（V）切片：每片一根会“跳动”的电弧
    float bands = 16.0;
    float seg = floor(texCoord0.y * bands);
    float beat = floor(time * 8.0);          // 每秒 8 次重新抖动
    float r1 = hash(seg * 3.7 + beat * 11.3);
    float r2 = hash(seg * 7.1 + beat * 5.9);

    // 主干 + 分叉的横向位置
    float cx  = 0.5 + (r1 - 0.5) * 0.85;
    float cx2 = cx + (r2 - 0.5) * 0.45;

    float dx  = abs(texCoord0.x - cx);
    float dx2 = abs(texCoord0.x - cx2);

    float core = smoothstep(0.115, 0.0, dx);          // 主电弧（修75：加宽）
    float fork = smoothstep(0.050, 0.0, dx2) * 0.45;  // 分叉

    // 沿长度方向的电流涌动
    float flow = 0.55 + 0.45 * sin(texCoord0.y * 26.0 - time * 9.0);

    float bolt = (core + fork) * flow;
    // 只有一部分片是亮的（否则整条剑都在闪，太假）
    bolt *= step(0.35, hash(seg * 1.7 + floor(time * 3.0))) * 1.45; // 修75：亮度 1.15→1.45

    // 颜色：青白核心 → 蓝紫外缘
    float mixv = smoothstep(0.0, 0.09, dx);
    vec3 coreCol = vec3(0.78, 0.96, 1.00);
    vec3 edgeCol = vec3(0.42, 0.52, 1.00);
    vec3 col = mix(coreCol, edgeCol, mixv);
    // 刃口再叠一点“整条通电”的辉光
    col += vec3(0.10, 0.22, 0.35) * flow * tex.a;

    float a = clamp(bolt, 0.0, 1.6) * vertexColor.a * opacity * tex.a;

    // 预乘输出 + JSON 里的 one/one 附加混合（真发光）
    fragColor = linear_fog(vec4(col * a * ColorModulator.rgb, a * ColorModulator.a),
                           vertexDistance, FogStart, FogEnd, FogColor);
}