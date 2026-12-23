#version 150

#moj_import <light.glsl>
#moj_import <fog.glsl>

in vec3 Position;
in vec2 UV0;
in vec4 Bone;
in vec3 Normal;

uniform sampler2D Sampler1;
uniform sampler2D Sampler2;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform mat3 IViewRotMat;
uniform int FogShape;

uniform vec3 Light0_Direction;
uniform vec3 Light1_Direction;

uniform vec4 EntityColor;
uniform ivec2 EntityOverlay;
uniform ivec2 EntityLight;
uniform mat4 BoneMatrices[56];

out float vertexDistance;
out vec4 vertexColor;
out vec4 lightMapColor;
out vec4 overlayColor;
out vec2 texCoord0;

void main() {
    int boneIdx = clamp(int(Bone.x + 0.5), 0, 55);
    mat4 boneMat = BoneMatrices[boneIdx];
    vec3 skinnedPos = (boneMat * vec4(Position, 1.0)).xyz;
    mat3 m3 = mat3(boneMat);
    float det = determinant(m3);
    vec3 skinnedNormal = abs(det) > 1e-8 ? normalize(transpose(inverse(m3)) * Normal) : vec3(0.0, 1.0, 0.0);
    if (Bone.y > 0.5 && skinnedNormal.x < 0.0) skinnedNormal.x = -skinnedNormal.x;
    if (Bone.z > 0.5 && skinnedNormal.y < 0.0) skinnedNormal.y = -skinnedNormal.y;
    if (Bone.w > 0.5 && skinnedNormal.z < 0.0) skinnedNormal.z = -skinnedNormal.z;

    gl_Position = ProjMat * ModelViewMat * vec4(skinnedPos, 1.0);

    vertexDistance = fog_distance(ModelViewMat, IViewRotMat * skinnedPos, FogShape);
    vertexColor = minecraft_mix_light(Light0_Direction, Light1_Direction, skinnedNormal, EntityColor);
    lightMapColor = texelFetch(Sampler2, EntityLight / 16, 0);
    overlayColor = texelFetch(Sampler1, EntityOverlay, 0);
    texCoord0 = UV0;
}
