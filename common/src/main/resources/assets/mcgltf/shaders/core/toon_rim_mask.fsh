#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D ToonRimParams;
uniform sampler2D ToonDepth;

layout(std140) uniform ToonProjection {
    mat4 ToonProjectionMatrix;
    vec4 ToonViewport;
    vec4 ToonSupersample;
};

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

float linearEyeDepth(float depth) {
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    float ndc = depth;
#else
    float ndc = depth * 2.0 - 1.0;
#endif
    float denominator = ndc * ToonProjectionMatrix[2][3] - ToonProjectionMatrix[2][2];
    float safeDenominator = abs(denominator) < 0.000001
        ? (denominator < 0.0 ? -0.000001 : 0.000001) : denominator;
    float viewZ = (ToonProjectionMatrix[3][2] - ndc * ToonProjectionMatrix[3][3]) / safeDenominator;
    return abs(viewZ);
}

void main() {
    ivec2 fullSize = textureSize(ToonDepth, 0);
    ivec2 pixel = clamp(ivec2(gl_FragCoord.xy), ivec2(0), fullSize - ivec2(1));
    vec2 uv = (vec2(pixel) + 0.5) / vec2(fullSize);
    vec4 params = texelFetch(ToonRimParams, pixel, 0);
    float center = linearEyeDepth(texture(ToonDepth, uv).r);
    // params.x is authored in final target pixels; convert to the supersampled
    // depth target's texels so the rim band keeps its intended screen width.
    vec2 offsetUv = clamp(uv + vec2(params.x * ToonSupersample.x / float(fullSize.x), 0.0),
        vec2(0.0), vec2(1.0));
    float offsetDepth = linearEyeDepth(texture(ToonDepth, offsetUv).r);
    float depthRim = smoothstep(0.0, max(params.y, 0.0001), offsetDepth - center);
    fragColor = vec4(depthRim, 0.0, 0.0, 1.0);
}
