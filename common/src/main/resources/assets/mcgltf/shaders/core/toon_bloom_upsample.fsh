#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D BloomA;
uniform sampler2D BloomB;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
    fragColor = texture(BloomA, texCoord) * 0.35
        + texture(BloomB, texCoord) * 0.65;
}
