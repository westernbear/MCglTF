package com.modularmods.mcgltf;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;

import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.buffers.Std140SizeCalculator;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.BlendOp;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.material.FogType;

final class ToonShaderRenderer {
	private static final int MATERIAL_UBO_SIZE = new Std140SizeCalculator()
		.putVec4().putVec4().putVec4().putVec4().putVec4().putVec4()
		.putVec4().putVec4().putVec4().putVec4().putVec4().putVec4()
		.putVec4().putVec4().putVec4().putVec4().putVec4().putVec4()
		.putVec4().get();
	private static final int DRAW_UBO_SIZE = new Std140SizeCalculator()
		.putVec4().putVec4().putVec4().putVec4().putVec4().putVec4().putMat4f().putMat4f().get();
	private static final int PROJECTION_UBO_SIZE = new Std140SizeCalculator().putMat4f().putVec4().putVec4().get();
	/** Sampler names of {@link #MATERIAL_LAYOUT}, in the order of {@link Material#textures()}. */
	private static final String[] TEXTURES = {"BaseTexture", "AlphaTexture", "ShadeTexture", "NormalTexture",
		"EmissionTexture", "MatcapTexture", "RimTexture", "OutlineWidthTexture", "LightMapTexture",
		"FaceLightMapTexture", "FaceShadowTexture", "RampTexture"};
	private static final BindGroupLayout PROJECTION_LAYOUT = BindGroupLayout.builder()
		.withUniform("ToonProjection", UniformType.UNIFORM_BUFFER)
		.build();
	private static final BindGroupLayout MATERIAL_LAYOUT = BindGroupLayout.builder()
		.withUniform("ToonStyle", UniformType.UNIFORM_BUFFER)
		.withUniform("ToonMaterial", UniformType.UNIFORM_BUFFER)
		.withUniform("ToonDraw", UniformType.UNIFORM_BUFFER)
		.withUniform("BaseTexture", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("AlphaTexture", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("ShadeTexture", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("NormalTexture", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("EmissionTexture", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("MatcapTexture", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("RimTexture", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("OutlineWidthTexture", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("LightMapTexture", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("FaceLightMapTexture", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("FaceShadowTexture", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("RampTexture", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("MinecraftLightmap", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("SceneDepth", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("SurfaceDepth", UniformType.COMBINED_IMAGE_SAMPLER)
		.build();
	private static final BindGroupLayout RIM_LAYOUT = BindGroupLayout.builder()
		.withUniform("ToonRim", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("ToonRimMask", UniformType.COMBINED_IMAGE_SAMPLER)
		.build();
	private static final BindGroupLayout RIM_MASK_LAYOUT = BindGroupLayout.builder()
		.withUniform("ToonRimParams", UniformType.COMBINED_IMAGE_SAMPLER)
		.withUniform("ToonDepth", UniformType.COMBINED_IMAGE_SAMPLER)
		.build();
	private static final BlendFunction ADDITIVE = new BlendFunction(BlendFactor.ONE, BlendFactor.ONE, BlendOp.ADD,
		BlendFactor.ZERO, BlendFactor.ONE, BlendOp.ADD);
	private static final int FLAG_NO_SHADE = 1;
	private static final int FLAG_NO_EMISSION = 1 << 1;
	private static final int FLAG_NO_MATCAP = 1 << 2;
	private static final int FLAG_NO_FACE = 1 << 3;
	private static final int FLAG_NO_NORMAL = 1 << 4;
	private static final int FLAG_NO_RIM = 1 << 5;
	private static final int FLAG_NO_ALPHA = 1 << 6;
	private static final long MATERIAL_LIFETIME_NANOS = 2_000_000_000L;
	private static final List<QueuedDraw> DRAWS = new ArrayList<>();
	private static final Map<Material, MaterialEntry> MATERIAL_ENTRIES = new IdentityHashMap<>();
	private static final Map<PipelineKey, RenderPipeline> PIPELINES = new HashMap<>();
	private static final Map<GpuFormat, RenderPipeline> RIM_PIPELINES = new HashMap<>();
	private static RenderPipeline rimMaskPipeline;
	private static final Matrix4f PROJECTION = new Matrix4f();
	private static final Matrix4f CLIP = new Matrix4f();
	private static final double LOD_OUTLINE_DISTANCE = parseDouble("celerant.toon.lodOutlineDistance", 48.0D);
	private static final double LOD_SMALL_PIXELS = parseDouble("celerant.toon.lodSmallPixels", 1.5D);

	/** What unprofiled MToon materials get: values that change nothing. */
	private static final ToonStyle.Look NEUTRAL = ToonStyle.Look.of(ToonStyle.GENSHIN);
	static volatile ToonStyle.Look look = NEUTRAL;

	private static ToonStyle.Look frameLook = NEUTRAL;
	private static GpuTexture failedColorTarget;
	private static long frameTime = Long.MIN_VALUE;
	private static long lastRenderNanos;
	private static int[] frameBounds;
	private static boolean frameHasRim;

	private ToonShaderRenderer() {
	}

	private static double parseDouble(String property, double fallback) {
		try {
			return Double.parseDouble(System.getProperty(property, Double.toString(fallback)));
		} catch (RuntimeException exception) {
			return fallback;
		}
	}

	static void captureProjection(Matrix4fc projection) {
		PROJECTION.set(projection);
	}

	/** Queues one primitive for {@link #render}; call while Minecraft prepares features, outside render passes. */
	static void queue(PoseStack.Pose pose, GpuMesh mesh, int[] triangles, float[] skinRows, float[] morphWeights,
		int packedLight, Material material, ToonShaderModel.Frame frame, float[] objectBounds) {
		beginFrame();
		Matrix4f modelView = RenderSystem.getModelViewMatrixCopy();
		Matrix4f positionTransform = new Matrix4f(modelView).mul(pose.pose());
		Matrix4f normalTransform = new Matrix4f().set(new Matrix3f(modelView).mul(pose.normal()));
		RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
		int width = Math.max(1, target.width);
		int height = Math.max(1, target.height);
		int[] projected = {0, 0, width, height};
		double distance = 0.0D;
		if (objectBounds != null) {
			Vector3f center = new Vector3f(objectBounds[0] + objectBounds[3], objectBounds[1] + objectBounds[4],
				objectBounds[2] + objectBounds[5]).mul(0.5F);
			double radius = 0.5D * Vector3f.distance(objectBounds[0], objectBounds[1], objectBounds[2],
				objectBounds[3], objectBounds[4], objectBounds[5]);
			distance = positionTransform.transformPosition(center, new Vector3f()).length();
			double pixelRadius = radius * Math.abs(PROJECTION.m11()) * height * 0.5D / Math.max(distance, 0.0001D);
			if (distance > 12.0D && pixelRadius * 2.0D < LOD_SMALL_PIXELS) {
				return;
			}
			CLIP.set(PROJECTION).mul(positionTransform);
			// Bones move vertices out of the rest pose, and the outline adds a few pixels.
			projected = ToonShaderGeometry.screenBounds(CLIP, center, radius * 1.3D, 8, width, height);
		}
		frameBounds = union(frameBounds, projected);
		MaterialEntry entry = MATERIAL_ENTRIES.computeIfAbsent(material, MaterialEntry::new);
		entry.lastFrame = frameTime;
		ToonStyle.Look style = material.profiled ? frameLook : NEUTRAL;
		boolean outline = !material.blend && material.outline && material.outlineWidth * style.outlineWidth() > 0.0F
			&& distance <= LOD_OUTLINE_DISTANCE;
		mesh.prepareIndices(triangles, false);
		if (outline) {
			mesh.prepareIndices(triangles, true);
		}
		Vector3f headForward = modelView.transformDirection(new Vector3f(frame.headForward())).normalize();
		Vector3f headRight = modelView.transformDirection(new Vector3f(frame.headRight())).normalize();
		Vector3f mainLight = modelView.transformDirection(new Vector3f(frame.mainLightDirection())).normalize();
		Vector3f dusk = frame.dusk();
		boolean cameraInWater = Minecraft.getInstance().gameRenderer.mainCamera().getFluidInCamera() == FogType.WATER;
		GpuBufferSlice uniforms = UniformArena.write(DRAW_UBO_SIZE, data -> Std140Builder.intoBuffer(data)
			.putVec4(material.doubleSided ? 1.0F : 0.0F, frame.night(), packedLight & 0xFFFF, packedLight >>> 16)
			.putVec4(headForward.x, headForward.y, headForward.z, material.profiled ? 1.0F : 0.0F)
			.putVec4(headRight.x, headRight.y, headRight.z, material.directionalFaceSdf ? 1.0F : 0.0F)
			.putVec4(mainLight.x, mainLight.y, mainLight.z, material.normalScale)
			.putVec4(dusk.x, dusk.y, dusk.z, frame.sunlight())
			.putVec4(frame.inWater() ? 1.0F : 0.0F, cameraInWater ? 1.0F : 0.0F, frame.duskAmount(), 0.0F)
			.putMat4f(positionTransform)
			.putMat4f(normalTransform));
		DRAWS.add(new QueuedDraw(mesh, triangles, entry, uniforms, mesh.writeDeform(skinRows, morphWeights),
			style, pipelineFor(material, style.style(), false),
			outline ? pipelineFor(material, style.style(), true) : null));
		// The other styles add their rim in the base pass.
		frameHasRim |= material.rimIntensity > 0.0F && style.style() == ToonStyle.GENSHIN;
	}

	/** Drops draws an earlier frame queued but never rendered; their uniforms and meshes may be gone. */
	private static void beginFrame() {
		long now = Minecraft.getInstance().getFrameTimeNs();
		if (now != frameTime) {
			frameTime = now;
			frameLook = look;
			DRAWS.clear();
			frameBounds = null;
			frameHasRim = false;
		}
	}

	private static int[] union(int[] a, int[] b) {
		return a == null ? b : new int[] {Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[2], b[2]),
			Math.max(a[3], b[3])};
	}

	private static ByteBuffer materialData(Material material) {
		ByteBuffer data = ByteBuffer.allocateDirect(MATERIAL_UBO_SIZE).order(ByteOrder.nativeOrder());
		Std140Builder.intoBuffer(data).putVec4(material.baseColor)
		.putVec4(material.shadeColor)
		.putVec4(material.emissionColor)
		.putVec4(material.rimColor)
		.putVec4(material.outlineColor1)
		.putVec4(material.outlineColor2)
		.putVec4(material.outlineColor3)
		.putVec4(material.outlineColor4)
		.putVec4(material.outlineColor5)
		.putVec4(material.blushColor)
		.putVec4(material.screenOffset)
		.putVec4(material.shadowOffset, material.shadowSmoothness, material.shadeShift, material.shadingToony)
		.putVec4(material.giEqualization, material.materialType, material.nonMetalSpecular,
			material.metalSpecular)
		.putVec4(material.specularShininess, material.emissionIntensity,
			material.metallic ? 1.0F : 0.0F, material.face ? 1.0F : 0.0F)
		.putVec4(material.rimOffset, material.rimThreshold, material.rimIntensity, material.rimPower)
		.putVec4(material.outlineWidth, material.outlineZOffset, material.outlineLightingMix,
			material.textureAlpha ? 1.0F : 0.0F)
		.putVec4(material.outlineDistanceNear, material.outlineDistanceFar, material.outlineScaleNear,
			material.outlineScaleFar)
		.putVec4(material.faceShadowStrength, material.faceShadowOffset, material.blushIntensity,
			material.legacyFaceInputs ? 1.0F : 0.0F)
		.putVec4(material.alphaCutoff, material.outlineScreenSpace ? 1.0F : 0.0F,
			material.outlineVertexAlpha ? 1.0F : 0.0F, material.backUv ? 1.0F : 0.0F);
		return data.flip();
	}

	static void render(GpuTextureView opaqueDepth) {
		beginFrame();
		if (DRAWS.isEmpty()) {
			releaseUnusedMaterials();
			return;
		}
		long started = System.nanoTime();
		try {
			Minecraft minecraft = Minecraft.getInstance();
			RenderTarget target = minecraft.gameRenderer.mainRenderTarget();
			if (target.getColorTexture() == null || target.getDepthTexture() == null) {
				return;
			}
			if (target.getColorTexture() == failedColorTarget) {
				return;
			}
			GpuFormat hdrFormat = ToonShaderPostProcess.hdrFormat();
			if (!ToonShaderPostProcess.prepare(target)) {
				return;
			}
			var encoder = RenderSystem.getDevice().createCommandEncoder();
			try {
				GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
				GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
				GpuTextureView surfaceDepthView = target.getDepthTextureView();
				GpuTextureView sceneDepthView = opaqueDepth == null || opaqueDepth.isClosed()
					? surfaceDepthView : opaqueDepth;
				int supersample = ToonShaderPostProcess.SUPERSAMPLE;
				int renderWidth = Math.max(1, target.width * supersample);
				int renderHeight = Math.max(1, target.height * supersample);
				float viewportWidth = renderWidth;
				float viewportHeight = renderHeight;
				GpuBufferSlice projectionUniform = UniformArena.write(PROJECTION_UBO_SIZE,
					data -> Std140Builder.intoBuffer(data).putMat4f(PROJECTION)
						.putVec4(viewportWidth, viewportHeight, 1.0F / viewportWidth, 1.0F / viewportHeight)
						.putVec4(supersample, target.width, target.height, 0.0F));
				GpuBufferSlice neutralUniform = styleUniform(NEUTRAL);
				GpuBufferSlice styleUniform = frameLook == NEUTRAL ? neutralUniform : styleUniform(frameLook);
				GpuTextureView lightmapView = minecraft.gameRenderer.levelLightmap();
				try (RenderPass pass = encoder.createRenderPass(
					ToonShaderPostProcess.basePassDescriptor("MCglTF ToonShader base pass"))) {
					bindShared(pass, projectionUniform, sceneDepthView, surfaceDepthView, nearest, lightmapView,
						linear);
					drawAll(pass, false, neutralUniform, styleUniform);
				}
				if (frameHasRim) {
					RenderPipeline maskPipeline = rimMaskPipeline();
					try (RenderPass pass = encoder.createRenderPass(() -> "MCglTF ToonShader rim mask",
						ToonShaderPostProcess.rimMaskView(), Optional.of(ToonShaderPostProcess.RIM_CLEAR))) {
						enableScissor(pass, frameBounds, supersample, renderWidth, renderHeight);
						pass.setPipeline(RenderSystem.getCompiledPipeline(maskPipeline));
						RenderSystem.bindDefaultUniforms(pass);
						pass.setUniform("ToonProjection", projectionUniform);
						pass.setUniform("ToonRimParams", ToonShaderPostProcess.rimParamsView(), nearest);
						pass.setUniform("ToonDepth", ToonShaderPostProcess.depthView(), nearest);
						pass.draw(3, 1, 0, 0);
					}
					RenderPipeline rimPipeline = rimPipeline(hdrFormat);
					try (RenderPass pass = encoder.createRenderPass(() -> "MCglTF ToonShader rim composite",
						ToonShaderPostProcess.colorView(), Optional.empty())) {
						enableScissor(pass, frameBounds, supersample, renderWidth, renderHeight);
						pass.setPipeline(RenderSystem.getCompiledPipeline(rimPipeline));
						RenderSystem.bindDefaultUniforms(pass);
						pass.setUniform("ToonRim", ToonShaderPostProcess.rimView(), nearest);
						pass.setUniform("ToonRimMask", ToonShaderPostProcess.rimMaskView(), linear);
						pass.draw(3, 1, 0, 0);
					}
				}
				try (RenderPass pass = encoder.createRenderPass(ToonShaderPostProcess.outlinePassDescriptor())) {
					bindShared(pass, projectionUniform, sceneDepthView, surfaceDepthView, nearest, lightmapView,
						linear);
					drawAll(pass, true, neutralUniform, styleUniform);
				}
				ToonShaderPostProcess.apply(encoder, target, frameBounds);
				ToonShaderPostProcess.applyDepth(encoder, target, frameBounds);
				failedColorTarget = null;
			} catch (RuntimeException exception) {
				failedColorTarget = target.getColorTexture();
				Constants.LOG.warn("ToonShader render failed; ShaderPack attachments were not used as Toon targets",
					exception);
			}
		} finally {
			lastRenderNanos = System.nanoTime() - started;
			DRAWS.clear();
			releaseUnusedMaterials();
		}
	}

	private static void enableScissor(RenderPass pass, int[] bounds, int scale, int targetWidth, int targetHeight) {
		if (bounds == null || bounds.length != 4) {
			return;
		}
		int x = Math.max(0, bounds[0] * scale);
		int y = Math.max(0, bounds[1] * scale);
		int right = Math.min(targetWidth, bounds[2] * scale);
		int top = Math.min(targetHeight, bounds[3] * scale);
		int width = right - x;
		int height = top - y;
		if (width > 0 && height > 0) {
			pass.enableScissor(x, y, width, height);
		}
	}

	static long lastRenderNanos() {
		return lastRenderNanos;
	}

	private static void releaseUnusedMaterials() {
		MATERIAL_ENTRIES.values().removeIf(entry -> {
			boolean unused = frameTime - entry.lastFrame > MATERIAL_LIFETIME_NANOS;
			if (unused) {
				entry.buffer.close();
			}
			return unused;
		});
	}

	private static GpuBufferSlice styleUniform(ToonStyle.Look look) {
		return UniformArena.write(ToonStyle.Look.UNIFORM_FLOATS * Float.BYTES, data -> {
			for (float value : look.uniforms()) {
				data.putFloat(value);
			}
		});
	}

	/** Binds what every draw of the frame shares; a pass keeps uniforms by name across pipelines. */
	private static void bindShared(RenderPass pass, GpuBufferSlice projectionUniform, GpuTextureView sceneDepthView,
		GpuTextureView surfaceDepthView, GpuSampler depthSampler, GpuTextureView lightmapView,
		GpuSampler lightmapSampler) {
		RenderSystem.bindDefaultUniforms(pass);
		pass.setUniform("ToonProjection", projectionUniform);
		pass.setUniform("MinecraftLightmap", lightmapView, lightmapSampler);
		pass.setUniform("SceneDepth", sceneDepthView, depthSampler);
		pass.setUniform("SurfaceDepth", surfaceDepthView, depthSampler);
	}

	/** Draws the queue in order, rebinding only what differs from the previous draw. */
	private static void drawAll(RenderPass pass, boolean outline, GpuBufferSlice neutralUniform,
		GpuBufferSlice styleUniform) {
		RenderPipeline bound = null;
		QueuedDraw previous = null;
		for (QueuedDraw draw : DRAWS) {
			RenderPipeline pipeline = outline ? draw.outlinePipeline : draw.pipeline;
			if (pipeline == null) {
				continue;
			}
			if (pipeline != bound) {
				pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline));
				bound = pipeline;
			}
			if (previous == null || draw.style != previous.style) {
				pass.setUniform("ToonStyle", draw.style == NEUTRAL ? neutralUniform : styleUniform);
			}
			if (previous == null || draw.material != previous.material) {
				pass.setUniform("ToonMaterial", draw.material.buffer);
				draw.material.bindTextures(pass, previous == null ? null : previous.material);
			}
			pass.setUniform("ToonDraw", draw.uniforms);
			// The hull keeps only its back faces, which reversed winding turns into the front faces.
			draw.mesh.draw(pass, draw.deform, draw.triangles, outline, previous == null ? null : previous.mesh);
			previous = draw;
		}
	}

	static void close() {
		DRAWS.clear();
		MATERIAL_ENTRIES.values().forEach(entry -> entry.buffer.close());
		MATERIAL_ENTRIES.clear();
		PIPELINES.clear();
		RIM_PIPELINES.clear();
		failedColorTarget = null;
		ToonShaderPostProcess.close();
	}

	private static RenderPipeline pipelineFor(Material material, ToonStyle style, boolean outline) {
		int flags = outline ? 0 : variantFlags(material);
		boolean hdr8 = ToonShaderPostProcess.hdrFormat() == GpuFormat.RGBA8_UNORM;
		return PIPELINES.computeIfAbsent(new PipelineKey(outline, outline || !material.doubleSided, material.blend,
			hdr8, flags, style), ToonShaderRenderer::buildPipeline);
	}

	private static int variantFlags(Material material) {
		int flags = 0;
		if (material.profiled) {
			flags |= FLAG_NO_SHADE;
		}
		if (material.emissionIntensity <= 0.0F) {
			flags |= FLAG_NO_EMISSION;
		}
		if (material.profiled && !material.metallic) {
			flags |= FLAG_NO_MATCAP;
		}
		if (!material.face) {
			flags |= FLAG_NO_FACE;
		}
		if (!material.mappedNormal) {
			flags |= FLAG_NO_NORMAL;
		}
		if (material.rimIntensity <= 0.0F) {
			flags |= FLAG_NO_RIM;
		}
		if (!material.textureAlpha) {
			flags |= FLAG_NO_ALPHA;
		}
		return flags;
	}

	private static RenderPipeline buildPipeline(PipelineKey key) {
		String name = "toon_shader_" + (key.outline ? "outline" : key.blend ? "blend" : "base")
			+ (key.cull ? "_cull" : "") + (key.hdr8 ? "_rgba8_" : "_") + key.style.name().toLowerCase(Locale.ROOT)
			+ "_" + Integer.toHexString(key.flags);
		GpuFormat hdrFormat = key.hdr8 ? GpuFormat.RGBA8_UNORM : GpuFormat.RGBA16_FLOAT;
		RenderPipeline.Builder builder = RenderPipeline.builder()
			.withLocation(Identifier.fromNamespaceAndPath(Constants.MOD_ID, "pipeline/" + name))
			.withVertexShader(Identifier.fromNamespaceAndPath(Constants.MOD_ID, "core/toon_shader_entity"))
			.withFragmentShader(Identifier.fromNamespaceAndPath(Constants.MOD_ID, "core/toon_shader_entity"))
			.withBindGroupLayout(BindGroupLayouts.PROJECTION)
			.withBindGroupLayout(BindGroupLayouts.LIGHTING)
			.withBindGroupLayout(BindGroupLayouts.GLOBALS)
			.withBindGroupLayout(PROJECTION_LAYOUT)
			.withBindGroupLayout(MATERIAL_LAYOUT)
			.withBindGroupLayout(GpuMesh.LAYOUT)
			.withVertexBinding(0, GpuMesh.FORMAT)
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
			.withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, !key.blend,
				0.0F, key.outline ? -128.0F : 128.0F))
			.withCull(key.cull);
		if (key.outline) {
			builder.withShaderDefine("TOON_SHADER_OUTLINE");
			builder.withColorTargetState(0,
				new ColorTargetState(Optional.empty(), hdrFormat, ColorTargetState.WRITE_ALL));
		} else {
			builder.withColorTargetState(0, new ColorTargetState(
				key.blend ? Optional.of(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA) : Optional.empty(),
				hdrFormat, ColorTargetState.WRITE_ALL));
			builder.withColorTargetState(1, new ColorTargetState(Optional.empty(),
				ToonShaderPostProcess.RIM_FORMAT, ColorTargetState.WRITE_ALL));
			builder.withColorTargetState(2, new ColorTargetState(Optional.empty(),
				ToonShaderPostProcess.RIM_PARAMS_FORMAT, ColorTargetState.WRITE_ALL));
		}
		int flags = key.flags;
		if ((flags & FLAG_NO_SHADE) != 0) {
			builder.withShaderDefine("TOON_NO_SHADE");
		}
		if ((flags & FLAG_NO_EMISSION) != 0) {
			builder.withShaderDefine("TOON_NO_EMISSION");
		}
		if ((flags & FLAG_NO_MATCAP) != 0) {
			builder.withShaderDefine("TOON_NO_MATCAP");
		}
		if ((flags & FLAG_NO_FACE) != 0) {
			builder.withShaderDefine("TOON_NO_FACE");
		}
		if ((flags & FLAG_NO_NORMAL) != 0) {
			builder.withShaderDefine("TOON_NO_NORMAL");
		}
		if ((flags & FLAG_NO_RIM) != 0) {
			builder.withShaderDefine("TOON_NO_RIM");
		}
		if ((flags & FLAG_NO_ALPHA) != 0) {
			builder.withShaderDefine("TOON_NO_ALPHA");
		}
		if (key.style.define != null) {
			builder.withShaderDefine(key.style.define);
		}
		return builder.build();
	}

	private static RenderPipeline rimPipeline(GpuFormat hdrFormat) {
		RenderPipeline pipeline = RIM_PIPELINES.get(hdrFormat);
		if (pipeline == null) {
			String name = "toon_rim_composite_" + hdrFormat.name().toLowerCase(Locale.ROOT);
			pipeline = RenderPipeline.builder(RenderPipelines.POST_PROCESSING_SNIPPET)
				.withLocation(Identifier.fromNamespaceAndPath(Constants.MOD_ID, "pipeline/" + name))
				.withVertexShader(Identifier.withDefaultNamespace("core/screenquad"))
				.withFragmentShader(Identifier.fromNamespaceAndPath(Constants.MOD_ID, "core/toon_rim_composite"))
				.withBindGroupLayout(RIM_LAYOUT)
				.withColorTargetState(new ColorTargetState(Optional.of(ADDITIVE), hdrFormat,
					ColorTargetState.WRITE_ALL))
				.withCull(false)
				.build();
			RIM_PIPELINES.put(hdrFormat, pipeline);
		}
		return pipeline;
	}

	private static RenderPipeline rimMaskPipeline() {
		if (rimMaskPipeline == null) {
			rimMaskPipeline = RenderPipeline.builder(RenderPipelines.POST_PROCESSING_SNIPPET)
				.withLocation(Identifier.fromNamespaceAndPath(Constants.MOD_ID, "pipeline/toon_rim_mask"))
				.withVertexShader(Identifier.withDefaultNamespace("core/screenquad"))
				.withFragmentShader(Identifier.fromNamespaceAndPath(Constants.MOD_ID, "core/toon_rim_mask"))
				.withBindGroupLayout(RIM_MASK_LAYOUT)
				.withBindGroupLayout(PROJECTION_LAYOUT)
				.withColorTargetState(new ColorTargetState(Optional.empty(), ToonShaderPostProcess.RIM_MASK_FORMAT,
					ColorTargetState.WRITE_ALL))
				.withCull(false)
				.build();
		}
		return rimMaskPipeline;
	}

	private static final class MaterialEntry {
		private final GpuBuffer buffer;
		private final Identifier[] identifiers;
		private final GpuTextureView[] views = new GpuTextureView[TEXTURES.length];
		private final GpuSampler[] samplers = new GpuSampler[TEXTURES.length];
		private long lastFrame;

		private MaterialEntry(Material material) {
			identifiers = material.textures();
			buffer = RenderSystem.getDevice().createBuffer(() -> "MCglTF ToonShader material",
				GpuBuffer.USAGE_UNIFORM, materialData(material));
		}

		private void bindTextures(RenderPass pass, MaterialEntry bound) {
			for (int i = 0; i < TEXTURES.length; i++) {
				if (views[i] == null || views[i].isClosed()) {
					AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(identifiers[i]);
					views[i] = texture.getTextureView();
					samplers[i] = texture.getSampler();
				}
				if (bound == null || bound.views[i] != views[i] || bound.samplers[i] != samplers[i]) {
					pass.setUniform(TEXTURES[i], views[i], samplers[i]);
				}
			}
		}
	}

	private record PipelineKey(boolean outline, boolean cull, boolean blend, boolean hdr8, int flags, ToonStyle style) {
	}

	record Material(Identifier baseTexture, Identifier alphaTexture, Identifier shadeTexture,
		Identifier normalTexture, Identifier emissionTexture, Identifier matcapTexture, Identifier rimTexture,
		Identifier outlineWidthTexture, Identifier lightMapTexture, Identifier faceLightMapTexture,
		Identifier faceShadowTexture,
		Identifier rampTexture, Vector4f baseColor, Vector4f shadeColor, Vector4f emissionColor, Vector4f rimColor,
		Vector4f outlineColor1, Vector4f outlineColor2, Vector4f outlineColor3,
		Vector4f outlineColor4, Vector4f outlineColor5, Vector4f blushColor, Vector4f screenOffset,
		float shadeShift, float shadingToony,
		float shadowOffset, float shadowSmoothness, float giEqualization, float materialType,
		float nonMetalSpecular, float metalSpecular,
		float specularShininess, float emissionIntensity, float rimOffset, float rimThreshold,
		float rimIntensity, float rimPower, float outlineWidth, float outlineDistanceNear,
		float outlineDistanceFar, float outlineScaleNear, float outlineScaleFar,
		float outlineZOffset, float outlineLightingMix,
		float faceShadowStrength, float faceShadowOffset, float blushIntensity, float alphaCutoff, float normalScale,
		boolean face, boolean metallic, boolean outline, boolean outlineScreenSpace, boolean outlineVertexAlpha,
		boolean backUv, boolean directionalFaceSdf, boolean legacyFaceInputs, boolean textureAlpha, boolean blend,
		boolean doubleSided, boolean profiled, boolean mappedNormal) {
		private Identifier[] textures() {
			return new Identifier[] {baseTexture, alphaTexture, shadeTexture, normalTexture, emissionTexture,
				matcapTexture, rimTexture, outlineWidthTexture, lightMapTexture, faceLightMapTexture,
				faceShadowTexture, rampTexture};
		}
	}

	private record QueuedDraw(GpuMesh mesh, int[] triangles, MaterialEntry material, GpuBufferSlice uniforms,
		GpuBufferSlice deform, ToonStyle.Look style, RenderPipeline pipeline, RenderPipeline outlinePipeline) {
	}
}
