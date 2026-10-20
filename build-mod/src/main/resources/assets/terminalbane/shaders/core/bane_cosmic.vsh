#version 150

#moj_import <fog.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform int FogShape;

out float vertexDistance;
out vec4 vertexColor;
out vec2 texCoord0;
out vec3 fPos;
// 【第32轮修80】模型本地坐标（物品模型空间是 0..16）——
// 星图必须用这个当采样坐标，不能用 UV0（atlas 空间，剑贴图只占 atlas 极小一块，采样范围太窄 ⇒ 只看到一条移动的光）
out vec2 luv;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    fPos = (ModelViewMat * vec4(Position, 1.0)).xyz;
    vertexDistance = fog_distance(ModelViewMat, Position, FogShape);
    vertexColor = Color;
    texCoord0 = UV0;
    luv = Position.xy;
}