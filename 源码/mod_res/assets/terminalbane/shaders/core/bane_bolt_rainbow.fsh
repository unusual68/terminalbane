#version 150
#define M_PI 3.1415926535897932384626433832795
#moj_import <fog.glsl>

const float lightmix = 0.2f;

uniform sampler2D Sampler0;
uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;
uniform float time;
uniform float yaw;
uniform float pitch;
uniform float externalScale;
uniform float opacity;
uniform float colorShift;

in float vertexDistance;
in vec4 vertexColor;
in vec2 texCoord0;
in vec4 normal;
in vec3 fPos;
out vec4 fragColor;

// ============ 工具函数 ============

mat4 rotationMatrix(vec3 axis, float angle) {
    axis = normalize(axis);
    float s = sin(angle);
    float c = cos(angle);
    float oc = 1.0 - c;
    return mat4(oc*axis.x*axis.x+c, oc*axis.x*axis.y-axis.z*s, oc*axis.z*axis.x+axis.y*s, 0.0,
    oc*axis.x*axis.y+axis.z*s, oc*axis.y*axis.y+c, oc*axis.y*axis.z-axis.x*s, 0.0,
    oc*axis.z*axis.x-axis.y*s, oc*axis.y*axis.z+axis.x*s, oc*axis.z*axis.z+c, 0.0,
    0.0, 0.0, 0.0, 1.0);
}

float hash(float n) {
    return fract(sin(n) * 43758.5453123);
}

float hash2(vec2 p) {
    return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453123);
}

vec3 hsv2rgb(vec3 c) {
    vec4 K = vec4(1.0, 2.0 / 3.0, 1.0 / 3.0, 3.0);
    vec3 p = abs(fract(c.xxx + K.xyz) * 6.0 - K.www);
    return c.z * mix(K.xxx, clamp(p - K.xxx, 0.0, 1.0), c.y);
}

// ============ 程序化星星生成函数 ============

// 1. 简单圆形星星
float starCircle(vec2 uv, float size) {
    float dist = length(uv - 0.5);
    return smoothstep(size, size * 0.5, dist);
}

// 2. 十字星（四射线）
float starCross(vec2 uv, float size) {
    vec2 p = abs(uv - 0.5);
    float horizontal = smoothstep(size, size * 0.3, p.y) * smoothstep(size * 2.0, 0.0, p.x);
    float vertical = smoothstep(size, size * 0.3, p.x) * smoothstep(size * 2.0, 0.0, p.y);
    return max(horizontal, vertical);
}

// 3. 六角星
float starHex(vec2 uv, float size) {
    vec2 p = uv - 0.5;
    float angle = atan(p.y, p.x);
    float dist = length(p);
    float rays = abs(sin(angle * 3.0)) * 0.3 + 0.7;
    return smoothstep(size, size * 0.3, dist / rays);
}

// 4. 八角星（八射线）
float starOcta(vec2 uv, float size) {
    vec2 p = uv - 0.5;
    float angle = atan(p.y, p.x);
    float dist = length(p);
    float rays = abs(sin(angle * 4.0)) * 0.4 + 0.6;
    return smoothstep(size, size * 0.2, dist / rays);
}

// 5. 钻石星（四尖）
float starDiamond(vec2 uv, float size) {
    vec2 p = abs(uv - 0.5);
    float dist = p.x + p.y;
    return smoothstep(size * 1.5, size * 0.5, dist);
}

// 6. 脉冲星（呼吸效果）
float starPulse(vec2 uv, float size, float time, float seed) {
    float dist = length(uv - 0.5);
    float pulse = sin(time * 0.005 + seed * 10.0) * 0.3 + 0.7;
    return smoothstep(size * pulse, size * pulse * 0.4, dist);
}

// 7. 闪烁星（随机强度）
float starTwinkle(vec2 uv, float size, float time, float seed) {
    float dist = length(uv - 0.5);
    float twinkle = sin(time * 0.008 + seed * 20.0) * sin(time * 0.013 + seed * 15.0);
    twinkle = twinkle * 0.4 + 0.8;
    return smoothstep(size, size * 0.5, dist) * twinkle;
}

// 8. 旋转星（旋转的十字）
float starRotating(vec2 uv, float size, float time, float seed) {
    vec2 p = uv - 0.5;
    float angle = atan(p.y, p.x) + time * 0.002 + seed;
    float dist = length(p);
    float rays = abs(sin(angle * 2.0)) * 0.5 + 0.5;
    return smoothstep(size, size * 0.3, dist / rays);
}

// 9. 超新星（带光晕）
float starSupernova(vec2 uv, float size, float time, float seed) {
    vec2 p = uv - 0.5;
    float dist = length(p);
    float core = smoothstep(size * 0.5, 0.0, dist);
    float halo = smoothstep(size * 2.0, size * 0.5, dist) * 0.5;
    float pulse = sin(time * 0.003 + seed) * 0.3 + 0.7;
    return (core + halo) * pulse;
}

// 10. 星云星（模糊发光）
float starNebula(vec2 uv, float size, float seed) {
    vec2 p = uv - 0.5;
    float dist = length(p);
    float noise = hash2(p * 10.0 + vec2(seed)) * 0.5 + 0.5;
    return smoothstep(size * 1.5, 0.0, dist) * noise;
}

// ============ 主星星生成函数 ============
// 根据类型返回不同的星星形状
float generateStar(vec2 uv, int type, float size, float time, float seed) {
    int starType = type % 10;

    if (starType == 0) return starCircle(uv, size);
    else if (starType == 1) return starCross(uv, size);
    else if (starType == 2) return starHex(uv, size);
    else if (starType == 3) return starOcta(uv, size);
    else if (starType == 4) return starDiamond(uv, size);
    else if (starType == 5) return starPulse(uv, size, time, seed);
    else if (starType == 6) return starTwinkle(uv, size, time, seed);
    else if (starType == 7) return starRotating(uv, size, time, seed);
    else if (starType == 8) return starSupernova(uv, size, time, seed);
    else return starNebula(uv, size, seed);
}

// ============ 主函数 ============

void main() {
    vec4 mask = texture(Sampler0, texCoord0.xy);
    int uvtiles = 16;

    float timeFlow = time * 0.001;

    // 彩虹渐变基底
    float gradient = (fPos.x + fPos.y + fPos.z) * 0.03 + timeFlow * 8.0;
    float hue = fract(gradient + colorShift);

    // 深色基底
    vec3 baseColor = vec3(0.08, 0.05, 0.12);
    vec3 rainbowGlow = hsv2rgb(vec3(hue, 0.8, 0.9));

    // 混合
    vec3 finalColor = mix(baseColor, rainbowGlow, 0.9);
    vec4 col = vec4(finalColor, 1.0);

    // 柔和呼吸
    float breathe = sin(time * 0.003) * 0.1 + 0.9;
    col.rgb *= breathe;

    // 设置相机方向
    vec4 dir = normalize(vec4(-fPos, 0));
    float sb = sin(pitch), cb = cos(pitch);
    dir = normalize(vec4(dir.x, dir.y * cb - dir.z * sb, dir.y * sb + dir.z * cb, 0));
    float sa = sin(-yaw), ca = cos(-yaw);
    dir = normalize(vec4(dir.z * sa + dir.x * ca, dir.y, dir.z * ca - dir.x * sa, 0));

    // ============ 程序化生成星星层 ============
    vec4 ray;
    for(int i = 0; i < 12; i++) {
        int mult = 16 - i;
        int j = i + 7;
        float rand1 = float(j * j * 4321 + j * 8) * 2.0;
        float rand2 = float((j + 1) * (j + 1) * (j + 1) * 239 + (j + 1) * 37) * 3.6;
        float rand3 = rand1 * 347.4 + rand2 * 63.4;

        vec3 axis = normalize(vec3(sin(rand1), sin(rand2), cos(rand3)));
        ray = dir * rotationMatrix(axis, mod(rand3, 2.0 * M_PI));

        float rawu = 0.5 + (atan(ray.z, ray.x) / (2.0 * M_PI));
        float rawv = 0.5 + (asin(ray.y) / M_PI);
        float scale = float(mult) * 0.5 + 2.75;
        float u = rawu * scale * externalScale;
        float v = (rawv + time * 0.0002 / externalScale) * scale * 0.6 * externalScale;

        int tu = int(mod(floor(u * float(uvtiles)), float(uvtiles)));
        int tv = int(mod(floor(v * float(uvtiles)), float(uvtiles)));

        // 生成伪随机位置标识
        int pos = ((171 * tu) + (489 * tv) + (303 * (i + 31)) + 17209) ^ 10;
        float posHash = hash(float(pos));

        // 只显示一部分星星（密度控制）
        if (posHash > 0.85) {  // 15%的位置显示星星
            int rotation = int(mod(pow(float(tu), float(tv)) + float(tu) + 3.0 + float(tv) * float(i), 8.0));
            bool flip = false;
            if(rotation >= 4) {
                rotation -= 4;
                flip = true;
            }

            // 计算UV坐标
            float ru = clamp(mod(u, 1.0) * float(uvtiles) - float(tu), 0.0, 1.0);
            float rv = clamp(mod(v, 1.0) * float(uvtiles) - float(tv), 0.0, 1.0);
            if (flip) ru = 1.0 - ru;

            // 应用旋转
            float oru = ru;
            float orv = rv;
            if (rotation == 1) {
                oru = 1.0 - rv;
                orv = ru;
            }
            else if (rotation == 2) {
                oru = 1.0 - ru;
                orv = 1.0 - rv;
            }
            else if (rotation == 3) {
                oru = rv;
                orv = 1.0 - ru;
            }

            vec2 starUV = vec2(oru, orv);

            // 选择星星类型（基于位置）
            int starType = pos % 10;

            // 生成星星形状
            float starSize = 0.15 + hash(float(pos) * 1.234) * 0.1;
            float starIntensity = generateStar(starUV, starType, starSize, time, rand1);

            // 边缘淡出
            float edgeFade = (1.0 - smoothstep(0.15, 0.48, abs(rawv - 0.5)));
            float a = starIntensity * (0.5 + (1.0 / float(mult))) * edgeFade;

            // 星星颜色（跟随整体色调）
            float starHue = fract(hue + rand1 * 0.03);

            // 不同类型星星有不同的颜色特征
            float colorVariation = 0.0;
            if (starType < 3) {
                // 蓝白星
                colorVariation = -0.1;
            } else if (starType < 6) {
                // 黄白星
                colorVariation = 0.1;
            } else {
                // 红橙星
                colorVariation = 0.15;
            }

            starHue = fract(starHue + colorVariation);
            vec3 starColor = hsv2rgb(vec3(starHue, 0.4, 1.2));

            // 闪烁效果
            float twinkle = 0.7 + sin(time * 0.004 + rand1 * 0.1) * 0.3;
            starColor *= twinkle;

            // 明亮星星的额外光晕
            float brightness = (starColor.r + starColor.g + starColor.b) / 3.0;
            if (brightness > 0.9) {
                vec2 centerOffset = starUV - 0.5;
                float centerDist = length(centerOffset);
                float glow = smoothstep(0.25, 0.0, centerDist) * brightness * 0.3;
                col.rgb += starColor * glow * a;
            }

            // 添加星星到场景
            col.rgb += starColor * a * 0.6;
        }
    }

    // 最终处理
    vec3 shade = vertexColor.rgb * lightmix + vec3(1.0 - lightmix);
    col.rgb *= shade;
    col.a *= mask.a * opacity;
    col = clamp(col, 0.0, 1.0);

    fragColor = linear_fog(col * ColorModulator, vertexDistance, FogStart, FogEnd, FogColor);
}
