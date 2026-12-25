#ifndef MCGLTF_GLTF_VERTEX_GLSL
#define MCGLTF_GLTF_VERTEX_GLSL

// Matches GpuMesh.FORMAT: UV1 is the back UV, UV2 the octahedral tangent, Normal the
// octahedral surface normal and LineWidth the smooth normal in tangent space.
layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV1;
layout(location = 4) in ivec2 UV2;
layout(location = 5) in uint Normal;
layout(location = 6) in uint LineWidth;

const int GLTF_MORPH_VEC4S = 32;

// Written by GpuMesh.writeDeform. DeformCounts holds the vertex count, influence sets << 8 |
// active morphs, and where this primitive starts in GltfSkinData and GltfMorphData. DeformData
// holds (slot, weight) morph pairs followed by three rows per joint.
layout(std140) uniform GltfDeform {
    ivec4 DeformCounts;
    vec4 DeformData[1022];
};

uniform samplerBuffer GltfSkinData;
uniform samplerBuffer GltfMorphData;

struct GltfVertex {
    vec3 position;
    vec3 normal;
    vec3 tangent;
    float handedness;
};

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

// Zero marks a mesh without normals.
vec3 decodeNormal(uint packedValue) {
    if (packedValue == 0x80008000u) {
        return vec3(0.0);
    }
    vec2 oct = clamp(vec2(signed16(packedValue & 0xFFFFu), signed16(packedValue >> 16u)) / 32767.0,
        vec2(-1.0), vec2(1.0));
    return octDecode(oct);
}

vec3 safeNormalize(vec3 value, vec3 fallback) {
    float square = dot(value, value);
    return square > 1.0e-12 ? value * inversesqrt(square) : fallback;
}

vec3 anyPerpendicular(vec3 normal) {
    vec3 result = abs(normal.x) < abs(normal.z)
        ? vec3(0.0, -normal.z, normal.y) : vec3(-normal.y, normal.x, 0.0);
    return safeNormalize(result, vec3(1.0, 0.0, 0.0));
}

// Morph targets, then linear blend skinning. The joint matrices are blended once and the
// normal uses the cofactor of the result: its inverse transpose up to scale, without an
// inverse that blows up on a collapsed joint.
GltfVertex gltfVertex() {
    vec4 tangent = decodeTangent(UV2);
    vec3 position = Position;
    vec3 normal = decodeNormal(Normal);
    vec3 direction = tangent.xyz;

    int vertices = DeformCounts.x;
    int morphs = DeformCounts.y & 0xFF;
    for (int i = 0; i < morphs; i++) {
        vec4 pair = DeformData[i >> 1];
        vec2 morph = (i & 1) == 0 ? pair.xy : pair.zw;
        int texel = DeformCounts.w + (int(morph.x) * vertices + gl_VertexIndex) * 2;
        position += morph.y * texelFetch(GltfMorphData, texel).xyz;
        normal += morph.y * texelFetch(GltfMorphData, texel + 1).xyz;
    }

    int sets = DeformCounts.y >> 8;
    vec4 row0 = vec4(0.0);
    vec4 row1 = vec4(0.0);
    vec4 row2 = vec4(0.0);
    float total = 0.0;
    for (int i = 0; i < sets; i++) {
        int texel = DeformCounts.z + (gl_VertexIndex * sets + i) * 2;
        vec4 joints = texelFetch(GltfSkinData, texel);
        vec4 weights = texelFetch(GltfSkinData, texel + 1);
        for (int j = 0; j < 4; j++) {
            int row = GLTF_MORPH_VEC4S + int(joints[j]) * 3;
            row0 += weights[j] * DeformData[row];
            row1 += weights[j] * DeformData[row + 1];
            row2 += weights[j] * DeformData[row + 2];
            total += weights[j];
        }
    }
    if (total > 0.0) {
        vec4 point = vec4(position, 1.0);
        position = vec3(dot(row0, point), dot(row1, point), dot(row2, point));
        vec3 cofactor0 = cross(row1.xyz, row2.xyz);
        vec3 cofactor1 = cross(row2.xyz, row0.xyz);
        vec3 cofactor2 = cross(row0.xyz, row1.xyz);
        // A mirrored joint flips the cofactor but must not flip the surface.
        normal = vec3(dot(cofactor0, normal), dot(cofactor1, normal), dot(cofactor2, normal))
            * (dot(row0.xyz, cofactor0) < 0.0 ? -1.0 : 1.0);
        direction = vec3(dot(row0.xyz, direction), dot(row1.xyz, direction), dot(row2.xyz, direction));
    }
    return GltfVertex(position, safeNormalize(normal, vec3(0.0)), direction, tangent.w);
}

// Rebuilds the stored smooth normal around the deformed surface frame.
vec3 gltfSmoothNormal(vec3 normal, vec3 tangent, float handedness) {
    vec3 direction = safeNormalize(tangent - normal * dot(tangent, normal), anyPerpendicular(normal));
    vec3 encoded = decodeNormal(LineWidth);
    return safeNormalize(direction * encoded.x + cross(normal, direction) * (handedness * encoded.y)
        + normal * encoded.z, normal);
}

#endif
