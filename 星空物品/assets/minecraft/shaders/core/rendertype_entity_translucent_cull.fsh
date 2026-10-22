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

in float vertexDistance;
in vec4 vertexColor;
in vec4 lightMapColor;
in vec4 overlayColor;
in vec2 texCoord0;

in vec3 fPos;
in vec3 modelPos;
in float orthoFlag;

out vec4 fragColor;

void main()
{
    vec4 color = texture(Sampler0, texCoord0);

    int ctype = cosmicMarkerType(textureLod(Sampler0, texCoord0, 0.0).rgb);

    if (color.a < (ctype >= 0 ? CM_MASK_CUTOUT : 0.1))
    {
        discard;
    }

    if (ctype >= 0)
    {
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
        vec4 outColor = vec4(cosmic,
        cosmicMaskAlpha(color.a, star) * vertexColor.a * ColorModulator.a);
        outColor.rgb = mix(overlayColor.rgb, outColor.rgb, overlayColor.a);
        fragColor = linear_fog(outColor, vertexDistance, FogStart, FogEnd, FogColor);
        return;
    }

    color *= vertexColor * ColorModulator;
    color.rgb = mix(overlayColor.rgb, color.rgb, overlayColor.a);
    color *= lightMapColor;
    fragColor = linear_fog(color, vertexDistance, FogStart, FogEnd, FogColor);
}