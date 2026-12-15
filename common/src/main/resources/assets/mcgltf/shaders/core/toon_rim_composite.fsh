#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D ToonRim;
uniform sampler2D ToonRimMask;

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

void main() {
    ivec2 size = textureSize(ToonRim, 0);
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec2 uv = (vec2(pixel) + 0.5) / vec2(size);
    vec4 rim = texelFetch(ToonRim, pixel, 0);
    float mask = texture(ToonRimMask, uv).r;
    fragColor = vec4(rim.rgb * mask, 0.0);
}
