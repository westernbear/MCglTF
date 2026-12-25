package com.modularmods.mcgltf;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.joml.Vector3f;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.vertex.VertexFormat;

import net.minecraft.util.ARGB;

/**
 * One primitive resident on the GPU. Vertices, skin influences and morph deltas are uploaded once; per frame the CPU
 * only writes the joint rows and morph weights that {@code include/gltf_vertex.glsl} evaluates in the vertex shader.
 */
final class GpuMesh implements AutoCloseable {
	/** Simultaneously active morph targets; the 52 ARKit shapes fit. */
	static final int MAX_MORPHS = 64;
	/** Distinct joints per primitive, which fills the 16 KiB every device guarantees for a uniform block. */
	static final int MAX_JOINTS = 330;
	static final int DEFORM_BYTES = (1 + MAX_MORPHS / 2 + MAX_JOINTS * 3) * 4 * Float.BYTES;
	private static final int SKIN_TEXEL_BYTES = 4 * Float.BYTES;
	private static final int MORPH_TEXEL_BYTES = 4 * Short.BYTES;
	/** Encoded normal of a mesh without normals; the fragment shader derives a face normal instead. */
	static final int NO_NORMAL = 0x80008000;

	static final VertexFormat FORMAT = VertexFormat.builder(0)
		.addAttribute("Position", GpuFormat.RGB32_FLOAT)
		.addAttribute("Color", GpuFormat.RGBA8_UNORM)
		.addAttribute("UV0", GpuFormat.RG32_FLOAT)
		.addAttribute("UV2", GpuFormat.RG16_SINT)
		.addAttribute("UV1", GpuFormat.RG16_SINT)
		.addAttribute("Normal", GpuFormat.R32_UINT)
		.addAttribute("LineWidth", GpuFormat.R32_UINT)
		.build();
	static final BindGroupLayout LAYOUT = BindGroupLayout.builder()
		.withUniform("GltfDeform", UniformType.UNIFORM_BUFFER)
		.withUniform("GltfSkinData", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT)
		.withUniform("GltfMorphData", UniformType.TEXEL_BUFFER, GpuFormat.RGBA16_FLOAT)
		.build();

	private final int vertexCount;
	private final int influenceSets;
	private final int[] palette;
	private final int[] morphSlots;
	/** Waiting for {@link #upload}, which moves the texels into buffers all primitives of a scene share. */
	private ByteBuffer vertexData;
	private ByteBuffer skinTexels;
	private ByteBuffer morphTexels;
	private GpuBuffer vertices;
	private GpuBuffer skinData;
	private GpuBuffer morphData;
	private int firstSkinTexel;
	private int firstMorphTexel;
	private final Map<int[], GpuBuffer> indices = new IdentityHashMap<>();
	private final Map<int[], GpuBuffer> reversedIndices = new IdentityHashMap<>();

	/**
	 * Packs a primitive on any thread; {@link #upload} must follow before it draws. {@code normals} may be null for a
	 * flat-shaded mesh and {@code toon} for one without tangent data.
	 */
	GpuMesh(float[] positions, float[] normals, float[] texcoords, float[] backTexcoords, int[] colors,
		ToonShaderGeometry toon, int influences, int[] joints, float[] weights, float[][] morphPositions,
		float[][] morphNormals) {
		vertexCount = positions.length / 3;
		influenceSets = influences / 4;
		palette = usedJoints(joints, weights);
		morphSlots = new int[morphPositions.length];
		int slots = 0;
		for (int target = 0; target < morphSlots.length; target++) {
			morphSlots[target] = morphPositions[target] == null && morphNormals[target] == null ? -1 : slots++;
		}
		vertexData = packVertices(positions, normals, texcoords, backTexcoords, colors, toon);
		skinTexels = packSkin(vertexCount, influences, joints, weights, palette);
		morphTexels = packMorphs(vertexCount, slots, morphSlots, morphPositions, morphNormals);
	}

	/**
	 * Uploads {@code meshes}, with their skin and morph data in one buffer each. Pointing a texel buffer at other storage
	 * costs an OpenGL driver about 10 microseconds, so a model must not do it once per primitive.
	 * ponytail: one buffer pair per scene; split it if a scene ever exceeds the 2^27 texels drivers allow.
	 */
	static void upload(List<GpuMesh> meshes) {
		if (meshes.isEmpty()) {
			return;
		}
		int[] skin = new int[meshes.size()];
		int[] morphs = new int[meshes.size()];
		GpuBuffer skinData = buffer("skin", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER,
			join(meshes.stream().map(mesh -> mesh.skinTexels).toList(), SKIN_TEXEL_BYTES, skin));
		GpuBuffer morphData = buffer("morphs", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER,
			join(meshes.stream().map(mesh -> mesh.morphTexels).toList(), MORPH_TEXEL_BYTES, morphs));
		for (int i = 0; i < skin.length; i++) {
			GpuMesh mesh = meshes.get(i);
			mesh.vertices = buffer("vertices", GpuBuffer.USAGE_VERTEX, mesh.vertexData);
			mesh.skinData = skinData;
			mesh.morphData = morphData;
			mesh.firstSkinTexel = skin[i];
			mesh.firstMorphTexel = morphs[i];
			mesh.vertexData = null;
			mesh.skinTexels = null;
			mesh.morphTexels = null;
		}
	}

	/** Concatenates {@code parts} and stores the texel each one starts at in {@code first}. */
	static ByteBuffer join(List<ByteBuffer> parts, int texelBytes, int[] first) {
		ByteBuffer data = allocate(parts.stream().mapToInt(ByteBuffer::remaining).reduce(0, Math::addExact));
		for (int i = 0; i < first.length; i++) {
			first[i] = data.position() / texelBytes;
			data.put(parts.get(i).duplicate());
		}
		return data.flip();
	}

	boolean canDeform(float[] morphWeights) {
		return palette.length <= MAX_JOINTS && activeMorphs(morphWeights) <= MAX_MORPHS;
	}

	private int activeMorphs(float[] weights) {
		int active = 0;
		for (int target = 0; target < Math.min(weights.length, morphSlots.length); target++) {
			if (weights[target] != 0.0F && morphSlots[target] >= 0) {
				active++;
			}
		}
		return active;
	}

	/** {@code skinRows} holds {@link MeshKernels#ROW_FLOATS} floats per joint of the whole skin, or is null. */
	GpuBufferSlice writeDeform(float[] skinRows, float[] morphWeights) {
		return UniformArena.write(DEFORM_BYTES, data -> {
			data.putInt(vertexCount).putInt((skinRows == null ? 0 : influenceSets) << 8 | activeMorphs(morphWeights))
				.putInt(firstSkinTexel).putInt(firstMorphTexel);
			int rows = data.position() + MAX_MORPHS * 2 * Float.BYTES;
			for (int target = 0; target < Math.min(morphWeights.length, morphSlots.length); target++) {
				if (morphWeights[target] != 0.0F && morphSlots[target] >= 0) {
					data.putFloat(morphSlots[target]).putFloat(morphWeights[target]);
				}
			}
			data.position(rows);
			for (int joint : skinRows == null ? new int[0] : palette) {
				for (int i = joint * MeshKernels.ROW_FLOATS, end = i + MeshKernels.ROW_FLOATS; i < end; i++) {
					data.putFloat(i < skinRows.length ? skinRows[i] : 0.0F);
				}
			}
		});
	}

	/** Uploads {@code triangles} once; call before a render pass opens. */
	void prepareIndices(int[] triangles, boolean reversed) {
		(reversed ? reversedIndices : indices).computeIfAbsent(triangles,
			key -> buffer("indices", GpuBuffer.USAGE_INDEX, packIndices(key, reversed)));
	}

	/**
	 * Binds what {@link #LAYOUT} and {@link #FORMAT} describe and draws; {@code reversed} flips the winding and
	 * {@code previous} is the mesh this pass drew last, or null.
	 */
	void draw(RenderPass pass, GpuBufferSlice deform, int[] triangles, boolean reversed, GpuMesh previous) {
		pass.setUniform("GltfDeform", deform);
		if (previous == null || previous.skinData != skinData) {
			pass.setUniform("GltfSkinData", skinData);
			pass.setUniform("GltfMorphData", morphData);
		}
		pass.setVertexBuffer(0, vertices.slice());
		pass.setIndexBuffer((reversed ? reversedIndices : indices).get(triangles), IndexType.INT);
		pass.drawIndexed(triangles.length, 1, 0, 0, 0);
	}

	@Override
	public void close() {
		if (vertices == null) {
			return;
		}
		vertices.close();
		// Shared with the other primitives of the scene, which close together; closing again does nothing.
		skinData.close();
		morphData.close();
		indices.values().forEach(GpuBuffer::close);
		indices.clear();
		reversedIndices.values().forEach(GpuBuffer::close);
		reversedIndices.clear();
	}

	private static GpuBuffer buffer(String name, int usage, ByteBuffer data) {
		return RenderSystem.getDevice().createBuffer(() -> "MCglTF " + name, usage, data);
	}

	private static ByteBuffer allocate(int bytes) {
		return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
	}

	/** Joints that move at least one vertex, sorted. */
	static int[] usedJoints(int[] joints, float[] weights) {
		int[] used = new int[joints.length];
		int count = 0;
		for (int i = 0; i < joints.length; i++) {
			if (weights[i] > 0.0F && joints[i] >= 0) {
				used[count++] = joints[i];
			}
		}
		return Arrays.stream(used, 0, count).sorted().distinct().toArray();
	}

	static ByteBuffer packVertices(float[] positions, float[] normals, float[] texcoords, float[] backTexcoords,
		int[] colors, ToonShaderGeometry toon) {
		int count = positions.length / 3;
		ByteBuffer data = allocate(count * FORMAT.getVertexSize());
		Vector3f vector = new Vector3f();
		for (int vertex = 0; vertex < count; vertex++) {
			int p = vertex * 3;
			int uv = vertex * 2;
			int t = vertex * 4;
			data.putFloat(positions[p]).putFloat(positions[p + 1]).putFloat(positions[p + 2]);
			int color = colors[vertex];
			data.put((byte) ARGB.red(color)).put((byte) ARGB.green(color)).put((byte) ARGB.blue(color))
				.put((byte) ARGB.alpha(color));
			data.putFloat(texcoords[uv]).putFloat(texcoords[uv + 1]);
			int tangent = 0;
			int smooth = 0;
			if (toon != null) {
				float[] tangents = toon.tangents();
				float[] smoothNormals = toon.smoothNormals();
				tangent = ToonShaderVertexPacking.packTangent(
					vector.set(tangents[t], tangents[t + 1], tangents[t + 2]), tangents[t + 3]);
				smooth = ToonShaderVertexPacking.packNormal(
					vector.set(smoothNormals[p], smoothNormals[p + 1], smoothNormals[p + 2]));
			}
			data.putInt(tangent);
			data.putShort(snorm(backTexcoords[uv])).putShort(snorm(backTexcoords[uv + 1]));
			data.putInt(normals == null ? NO_NORMAL : ToonShaderVertexPacking.packNormal(
				vector.set(normals[p], normals[p + 1], normals[p + 2])));
			data.putInt(smooth);
		}
		return data.flip();
	}

	private static short snorm(float value) {
		return (short) Math.round(Math.max(-1.0F, Math.min(1.0F, value)) * 32767.0F);
	}

	/** Two texels per four influences: palette slots, then weights renormalized over the valid joints. */
	static ByteBuffer packSkin(int vertexCount, int influences, int[] joints, float[] weights, int[] palette) {
		ByteBuffer data = allocate(Math.max(1, vertexCount * influences / 4) * 8 * Float.BYTES);
		for (int vertex = 0; influences > 0 && vertex < vertexCount; vertex++) {
			int first = vertex * influences;
			float total = 0.0F;
			for (int i = first; i < first + influences; i++) {
				total += weights[i] > 0.0F && joints[i] >= 0 ? weights[i] : 0.0F;
			}
			for (int set = first; set < first + influences; set += 4) {
				for (int i = set; i < set + 4; i++) {
					data.putFloat(weights[i] > 0.0F && joints[i] >= 0 ? Arrays.binarySearch(palette, joints[i]) : 0);
				}
				for (int i = set; i < set + 4; i++) {
					data.putFloat(weights[i] > 0.0F && joints[i] >= 0 ? weights[i] / total : 0.0F);
				}
			}
		}
		return data.clear();
	}

	/**
	 * Two half-float texels per vertex and target: position delta, then normal delta.
	 * ponytail: dense per target; a sparse vertex list would shrink face meshes if VRAM ever matters.
	 */
	static ByteBuffer packMorphs(int vertexCount, int slots, int[] morphSlots, float[][] positions,
		float[][] normals) {
		ByteBuffer data = allocate(Math.max(1, vertexCount * slots) * 8 * Short.BYTES);
		for (int target = 0; target < morphSlots.length; target++) {
			for (int vertex = 0; morphSlots[target] >= 0 && vertex < vertexCount; vertex++) {
				putDelta(data, positions[target], vertex);
				putDelta(data, normals[target], vertex);
			}
		}
		return data.clear();
	}

	private static void putDelta(ByteBuffer data, float[] deltas, int vertex) {
		for (int i = vertex * 3; i < vertex * 3 + 3; i++) {
			data.putShort(deltas == null ? 0 : Float.floatToFloat16(deltas[i]));
		}
		data.putShort((short) 0);
	}

	static ByteBuffer packIndices(int[] triangles, boolean reversed) {
		ByteBuffer data = allocate(triangles.length * Integer.BYTES);
		for (int i = 0; i < triangles.length; i++) {
			int corner = i % 3;
			data.putInt(triangles[reversed ? i - corner + 2 - corner : i]);
		}
		return data.flip();
	}
}
