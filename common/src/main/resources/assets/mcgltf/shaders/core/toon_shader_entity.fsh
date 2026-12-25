#version 330
#extension GL_ARB_separate_shader_objects : require

#include <mcgltf:toon_style.glsl>

#if defined(TOON_STYLE_ZENLESS) || defined(TOON_STYLE_ENDFIELD)
#define TOON_STYLED
#endif

uniform sampler2D BaseTexture;
uniform sampler2D AlphaTexture;
uniform sampler2D ShadeTexture;
uniform sampler2D NormalTexture;
uniform sampler2D EmissionTexture;
uniform sampler2D MatcapTexture;
uniform sampler2D RimTexture;
uniform sampler2D LightMapTexture;
uniform sampler2D FaceLightMapTexture;
uniform sampler2D FaceShadowTexture;
uniform sampler2D RampTexture;
uniform sampler2D SceneDepth;
uniform sampler2D SurfaceDepth;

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
    // The light of a low sun, and how much of the sun or moon reaches the character.
    vec4 Sun;
    // Whether the character stands in water, whether the camera is under it, and how far the sun is down.
    vec4 Medium;
    mat4 ToonModelViewMatrix;
    mat4 ToonNormalMatrix;
};

layout(std140) uniform ToonProjection {
    mat4 ToonProjectionMatrix;
    vec4 ToonViewport;
    vec4 ToonSupersample;
};

layout(location = 0) in vec4 vertexColor;
layout(location = 1) in vec4 lightMapColor;
layout(location = 2) in vec2 texCoord0;
layout(location = 3) in vec2 backTexCoord;
layout(location = 4) in vec3 viewPosition;
layout(location = 5) in vec3 viewNormal;
layout(location = 6) in vec4 viewTangent;

layout(location = 0) out vec4 fragColor;
#ifndef TOON_SHADER_OUTLINE
layout(location = 1) out vec4 fragRim;
layout(location = 2) out vec4 fragRimParams;
#endif

vec3 srgbToLinear(vec3 color) {
    vec3 low = color / 12.92;
    vec3 high = pow((color + 0.055) / 1.055, vec3(2.4));
    return mix(low, high, step(vec3(0.04045), color));
}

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

const float SCENE_LIGHT_CURVE = 0.55;
const float SCENE_LIGHT_FLOOR = 0.1;
const float SCENE_LIGHT_COLOR = 0.45;
// The share of a character lost per metre of water, at the surface of water seen from above, and behind glass.
const float WATER_DENSITY = 0.18;
const float WATER_SURFACE = 0.6;
const float GLASS_SURFACE = 0.15;

// The light of the place the character stands in. Every shader pack grades its world in its own way, so this
// follows Minecraft's light map, softened because a character has to stay readable in the dark.
vec3 sceneLight() {
    if (HeadForward.w < 0.5) {
        return vec3(1.0);
    }
    vec3 light = pow(srgbToLinear(lightMapColor.rgb), vec3(SCENE_LIGHT_CURVE));
    light = mix(vec3(dot(light, vec3(0.2126, 0.7152, 0.0722))), light, SCENE_LIGHT_COLOR);
    light = mix(max(light, vec3(SCENE_LIGHT_FLOOR)), Sun.rgb, Medium.z);
    return mix(vec3(1.0), light, styleSceneLight);
}

// How much of a pixel at this depth is lost in the water or the translucent surface in front of it.
float veil(float eyeDepth, float surfaceDepth) {
    bool covered = surfaceDepth < eyeDepth - max(0.01, eyeDepth * 0.004);
    float water = 0.0;
    float surface = covered ? GLASS_SURFACE : 0.0;
    if (Medium.y > 0.5) {
        water = min(surfaceDepth, eyeDepth);
    } else if (covered && Medium.x > 0.5) {
        water = eyeDepth - surfaceDepth;
        surface = WATER_SURFACE;
    }
    return 1.0 - exp(-WATER_DENSITY * water) * (1.0 - surface);
}

float bodyShadow(vec3 normal, vec3 lightDirection, float ao) {
    float halfLambert = 0.5 * dot(normal, lightDirection) + 0.5;
    float shadow = clamp(2.0 * halfLambert * ao, 0.0, 1.0);
    return mix(shadow, 1.0, step(0.9, ao));
}

#ifndef TOON_NO_FACE
// The stored SDF in x and the value the light has to beat in y.
vec2 faceSdf(vec2 uv, vec3 lightDirection) {
    vec3 forward = normalize(HeadForward.xyz);
    vec3 right = normalize(HeadRight.xyz);
    vec3 up = normalize(cross(right, forward));
    forward -= up * dot(forward, up);
    lightDirection -= up * dot(lightDirection, up);
    forward = length(forward) > 0.0001 ? normalize(forward) : vec3(0.0, 0.0, -1.0);
    lightDirection = length(lightDirection) > 0.0001 ? normalize(lightDirection) : vec3(0.0);
    float forwardDotLight = dot(forward, lightDirection);
    float crossDirection = dot(cross(forward, lightDirection), up);
    float sdf;
    if (HeadRight.w > 0.5) {
        vec2 directionalSdf = texture(FaceLightMapTexture, uv).rg;
        sdf = mix(directionalSdf.r, directionalSdf.g, step(0.0, crossDirection));
    } else {
        vec2 shadowUv = uv;
        shadowUv.x = mix(shadowUv.x, 1.0 - shadowUv.x, step(0.0, crossDirection));
        sdf = texture(FaceLightMapTexture, shadowUv).r;
    }
    return vec2(sdf, -0.5 * forwardDotLight + 0.5 + FaceParams.y);
}
#endif

float materialRow(float encodedMaterial) {
    if (MaterialParams.y >= 0.0) {
        return clamp(MaterialParams.y, 0.0, 4.0);
    }
    float index = 4.0;
    index = mix(index, 1.0, step(0.2, encodedMaterial));
    index = mix(index, 2.0, step(0.4, encodedMaterial));
    index = mix(index, 0.0, step(0.6, encodedMaterial));
    return mix(index, 3.0, step(0.8, encodedMaterial));
}

#ifndef TOON_STYLED
vec3 shadowColor(float shadow, float material, float night) {
    float rangeMax = 0.5 + ShadowParams.x + styleShadowOffset;
    float rangeMin = rangeMax - ShadowParams.y * styleShadowSoftness;
    // Genshin ramp sheets are authored for Unity, whose V axis runs bottom-up, so the
    // five daylight rows sit at the top of the image. Minecraft samples V top-down,
    // and the row address has to be mirrored for those sheets to land on the right
    // material bands instead of swapping day for night.
    float position = smoothstep(rangeMin, rangeMax, shadow);
    float row = 1.0 - (material / 10.0 + 0.05);
    // Model textures repeat, so the outer half texels would mix the shadow end with the lit end.
    float halfTexel = 0.5 / float(textureSize(RampTexture, 0).x);
    float column = clamp(position, halfTexel, 1.0 - halfTexel);
    // Dusk and rain lie between the two sets of rows. Blending the colours keeps each material on its own
    // row; blending the row address would slide it across the rows of the other materials.
    vec3 ramp = mix(srgbToLinear(texture(RampTexture, vec2(column, row - 0.5)).rgb),
        srgbToLinear(texture(RampTexture, vec2(column, row)).rgb), night);
    ramp = pow(max(ramp, vec3(0.0001)), vec3(styleShadowStrength));
    vec3 color = ramp * mix(ShadeColor.rgb * srgbToLinear(styleShadowTint.rgb), vec3(1.0),
        smoothstep(0.9, 1.0, position));
    return mix(color, vec3(1.0), step(rangeMax, shadow));
}
#endif

vec3 outlineColor(float encodedMaterial, float material) {
    if (MaterialParams.y >= 0.0) {
        if (material > 2.5 && material < 3.5) return OutlineColor1.rgb;
        if (material < 0.5) return OutlineColor2.rgb;
        if (material > 1.5 && material < 2.5) return OutlineColor3.rgb;
        if (material > 0.5 && material < 1.5) return OutlineColor4.rgb;
        return OutlineColor5.rgb;
    }
    vec3 color = OutlineColor5.rgb;
    color = mix(color, OutlineColor4.rgb, step(0.2, encodedMaterial));
    color = mix(color, OutlineColor3.rgb, step(0.4, encodedMaterial));
    color = mix(color, OutlineColor2.rgb, step(0.6, encodedMaterial));
    return mix(color, OutlineColor1.rgb, step(0.8, encodedMaterial));
}

float luminance(vec3 color) {
    return dot(color, vec3(0.2126, 0.7152, 0.0722));
}

vec3 saturation(vec3 color, float amount) {
    return max(mix(vec3(luminance(color)), color, amount), vec3(0.0));
}

float edgeStep(float edge, float value, float softness) {
    float width = max(fwidth(value) * 0.75, softness);
    return smoothstep(edge - width, edge + width, value);
}

// Applies the scene to a finished colour: its light, and what lies between the character and the camera.
vec4 inScene(vec3 color, vec3 emission, float alpha, float visible) {
    color = saturation(color * sceneLight() + emission, styleSaturation) * styleBrightness;
    return vec4(color * alpha, alpha) * visible;
}

#ifdef TOON_STYLED
struct Surface {
    vec3 albedo;
    vec3 normal;
    vec3 view;
    vec3 light;
    vec4 lightMap;
    vec3 matcap;
    // SDF value, SDF edge, whether this is a face pixel at all and how much shadow it accepts.
    vec4 face;
    int row;
};

// A GGX lobe scaled to peak at one, so its width can be shaped apart from its strength.
float ggxShape(float normalDotHalf, float roughness) {
    float alpha = roughness * roughness;
    float a2 = alpha * alpha;
    float d = normalDotHalf * normalDotHalf * (a2 - 1.0) + 1.0;
    return (a2 / d) * (a2 / d);
}
#endif

#ifdef TOON_STYLE_ZENLESS
// Rows: cloth, skin, hair, metal, everything else.
const float ZENLESS_ROUGHNESS[5] = float[5](0.50, 0.60, 0.40, 0.42, 0.40);

vec3 zenlessStyle(Surface s) {
    float ndl = dot(s.normal, s.light);
    float wrapped = 0.5 * ndl + 0.5 + (s.lightMap.g - 0.5) * 0.2;
    float edge = 0.50 + styleShadowOffset;
    float lit = edgeStep(edge, wrapped, styleShadowSoftness) * Sun.w;
    float shallow = edgeStep(edge - styleShallowWidth, wrapped, styleShadowSoftness);
    if (s.face.z > 0.5) {
        lit = edgeStep(s.face.y, s.face.x, styleFaceShadowSoftness) * Sun.w;
        shallow = edgeStep(s.face.y - 0.65 * styleShallowWidth, s.face.x, styleFaceShadowSoftness);
        lit = 1.0 - (1.0 - lit) * s.face.w;
    }
    // The lit surface drops to a shallow colour and then to a cooler shadow in two hard steps.
    vec3 shallowTint = styleClothShallow.rgb;
    vec3 shadowTint = styleClothShadow.rgb;
    if (s.row == 1) {
        shallowTint = styleSkinShallow.rgb;
        shadowTint = styleSkinShadow.rgb;
    } else if (s.row == 2) {
        shallowTint = styleHairShallow.rgb;
        shadowTint = styleHairShadow.rgb;
    } else if (s.row == 3) {
        shallowTint = styleMetalShallow.rgb;
        shadowTint = styleMetalShadow.rgb;
    }
    vec3 tint = srgbToLinear(mix(mix(shadowTint, shallowTint, shallow), vec3(1.0), lit));
    // The matcap belongs to the base colour, so it is shaded like the rest of the material.
    vec3 base = s.albedo * s.matcap;
    vec3 color = saturation(base, mix(styleShadowSaturation, 1.0, lit))
        * pow(max(tint, vec3(0.0001)), vec3(styleShadowStrength));

    vec3 halfDirection = normalize(s.light + s.view);
    float geometry = clamp(ndl * 0.75 + 0.25, 0.0, 1.0);
    float area;
    if (s.row == 2) {
        // Hair carries one broad, flat gradient instead of a sparkle on every strand.
        float along = max(dot(normalize(s.normal + vec3(0.0, 0.55, 0.0)), halfDirection), 0.0);
        area = styleHairHighlight * smoothstep(0.80, 0.97, along) * geometry;
    } else {
        float roughness = ZENLESS_ROUGHNESS[s.row];
        float shape = ggxShape(max(dot(s.normal, halfDirection), 0.0), roughness);
        area = clamp((shape - (1.0 - roughness)) * geometry / (roughness * roughness), 0.0, 1.0);
    }
    float strength = s.row == 3 ? MaterialParams.w * styleMetal
        : s.lightMap.r * MaterialParams.z * 2.0 * styleSpecular;
    color += area * strength * mix(vec3(1.0), s.albedo, s.row == 3 ? 0.7 : 0.25);

    // The rim is a soft glow that favours the side facing away from the light, strongest on hair.
    float fresnel = pow(1.0 - clamp(dot(s.normal, s.view), 0.0, 1.0), 3.0 / styleRimWidth);
    float side = mix(0.45, 1.0, clamp(0.5 - 0.5 * ndl, 0.0, 1.0)) * (s.row == 2 ? 1.5 : 1.0);
    return color + fresnel * side * RimParams.z * styleRimStrength * mix(s.albedo, vec3(1.0), 0.45);
}

vec3 zenlessOutline(vec3 base, float ndl) {
    float value = max(base.r, max(base.g, base.b));
    float chroma = value > 0.0001 ? 1.0 - min(base.r, min(base.g, base.b)) / value : 0.0;
    float darken = ((chroma - value) * 0.2 + 0.6) * (smoothstep(0.28, 0.38, ndl) * 0.5 + 0.5);
    return saturation(base, 1.3) * darken * vec3(0.80, 0.76, 0.92);
}
#endif

#ifdef TOON_STYLE_ENDFIELD
// Rows: cloth, skin, hair, metal, everything else.
const float ENDFIELD_ROUGHNESS[5] = float[5](0.62, 0.55, 0.45, 0.34, 0.50);
const float ENDFIELD_SPECULAR[5] = float[5](0.06, 0.05, 0.00, 0.90, 0.10);

float hairLobe(float tangentDotHalf, float exponent) {
    float sine = sqrt(max(1.0 - tangentDotHalf * tangentDotHalf, 0.0));
    return smoothstep(-1.0, 0.0, tangentDotHalf) * pow(sine, exponent);
}

vec3 endfieldStyle(Surface s) {
    float ndl = dot(s.normal, s.light);
    float wrapped = clamp(0.5 * ndl + 0.5 + (s.lightMap.g - 0.5) * 0.15, 0.0, 1.0);
    float edge = 0.50 + styleShadowOffset;
    float lit = smoothstep(edge - styleShadowSoftness, edge + styleShadowSoftness, wrapped) * Sun.w;
    if (s.face.z > 0.5) {
        // The face edge is sharp in front light and spreads as the light swings to the side.
        edge = clamp(s.face.y, 0.001, 0.999);
        float spread = max(min(edge, 1.0 - edge) * styleFaceShadowSoftness, 0.001);
        lit = smoothstep(edge - spread, edge + spread, s.face.x) * Sun.w;
        lit = 1.0 - (1.0 - lit) * s.face.w;
    }
    bool skin = s.row == 1;
    float depth = pow(max(skin ? styleSkinShadowDepth : styleShadowDepth, 0.0001), styleShadowStrength);
    vec3 base = mix(saturation(s.albedo * depth, styleShadowSaturation), s.albedo, lit) * s.matcap;
    // Cool shadow, a thin warm band where light turns into shadow, neutral light. The tint only
    // moves the hue: brightness stays with the graded colour.
    vec3 shadowTint = skin ? styleSkinShadow.rgb : s.row == 2 ? styleHairShadow.rgb
        : s.row == 3 ? styleMetalShadow.rgb : styleClothShadow.rgb;
    float band = clamp(4.0 * lit * (1.0 - lit) * styleTerminatorStrength * (skin ? 0.6 : 0.35)
        * (s.face.z > 0.5 ? s.face.w : 1.0), 0.0, 1.0);
    vec3 tint = mix(srgbToLinear(shadowTint), vec3(1.0), lit)
        * mix(vec3(1.0), srgbToLinear(skin ? styleSkinTerminator.rgb : styleTerminator.rgb), band);
    vec3 tinted = base * tint;
    vec3 color = tinted * min(luminance(base) / max(luminance(tinted), 0.001), 1.5);

    vec3 up = normalize(cross(HeadRight.xyz, HeadForward.xyz));
    float top = clamp(dot(s.normal, up) + 0.3, 0.0, 1.0);
    color += s.albedo * srgbToLinear(styleFillColor.rgb) * (styleFillLight + styleTopLight * top) * (1.0 - lit);

    // Highlights follow the camera more than the sun, which keeps them in view.
    vec3 halfDirection = normalize(s.view * (styleHighlightFollow + 0.001) + s.light);
    float received = 0.35 + 0.65 * lit;
    if (s.row == 2) {
        vec3 strand = normalize(up - s.normal * dot(up, s.normal) + vec3(0.00001));
        float primary = hairLobe(dot(normalize(strand + s.normal * 0.10), halfDirection), 48.0);
        float secondary = hairLobe(dot(normalize(strand - s.normal * 0.12), halfDirection), 14.0);
        color += (primary * 0.16 * vec3(1.0) + secondary * 0.22 * s.albedo) * received * styleHairHighlight
            * max(dot(s.normal, s.view), 0.0);
    } else {
        float shape = ggxShape(max(dot(s.normal, halfDirection), 0.0), ENDFIELD_ROUGHNESS[s.row]);
        color += shape * ENDFIELD_SPECULAR[s.row] * received
            * (s.row == 3 ? s.albedo * styleMetal : vec3(styleSpecular));
    }
    float fresnel = pow(1.0 - clamp(dot(s.normal, s.view), 0.0, 1.0), 4.0 / styleRimWidth);
    return color + fresnel * clamp(ndl + 0.5, 0.0, 1.0) * RimParams.z * styleRimStrength
        * mix(s.albedo, vec3(1.0), 0.3);
}

// A thin line in the colour the surface already takes in shadow, warmer on skin.
vec3 endfieldOutline(vec3 base, int row) {
    vec3 shadow = saturation(base * 0.30, 1.5);
    return shadow * (row == 1 ? vec3(1.10, 0.62, 0.50) : vec3(1.00, 0.92, 0.90));
}
#endif

void main() {
    vec2 screenUv = gl_FragCoord.xy * ToonViewport.zw;
    float sceneEyeDepth = linearEyeDepth(texture(SceneDepth, screenUv).r);
    float currentEyeDepth = abs(viewPosition.z);
    if (currentEyeDepth > sceneEyeDepth + max(0.002, currentEyeDepth * 0.002)) {
        discard;
    }
    float visible = 1.0 - veil(currentEyeDepth, linearEyeDepth(texture(SurfaceDepth, screenUv).r));

    vec2 uv = texCoord0;
    if (!gl_FrontFacing && Flags2.x > 0.5 && Flags.w > 0.5) {
        uv = backTexCoord;
    }
    vec4 baseSample = texture(BaseTexture, uv);
#ifdef TOON_NO_ALPHA
    float alpha = 1.0;
#else
    float alpha = OutlineParams.w > 0.5
        ? texture(AlphaTexture, uv).a * BaseColor.a * vertexColor.a : 1.0;
#endif
    // Outlines too: models hide the body under clothes with alpha 0, and its line would show through.
    if (alpha < Flags.x) {
        discard;
    }

    vec4 lightMap = texture(LightMapTexture, uv);
    float material = materialRow(lightMap.a);
    bool profiled = HeadForward.w > 0.5;

#ifdef TOON_SHADER_OUTLINE
#ifdef TOON_STYLED
    vec3 lineBase = srgbToLinear(baseSample.rgb) * BaseColor.rgb;
#ifdef TOON_STYLE_ZENLESS
    vec3 line = zenlessOutline(lineBase, dot(normalize(viewNormal), normalize(MainLightDirection.xyz)));
#else
    vec3 line = endfieldOutline(lineBase, int(material + 0.5));
#endif
    fragColor = vec4(line * styleOutlineBrightness * sceneLight(), 1.0) * visible;
    return;
#endif
    vec3 color = outlineColor(lightMap.a, material);
    if (profiled) {
        color = srgbToLinear(color) * styleOutlineBrightness * sceneLight();
    } else {
        color *= mix(vec3(1.0), lightMapColor.rgb, OutlineParams.z);
    }
    fragColor = vec4(color, 1.0) * visible;
    return;
#endif

    vec3 normal = normalize(viewNormal);
#ifndef TOON_NO_NORMAL
    vec3 tangent = normalize(viewTangent.xyz - normal * dot(normal, viewTangent.xyz));
    vec3 bitangent = normalize(cross(normal, tangent)) * viewTangent.w;
    vec3 mappedNormal = texture(NormalTexture, uv).xyz * 2.0 - 1.0;
    mappedNormal.xy *= MainLightDirection.w;
    normal = normalize(tangent * mappedNormal.x + bitangent * mappedNormal.y + normal * mappedNormal.z);
#endif
    vec3 viewDirection = normalize(-viewPosition);
    vec3 lightDirection = normalize(MainLightDirection.xyz);
    bool facePixel = false;
    float shadow;
#ifndef TOON_NO_FACE
    facePixel = SpecularParams.w > 0.5;
    vec4 face = vec4(0.0);
    if (facePixel) {
        // The shadow sheet's alpha keeps the eyes lit.
        face = vec4(faceSdf(uv, lightDirection), 1.0, (1.0 - texture(FaceShadowTexture, uv).a)
            * FaceParams.x * styleFaceShadowStrength);
    }
    shadow = facePixel
        ? 1.0 - (1.0 - edgeStep(face.y, face.x, styleFaceShadowSoftness) * Sun.w) * face.w
        : bodyShadow(normal, lightDirection, lightMap.g * vertexColor.r) * Sun.w;
#else
    vec4 face = vec4(0.0);
    shadow = bodyShadow(normal, lightDirection, lightMap.g * vertexColor.r) * Sun.w;
#endif

    vec3 vertexTint = profiled ? vec3(1.0) : vertexColor.rgb;
    vec3 albedo = srgbToLinear(baseSample.rgb) * BaseColor.rgb * vertexTint;
    if (facePixel) {
        // Official face inputs carry the blush mask in the face light map's blue
        // channel; only the legacy single-sheet layout had to fall back to the base
        // texture's alpha, which covers the whole face and cannot localise a blush.
        float blushMask = FaceParams.w > 0.5 ? baseSample.a : texture(FaceLightMapTexture, uv).b;
        albedo = mix(albedo, srgbToLinear(BlushColor.rgb),
            min(FaceParams.z * styleBlush * blushMask, 1.0));
    }
    if (!facePixel && abs(material - 1.0) > 0.01) {
        // White cloth and hair can sit below white, which leaves room for highlights above them.
        albedo *= mix(1.0, styleWhiteLevel, smoothstep(0.5, 1.0, luminance(albedo)));
    }
#ifdef TOON_STYLED
    vec3 matcapTint = vec3(1.0);
#ifndef TOON_NO_MATCAP
    matcapTint = mix(vec3(1.0),
        srgbToLinear(texture(MatcapTexture, vec2(normal.x, -normal.y) * 0.5 + 0.5).rgb) * 1.6, styleMatcap);
#endif
    Surface surface = Surface(albedo, normal, viewDirection, lightDirection, lightMap, matcapTint, face,
        int(material + 0.5));
#ifdef TOON_STYLE_ZENLESS
    vec3 styled = zenlessStyle(surface);
#else
    vec3 styled = endfieldStyle(surface);
#endif
#ifdef TOON_NO_EMISSION
    vec3 emission = vec3(0.0);
#else
    vec3 emission = albedo * SpecularParams.y * styleEmission
        * srgbToLinear(texture(EmissionTexture, uv).rgb).r;
#endif
    fragColor = inScene(styled, emission, alpha, visible);
#ifndef TOON_SHADER_OUTLINE
    // These styles light their own rim above, so the shared rim pass gets nothing.
    fragRim = vec4(0.0);
    fragRimParams = vec4(0.0);
#endif
#else
    vec3 rampColor = shadowColor(shadow, material, Flags2.y);
#if defined(TOON_NO_SHADE)
    vec3 shaded = albedo * rampColor;
#else
    vec3 shadeAlbedo = srgbToLinear(texture(ShadeTexture, uv).rgb) * BaseColor.rgb * vertexTint;
    vec3 shaded = profiled ? albedo * rampColor : mix(shadeAlbedo, albedo, shadow) * rampColor;
#endif

    vec3 halfDirection = normalize(lightDirection + viewDirection);
    float blinnPhong = pow(max(dot(normal, halfDirection), 0.0), max(SpecularParams.x, 0.0001));
#ifdef TOON_NO_MATCAP
    vec3 hairNormal = normalize(normal + vec3(0.0, 0.55, 0.0));
    float hairBlinn = pow(max(dot(hairNormal, halfDirection), 0.0), max(SpecularParams.x, 0.0001));
    float nonMetalGate = step(1.1, lightMap.b + blinnPhong);
    if (abs(material - 2.0) < 0.01) {
        nonMetalGate = smoothstep(1.02, 1.22, lightMap.b + hairBlinn);
    }
    vec3 specular = vec3(nonMetalGate * lightMap.r * MaterialParams.z * styleSpecular);
#else
    // Matcap sheets are authored with the highlight upwards under Unity's bottom-up
    // V axis, so the lookup is mirrored to keep metal lit from above here.
    vec3 matcap = srgbToLinear(texture(MatcapTexture, vec2(normal.x, -normal.y) * 0.5 + 0.5).rgb);
    // Hair locks are sculpted tubes whose normals rotate around the lock axis, so the
    // plain Blinn gate fires in isolated facets along each strand. For the hair ramp
    // row, stretch the normal along view Y (the hanging direction of an upright
    // character's locks) to elongate the lobe along the strands, and soften the
    // gate so the highlight cannot sparkle per facet.
    vec3 hairNormal = normalize(normal + vec3(0.0, 0.55, 0.0));
    float hairBlinn = pow(max(dot(hairNormal, halfDirection), 0.0), max(SpecularParams.x, 0.0001));
    float nonMetalGate = step(1.1, lightMap.b + blinnPhong);
    if (abs(material - 2.0) < 0.01) {
        nonMetalGate = smoothstep(1.02, 1.22, lightMap.b + hairBlinn);
    }
    vec3 nonMetallic = vec3(nonMetalGate * lightMap.r * MaterialParams.z * styleSpecular);
    vec3 metallic = blinnPhong * lightMap.b * albedo * matcap * MaterialParams.w * styleMetal;
    float metalSelector = max(step(0.9, lightMap.r), SpecularParams.z);
    vec3 specular = mix(nonMetallic, metallic, metalSelector);
#endif

#ifdef TOON_NO_EMISSION
    vec3 emission = vec3(0.0);
#else
    vec3 emissionSample = srgbToLinear(texture(EmissionTexture, uv).rgb);
    vec3 emissionMask = emissionSample * EmissionColor.rgb;
    vec3 emission = albedo * SpecularParams.y * styleEmission
        * (profiled ? vec3(emissionSample.r) : baseSample.a * emissionMask);
#endif

#ifdef TOON_NO_RIM
    vec3 rimBase = vec3(0.0);
    vec4 rimParamsOut = vec4(0.0);
#else
    float fresnel = pow(clamp(1.0 - dot(normal, viewDirection), 0.0, 1.0), max(RimParams.w, 0.0001));
    vec3 rimMask = profiled ? vec3(1.0) : texture(RimTexture, uv).rrr * RimColor.rgb;
    vec3 rimBase = albedo * fresnel * rimMask * RimParams.z * styleRimStrength;
    vec4 rimParamsOut = vec4(RimParams.x * styleRimWidth * normal.x, RimParams.y, 0.0, 0.0);
#endif

    vec3 ambient = mix(lightMapColor.rgb, vec3(1.0), clamp(MaterialParams.x, 0.0, 1.0));
    fragColor = inScene(shaded * (profiled ? vec3(1.0) : ambient) + specular, emission, alpha, visible);
#ifndef TOON_SHADER_OUTLINE
    fragRim = vec4(rimBase * sceneLight() * alpha * visible, 0.0);
    fragRimParams = rimParamsOut;
#endif
#endif
}
