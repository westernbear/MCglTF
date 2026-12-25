package com.modularmods.mcgltf;

import java.util.ArrayList;
import java.util.List;

/**
 * A game's character lighting together with the values that tune it. {@link ToonShader#setStyle} applies
 * one to every model that has a toon profile, at any time; the profile keeps describing the model itself.
 *
 * <p>The defaults follow measurements of each game's own screenshots. GENSHIN's leave the profile's
 * authored ramps and strengths exactly as they are.</p>
 */
public enum ToonStyle {
	/** Ramp shadows from the light map, a face SDF, a thin depth rim and coloured outlines. */
	GENSHIN(null,
		List.of(color("shadowTint", 1.0F, 1.0F, 1.0F)),
		new Common(1.0F, 1.0F, 0.0F, 3.0F, 1.0F, 0.001F, 1.0F, 1.0F, 1.0F, 1.0F, 1.0F),
		List.of()),
	/** Lit, shallow and shadow steps per material, matcap in the base colour and a soft rim glow. */
	ZENLESS_ZONE_ZERO("TOON_STYLE_ZENLESS",
		List.of(color("clothShallow", 0.79F, 0.79F, 0.82F), color("clothShadow", 0.66F, 0.66F, 0.73F),
			color("skinShallow", 0.90F, 0.82F, 0.80F), color("skinShadow", 0.80F, 0.69F, 0.69F),
			color("hairShallow", 0.79F, 0.79F, 0.83F), color("hairShadow", 0.66F, 0.65F, 0.74F),
			color("metalShallow", 0.72F, 0.72F, 0.80F), color("metalShadow", 0.48F, 0.48F, 0.60F)),
		new Common(0.78F, 0.012F, 0.0F, 0.3F, 1.0F, 0.004F, 0.65F, 1.3F, 1.2F, 1.0F, 1.27F),
		List.of(range("shallowWidth", 0.14F, 0.0F, 0.4F), range("shadowSaturation", 1.2F, 0.0F, 2.0F),
			range("hairHighlight", 0.55F, 0.0F, 2.0F), range("matcap", 0.8F, 0.0F, 1.0F))),
	/** Smooth graded shadows with a warm terminator, camera-following highlights and faint outlines. */
	ENDFIELD("TOON_STYLE_ENDFIELD",
		List.of(color("clothShadow", 0.92F, 0.93F, 1.0F), color("skinShadow", 1.0F, 0.86F, 0.84F),
			color("hairShadow", 0.94F, 0.94F, 1.0F), color("metalShadow", 0.90F, 0.93F, 1.0F),
			color("terminator", 0.95F, 0.95F, 0.93F), color("skinTerminator", 1.0F, 0.83F, 0.76F),
			color("fillColor", 0.92F, 0.95F, 1.0F)),
		new Common(0.78F, 0.16F, 0.01F, 0.5F, 0.3F, 1.0F, 0.6F, 1.0F, 0.8F, 0.65F, 1.64F),
		List.of(range("shadowDepth", 0.28F, 0.0F, 1.0F), range("skinShadowDepth", 0.42F, 0.0F, 1.0F),
			range("shadowSaturation", 1.2F, 0.0F, 2.0F), range("terminatorStrength", 1.0F, 0.0F, 2.0F),
			range("fillLight", 0.03F, 0.0F, 0.5F), range("topLight", 0.06F, 0.0F, 0.5F),
			range("highlightFollow", 1.5F, 0.0F, 4.0F), range("hairHighlight", 1.0F, 0.0F, 3.0F),
			range("matcap", 0.8F, 0.0F, 1.0F)));

	/** The shader define that selects the lighting model. */
	final String define;
	private final List<Parameter> parameters;

	ToonStyle(String define, List<Parameter> colors, Common common, List<Parameter> own) {
		this.define = define;
		List<Parameter> all = new ArrayList<>(colors);
		all.addAll(common.parameters());
		all.addAll(own);
		parameters = List.copyOf(all);
	}

	/** The tunable values, in the order {@link ToonShader#setStyle} takes them. */
	public List<Parameter> parameters() {
		return parameters;
	}

	private static Parameter color(String key, float red, float green, float blue) {
		return new Parameter(key, 0.0F, 1.0F, List.of(red, green, blue));
	}

	private static Parameter range(String key, float value, float min, float max) {
		return new Parameter(key, min, max, List.of(value));
	}

	/**
	 * One tunable value.
	 *
	 * @param defaults one number, or red, green and blue for an sRGB colour
	 */
	public record Parameter(String key, float min, float max, List<Float> defaults) {
		public boolean isColor() {
			return defaults.size() == 3;
		}
	}

	/** What every style shares; only the defaults differ. Strengths and widths multiply the profile's own. */
	private record Common(float whiteLevel, float shadowSoftness, float minSoftness, float maxSoftness,
		float faceShadowStrength, float faceShadowSoftness, float blush, float metal, float rim, float outlineWidth, float lightHeight) {
		private List<Parameter> parameters() {
			return List.of(
				range("whiteLevel", whiteLevel, 0.4F, 1.0F),
				range("shadowOffset", 0.0F, -0.3F, 0.3F),
				range("shadowSoftness", shadowSoftness, minSoftness, maxSoftness),
				range("shadowStrength", 1.0F, 0.0F, 2.0F),
				range("faceShadowStrength", faceShadowStrength, 0.0F, 1.0F),
				range("faceShadowSoftness", faceShadowSoftness, 0.0F, 1.0F),
				range("blush", blush, 0.0F, 3.0F),
				range("specular", 1.0F, 0.0F, 3.0F),
				range("metal", metal, 0.0F, 3.0F),
				range("rimStrength", rim, 0.0F, 3.0F),
				range("rimWidth", 1.0F, 0.25F, 3.0F),
				range("outlineWidth", outlineWidth, 0.0F, 3.0F),
				range("outlineBrightness", 1.0F, 0.0F, 3.0F),
				range("emission", 1.0F, 0.0F, 3.0F),
				range("saturation", 1.0F, 0.0F, 2.0F),
				range("brightness", 1.0F, 0.5F, 1.5F),
				range("lightHeight", lightHeight, 0.1F, 3.0F),
				range("sceneLight", 1.0F, 0.0F, 1.0F));
		}
	}

	/** A style with checked values, laid out the way {@code toon_style.glsl} reads them. */
	record Look(ToonStyle style, float[] uniforms, float lightHeight, float outlineWidth) {
		/** Room for the largest block, in floats. */
		static final int UNIFORM_FLOATS = 64;

		static Look of(ToonStyle style) {
			List<Float> values = new ArrayList<>();
			style.parameters.forEach(parameter -> values.addAll(parameter.defaults));
			float[] array = new float[values.size()];
			for (int i = 0; i < array.length; i++) {
				array[i] = values.get(i);
			}
			return of(style, array);
		}

		static Look of(ToonStyle style, float[] values) {
			int expected = style.parameters.stream().mapToInt(parameter -> parameter.defaults.size()).sum();
			if (values.length != expected) {
				throw new IllegalArgumentException(style + " takes " + expected + " values, not " + values.length);
			}
			float[] uniforms = new float[UNIFORM_FLOATS];
			float lightHeight = 1.0F;
			float outlineWidth = 1.0F;
			int in = 0;
			int out = 0;
			for (Parameter parameter : style.parameters) {
				for (int i = 0; i < parameter.defaults.size(); i++) {
					float value = values[in++];
					uniforms[out++] = Float.isFinite(value)
						? Math.clamp(value, parameter.min, parameter.max) : parameter.defaults.get(i);
				}
				if (parameter.isColor()) {
					uniforms[out++] = 1.0F;
				} else if (parameter.key.equals("lightHeight")) {
					lightHeight = uniforms[out - 1];
				} else if (parameter.key.equals("outlineWidth")) {
					outlineWidth = uniforms[out - 1];
				}
			}
			return new Look(style, uniforms, lightHeight, outlineWidth);
		}
	}
}
