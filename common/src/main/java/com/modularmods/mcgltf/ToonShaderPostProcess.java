package com.modularmods.mcgltf;

import java.util.Optional;
import java.util.OptionalDouble;

import org.joml.Vector4f;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;

import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

final class ToonShaderPostProcess {
	/**
	 * Character targets are rendered at this multiple of the main target size and
	 * resolved down into the main target, so hull outlines and depth-derived rim
	 * masks get real subpixel coverage instead of single-sample stair steps. Two is
	 * where the resolve's single bilinear tap averages every sample exactly; a larger
	 * factor would skip most of the pixels it paid for.
	 */
	static final int SUPERSAMPLE = 2;
	private static final int BLOOM_LEVELS = 2;
	private static final int COLOR_USAGE = GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT;
	static final GpuFormat RIM_FORMAT = GpuFormat.RGBA16_FLOAT;
	static final GpuFormat RIM_PARAMS_FORMAT = GpuFormat.RG16_FLOAT;
	static final GpuFormat RIM_MASK_FORMAT = GpuFormat.RG16_FLOAT;
	static final Vector4f CLEAR = new Vector4f(0.0F, 0.0F, 0.0F, 0.0F);
	static final Vector4f RIM_CLEAR = new Vector4f(0.0F, 0.0F, 0.0F, 0.0F);
	private static final BindGroupLayout SOURCE_LAYOUT = BindGroupLayout.builder()
		.withUniform("ToonSource", UniformType.COMBINED_IMAGE_SAMPLER)
		.build();
	private static final BindGroupLayout BLUR_LAYOUT = BindGroupLayout.builder()
		.withUniform("ToonSource", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("ToonFull", UniformType.COMBINED_IMAGE_SAMPLER)
		.build();
	private static final BindGroupLayout UPSAMPLE_LAYOUT = BindGroupLayout.builder()
		.withUniform("BloomA", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("BloomB", UniformType.COMBINED_IMAGE_SAMPLER)
		.build();
	private static final BindGroupLayout RESOLVE_LAYOUT = BindGroupLayout.builder()
		.withUniform("ToonHdr", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("BloomTexture", UniformType.COMBINED_IMAGE_SAMPLER)
		.build();
	private static final BindGroupLayout DEPTH_LAYOUT = BindGroupLayout.builder()
		.withUniform("ToonHdr", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("ToonDepth", UniformType.COMBINED_IMAGE_SAMPLER)
		.build();
	private static final RenderPipeline PREFILTER = pipeline("toon_bloom_prefilter", "toon_bloom_prefilter",
		SOURCE_LAYOUT, GpuFormat.RGBA16_FLOAT, ColorTargetState.WRITE_ALL, false);
	private static final RenderPipeline BLUR_HORIZONTAL_1X = pipeline("toon_bloom_horizontal_1x", "toon_bloom_blur",
		BLUR_LAYOUT, GpuFormat.RGBA16_FLOAT, ColorTargetState.WRITE_ALL, false, "TOON_HORIZONTAL");
	private static final RenderPipeline BLUR_HORIZONTAL_2X = pipeline("toon_bloom_horizontal_2x", "toon_bloom_blur",
		BLUR_LAYOUT, GpuFormat.RGBA16_FLOAT, ColorTargetState.WRITE_ALL, false,
		"TOON_HORIZONTAL", "TOON_DOUBLE_RADIUS");
	private static final RenderPipeline BLUR_VERTICAL_1X = pipeline("toon_bloom_vertical_1x", "toon_bloom_blur",
		BLUR_LAYOUT, GpuFormat.RGBA16_FLOAT, ColorTargetState.WRITE_ALL, false);
	private static final RenderPipeline UPSAMPLE = pipeline("toon_bloom_upsample", "toon_bloom_upsample",
		UPSAMPLE_LAYOUT, GpuFormat.RGBA16_FLOAT, ColorTargetState.WRITE_ALL, false);
	private static final RenderPipeline RESOLVE = pipeline("toon_post_resolve", "toon_post_resolve",
		RESOLVE_LAYOUT, GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_COLOR, true);
	private static final RenderPipeline RESOLVE_WITHOUT_BLOOM = pipeline("toon_post_resolve_without_bloom",
		"toon_post_resolve", RESOLVE_LAYOUT, GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_COLOR, true,
		"TOON_NO_BLOOM");
	private static final RenderPipeline RESOLVE_DEPTH = builder("toon_depth_resolve", "toon_depth_resolve",
		DEPTH_LAYOUT, GpuFormat.RGBA8_UNORM, ColorTargetState.WRITE_NONE, false)
		.withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true)).build();
	private static final RenderPipeline[] PIPELINES = {PREFILTER, BLUR_HORIZONTAL_1X, BLUR_HORIZONTAL_2X,
		BLUR_VERTICAL_1X, UPSAMPLE, RESOLVE, RESOLVE_WITHOUT_BLOOM, RESOLVE_DEPTH};

	private static GpuTexture toonHdr;
	private static GpuTextureView toonHdrView;
	private static GpuFormat toonHdrFormat;
	private static GpuTexture toonDepth;
	private static GpuTextureView toonDepthView;
	private static GpuTexture toonRim;
	private static GpuTextureView toonRimView;
	private static GpuTexture toonRimParams;
	private static GpuTextureView toonRimParamsView;
	private static GpuTexture toonRimMask;
	private static GpuTextureView toonRimMaskView;
	private static final GpuTexture[] bloomA = new GpuTexture[BLOOM_LEVELS];
	private static final GpuTextureView[] bloomAViews = new GpuTextureView[BLOOM_LEVELS];
	private static final GpuTexture[] bloomB = new GpuTexture[BLOOM_LEVELS];
	private static final GpuTextureView[] bloomBViews = new GpuTextureView[BLOOM_LEVELS];
	private static GpuTexture failedColor;
	private static GpuTexture failedDepth;

	private ToonShaderPostProcess() {
	}

	static GpuFormat hdrFormat() {
		return ToonShader.isBloomEnabled() ? GpuFormat.RGBA16_FLOAT : GpuFormat.RGBA8_UNORM;
	}

	static boolean prepare(RenderTarget target) {
		GpuTexture color = target.getColorTexture();
		GpuTexture depth = target.getDepthTexture();
		if (color == null || depth == null || color.getFormat() != GpuFormat.RGBA8_UNORM
			|| !depth.getFormat().hasDepthAspect()
			|| (color.usage() & GpuTexture.USAGE_RENDER_ATTACHMENT) == 0
			|| (depth.usage() & GpuTexture.USAGE_TEXTURE_BINDING) == 0
			|| (depth.usage() & GpuTexture.USAGE_RENDER_ATTACHMENT) == 0
			|| target.getColorTextureView() == null) {
			return false;
		}
		if (color == failedColor && depth == failedDepth) {
			return false;
		}
		GpuFormat desiredFormat = hdrFormat();
		int renderWidth = Math.max(1, target.width * SUPERSAMPLE);
		int renderHeight = Math.max(1, target.height * SUPERSAMPLE);
		if (toonHdr != null && toonDepth != null && toonRim != null && toonRimParams != null
			&& toonRimMask != null && toonHdrView != null && toonDepthView != null && toonRimView != null
			&& toonRimParamsView != null && toonRimMaskView != null
			&& toonHdrFormat == desiredFormat
			&& toonHdr.getWidth(0) == renderWidth && toonHdr.getHeight(0) == renderHeight
			&& toonDepth.getFormat() == depth.getFormat()) {
			return true;
		}
		close();
		try {
			for (RenderPipeline pipeline : PIPELINES) {
				// Compiles on demand through the fallback pipeline cache; throws when the shader is invalid.
				RenderSystem.getCompiledPipeline(pipeline);
			}
			toonHdrFormat = desiredFormat;
			toonHdr = texture("MCglTF ToonShader HDR", desiredFormat, renderWidth, renderHeight);
			toonHdrView = RenderSystem.getDevice().createTextureView(toonHdr);
			toonDepth = RenderSystem.getDevice().createTexture("MCglTF ToonShader depth",
				GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING,
				depth.getFormat(), renderWidth, renderHeight, 1, 1);
			toonDepthView = RenderSystem.getDevice().createTextureView(toonDepth);
			toonRim = texture("MCglTF ToonShader rim", RIM_FORMAT, renderWidth, renderHeight);
			toonRimView = RenderSystem.getDevice().createTextureView(toonRim);
			toonRimParams = texture("MCglTF ToonShader rim params", RIM_PARAMS_FORMAT, renderWidth, renderHeight);
			toonRimParamsView = RenderSystem.getDevice().createTextureView(toonRimParams);
			toonRimMask = texture("MCglTF ToonShader rim mask", RIM_MASK_FORMAT, renderWidth, renderHeight);
			toonRimMaskView = RenderSystem.getDevice().createTextureView(toonRimMask);
			int width = Math.max(1, Math.round(target.width / 8.0F));
			int height = Math.max(1, Math.round(target.height / 8.0F));
			for (int i = 0; i < BLOOM_LEVELS; i++) {
				bloomA[i] = texture("MCglTF ToonShader bloom A" + i, GpuFormat.RGBA16_FLOAT, width, height);
				bloomAViews[i] = RenderSystem.getDevice().createTextureView(bloomA[i]);
				bloomB[i] = texture("MCglTF ToonShader bloom B" + i, GpuFormat.RGBA16_FLOAT, width, height);
				bloomBViews[i] = RenderSystem.getDevice().createTextureView(bloomB[i]);
				width = Math.max(1, width / 2);
				height = Math.max(1, height / 2);
			}
			failedColor = null;
			failedDepth = null;
			return true;
		} catch (RuntimeException exception) {
			closeResources();
			failedColor = color;
			failedDepth = depth;
			Constants.LOG.warn("Disabling ToonShader for an unsupported HDR/post-process contract", exception);
			return false;
		}
	}

	static GpuTextureView colorView() {
		return toonHdrView;
	}

	static GpuTextureView depthView() {
		return toonDepthView;
	}

	static GpuTextureView rimView() {
		return toonRimView;
	}

	static GpuTextureView rimParamsView() {
		return toonRimParamsView;
	}

	static GpuTextureView rimMaskView() {
		return toonRimMaskView;
	}

	static RenderPassDescriptor basePassDescriptor(String label) {
		return RenderPassDescriptor.builder(() -> label)
			.withColorAttachment(toonHdrView, Optional.of(CLEAR))
			.withColorAttachment(toonRimView, Optional.of(RIM_CLEAR))
			.withColorAttachment(toonRimParamsView, Optional.of(RIM_CLEAR))
			.withDepthAttachment(toonDepthView, OptionalDouble.of(0.0D))
			.build();
	}

	static RenderPassDescriptor outlinePassDescriptor() {
		return RenderPassDescriptor.builder(() -> "MCglTF ToonShader outline pass")
			.withColorAttachment(toonHdrView, Optional.empty())
			.withDepthAttachment(toonDepthView, OptionalDouble.empty())
			.build();
	}

	static void apply(CommandEncoder encoder, RenderTarget target, int[] bounds) {
		GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
		if (!ToonShader.isBloomEnabled()) {
			compositePass(encoder, target, bounds, "post resolve without bloom", RESOLVE_WITHOUT_BLOOM, linear);
			return;
		}
		sourcePass(encoder, "prefilter", bloomAViews[0], PREFILTER, toonHdrView, linear);
		blurPass(encoder, "horizontal 1x", bloomBViews[0], BLUR_HORIZONTAL_1X, bloomAViews[0], linear);
		blurPass(encoder, "vertical 1x", bloomAViews[0], BLUR_VERTICAL_1X, bloomBViews[0], linear);
		for (int i = 1; i < BLOOM_LEVELS; i++) {
			blurPass(encoder, "horizontal 2x " + i, bloomBViews[i], BLUR_HORIZONTAL_2X,
				bloomAViews[i - 1], linear);
			blurPass(encoder, "vertical 1x " + i, bloomAViews[i], BLUR_VERTICAL_1X, bloomBViews[i], linear);
		}
		try (RenderPass pass = encoder.createRenderPass(() -> "MCglTF ToonShader bloom upsample",
			bloomBViews[0], Optional.empty())) {
			pass.setPipeline(RenderSystem.getCompiledPipeline(UPSAMPLE));
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("BloomA", bloomAViews[0], linear);
			pass.setUniform("BloomB", bloomAViews[1], linear);
			pass.draw(3, 1, 0, 0);
		}
		compositePass(encoder, target, bounds, "post resolve", RESOLVE, linear);
	}

	/** Leaves the characters in the depth of the picture, for the depth of field or occlusion other mods add to it. */
	static void applyDepth(CommandEncoder encoder, RenderTarget target, int[] bounds) {
		GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
		GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
		try (RenderPass pass = encoder.createRenderPass(
			RenderPassDescriptor.builder(() -> "MCglTF ToonShader depth resolve")
				.withColorAttachment(target.getColorTextureView(), Optional.empty())
				.withDepthAttachment(target.getDepthTextureView(), OptionalDouble.empty())
				.build())) {
			applyScissor(pass, bounds);
			pass.setPipeline(RenderSystem.getCompiledPipeline(RESOLVE_DEPTH));
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("ToonHdr", toonHdrView, linear);
			pass.setUniform("ToonDepth", toonDepthView, nearest);
			pass.draw(3, 1, 0, 0);
		}
	}

	private static void compositePass(CommandEncoder encoder, RenderTarget target, int[] bounds, String name,
		RenderPipeline pipeline, GpuSampler sampler) {
		try (RenderPass pass = encoder.createRenderPass(() -> "MCglTF ToonShader " + name,
			target.getColorTextureView(), Optional.empty())) {
			applyScissor(pass, bounds);
			pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline));
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("ToonHdr", toonHdrView, sampler);
			pass.setUniform("BloomTexture", bloomBViews[0], sampler);
			pass.draw(3, 1, 0, 0);
		}
	}

	private static void applyScissor(RenderPass pass, int[] bounds) {
		if (bounds == null || bounds.length != 4) {
			return;
		}
		int x = Math.max(0, bounds[0]);
		int y = Math.max(0, bounds[1]);
		int width = bounds[2] - x;
		int height = bounds[3] - y;
		if (width > 0 && height > 0) {
			pass.enableScissor(x, y, width, height);
		}
	}

	static void close() {
		closeResources();
		failedColor = null;
		failedDepth = null;
	}

	private static void closeResources() {
		close(toonHdrView);
		toonHdrView = null;
		close(toonHdr);
		toonHdr = null;
		toonHdrFormat = null;
		close(toonDepthView);
		toonDepthView = null;
		close(toonDepth);
		toonDepth = null;
		close(toonRimView);
		toonRimView = null;
		close(toonRim);
		toonRim = null;
		close(toonRimParamsView);
		toonRimParamsView = null;
		close(toonRimParams);
		toonRimParams = null;
		close(toonRimMaskView);
		toonRimMaskView = null;
		close(toonRimMask);
		toonRimMask = null;
		for (int i = 0; i < BLOOM_LEVELS; i++) {
			close(bloomAViews[i]);
			bloomAViews[i] = null;
			close(bloomA[i]);
			bloomA[i] = null;
			close(bloomBViews[i]);
			bloomBViews[i] = null;
			close(bloomB[i]);
			bloomB[i] = null;
		}
	}

	private static void sourcePass(CommandEncoder encoder, String name, GpuTextureView destination,
		RenderPipeline pipeline, GpuTextureView source, GpuSampler sampler) {
		try (RenderPass pass = encoder.createRenderPass(() -> "MCglTF ToonShader bloom " + name,
			destination, Optional.empty())) {
			pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline));
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("ToonSource", source, sampler);
			pass.draw(3, 1, 0, 0);
		}
	}

	private static void blurPass(CommandEncoder encoder, String name, GpuTextureView destination,
		RenderPipeline pipeline, GpuTextureView source, GpuSampler sampler) {
		try (RenderPass pass = encoder.createRenderPass(() -> "MCglTF ToonShader bloom " + name,
			destination, Optional.empty())) {
			pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline));
			RenderSystem.bindDefaultUniforms(pass);
			pass.setUniform("ToonSource", source, sampler);
			pass.setUniform("ToonFull", toonHdrView, sampler);
			pass.draw(3, 1, 0, 0);
		}
	}

	private static GpuTexture texture(String name, GpuFormat format, int width, int height) {
		return RenderSystem.getDevice().createTexture(name, COLOR_USAGE, format,
			width, height, 1, 1);
	}

	private static void close(AutoCloseable resource) {
		if (resource != null) {
			try {
				resource.close();
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		}
	}

	private static RenderPipeline pipeline(String name, String shader, BindGroupLayout layout,
		GpuFormat format, int writeMask, boolean blend, String... defines) {
		RenderPipeline.Builder builder = builder(name, shader, layout, format, writeMask, blend);
		for (String define : defines) {
			builder.withShaderDefine(define);
		}
		// 26.3: RenderPipelines.register is private; the pipeline cache compiles on demand.
		return builder.build();
	}

	private static RenderPipeline.Builder builder(String name, String shader, BindGroupLayout layout,
		GpuFormat format, int writeMask, boolean blend) {
		return RenderPipeline.builder(RenderPipelines.POST_PROCESSING_SNIPPET)
			.withLocation(Identifier.fromNamespaceAndPath(Constants.MOD_ID, "pipeline/" + name))
			.withVertexShader(Identifier.withDefaultNamespace("core/screenquad"))
			.withFragmentShader(Identifier.fromNamespaceAndPath(Constants.MOD_ID, "core/" + shader))
			.withBindGroupLayout(layout)
			.withColorTargetState(new ColorTargetState(blend
				? Optional.of(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA) : Optional.empty(), format, writeMask))
			.withCull(false);
	}
}
