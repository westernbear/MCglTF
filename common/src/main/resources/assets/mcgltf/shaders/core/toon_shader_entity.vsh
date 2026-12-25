#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:sample_lightmap.glsl>
#include <mcgltf:gltf_vertex.glsl>
#include <mcgltf:toon_style.glsl>

uniform sampler2D OutlineWidthTexture;
uniform sampler2D MinecraftLightmap;

layout(std140) uniform ToonMaterial {
    vec4 BaseColor;
    vec4 ShadeColor;
    vec4 EmissionColor;
    vec4 RimColor;
    vec4 OutlineColor1;
    vec4 OutlineColor2;
    vec4 OutlineColor3;
    vec4 OutlineColor4;
    vec4 OutlineColor5;
    vec4 BlushColor;
    vec4 ScreenOffset;
    vec4 ShadowParams;
    vec4 MaterialParams;
    vec4 SpecularParams;
    vec4 RimParams;
    vec4 OutlineParams;
    vec4 OutlineWidthParams;
    vec4 FaceParams;
    vec4 Flags;
};

layout(std140) uniform ToonDraw {
    vec4 Flags2;
    vec4 HeadForward;
    vec4 HeadRight;
    vec4 MainLightDirection;
    vec4 Sun;
    vec4 Medium;
    mat4 ToonModelViewMatrix;
    mat4 ToonNormalMatrix;
};

layout(std140) uniform ToonProjection {
    mat4 ToonProjectionMatrix;
    vec4 ToonViewport;
    vec4 ToonSupersample;
};

layout(location = 0) out vec4 vertexColor;
layout(location = 1) out vec4 lightMapColor;
layout(location = 2) out vec2 texCoord0;
layout(location = 3) out vec2 backTexCoord;
layout(location = 4) out vec3 viewPosition;
layout(location = 5) out vec3 viewNormal;
layout(location = 6) out vec4 viewTangent;

float outlineMask() {
    float mask = textureLod(OutlineWidthTexture, UV0, 0.0).g * styleOutlineWidth;
    if (Flags.z > 0.5) {
        mask *= Color.a;
    }
    return mask;
}

float outlineDistanceScale(float viewZ) {
    float fovFactor = 2.414 / max(abs(ToonProjectionMatrix[1][1]), 0.0001);
    float z = abs(viewZ * fovFactor);
    float denominator = max(OutlineWidthParams.y - OutlineWidthParams.x, 0.0001);
    float k = clamp((z - OutlineWidthParams.x) / denominator, 0.0, 1.0);
    return mix(OutlineWidthParams.z, OutlineWidthParams.w, k);
}

float outlineWorldWidth(float viewZ, bool profiled) {
    float width = 0.01 * OutlineParams.x * outlineMask();
    return profiled ? width * outlineDistanceScale(viewZ) : width;
}

float outlinePixelWidth(float viewZ, bool profiled) {
    // Two pixels per unit keeps the authored widths readable at 16:9 while
    // staying close to Genshin's thin character lines. ToonViewport addresses
    // the supersampled character target, so scale the pixel width by the same
    // factor to keep the resolved outline at its intended screen width.
    float width = OutlineParams.x * 2.0 * outlineMask() * ToonSupersample.x;
    return profiled ? width * outlineDistanceScale(viewZ) : width;
}

void main() {
    GltfVertex vertex = gltfVertex();
    vec3 position = (ToonModelViewMatrix * vec4(vertex.position, 1.0)).xyz;
    vec3 geometricNormal = normalize(mat3(ToonNormalMatrix) * vertex.normal);
    vec3 smoothNormal = normalize(mat3(ToonNormalMatrix)
        * gltfSmoothNormal(vertex.normal, vertex.tangent, vertex.handedness));

    // The smoothed normal is the shading normal for the interior surface too,
    // so low-poly or split-normal meshes do not show triangle facets in the
    // toon ramp. Rebuild the tangent around it for normal mapping.
    vec3 shadingTangent = mat3(ToonModelViewMatrix) * vertex.tangent;
    shadingTangent = safeNormalize(shadingTangent - smoothNormal * dot(shadingTangent, smoothNormal),
        anyPerpendicular(smoothNormal));

#ifdef TOON_SHADER_OUTLINE
    // Inverted hull: expand the silhouette in screen space. When the mesh uses
    // world-space outlines (legacy MToon or an explicit profile), keep the
    // official view-space offset instead.
    vec3 outlineSource = smoothNormal;
    vec3 outlineNormal = vec3(outlineSource.x, outlineSource.y, 0.0);
    float outlineLength = length(outlineNormal);
    if (outlineLength <= 0.0001) {
        outlineNormal = vec3(geometricNormal.x, geometricNormal.y, 0.0);
        outlineLength = length(outlineNormal);
    }
    if (outlineLength <= 0.0001) {
        outlineNormal = vec3(position.x, position.y, 0.0);
        outlineLength = length(outlineNormal);
    }
    outlineNormal = outlineLength > 0.0001
        ? outlineNormal / outlineLength : vec3(0.0, 1.0, 0.0);
    vec3 viewDirection = length(position) > 0.0001 ? normalize(position) : vec3(0.0, 0.0, -1.0);
    position += 0.01 * OutlineParams.y * viewDirection;
    bool profiled = HeadForward.w > 0.5;
    bool screenSpace = Flags.y > 0.5;
    if (!screenSpace) {
        position += outlineWorldWidth(position.z, profiled) * vec3(outlineNormal.xy, 0.0);
    }
#endif
    gl_Position = ToonProjectionMatrix * vec4(position, 1.0);
#ifdef TOON_SHADER_OUTLINE
    if (screenSpace) {
        float pixels = outlinePixelWidth(position.z, profiled);
        gl_Position.xy += 2.0 * pixels * outlineNormal.xy * ToonViewport.zw * gl_Position.w;
    }
    gl_Position.xy += ScreenOffset.zw * gl_Position.w;
#else
    gl_Position.xy += ScreenOffset.xy * gl_Position.w;
#endif
    vertexColor = Color;
    lightMapColor = sample_lightmap(MinecraftLightmap, ivec2(round(Flags2.zw)));
    texCoord0 = UV0;
    backTexCoord = vec2(UV1) / 32767.0;
    viewPosition = position;
    viewNormal = smoothNormal;
    viewTangent = vec4(shadingTangent, vertex.handedness);
}
