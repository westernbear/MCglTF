package com.modularmods.mcgltf;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;

import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.buffers.Std140SizeCalculator;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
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
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.vertex.VertexFormat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.DynamicGpuDataStorage;
import net.minecraft.client.renderer.DynamicGpuDataStorageMapped;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;

final class ToonShaderRenderer {
	private static final int MAX_SKIN_JOINTS = ToonShaderGeometry.MAX_SKIN_JOINTS;
	private static final int MATERIAL_UBO_SIZE = new Std140SizeCalculator()
		.putVec4().putVec4().putVec4().putVec4().putVec4().putVec4()
		.putVec4().putVec4().putVec4().putVec4().putVec4().putVec4()
		.putVec4().putVec4().putVec4().putVec4().putVec4().putVec4()
		.putVec4().get();
	private static final int DRAW_UBO_SIZE = new Std140SizeCalculator()
		.putVec4().putVec4().putVec4().putVec4().putVec4().putMat4f().putMat4f().get();
	private static final int SKIN_UBO_SIZE = MAX_SKIN_JOINTS * 64;
	private static final int PROJECTION_UBO_SIZE = new Std140SizeCalculator().putMat4f().putVec4().get();
	private static final Matrix4f ZERO_MATRIX = new Matrix4f().zero();
	private static final VertexFormat VERTEX_FORMAT = VertexFormat.builder(0)
		.addAttribute("Position", GpuFormat.RGB32_FLOAT)
		.addAttribute("Color", GpuFormat.RGBA8_UNORM)
		.addAttribute("UV0", GpuFormat.RG32_FLOAT)
		.addAttribute("UV2", GpuFormat.RG16_SINT)
		.addAttribute("UV1", GpuFormat.RG16_SINT)
		.addAttribute("Normal", GpuFormat.RGBA8_SNORM)
		.addAttribute("LineWidth", GpuFormat.R32_UINT)
		.build();
	private static final BindGroupLayout PROJECTION_LAYOUT = BindGroupLayout.builder()
		.withUniform("ToonProjection", UniformType.UNIFORM_BUFFER)
		.build();
	private static final BindGroupLayout MATERIAL_LAYOUT = BindGroupLayout.builder()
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
		.build();
	private static final BindGroupLayout SKIN_LAYOUT = BindGroupLayout.builder()
		.withUniform("ToonSkin", UniformType.UNIFORM_BUFFER)
		.withUniform("SkinData", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT)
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
	private static final int FLAG_NO_VERTEX_LIGHTMAP = 1 << 7;
	private static final StagedVertexBuffer BUFFER = new StagedVertexBuffer(() -> "MCglTF ToonShader", 1024 * 1024);
	private static final DynamicGpuDataStorage<DrawUniform> DRAW_UNIFORMS =
		new DynamicGpuDataStorageMapped<>("MCglTF ToonShader draw", DRAW_UBO_SIZE, GpuBuffer.USAGE_UNIFORM, 128);
	private static final DynamicGpuDataStorage<SkinUniform> SKIN_UNIFORMS =
		new DynamicGpuDataStorageMapped<>("MCglTF ToonShader skin", SKIN_UBO_SIZE, GpuBuffer.USAGE_UNIFORM, 64);
	private static final DynamicGpuDataStorage<ProjectionUniform> PROJECTION_UNIFORMS =
		new DynamicGpuDataStorageMapped<>("MCglTF ToonShader projection", PROJECTION_UBO_SIZE, GpuBuffer.USAGE_UNIFORM, 1);
	private static final List<QueuedDraw> DRAWS = new ArrayList<>();
	private static final Map<int[], IndexEntry> INDEX_BUFFERS = new IdentityHashMap<>();
	private static final Set<int[]> USED_INDICES = Collections.newSetFromMap(new IdentityHashMap<>());
	private static final Map<ResidentKey, ResidentEntry> RESIDENT_VERTEX_BUFFERS = new HashMap<>();
	private static final Set<ResidentKey> USED_RESIDENT = new HashSet<>();
	private static final Map<Material, MaterialEntry> MATERIAL_ENTRIES = new IdentityHashMap<>();
	private static final Set<Material> USED_MATERIALS = Collections.newSetFromMap(new IdentityHashMap<>());
	private static final Map<SkinBufferKey, SkinBufferEntry> SKIN_BUFFERS = new HashMap<>();
	private static final Set<SkinBufferKey> USED_SKIN_BUFFERS = new HashSet<>();
	private static final Map<Object, GpuBufferSlice> FRAME_SKIN_SLICES = new IdentityHashMap<>();
	private static final Map<PipelineKey, RenderPipeline> PIPELINES = new HashMap<>();
	private static final Map<GpuFormat, RenderPipeline> RIM_PIPELINES = new HashMap<>();
	private static RenderPipeline rimMaskPipeline;
	private static final Matrix4f PROJECTION = new Matrix4f();
	private static final Matrix4f CLIP = new Matrix4f();
	private static final Vector4f PROJECTION_SCRATCH = new Vector4f();
	private static final double LOD_OUTLINE_DISTANCE = parseDouble("celerant.toon.lodOutlineDistance", 48.0D);
	private static final double LOD_SMALL_PIXELS = parseDouble("celerant.toon.lodSmallPixels", 1.5D);

	private static GpuTexture failedColorTarget;
	private static GpuBuffer dummySkinUniform;
	private static SkinBufferEntry dummySkinBuffer;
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

	static void queue(PoseStack.Pose pose, float[] positions, float[] normals, float[] tangents,
		float[] smoothNormals, float[] texcoords, float[] backTexcoords, int[] vertexColors, int[] indices,
		int packedLight, Material material, ToonShaderModel.Frame frame, Object geometryKey, boolean allowResident,
		Matrix4f[] skinMatrices, Object skinKey, int[] skinJoints, float[] skinWeights, int skinInfluences,
		int skinJointCount, float[] objectBounds) {
		long currentFrame = Minecraft.getInstance().getFrameTimeNs();
		if (currentFrame != frameTime) {
			if (!DRAWS.isEmpty()) {
				BUFFER.endFrame();
				DRAWS.clear();
			}
			USED_INDICES.clear();
			USED_RESIDENT.clear();
			USED_MATERIALS.clear();
			USED_SKIN_BUFFERS.clear();
			FRAME_SKIN_SLICES.clear();
			frameBounds = null;
			frameHasRim = false;
			frameTime = currentFrame;
		}
		Matrix4f modelView = RenderSystem.getModelViewMatrixCopy();
		Matrix4f positionTransform = new Matrix4f(modelView).mul(pose.pose());
		Matrix4f normalTransform = new Matrix4f().set(new Matrix3f(modelView).mul(pose.normal()));
		int[] projected = null;
		double distance = 0.0D;
		if (objectBounds != null) {
			double cx = (objectBounds[0] + objectBounds[3]) * 0.5D;
			double cy = (objectBounds[1] + objectBounds[4]) * 0.5D;
			double cz = (objectBounds[2] + objectBounds[5]) * 0.5D;
			Vector3f viewCenter = positionTransform.transformPosition(new Vector3f((float) cx, (float) cy, (float) cz));
			distance = Math.sqrt(viewCenter.x * viewCenter.x + viewCenter.y * viewCenter.y
				+ viewCenter.z * viewCenter.z);
			double dx = objectBounds[3] - objectBounds[0];
			double dy = objectBounds[4] - objectBounds[1];
			double dz = objectBounds[5] - objectBounds[2];
			double radius = 0.5D * Math.sqrt(dx * dx + dy * dy + dz * dz);
			RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
			int width = Math.max(1, target.width);
			int height = Math.max(1, target.height);
			double pixelRadius = radius * Math.abs(PROJECTION.m11()) * height * 0.5D
				/ Math.max(distance, 0.0001D);
			if (distance > 12.0D && pixelRadius * 2.0D < LOD_SMALL_PIXELS) {
				return;
			}
			CLIP.set(PROJECTION).mul(positionTransform);
			PROJECTION_SCRATCH.set((float) cx, (float) cy, (float) cz, 1.0F).mul(CLIP);
			if (PROJECTION_SCRATCH.w > 0.0001F) {
				double ndcX = PROJECTION_SCRATCH.x / PROJECTION_SCRATCH.w;
				double ndcY = PROJECTION_SCRATCH.y / PROJECTION_SCRATCH.w;
				double centerX = (ndcX * 0.5D + 0.5D) * width;
				double centerY = (ndcY * 0.5D + 0.5D) * height;
				double extent = pixelRadius * 1.3D + 8.0D;
				projected = new int[] {
					(int) Math.floor(centerX - extent), (int) Math.floor(centerY - extent),
					(int) Math.ceil(centerX + extent), (int) Math.ceil(centerY + extent)
				};
				frameBounds = unionBounds(frameBounds, projected);
			} else {
				frameBounds = null;
			}
		}
		MaterialEntry materialEntry = materialEntry(material);
		materialEntry.lastFrame = currentFrame;
		USED_MATERIALS.add(material);
		GpuBufferSlice skinUniformSlice;
		GpuBufferSlice skinDataSlice;
		int gpuSkin = 0;
		int jointCount = 0;
		if (skinMatrices != null && skinKey != null && skinJoints != null && skinWeights != null
			&& skinInfluences > 0 && skinJointCount > 0 && skinJointCount <= MAX_SKIN_JOINTS) {
			SkinBufferKey skinBufferKey = new SkinBufferKey(skinJoints, skinWeights, skinInfluences,
				positions.length / 3);
			SkinBufferEntry skinBuffer = SKIN_BUFFERS.get(skinBufferKey);
			if (skinBuffer == null) {
				Boolean skipExtension = IrisImmediateState.skipExtensionGet();
				try {
					IrisImmediateState.skipExtensionSet(true);
					skinBuffer = createSkinBuffer(skinJoints, skinWeights, skinInfluences, positions.length / 3,
						currentFrame);
				} finally {
					IrisImmediateState.skipExtensionSet(skipExtension);
				}
				SKIN_BUFFERS.put(skinBufferKey, skinBuffer);
			}
			skinBuffer.lastFrame = currentFrame;
			USED_SKIN_BUFFERS.add(skinBufferKey);
			skinDataSlice = skinBuffer.slice;
			skinUniformSlice = FRAME_SKIN_SLICES.get(skinKey);
			if (skinUniformSlice == null) {
				skinUniformSlice = SKIN_UNIFORMS.writeData(new SkinUniform(skinMatrices));
				FRAME_SKIN_SLICES.put(skinKey, skinUniformSlice);
			}
			gpuSkin = 1;
			jointCount = skinJointCount;
		} else {
			skinDataSlice = dummySkinBuffer().slice;
			skinUniformSlice = dummySkinUniform();
		}
		StagedVertexBuffer.Draw base = null;
		GpuBufferSlice residentVertexBuffer = null;
		if (allowResident && geometryKey != null) {
			ResidentKey key = new ResidentKey(geometryKey, indices);
			ResidentEntry resident = RESIDENT_VERTEX_BUFFERS.get(key);
			if (resident == null) {
				Boolean skipExtension = IrisImmediateState.skipExtensionGet();
				try {
					IrisImmediateState.skipExtensionSet(true);
					resident = createResidentVertexBuffer(positions, normals, tangents, smoothNormals,
						texcoords, backTexcoords, vertexColors);
				} finally {
					IrisImmediateState.skipExtensionSet(skipExtension);
				}
				RESIDENT_VERTEX_BUFFERS.put(key, resident);
			}
			resident.lastFrame = currentFrame;
			USED_RESIDENT.add(key);
			residentVertexBuffer = resident.slice;
		} else {
			base = BUFFER.appendDraw(VERTEX_FORMAT, PrimitiveTopology.TRIANGLES);
			Boolean skipExtension = IrisImmediateState.skipExtensionGet();
			try {
				IrisImmediateState.skipExtensionSet(true);
				emit(BUFFER.getVertexBuilder(base), positions, normals, tangents, smoothNormals,
					texcoords, backTexcoords, vertexColors);
			} finally {
				IrisImmediateState.skipExtensionSet(skipExtension);
			}
		}
		GpuBuffer indexBuffer = indexBuffer(indices);
		int indexCount = indices.length;
		ToonShaderModel.Frame viewFrame = new ToonShaderModel.Frame(
			modelView.transformDirection(new Vector3f(frame.headForward())).normalize(),
			modelView.transformDirection(new Vector3f(frame.headRight())).normalize(),
			modelView.transformDirection(new Vector3f(frame.mainLightDirection())).normalize(), frame.night());
		RenderPipeline basePipeline = pipelineFor(material, false, material.doubleSided, !material.blend,
			material.blend);
		int vertexCount = positions.length / 3;
		DRAWS.add(new QueuedDraw(false, base, residentVertexBuffer, indexBuffer, indexCount, vertexCount,
			basePipeline, material, materialEntry, viewFrame, packedLight, positionTransform, normalTransform,
			skinUniformSlice, skinDataSlice, gpuSkin, jointCount));
		if (material.rimIntensity > 0.0F) {
			frameHasRim = true;
		}
		if (!material.blend && material.outline && material.outlineWidth > 0.0F
			&& distance <= LOD_OUTLINE_DISTANCE) {
			RenderPipeline outlinePipeline = pipelineFor(material, true, false, true, false);
			DRAWS.add(new QueuedDraw(true, base, residentVertexBuffer, indexBuffer, indexCount, vertexCount,
				outlinePipeline, material, materialEntry, viewFrame, packedLight, positionTransform, normalTransform,
				skinUniformSlice, skinDataSlice, gpuSkin, jointCount));
		}
	}

	private static int[] unionBounds(int[] a, int[] b) {
		if (b == null) {
			return a;
		}
		RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
		int width = Math.max(1, target.width);
		int height = Math.max(1, target.height);
		int bx0 = Math.max(0, b[0]);
		int by0 = Math.max(0, b[1]);
		int bx1 = Math.min(width, b[2]);
		int by1 = Math.min(height, b[3]);
		if (a == null) {
			return new int[] {bx0, by0, bx1, by1};
		}
		return new int[] {Math.min(a[0], bx0), Math.min(a[1], by0), Math.max(a[2], bx1), Math.max(a[3], by1)};
	}

	private static SkinBufferEntry createSkinBuffer(int[] joints, float[] weights, int influences,
		int vertexCount, long currentFrame) {
		ByteBuffer data = ByteBuffer.allocateDirect(vertexCount * 2 * 4 * Float.BYTES)
			.order(ByteOrder.nativeOrder());
		for (int vertex = 0; vertex < vertexCount; vertex++) {
			for (int i = 0; i < 4; i++) {
				data.putFloat(i < influences ? joints[vertex * influences + i] : 0);
			}
			for (int i = 0; i < 4; i++) {
				data.putFloat(i < influences ? weights[vertex * influences + i] : 0.0F);
			}
		}
		data.flip();
		GpuBuffer buffer = RenderSystem.getDevice().createBuffer(
			() -> "MCglTF ToonShader skin data", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, data);
		return new SkinBufferEntry(buffer, buffer.slice(), currentFrame);
	}

	private static SkinBufferEntry dummySkinBuffer() {
		if (dummySkinBuffer == null) {
			ByteBuffer data = ByteBuffer.allocateDirect(2 * 4 * Float.BYTES).order(ByteOrder.nativeOrder());
			GpuBuffer buffer = RenderSystem.getDevice().createBuffer(
				() -> "MCglTF ToonShader dummy skin data", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, data);
			dummySkinBuffer = new SkinBufferEntry(buffer, buffer.slice(), 0L);
		}
		return dummySkinBuffer;
	}

	private static GpuBufferSlice dummySkinUniform() {
		if (dummySkinUniform == null) {
			ByteBuffer data = ByteBuffer.allocateDirect(SKIN_UBO_SIZE).order(ByteOrder.nativeOrder());
			dummySkinUniform = RenderSystem.getDevice().createBuffer(
				() -> "MCglTF ToonShader dummy skin", GpuBuffer.USAGE_UNIFORM, data);
		}
		return dummySkinUniform.slice();
	}

	private static MaterialEntry materialEntry(Material material) {
		MaterialEntry entry = MATERIAL_ENTRIES.get(material);
		if (entry == null) {
			ByteBuffer data = ByteBuffer.allocateDirect(MATERIAL_UBO_SIZE).order(ByteOrder.nativeOrder());
			Std140Builder builder = Std140Builder.intoBuffer(data);
			builder.putVec4(material.baseColor)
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
			data.flip();
			GpuBuffer buffer = RenderSystem.getDevice().createBuffer(
				() -> "MCglTF ToonShader material", GpuBuffer.USAGE_UNIFORM, data);
			entry = new MaterialEntry(material, buffer);
			MATERIAL_ENTRIES.put(material, entry);
		}
		return entry;
	}

	private static ResidentEntry createResidentVertexBuffer(float[] positions, float[] normals, float[] tangents,
		float[] smoothNormals, float[] texcoords, float[] backTexcoords, int[] vertexColors) {
		int vertexCount = positions.length / 3;
		int bytes = Math.max(1, vertexCount) * VERTEX_FORMAT.getVertexSize();
		GpuBuffer buffer;
		try (ByteBufferBuilder byteBuffer = new ByteBufferBuilder(bytes)) {
			BufferBuilder builder = new BufferBuilder(byteBuffer, PrimitiveTopology.TRIANGLES, VERTEX_FORMAT);
			emit(builder, positions, normals, tangents, smoothNormals, texcoords, backTexcoords, vertexColors);
			MeshData mesh = builder.build();
			if (mesh == null) {
				throw new IllegalStateException("Static toon vertex emission produced no vertices");
			}
			try (mesh) {
				buffer = RenderSystem.getDevice().createBuffer(
					() -> "MCglTF ToonShader static vertices", GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
			}
		}
		return new ResidentEntry(buffer, buffer.slice(), frameTime);
	}

	static void render() {
		if (DRAWS.isEmpty()) {
			releaseUnusedIndexBuffers();
			releaseUnusedResidentBuffers();
			releaseUnusedSkinBuffers();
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
				BUFFER.upload();
				GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
				GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
				GpuTextureView sceneDepthView = target.getDepthTextureView();
				float viewportWidth = Math.max(1.0F, target.width);
				float viewportHeight = Math.max(1.0F, target.height);
				var projectionUniform = PROJECTION_UNIFORMS.writeData(new ProjectionUniform(PROJECTION,
					new Vector4f(viewportWidth, viewportHeight, 1.0F / viewportWidth, 1.0F / viewportHeight)));
				GpuTextureView lightmapView = minecraft.gameRenderer.levelLightmap();
				try (RenderPass pass = encoder.createRenderPass(
					ToonShaderPostProcess.basePassDescriptor("MCglTF ToonShader base pass"))) {
					for (QueuedDraw draw : DRAWS) {
						if (draw.outline) {
							continue;
						}
						draw(pass, draw, projectionUniform, sceneDepthView, nearest, lightmapView, linear);
					}
				}
				if (frameHasRim && frameBounds != null) {
					RenderPipeline maskPipeline = rimMaskPipeline();
					try (RenderPass pass = encoder.createRenderPass(() -> "MCglTF ToonShader rim mask",
						ToonShaderPostProcess.rimMaskView(), Optional.of(ToonShaderPostProcess.RIM_CLEAR))) {
						enableScissorHalf(pass, frameBounds);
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
						enableScissor(pass, frameBounds);
						pass.setPipeline(RenderSystem.getCompiledPipeline(rimPipeline));
						RenderSystem.bindDefaultUniforms(pass);
						pass.setUniform("ToonRim", ToonShaderPostProcess.rimView(), nearest);
						pass.setUniform("ToonRimMask", ToonShaderPostProcess.rimMaskView(), linear);
						pass.draw(3, 1, 0, 0);
					}
				}
				try (RenderPass pass = encoder.createRenderPass(ToonShaderPostProcess.outlinePassDescriptor())) {
					for (QueuedDraw draw : DRAWS) {
						if (!draw.outline) {
							continue;
						}
						draw(pass, draw, projectionUniform, sceneDepthView, nearest, lightmapView, linear);
					}
				}
				ToonShaderPostProcess.apply(encoder, target, frameBounds);
				failedColorTarget = null;
			} catch (RuntimeException exception) {
				failedColorTarget = target.getColorTexture();
				Constants.LOG.warn("ToonShader render failed; ShaderPack attachments were not used as Toon targets",
					exception);
			}
		} finally {
			lastRenderNanos = System.nanoTime() - started;
			DRAWS.clear();
			BUFFER.endFrame();
			DRAW_UNIFORMS.endFrame();
			SKIN_UNIFORMS.endFrame();
			PROJECTION_UNIFORMS.endFrame();
			FRAME_SKIN_SLICES.clear();
			releaseUnusedIndexBuffers();
			releaseUnusedResidentBuffers();
			releaseUnusedSkinBuffers();
			releaseUnusedMaterials();
		}
	}

	private static void enableScissor(RenderPass pass, int[] bounds) {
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

	private static void enableScissorHalf(RenderPass pass, int[] bounds) {
		if (bounds == null || bounds.length != 4) {
			return;
		}
		RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
		int halfWidth = Math.max(1, (target.width + 1) / 2);
		int halfHeight = Math.max(1, (target.height + 1) / 2);
		int x = Math.max(0, bounds[0] / 2);
		int y = Math.max(0, bounds[1] / 2);
		int right = Math.min(halfWidth, (bounds[2] + 1) / 2);
		int top = Math.min(halfHeight, (bounds[3] + 1) / 2);
		int width = right - x;
		int height = top - y;
		if (width > 0 && height > 0) {
			pass.enableScissor(x, y, width, height);
		}
	}

	static long lastRenderNanos() {
		return lastRenderNanos;
	}

	private static GpuBuffer indexBuffer(int[] indices) {
		USED_INDICES.add(indices);
		IndexEntry cached = INDEX_BUFFERS.get(indices);
		if (cached != null) {
			cached.lastFrame = frameTime;
			return cached.buffer;
		}
		ByteBuffer data = ByteBuffer.allocateDirect(indices.length * Integer.BYTES)
			.order(ByteOrder.nativeOrder());
		data.asIntBuffer().put(indices);
		GpuBuffer created = RenderSystem.getDevice().createBuffer(
			() -> "MCglTF ToonShader indices", GpuBuffer.USAGE_INDEX, data);
		INDEX_BUFFERS.put(indices, new IndexEntry(created, frameTime));
		return created;
	}

	private static void releaseUnusedIndexBuffers() {
		// Keep stale buffers for a couple of seconds so a command buffer still in flight is safe.
		Iterator<Map.Entry<int[], IndexEntry>> iterator = INDEX_BUFFERS.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<int[], IndexEntry> entry = iterator.next();
			IndexEntry value = entry.getValue();
			if (!USED_INDICES.contains(entry.getKey()) && frameTime - value.lastFrame > 2_000_000_000L) {
				value.buffer.close();
				iterator.remove();
			}
		}
	}

	private static void releaseUnusedResidentBuffers() {
		Iterator<Map.Entry<ResidentKey, ResidentEntry>> iterator = RESIDENT_VERTEX_BUFFERS.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<ResidentKey, ResidentEntry> entry = iterator.next();
			ResidentEntry value = entry.getValue();
			if (!USED_RESIDENT.contains(entry.getKey()) && frameTime - value.lastFrame > 2_000_000_000L) {
				value.buffer.close();
				iterator.remove();
			}
		}
	}

	private static void releaseUnusedSkinBuffers() {
		Iterator<Map.Entry<SkinBufferKey, SkinBufferEntry>> iterator = SKIN_BUFFERS.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<SkinBufferKey, SkinBufferEntry> entry = iterator.next();
			SkinBufferEntry value = entry.getValue();
			if (!USED_SKIN_BUFFERS.contains(entry.getKey()) && frameTime - value.lastFrame > 2_000_000_000L) {
				value.buffer.close();
				iterator.remove();
			}
		}
	}

	private static void releaseUnusedMaterials() {
		Iterator<Map.Entry<Material, MaterialEntry>> iterator = MATERIAL_ENTRIES.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<Material, MaterialEntry> entry = iterator.next();
			MaterialEntry value = entry.getValue();
			if (!USED_MATERIALS.contains(entry.getKey()) && frameTime - value.lastFrame > 2_000_000_000L) {
				value.buffer.close();
				iterator.remove();
			}
		}
	}

	private static void draw(RenderPass pass, QueuedDraw draw, GpuBufferSlice projectionUniform,
		GpuTextureView sceneDepthView, GpuSampler sceneDepthSampler, GpuTextureView lightmapView,
		GpuSampler lightmapSampler) {
		GpuBufferSlice vertexBuffer;
		int baseVertex;
		if (draw.residentVertexBuffer != null) {
			vertexBuffer = draw.residentVertexBuffer;
			baseVertex = 0;
		} else {
			StagedVertexBuffer.ExecuteInfo info = BUFFER.getExecuteInfo(draw.stagedDraw);
			if (info == null) {
				return;
			}
			vertexBuffer = info.vertexBuffer().slice();
			baseVertex = info.baseVertex();
		}
		pass.setPipeline(RenderSystem.getCompiledPipeline(draw.pipeline));
		RenderSystem.bindDefaultUniforms(pass);
		pass.setUniform("ToonProjection", projectionUniform);
		pass.setUniform("ToonMaterial", draw.materialEntry.buffer);
		pass.setUniform("ToonDraw", DRAW_UNIFORMS.writeData(new DrawUniform(draw.material, draw.frame,
			draw.packedLight, baseVertex, draw.vertexCount, draw.skinJointCount, draw.gpuSkin != 0,
			draw.positionTransform, draw.normalTransform)));
		pass.setUniform("ToonSkin", draw.skinUniform);
		pass.setUniform("SkinData", draw.skinData);
		bindMaterial(pass, draw.materialEntry);
		pass.setUniform("MinecraftLightmap", lightmapView, lightmapSampler);
		pass.setUniform("SceneDepth", sceneDepthView, sceneDepthSampler);
		pass.setVertexBuffer(0, vertexBuffer);
		pass.setIndexBuffer(draw.indexBuffer, IndexType.INT);
		pass.drawIndexed(draw.indexCount, 1, 0, baseVertex, 0);
	}

	static void close() {
		DRAWS.clear();
		INDEX_BUFFERS.values().forEach(entry -> entry.buffer.close());
		INDEX_BUFFERS.clear();
		USED_INDICES.clear();
		RESIDENT_VERTEX_BUFFERS.values().forEach(entry -> entry.buffer.close());
		RESIDENT_VERTEX_BUFFERS.clear();
		USED_RESIDENT.clear();
		MATERIAL_ENTRIES.values().forEach(entry -> entry.buffer.close());
		MATERIAL_ENTRIES.clear();
		USED_MATERIALS.clear();
		SKIN_BUFFERS.values().forEach(entry -> entry.buffer.close());
		SKIN_BUFFERS.clear();
		USED_SKIN_BUFFERS.clear();
		if (dummySkinBuffer != null) {
			dummySkinBuffer.buffer.close();
			dummySkinBuffer = null;
		}
		if (dummySkinUniform != null) {
			dummySkinUniform.close();
			dummySkinUniform = null;
		}
		BUFFER.close();
		DRAW_UNIFORMS.close();
		SKIN_UNIFORMS.close();
		PROJECTION_UNIFORMS.close();
		PIPELINES.clear();
		RIM_PIPELINES.clear();
		failedColorTarget = null;
		ToonShaderPostProcess.close();
	}

	private static void bindMaterial(RenderPass pass, MaterialEntry entry) {
		Material material = entry.material;
		bind(pass, entry, "BaseTexture", material.baseTexture);
		bind(pass, entry, "AlphaTexture", material.alphaTexture);
		bind(pass, entry, "ShadeTexture", material.shadeTexture);
		bind(pass, entry, "NormalTexture", material.normalTexture);
		bind(pass, entry, "EmissionTexture", material.emissionTexture);
		bind(pass, entry, "MatcapTexture", material.matcapTexture);
		bind(pass, entry, "RimTexture", material.rimTexture);
		bind(pass, entry, "OutlineWidthTexture", material.outlineWidthTexture);
		bind(pass, entry, "LightMapTexture", material.lightMapTexture);
		bind(pass, entry, "FaceLightMapTexture", material.faceLightMapTexture);
		bind(pass, entry, "FaceShadowTexture", material.faceShadowTexture);
		bind(pass, entry, "RampTexture", material.rampTexture);
	}

	private static void bind(RenderPass pass, MaterialEntry entry, String name, Identifier identifier) {
		BoundTexture bound = entry.bindings.get(name);
		if (bound == null || !bound.identifier.equals(identifier) || bound.view.isClosed()) {
			AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(identifier);
			bound = new BoundTexture(identifier, texture.getTextureView(), texture.getSampler());
			entry.bindings.put(name, bound);
		}
		pass.setUniform(name, bound.view, bound.sampler);
	}

	private static RenderPipeline pipelineFor(Material material, boolean outline, boolean doubleSided,
		boolean writeDepth, boolean blend) {
		int flags = variantFlags(material);
		if (outline) {
			flags &= FLAG_NO_VERTEX_LIGHTMAP;
		}
		boolean hdr8 = ToonShaderPostProcess.hdrFormat() == GpuFormat.RGBA8_UNORM;
		// The outline pass draws the inverted hull's back faces and discards the
		// front faces in the fragment shader, so it must not back-face cull.
		boolean cull = !outline && !doubleSided;
		PipelineKey key = new PipelineKey(outline, cull, writeDepth, blend, hdr8, flags);
		RenderPipeline pipeline = PIPELINES.get(key);
		if (pipeline == null) {
			pipeline = buildPipeline(key);
			PIPELINES.put(key, pipeline);
		}
		return pipeline;
	}

	private static int variantFlags(Material material) {
		int flags = 0;
		if (material.profiled) {
			flags |= FLAG_NO_SHADE | FLAG_NO_VERTEX_LIGHTMAP;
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
		StringBuilder name = new StringBuilder(key.outline ? "toon_shader_outline_" : "toon_shader_base_");
		name.append(Integer.toHexString(key.hashCode()));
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
			.withBindGroupLayout(SKIN_LAYOUT)
			.withVertexBinding(0, VERTEX_FORMAT)
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
			.withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, key.writeDepth,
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
		if ((flags & FLAG_NO_VERTEX_LIGHTMAP) != 0) {
			builder.withShaderDefine("TOON_NO_VERTEX_LIGHTMAP");
		}
		return builder.build();
	}

	private static RenderPipeline rimPipeline(GpuFormat hdrFormat) {
		RenderPipeline pipeline = RIM_PIPELINES.get(hdrFormat);
		if (pipeline == null) {
			String name = "toon_rim_composite_" + hdrFormat.name().toLowerCase(java.util.Locale.ROOT);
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

	private static void emit(VertexConsumer consumer, float[] positions, float[] normals, float[] tangents,
		float[] smoothNormals, float[] texcoords,
		float[] backTexcoords, int[] colors) {
		Vector3f packedVector = new Vector3f();
		for (int vertex = 0; vertex < positions.length / 3; vertex++) {
			emitVertex(consumer, packedVector, positions, normals, tangents, smoothNormals,
				texcoords, backTexcoords, colors, vertex);
		}
	}

	private static void emitVertex(VertexConsumer consumer, Vector3f packedVector, float[] positions, float[] normals,
		float[] tangents, float[] smoothNormals,
		float[] texcoords, float[] backTexcoords, int[] colors, int vertex) {
		int p = vertex * 3;
		int tangent = vertex * 4;
		int uv = vertex * 2;
		packedVector.set(tangents[tangent], tangents[tangent + 1], tangents[tangent + 2]);
		int packedTangent = ToonShaderVertexPacking.packTangent(packedVector, tangents[tangent + 3]);
		packedVector.set(smoothNormals[p], smoothNormals[p + 1], smoothNormals[p + 2]);
		int packedSmoothNormal = ToonShaderVertexPacking.packSmoothNormal(packedVector);
		consumer.addVertex(positions[p], positions[p + 1], positions[p + 2], colors[vertex],
			texcoords[uv], texcoords[uv + 1], packUv(backTexcoords[uv], backTexcoords[uv + 1]),
			packedTangent, normals[p], normals[p + 1], normals[p + 2]);
		consumer.setLineWidth(Float.intBitsToFloat(packedSmoothNormal));
	}

	private static int packUv(float u, float v) {
		return pack(u) & 0xFFFF | pack(v) << 16;
	}

	private static int pack(float value) {
		return Math.round(Math.max(-1.0F, Math.min(1.0F, value)) * 32767.0F);
	}

	private static final class ResidentKey {
		private final Object geometry;
		private final int[] indices;

		private ResidentKey(Object geometry, int[] indices) {
			this.geometry = geometry;
			this.indices = indices;
		}

		@Override
		public boolean equals(Object other) {
			return other instanceof ResidentKey key && key.geometry == geometry && key.indices == indices;
		}

		@Override
		public int hashCode() {
			return System.identityHashCode(geometry) * 31 + System.identityHashCode(indices);
		}
	}

	private static final class ResidentEntry {
		private final GpuBuffer buffer;
		private final GpuBufferSlice slice;
		private long lastFrame;

		private ResidentEntry(GpuBuffer buffer, GpuBufferSlice slice, long lastFrame) {
			this.buffer = buffer;
			this.slice = slice;
			this.lastFrame = lastFrame;
		}
	}

	private static final class IndexEntry {
		private final GpuBuffer buffer;
		private long lastFrame;

		private IndexEntry(GpuBuffer buffer, long lastFrame) {
			this.buffer = buffer;
			this.lastFrame = lastFrame;
		}
	}

	private static final class SkinBufferKey {
		private final int[] joints;
		private final float[] weights;
		private final int influences;
		private final int vertexCount;

		private SkinBufferKey(int[] joints, float[] weights, int influences, int vertexCount) {
			this.joints = joints;
			this.weights = weights;
			this.influences = influences;
			this.vertexCount = vertexCount;
		}

		@Override
		public boolean equals(Object other) {
			return other instanceof SkinBufferKey key && key.joints == joints && key.weights == weights
				&& key.influences == influences && key.vertexCount == vertexCount;
		}

		@Override
		public int hashCode() {
			return System.identityHashCode(joints) * 31 + System.identityHashCode(weights);
		}
	}

	private static final class SkinBufferEntry {
		private final GpuBuffer buffer;
		private final GpuBufferSlice slice;
		private long lastFrame;

		private SkinBufferEntry(GpuBuffer buffer, GpuBufferSlice slice, long lastFrame) {
			this.buffer = buffer;
			this.slice = slice;
			this.lastFrame = lastFrame;
		}
	}

	private static final class MaterialEntry {
		private final GpuBuffer buffer;
		private final Material material;
		private final Map<String, BoundTexture> bindings = new HashMap<>();
		private long lastFrame;

		private MaterialEntry(Material material, GpuBuffer buffer) {
			this.material = material;
			this.buffer = buffer;
		}
	}

	private record BoundTexture(Identifier identifier, GpuTextureView view, GpuSampler sampler) {
	}

	private record PipelineKey(boolean outline, boolean cull, boolean writeDepth, boolean blend, boolean hdr8,
		int flags) {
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
	}

	private record QueuedDraw(boolean outline, StagedVertexBuffer.Draw stagedDraw,
		GpuBufferSlice residentVertexBuffer, GpuBuffer indexBuffer, int indexCount, int vertexCount,
		RenderPipeline pipeline, Material material, MaterialEntry materialEntry, ToonShaderModel.Frame frame,
		int packedLight, Matrix4f positionTransform, Matrix4f normalTransform, GpuBufferSlice skinUniform,
		GpuBufferSlice skinData, int gpuSkin, int skinJointCount) {
	}

	private record DrawUniform(Material material, ToonShaderModel.Frame frame, int packedLight, int baseVertex,
		int vertexCount, int skinJointCount, boolean gpuSkin, Matrix4f positionTransform, Matrix4f normalTransform)
		implements DynamicGpuDataStorage.DynamicGpuData {
		@Override
		public void write(ByteBuffer buffer) {
			Std140Builder builder = Std140Builder.intoBuffer(buffer);
			builder.putVec4(material.doubleSided ? 1.0F : 0.0F, frame.night(), packedLight & 0xFFFF,
				packedLight >>> 16 & 0xFFFF)
				.putVec4(frame.headForward().x, frame.headForward().y, frame.headForward().z,
					material.profiled ? 1.0F : 0.0F)
				.putVec4(frame.headRight().x, frame.headRight().y, frame.headRight().z,
					material.directionalFaceSdf ? 1.0F : 0.0F)
				.putVec4(frame.mainLightDirection().x, frame.mainLightDirection().y,
					frame.mainLightDirection().z, material.normalScale)
				.putVec4(baseVertex, vertexCount, skinJointCount, gpuSkin ? 1.0F : 0.0F)
				.putMat4f(positionTransform)
				.putMat4f(normalTransform);
		}
	}

	private record SkinUniform(Matrix4f[] matrices) implements DynamicGpuDataStorage.DynamicGpuData {
		@Override
		public void write(ByteBuffer buffer) {
			Std140Builder builder = Std140Builder.intoBuffer(buffer);
			for (int i = 0; i < MAX_SKIN_JOINTS; i++) {
				builder.putMat4f(i < matrices.length ? matrices[i] : ZERO_MATRIX);
			}
		}
	}

	private record ProjectionUniform(Matrix4f projection, Vector4f viewport)
		implements DynamicGpuDataStorage.DynamicGpuData {
		@Override
		public void write(ByteBuffer buffer) {
			Std140Builder.intoBuffer(buffer).putMat4f(projection).putVec4(viewport);
		}
	}
}
