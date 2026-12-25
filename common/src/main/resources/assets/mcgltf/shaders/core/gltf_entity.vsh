#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>
#include <mcgltf:gltf_vertex.glsl>

uniform sampler2D Sampler1;
uniform sampler2D Sampler2;

layout(std140) uniform GltfDraw {
    mat4 PoseMatrix;
    mat4 PoseNormalMatrix;
    vec4 ColorFactor;
    vec4 Atlas;
    vec4 LightOverlay;
    vec4 LightDirection;
};

layout(location = 0) out float sphericalVertexDistance;
layout(location = 1) out float cylindricalVertexDistance;
layout(location = 2) out vec4 vertexColor;
layout(location = 3) out vec4 lightMapColor;
layout(location = 4) out vec4 overlayColor;
layout(location = 5) out vec2 texCoord0;
layout(location = 6) out vec3 posePosition;
layout(location = 7) out vec3 poseNormal;
layout(location = 8) out vec3 poseView;

// Model units, as the hull has always been.
const float OUTLINE_WIDTH = 0.003;

void main() {
    GltfVertex vertex = gltfVertex();
#ifdef GLTF_OUTLINE
    vertex.position += OUTLINE_WIDTH * gltfSmoothNormal(vertex.normal, vertex.tangent, vertex.handedness);
#endif
    posePosition = (PoseMatrix * vec4(vertex.position, 1.0)).xyz;
    vec3 viewPosition = (ModelViewMat * vec4(posePosition, 1.0)).xyz;
    gl_Position = ProjMat * vec4(viewPosition, 1.0);
    sphericalVertexDistance = fog_spherical_distance(posePosition);
    cylindricalVertexDistance = fog_cylindrical_distance(posePosition);
    vertexColor = Color * ColorFactor;
    lightMapColor = sample_lightmap(Sampler2, ivec2(LightOverlay.xy + 0.5));
    overlayColor = texelFetch(Sampler1, ivec2(LightOverlay.zw + 0.5), 0);
    texCoord0 = UV0;
    poseNormal = mat3(PoseNormalMatrix) * vertex.normal;
    poseView = -viewPosition * mat3(ModelViewMat);
}
