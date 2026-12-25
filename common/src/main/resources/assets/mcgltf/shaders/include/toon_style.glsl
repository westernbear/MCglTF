// The live values of com.modularmods.mcgltf.ToonStyle, in its order. ToonStyleTest compares the two.
layout(std140) uniform ToonStyle {
#if defined(TOON_STYLE_ZENLESS)
    vec4 styleClothShallow;
    vec4 styleClothShadow;
    vec4 styleSkinShallow;
    vec4 styleSkinShadow;
    vec4 styleHairShallow;
    vec4 styleHairShadow;
    vec4 styleMetalShallow;
    vec4 styleMetalShadow;
#elif defined(TOON_STYLE_ENDFIELD)
    vec4 styleClothShadow;
    vec4 styleSkinShadow;
    vec4 styleHairShadow;
    vec4 styleMetalShadow;
    vec4 styleTerminator;
    vec4 styleSkinTerminator;
    vec4 styleFillColor;
#else
    vec4 styleShadowTint;
#endif
    float styleWhiteLevel;
    float styleShadowOffset;
    float styleShadowSoftness;
    float styleShadowStrength;
    float styleFaceShadowStrength;
    float styleFaceShadowSoftness;
    float styleBlush;
    float styleSpecular;
    float styleMetal;
    float styleRimStrength;
    float styleRimWidth;
    float styleOutlineWidth;
    float styleOutlineBrightness;
    float styleEmission;
    float styleSaturation;
    float styleBrightness;
    float styleLightHeight;
    float styleSceneLight;
#if defined(TOON_STYLE_ZENLESS)
    float styleShallowWidth;
    float styleShadowSaturation;
    float styleHairHighlight;
    float styleMatcap;
#elif defined(TOON_STYLE_ENDFIELD)
    float styleShadowDepth;
    float styleSkinShadowDepth;
    float styleShadowSaturation;
    float styleTerminatorStrength;
    float styleFillLight;
    float styleTopLight;
    float styleHighlightFollow;
    float styleHairHighlight;
    float styleMatcap;
#endif
};
