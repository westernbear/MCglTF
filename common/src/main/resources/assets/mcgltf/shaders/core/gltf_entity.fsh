#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:dynamictransforms.glsl>
#include <minecraft:light.glsl>
#include <minecraft:oit.glsl>

uniform sampler2D Sampler0;

layout(std140) uniform GltfDraw {
    mat4 PoseMatrix;
    mat4 PoseNormalMatrix;
    vec4 ColorFactor;
    vec4 Atlas;
    vec4 LightOverlay;
    vec4 LightDirection;
};

layout(location = 0) in float sphericalVertexDistance;
layout(location = 1) in float cylindricalVertexDistance;
layout(location = 2) in vec4 vertexColor;
layout(location = 3) in vec4 lightMapColor;
layout(location = 4) in vec4 overlayColor;
layout(location = 5) in vec2 texCoord0;
layout(location = 6) in vec3 posePosition;
layout(location = 7) in vec3 poseNormal;
layout(location = 8) in vec3 poseView;

#ifndef OIT_ALPHA_ONLY
layout(location = 0) out vec4 fragColor;
#endif

// MToon materials stack the base texture over the shade texture. Wrapping per fragment keeps
// a triangle whose corner sits exactly on V = 1 from collapsing onto V = 0.
vec2 atlasUv(float shadeOffset) {
    if (Atlas.w < 0.5) {
        return texCoord0;
    }
    float v = Atlas.z > 0.5 ? fract(texCoord0.y) : clamp(texCoord0.y, 0.0, 1.0);
    return vec2(texCoord0.x, Atlas.y + v * Atlas.x + shadeOffset);
}

vec3 surfaceNormal() {
    if (dot(poseNormal, poseNormal) < 1.0e-6) {
        vec3 face = normalize(cross(dFdx(posePosition), dFdy(posePosition)));
        return dot(face, poseView) < 0.0 ? -face : face;
    }
    return normalize(gl_FrontFacing ? poseNormal : -poseNormal);
}

vec3 mtoon(vec4 base, vec3 normal) {
    vec4 shade = texture(Sampler0, atlasUv(0.5));
    float control = floor(shade.a * 255.0 + 0.5);
    float toony = floor(control / 32.0) / 7.0;
    float shift = clamp((floor(mod(control, 32.0) / 4.0) - 3.0) / 3.0, -1.0, 1.0);
    float rimExponent = exp2(mod(control, 4.0));
    shade.rgb *= vertexColor.rgb * ColorModulator.rgb;

    // The entity lights cancel out in the Nether and GUIs have no sun, so fall back to the first one.
    vec3 light = dot(LightDirection.xyz, LightDirection.xyz) > 0.0 ? LightDirection.xyz : Light0_Direction;
    float feather = max(0.04, 0.62 * (1.0 - toony));
    float ramp = smoothstep(-feather, feather, dot(normal, normalize(light)) + shift);
    vec3 color = mix(shade.rgb, base.rgb, ramp) * lightMapColor.rgb;
    float rim = pow(1.0 - clamp(dot(normal, normalize(poseView)), 0.0, 1.0), rimExponent);
    return color + min(base.rgb * lightMapColor.rgb * (0.06 * rim), max(1.0 - color, 0.0));
}

void main() {
    vec4 base = texture(Sampler0, atlasUv(0.0)) * vertexColor * ColorModulator;
#ifdef ALPHA_CUTOUT
    if (base.a < ALPHA_CUTOUT) {
        discard;
    }
#endif
#ifdef OIT_ALPHA_ONLY
    executeAlphaOnlyPhase(gl_FragCoord.z, base.a);
#else
    vec4 color = base;
#if defined(GLTF_OUTLINE)
    // A darker, more saturated version of the surface it borders.
    color.rgb = base.rgb * base.rgb * 0.45 * lightMapColor.rgb;
#else
    vec3 normal = surfaceNormal();
    color.rgb = Atlas.w > 0.5 ? mtoon(base, normal)
        : minecraft_mix_light(Light0_Direction, Light1_Direction, normal, base).rgb * lightMapColor.rgb;
#endif
    color.rgb = mix(overlayColor.rgb, color.rgb, overlayColor.a);
    vec4 fogColor = FogColor;
#ifdef OIT_ACCUMULATE
    color = sampleColorForAccumulation(color);
    fogColor.rgb *= color.a;
#endif
    fragColor = apply_fog(color, sphericalVertexDistance, cylindricalVertexDistance, FogEnvironmentalStart,
        FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, fogColor);
#endif
}
