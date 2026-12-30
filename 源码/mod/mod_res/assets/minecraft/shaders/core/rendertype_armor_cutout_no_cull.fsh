#version 150

#moj_import <fog.glsl>
#moj_import <cosmic.glsl>

uniform sampler2D Sampler0;

uniform vec4 ColorModulator;
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;

uniform float GameTime;
uniform mat3 IViewRotMat;

uniform float CosmicScale;
uniform float CosmicBrightness;
uniform float CosmicSpeed;
uniform float CosmicEnabled;

in float vertexDistance;
in vec4 vertexColor;
in vec2 texCoord0;

in vec3 fPos;
in vec3 modelPos;
in float orthoFlag;

out vec4 fragColor;

// 【修641 · L-15】★替换原版 shader 是全局改动：非目标分支必须与 1.20.1 原版逐字等价★
//   原版 rendertype_armor_cutout_no_cull.fsh 只有三行：
//       color = texture(Sampler0, texCoord0) * vertexColor * ColorModulator;
//       if (color.a < 0.1) discard;
//       fragColor = linear_fog(color, ...);
//   参照物包把 discard 挪到了乘法之前、还混了 overlayColor ⇒ 半透明边缘阈值与受伤闪红都会变。
//   这里把非标记分支整段还原成原版；只有 ctype >= 0 的分支是我们自己的。
//   盔甲：原版同样不混 overlay（盔甲闪红走的是别的管线）。
void main()
{
    vec4 color = texture(Sampler0, texCoord0);

    // 标记判定走 mip 0：避免 mipmap 把品红与透明底混合出"半紫像素"而误判。
    int ctype = cosmicMarkerType(textureLod(Sampler0, texCoord0, 0.0).rgb);

    if (ctype >= 0)
    {
        // 控制图（mask）本身不该被看见：关掉星空时直接丢弃这一层，
        // 不能让它掉进下面的原版分支——那会把品红画到剑身上。
        if (CosmicEnabled < 0.5 || color.a < CM_MASK_CUTOUT)
        {
            discard;
        }

        float t = GameTime * 24000.0 * CosmicSpeed;

        vec3 dir;
        if (orthoFlag > 0.5)
        {
            dir = normalize(vec3((modelPos.xy - vec2(0.5)) * 0.8, 1.0));
            dir = cm_rotate(dir, vec3(0.0, 1.0, 0.0), t * 0.0016);
        }
        else
        {
            dir = IViewRotMat * normalize(-fPos);
        }

        vec3 cosmic = clamp(cosmicSample(dir, t, ctype, CosmicScale) * CosmicBrightness, 0.0, 1.0);
        float star = cosmicStar(cosmic, ctype, t, CosmicBrightness);

        // 【修646】低 alpha 必须真的淡掉颜色（详见 rendertype_item_entity_translucent_cull.fsh 的注释）：
        //   原来 rgb 是完整星空色、只有 a 变小 ⇒ 半透明混合下"小权重叠完整亮色" ⇒ 多帧累积成灰白。
        float maskA = cosmicMaskAlpha(color.a, star);
        vec3 cosmicFaded = cosmic * maskA;
        vec4 outColor = vec4(cosmicFaded,
        maskA * vertexColor.a * ColorModulator.a);

        fragColor = linear_fog(outColor, vertexDistance, FogStart, FogEnd, FogColor);
        return;
    }

    // ↓↓↓ 以下与 1.20.1 原版逐字一致，不改 ↓↓↓
    color *= vertexColor * ColorModulator;
    if (color.a < 0.1)
    {
        discard;
    }
    fragColor = linear_fog(color, vertexDistance, FogStart, FogEnd, FogColor);
}
