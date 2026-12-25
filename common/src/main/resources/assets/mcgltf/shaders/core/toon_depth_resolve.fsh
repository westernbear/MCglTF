#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D ToonHdr;
uniform sampler2D ToonDepth;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

void main() {
	// Fringes and characters deep in water keep the depth of what shows through them.
	if (texture(ToonHdr, texCoord).a < 0.5) {
		discard;
	}
	// The nearest of the samples of this pixel; the depth is reversed.
	ivec2 corner = ivec2(gl_FragCoord.xy) * 2;
	gl_FragDepth = max(
		max(texelFetch(ToonDepth, corner, 0).r, texelFetch(ToonDepth, corner + ivec2(1, 0), 0).r),
		max(texelFetch(ToonDepth, corner + ivec2(0, 1), 0).r, texelFetch(ToonDepth, corner + ivec2(1, 1), 0).r));
	fragColor = vec4(0.0);
}
