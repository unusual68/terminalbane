#version 150

#moj_import <light.glsl>
#moj_import <fog.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in vec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform sampler2D Sampler2;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform mat3 IViewRotMat;
uniform int FogShape;

uniform vec3 Light0_Direction;
uniform vec3 Light1_Direction;

out float vertexDistance;
out vec4 vertexColor;
out vec2 texCoord0;
out vec2 texCoord1;
out vec2 texCoord2;
out vec4 normal;

out vec3 fPos;
out vec3 modelPos;
out float orthoFlag;

// 【修641 · L-15】★非目标分支必须与 1.20.1 原版逐字等价★
//   下面这些 varying（vertexDistance / vertexColor / texCoord0..2 / normal）与
//   它们的赋值语句，全部照抄 1.20.1 原版 rendertype_item_entity_translucent_cull.vsh，一个字符都没改。
//   手持/掉落物：原版用 IViewRotMat * Position 算雾距离。
//   fPos / modelPos / orthoFlag 是**新增** varying，只有品红标记分支会用到；
//   原版 fsh 不读它们 ⇒ 对「别家物品」零影响。
void main()
{
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

    vertexDistance = fog_distance(ModelViewMat, IViewRotMat * Position, FogShape);
    vertexColor = minecraft_mix_light(Light0_Direction, Light1_Direction, Normal, Color) * texelFetch(Sampler2, UV2 / 16, 0);
    texCoord0 = UV0;
    texCoord1 = UV1;
    texCoord2 = UV2;
    normal = ProjMat * ModelViewMat * vec4(Normal, 0.0);

    fPos = (ModelViewMat * vec4(Position, 1.0)).xyz;
    modelPos = Position;
    orthoFlag = (ProjMat[3][3] == 1.0) ? 1.0 : 0.0;
}
