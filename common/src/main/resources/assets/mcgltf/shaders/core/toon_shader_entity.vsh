#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:sample_lightmap.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV1;
layout(location = 4) in ivec2 UV2;
layout(location = 5) in vec3 Normal;
layout(location = 6) in uint LineWidth;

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
    vec4 SkinParams;
    mat4 ToonModelViewMatrix;
    mat4 ToonNormalMatrix;
};

layout(std140) uniform ToonSkin {
    mat4 ToonSkinMatrices[256];
};

uniform samplerBuffer SkinData;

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

vec3 octDecode(vec2 encoded) {
    vec3 value = vec3(encoded, 1.0 - abs(encoded.x) - abs(encoded.y));
    if (value.z < 0.0) {
        value.xy = (1.0 - abs(value.yx))
            * vec2(value.x < 0.0 ? -1.0 : 1.0, value.y < 0.0 ? -1.0 : 1.0);
    }
    return normalize(value);
}

vec4 decodeTangent(ivec2 packedValue) {
    uint x = uint(packedValue.x) & 0xFFFFu;
    uint y = uint(packedValue.y) & 0xFFFFu;
    vec2 oct = vec2(x & 0x7FFFu, y & 0x7FFFu) / 32767.0 * 2.0 - 1.0;
    return vec4(octDecode(oct), (x & 0x8000u) == 0u ? 1.0 : -1.0);
}

int signed16(uint value) {
    return value >= 0x8000u ? int(value) - 0x10000 : int(value);
}

vec3 decodeSmoothNormal(uint packedValue) {
    vec2 oct = clamp(vec2(signed16(packedValue & 0xFFFFu), signed16(packedValue >> 16u)) / 32767.0,
        vec2(-1.0), vec2(1.0));
    return octDecode(oct);
}

float outlineMask() {
    float mask = textureLod(OutlineWidthTexture, UV0, 0.0).g;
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

vec3 fallbackTangent(vec3 normal) {
    return abs(normal.x) < abs(normal.z)
        ? vec3(0.0, -normal.z, normal.y) : vec3(-normal.y, normal.x, 0.0);
}

void main() {
    vec3 localPosition = Position;
    vec3 localNormal = Normal;
    vec4 sourceTangent = decodeTangent(UV2);
    vec3 localTangent = sourceTangent.xyz;
    if (SkinParams.w > 0.5) {
        int vertexIndex = int(gl_VertexIndex - int(SkinParams.x + 0.5));
        int vertexCount = int(SkinParams.y + 0.5);
        int jointCount = int(SkinParams.z + 0.5);
        if (vertexIndex >= 0 && vertexIndex < vertexCount) {
            vec4 joints = texelFetch(SkinData, vertexIndex * 2).xyzw;
            vec4 weights = texelFetch(SkinData, vertexIndex * 2 + 1).xyzw;
            vec3 skinnedPosition = vec3(0.0);
            vec3 skinnedNormal = vec3(0.0);
            vec3 skinnedTangent = vec3(0.0);
            float totalWeight = 0.0;
            for (int i = 0; i < 4; i++) {
                float weight = weights[i];
                int joint = int(joints[i] + 0.5);
                if (weight > 0.0 && joint >= 0 && joint < jointCount) {
                    mat4 matrix = ToonSkinMatrices[joint];
                    skinnedPosition += weight * (matrix * vec4(localPosition, 1.0)).xyz;
                    mat3 normalMatrix = transpose(inverse(mat3(matrix)));
                    skinnedNormal += weight * (normalMatrix * localNormal);
                    skinnedTangent += weight * (mat3(matrix) * localTangent);
                    totalWeight += weight;
                }
            }
            if (totalWeight > 0.000001) {
                localPosition = skinnedPosition / totalWeight;
                localNormal = skinnedNormal / totalWeight;
                localTangent = skinnedTangent / totalWeight;
            }
        }
    }
    if (dot(localNormal, localNormal) > 0.000000000001) {
        localNormal = normalize(localNormal);
    }
    if (dot(localTangent, localTangent) > 0.000000000001) {
        localTangent -= localNormal * dot(localTangent, localNormal);
        if (dot(localTangent, localTangent) > 0.000000000001) {
            localTangent = normalize(localTangent);
        }
    }

    vec3 position = (ToonModelViewMatrix * vec4(localPosition, 1.0)).xyz;
    vec3 geometricNormal = normalize(mat3(ToonNormalMatrix) * localNormal);
    vec3 transformedTangent = mat3(ToonModelViewMatrix) * localTangent;
    vec3 tangentDirection = transformedTangent - geometricNormal * dot(transformedTangent, geometricNormal);
    if (dot(tangentDirection, tangentDirection) <= 0.000000000001) {
        tangentDirection = fallbackTangent(geometricNormal);
    }
    tangentDirection = normalize(tangentDirection);
    vec3 bitangent = cross(geometricNormal, tangentDirection) * sourceTangent.w;
    vec3 tangentSmoothNormal = decodeSmoothNormal(LineWidth);
    vec3 smoothNormal = tangentDirection * tangentSmoothNormal.x
        + bitangent * tangentSmoothNormal.y + geometricNormal * tangentSmoothNormal.z;
    if (dot(smoothNormal, smoothNormal) > 0.000000000001) {
        smoothNormal = normalize(smoothNormal);
    } else {
        smoothNormal = geometricNormal;
    }

    // The smoothed normal is the shading normal for the interior surface too,
    // so low-poly or split-normal meshes do not show triangle facets in the
    // toon ramp. Rebuild the tangent around it for normal mapping.
    vec3 shadingTangent = transformedTangent - smoothNormal * dot(transformedTangent, smoothNormal);
    if (dot(shadingTangent, shadingTangent) <= 0.000000000001) {
        shadingTangent = fallbackTangent(smoothNormal);
    }
    shadingTangent = normalize(shadingTangent);
    vec4 tangent = vec4(shadingTangent, sourceTangent.w);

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
#ifdef TOON_NO_VERTEX_LIGHTMAP
    lightMapColor = vec4(0.0);
#else
    lightMapColor = sample_lightmap(MinecraftLightmap, ivec2(round(Flags2.zw)));
#endif
    texCoord0 = UV0;
    backTexCoord = vec2(UV1) / 32767.0;
    viewPosition = position;
    viewNormal = smoothNormal;
    viewTangent = tangent;
}
