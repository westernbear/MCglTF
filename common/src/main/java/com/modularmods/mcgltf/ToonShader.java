package com.modularmods.mcgltf;

import org.joml.Matrix4fc;

import com.mojang.renderpearl.api.textures.GpuTextureView;

/** Entry points for the optional ToonShader renderer. */
public final class ToonShader {
	private static volatile boolean bloomEnabled = true;

	private ToonShader() {
	}

	public static void renderFrame() {
		renderFrame(null);
	}

	/**
	 * Draws the queued characters over the finished picture.
	 *
	 * @param opaqueDepth the depth of the scene before water, glass and other translucent surfaces were drawn, which
	 *     then tint a character behind them; null if unknown, which makes them hide it
	 */
	public static void renderFrame(GpuTextureView opaqueDepth) {
		ToonShaderRenderer.render(opaqueDepth);
	}

	public static void captureProjection(Matrix4fc projection) {
		ToonShaderRenderer.captureProjection(projection);
	}

	public static long getLastRenderNanos() {
		return ToonShaderRenderer.lastRenderNanos();
	}

	/**
	 * Relights every model that has a toon profile, from the next frame on.
	 *
	 * @param values one number per range and three per colour, in {@link ToonStyle#parameters()} order;
	 *     none at all for the style's defaults
	 */
	public static void setStyle(ToonStyle style, float... values) {
		ToonShaderRenderer.look = values.length == 0 ? ToonStyle.Look.of(style) : ToonStyle.Look.of(style, values);
	}

	public static ToonStyle getStyle() {
		return ToonShaderRenderer.look.style();
	}

	public static void setBloomEnabled(boolean enabled) {
		bloomEnabled = enabled;
	}

	public static boolean isBloomEnabled() {
		return bloomEnabled;
	}
}
