#version 150

#moj_import <fog.glsl>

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

void main() {
    vec4 tex = texture(Sampler0, texCoord0);
    if (tex.a < 0.02) {
        discard;
    }
    // 呼吸脉冲（不依赖光照，暗处也亮）
    float pulse = 0.78 + 0.22 * sin(time * 2.35);
    vec3 col = tex.rgb * vertexColor.rgb * (1.0 + 0.35 * pulse);
    float a = tex.a * vertexColor.a * opacity * pulse;
    // 第30轮修5：预乘输出，配合 JSON 里的 one/one 附加混合（真发光）
    fragColor = linear_fog(vec4(col * a * ColorModulator.rgb, a * ColorModulator.a), vertexDistance, FogStart, FogEnd, FogColor);
}
