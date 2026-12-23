#version 150

#moj_import <fog.glsl>

in vec3 Position;
in vec2 UV0;
in vec4 Bone;
in vec3 Normal;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform mat3 IViewRotMat;
uniform int FogShape;

uniform vec4 EntityColor;
uniform mat4 BoneMatrices[56];

out float vertexDistance;
out vec4 vertexColor;
out vec2 texCoord0;

void main() {
    int boneIdx = clamp(int(Bone.x + 0.5), 0, 55);
    vec3 skinnedPos = (BoneMatrices[boneIdx] * vec4(Position, 1.0)).xyz;
    gl_Position = ProjMat * ModelViewMat * vec4(skinnedPos, 1.0);

    vertexDistance = fog_distance(ModelViewMat, IViewRotMat * skinnedPos, FogShape);
    vertexColor = EntityColor;
    texCoord0 = UV0;
}
