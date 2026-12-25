package com.modularmods.mcgltf;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

class GpuMeshTest {
	private static float[] floats(ByteBuffer data) {
		float[] result = new float[data.remaining() / Float.BYTES];
		data.asFloatBuffer().get(result);
		return result;
	}

	@Test
	void remapsJointsToThePaletteAndRenormalizesWeights() {
		int[] joints = {90, 7, 0, 0, 7, -1, 3, 3};
		float[] weights = {0.5F, 0.5F, 0, 0, 0.25F, 0.5F, 0.25F, 0};

		int[] palette = GpuMesh.usedJoints(joints, weights);

		assertArrayEquals(new int[] {3, 7, 90}, palette);
		assertArrayEquals(new float[] {2, 1, 0, 0, 0.5F, 0.5F, 0, 0, 1, 0, 0, 0, 0.5F, 0, 0.5F, 0},
			floats(GpuMesh.packSkin(2, 4, joints, weights, palette)));
	}

	@Test
	void packsLiveMorphTargetsAsHalfFloats() {
		float[][] positions = {null, {0.5F, 0, -1, 0, 0, 0}, null};
		float[][] normals = {null, null, {0, 0, 0, 0, 0.25F, 0}};

		ByteBuffer data = GpuMesh.packMorphs(2, 2, new int[] {-1, 0, 1}, positions, normals);

		// Two vertices, two targets, two RGBA16F texels each: position delta, then normal delta.
		assertEquals(2 * 2 * 2 * 8, data.remaining());
		assertEquals(0.5F, Float.float16ToFloat(data.getShort(0)));
		assertEquals(-1.0F, Float.float16ToFloat(data.getShort(4)));
		assertEquals(0.25F, Float.float16ToFloat(data.getShort((2 * 2 + 2 + 1) * 8 + 2)));
	}

	@Test
	void joinedPrimitivesStartWhereTheirTexelsBegin() {
		ByteBuffer first = ByteBuffer.wrap(new byte[] {1, 2, 3, 4, 5, 6, 7, 8});
		ByteBuffer second = ByteBuffer.wrap(new byte[] {9, 10, 11, 12});
		int[] starts = new int[3];

		ByteBuffer data = GpuMesh.join(List.of(first, second, second), 4, starts);

		assertArrayEquals(new int[] {0, 2, 3}, starts);
		assertEquals(16, data.remaining());
		assertEquals(9, data.get(starts[1] * 4));
		assertEquals(12, data.get(starts[2] * 4 + 3));
	}

	@Test
	void reversesWindingWithoutMovingTriangles() {
		int[] reversed = new int[6];
		GpuMesh.packIndices(new int[] {0, 1, 2, 2, 1, 3}, true).asIntBuffer().get(reversed);
		assertArrayEquals(new int[] {2, 1, 0, 3, 1, 2}, reversed);
	}

	@Test
	void encodesNormalsAndMarksTheirAbsence() {
		float[] position = {1, 2, 3};
		int stride = GpuMesh.FORMAT.getVertexSize();
		int normal = GpuMesh.FORMAT.getVertexSize() - 2 * Integer.BYTES;

		ByteBuffer shaded = GpuMesh.packVertices(position, new float[] {0, 1, 0}, new float[2], new float[2],
			new int[] {0xFF102030}, null);
		ByteBuffer flat = GpuMesh.packVertices(position, null, new float[2], new float[2], new int[] {-1}, null);

		assertEquals(stride, shaded.remaining());
		assertEquals(0x7FFF0000, shaded.getInt(normal));
		assertEquals(GpuMesh.NO_NORMAL, flat.getInt(normal));
		assertEquals(0x10, shaded.get(12));
		assertEquals((byte) 0xFF, shaded.get(15));
	}

	@Test
	void deformBlockMatchesTheShader() throws Exception {
		assertTrue(GpuMesh.DEFORM_BYTES <= 16384, "exceeds the uniform block size every device guarantees");
		try (var stream = getClass().getResourceAsStream("/assets/mcgltf/shaders/include/gltf_vertex.glsl")) {
			String shader = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
			assertTrue(shader.contains("vec4 DeformData[" + (GpuMesh.DEFORM_BYTES / 16 - 1) + "];"));
			assertTrue(shader.contains("const int GLTF_MORPH_VEC4S = " + GpuMesh.MAX_MORPHS / 2 + ";"));
		}
	}
}
