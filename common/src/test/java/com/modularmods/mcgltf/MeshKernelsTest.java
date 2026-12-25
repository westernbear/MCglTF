package com.modularmods.mcgltf;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

class MeshKernelsTest {
	private static int[] grid(int size) {
		int[] indices = new int[size * size * 6];
		int i = 0;
		for (int y = 0; y < size; y++) {
			for (int x = 0; x < size; x++) {
				int a = y * (size + 1) + x;
				for (int vertex : new int[] {a, a + 1, a + size + 2, a, a + size + 2, a + size + 1}) {
					indices[i++] = vertex;
				}
			}
		}
		return indices;
	}

	private static float[] gridPositions(int size) {
		float[] positions = new float[(size + 1) * (size + 1) * 3];
		for (int i = 0; i < positions.length / 3; i++) {
			positions[i * 3] = i % (size + 1);
			positions[i * 3 + 1] = i / (size + 1);
		}
		return positions;
	}

	/** Every non-degenerate triangle, rotated to start at its lowest vertex so that winding still matters. */
	private static List<String> triangles(int[] indices, int stride) {
		List<String> result = new ArrayList<>();
		for (int i = 0; i < indices.length; i += stride) {
			add(result, indices[i], indices[i + 1], indices[i + 2]);
			if (stride == 4) {
				add(result, indices[i + 2], indices[i + 3], indices[i]);
			}
		}
		Collections.sort(result);
		return result;
	}

	private static void add(List<String> output, int a, int b, int c) {
		if (a != b && b != c && c != a) {
			int low = Math.min(a, Math.min(b, c));
			output.add(low == a ? a + "," + b + "," + c : low == b ? b + "," + c + "," + a : c + "," + a + "," + b);
		}
	}

	@Test
	void quadsKeepEveryTriangleAndItsWinding() {
		int[] indices = grid(8);
		int[] quads = MeshKernels.quads(indices, gridPositions(8), true);

		assertEquals(triangles(indices, 3), triangles(quads, 4));
		assertTrue(quads.length <= indices.length / 3 * 4 * 0.6, "paired quads still use " + quads.length + " corners");
		assertEquals(indices.length / 3 * 4, MeshKernels.quads(indices, gridPositions(8), false).length);
	}

	@Test
	void quadsDoNotBendAroundHardEdges() {
		float[] positions = {0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 0, 1};
		int[] indices = {0, 1, 2, 0, 3, 1};
		int[] quads = MeshKernels.quads(indices, positions, true);

		assertEquals(8, quads.length);
		assertEquals(triangles(indices, 3), triangles(quads, 4));
	}

	@Test
	void compactionKeepsOnlyReferencedVertices() {
		int[] indices = {7, 2, 5, 5, 2, 9};
		float[] values = new float[30];
		for (int i = 0; i < values.length; i++) {
			values[i] = i;
		}

		int[] used = MeshKernels.compactIndices(indices, 10);

		assertArrayEquals(new int[] {7, 2, 5, 9}, used);
		assertArrayEquals(new int[] {0, 1, 2, 2, 1, 3}, indices);
		assertArrayEquals(new float[] {21, 22, 23, 6, 7, 8, 15, 16, 17, 27, 28, 29},
			MeshKernels.gather(values, 3, used));
		assertArrayEquals(new int[] {1, 0}, MeshKernels.gather(new int[] {0, 1}, 1, new int[] {1, 0}));
	}

	@Test
	void skinningMatchesTheMatrixDefinition() {
		Random random = new Random(7);
		Matrix4f[] joints = new Matrix4f[4];
		float[] rows = new float[joints.length * MeshKernels.ROW_FLOATS];
		for (int i = 0; i < joints.length; i++) {
			joints[i] = new Matrix4f().translate(random.nextFloat(), random.nextFloat(), random.nextFloat())
				.rotateXYZ(random.nextFloat(), random.nextFloat(), random.nextFloat())
				.scale(i == 3 ? -1.2F : 0.5F + random.nextFloat(), 1.0F, 0.8F);
			MeshKernels.writeRows(joints[i], rows, i * MeshKernels.ROW_FLOATS);
		}
		float[] weights = {0.5F, 0.25F, 0.25F, 0.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 0.0F};
		int[] indices = {0, 1, 2, 3, 0, 0, 0, 3, 0, 1, 2, 3};
		float[] positions = {1, 2, 3, -1, 0.5F, 2, 4, 5, 6};
		float[] normals = {0, 0.6F, 0.8F, 1, 0, 0, 0, 0, 1};

		Vector3f position = new Vector3f();
		Matrix3f linear = new Matrix3f().zero();
		for (int i = 0; i < 3; i++) {
			position.fma(weights[i], joints[i].transformPosition(new Vector3f(1, 2, 3)));
			linear.add(new Matrix3f(joints[i]).scaleLocal(weights[i], weights[i], weights[i]));
		}
		Vector3f normal = linear.invert().transpose().transform(new Vector3f(0, 0.6F, 0.8F)).normalize();
		Vector3f mirrored = new Matrix3f(joints[3]).invert().transpose().transform(new Vector3f(1, 0, 0)).normalize();

		MeshKernels.skin(positions, normals, 4, indices, weights, rows);
		MeshKernels.normalize(normals);

		assertVector(position, positions, 0);
		assertVector(normal, normals, 0);
		assertVector(mirrored, normals, 3);
		// An unweighted vertex stays where it was.
		assertVector(new Vector3f(4, 5, 6), positions, 6);
	}

	private static void assertVector(Vector3f expected, float[] actual, int offset) {
		assertArrayEquals(new float[] {expected.x, expected.y, expected.z},
			new float[] {actual[offset], actual[offset + 1], actual[offset + 2]}, 1.0E-4F);
	}

	@Test
	void collapsedJointsNeverProduceNonFiniteNormals() {
		float[] normals = {0, 1, 0};
		MeshKernels.skin(new float[] {1, 1, 1}, normals, 1, new int[] {0}, new float[] {1},
			new float[MeshKernels.ROW_FLOATS]);
		MeshKernels.normalize(normals);
		assertArrayEquals(new float[] {0, 1, 0}, normals);
	}

	@Test
	void morphAddsWeightedDeltasAndDropsEmptyOnes() {
		float[] values = {1, 1, 1};
		MeshKernels.morph(values, new float[] {2, 4, 6}, 0.5F);
		MeshKernels.morph(values, null, 1.0F);
		assertArrayEquals(new float[] {2, 3, 4}, values);
		assertNull(MeshKernels.dropZero(new float[] {0, -0.0F, 0}));
		assertArrayEquals(new float[] {0, 0, 1}, MeshKernels.dropZero(new float[] {0, 0, 1}));
	}

	@Test
	void simplifiedMeshCoversTheSameAreaAndKeepsJointsApart() {
		int size = 32;
		float[] positions = gridPositions(size);
		int vertices = positions.length / 3;
		int[] joints = new int[vertices];
		float[] weights = new float[vertices];
		for (int vertex = 0; vertex < vertices; vertex++) {
			joints[vertex] = vertex % (size + 1) < size / 2 ? 3 : 7;
			weights[vertex] = 1.0F;
		}
		int[] coarse = MeshKernels.simplify(grid(size), positions, new float[vertices * 2], 1, joints, weights, 4.0F);
		assertTrue(coarse.length > 0 && coarse.length <= grid(size).length / 12, coarse.length + " indices");
		double area = 0.0D;
		for (int i = 0; i < coarse.length; i += 3) {
			int a = coarse[i] * 3;
			int b = coarse[i + 1] * 3;
			int c = coarse[i + 2] * 3;
			double doubled = (positions[b] - positions[a]) * (positions[c + 1] - positions[a + 1])
				- (positions[c] - positions[a]) * (positions[b + 1] - positions[a + 1]);
			assertTrue(doubled > 0.0D, "winding");
			area += doubled * 0.5D;
		}
		assertEquals(size * size, area, size * size * 0.1D);
		boolean[] used = new boolean[8];
		for (int vertex : coarse) {
			used[joints[vertex]] = true;
		}
		assertTrue(used[3] && used[7]);
	}
}
