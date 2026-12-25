package com.modularmods.mcgltf;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.joml.Matrix4f;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/** CPU mesh kernels over flat arrays. Pure functions: no Minecraft, GPU or glTF state. */
final class MeshKernels {
	/** Floats per joint: the first three rows of its 4x4 matrix. */
	static final int ROW_FLOATS = 12;
	/** Rest-pose cosine above which two triangles may share one quad (Iris derives one face normal per quad). */
	private static final float COPLANAR = 0.7F;

	private MeshKernels() {
	}

	/** Returns the vertices {@code indices} uses, in first-use order, and rewrites {@code indices} to address them. */
	static int[] compactIndices(int[] indices, int vertexCount) {
		int[] slots = new int[vertexCount];
		int[] used = new int[vertexCount];
		int count = 0;
		for (int i = 0; i < indices.length; i++) {
			int vertex = indices[i];
			if (slots[vertex] == 0) {
				used[count] = vertex;
				slots[vertex] = ++count;
			}
			indices[i] = slots[vertex] - 1;
		}
		return Arrays.copyOf(used, count);
	}

	static float[] gather(float[] values, int components, int[] vertices) {
		if (values == null) {
			return null;
		}
		float[] result = new float[vertices.length * components];
		for (int i = 0; i < vertices.length; i++) {
			System.arraycopy(values, vertices[i] * components, result, i * components, components);
		}
		return result;
	}

	static int[] gather(int[] values, int components, int[] vertices) {
		int[] result = new int[vertices.length * components];
		for (int i = 0; i < vertices.length; i++) {
			System.arraycopy(values, vertices[i] * components, result, i * components, components);
		}
		return result;
	}

	/**
	 * Converts triangles to the quads Minecraft's entity pipelines draw as (0,1,2)+(2,3,0). Neighbours that share an
	 * edge become one quad; the rest repeat their last corner. Winding and coverage are unchanged.
	 */
	static int[] quads(int[] triangles, float[] positions, boolean pair) {
		int[] quads = new int[triangles.length / 3 * 4];
		int count = 0;
		Long2IntOpenHashMap edges = new Long2IntOpenHashMap(pair ? triangles.length : 0);
		edges.defaultReturnValue(-1);
		if (pair) {
			for (int i = 0; i < triangles.length; i++) {
				edges.putIfAbsent(edge(triangles[i], triangles[next(i)]), i);
			}
		}
		boolean[] done = new boolean[triangles.length / 3];
		for (int triangle = 0; triangle < done.length; triangle++) {
			if (done[triangle]) {
				continue;
			}
			done[triangle] = true;
			int start = triangle * 3;
			int first = start;
			int partner = -1;
			for (int corner = start; pair && partner < 0 && corner < start + 3; corner++) {
				int match = edges.get(edge(triangles[next(corner)], triangles[corner]));
				if (match >= 0 && !done[match / 3] && coplanar(positions, triangles, start, match / 3 * 3)) {
					partner = match;
					first = next(corner);
				}
			}
			// The shared edge runs from the third corner back to the first.
			quads[count++] = triangles[first];
			quads[count++] = triangles[next(first)];
			quads[count++] = triangles[next(next(first))];
			quads[count] = partner < 0 ? quads[count - 1] : triangles[next(next(partner))];
			count++;
			if (partner >= 0) {
				done[partner / 3] = true;
			}
		}
		return count == quads.length ? quads : Arrays.copyOf(quads, count);
	}

	private static int next(int corner) {
		return corner % 3 == 2 ? corner - 2 : corner + 1;
	}

	private static long edge(int from, int to) {
		return (long) from << 32 | to;
	}

	private static boolean coplanar(float[] positions, int[] triangles, int a, int b) {
		float[] first = faceNormal(positions, triangles[a], triangles[a + 1], triangles[a + 2]);
		float[] second = faceNormal(positions, triangles[b], triangles[b + 1], triangles[b + 2]);
		return first[0] * second[0] + first[1] * second[1] + first[2] * second[2] > COPLANAR;
	}

	/**
	 * Merges vertices that share a grid cell, their strongest joint and a sixteenth of the texture, and returns the
	 * triangles that survive.
	 */
	static int[] simplify(int[] triangles, float[] positions, float[] texcoords, int influences, int[] joints,
		float[] weights, float cell) {
		Map<List<Integer>, Integer> cells = new HashMap<>();
		int[] merged = new int[positions.length / 3];
		for (int vertex = 0; vertex < merged.length; vertex++) {
			int joint = -1;
			float strongest = 0.0F;
			for (int i = vertex * influences; i < (vertex + 1) * influences; i++) {
				if (weights[i] > strongest) {
					strongest = weights[i];
					joint = joints[i];
				}
			}
			Integer first = cells.putIfAbsent(List.of(joint, (int) Math.floor(positions[vertex * 3] / cell),
				(int) Math.floor(positions[vertex * 3 + 1] / cell), (int) Math.floor(positions[vertex * 3 + 2] / cell),
				(int) Math.floor(texcoords[vertex * 2] * 16.0F), (int) Math.floor(texcoords[vertex * 2 + 1] * 16.0F)),
				vertex);
			merged[vertex] = first == null ? vertex : first;
		}
		int[] kept = new int[triangles.length];
		int count = 0;
		Set<List<Integer>> seen = new HashSet<>();
		for (int i = 0; i < triangles.length; i += 3) {
			int a = merged[triangles[i]];
			int b = merged[triangles[i + 1]];
			int c = merged[triangles[i + 2]];
			// Small triangles collapse, and what is left of a dense patch can repeat itself.
			if (a != b && b != c && c != a
				&& seen.add(a < b && a < c ? List.of(a, b, c) : b < c ? List.of(b, c, a) : List.of(c, a, b))) {
				kept[count++] = a;
				kept[count++] = b;
				kept[count++] = c;
			}
		}
		return Arrays.copyOf(kept, count);
	}

	/** Unit face normal, or +Y for a degenerate triangle. */
	static float[] faceNormal(float[] positions, int a, int b, int c) {
		a *= 3;
		b *= 3;
		c *= 3;
		float ux = positions[b] - positions[a];
		float uy = positions[b + 1] - positions[a + 1];
		float uz = positions[b + 2] - positions[a + 2];
		float vx = positions[c] - positions[a];
		float vy = positions[c + 1] - positions[a + 1];
		float vz = positions[c + 2] - positions[a + 2];
		float x = uy * vz - uz * vy;
		float y = uz * vx - ux * vz;
		float z = ux * vy - uy * vx;
		float length = (float) Math.sqrt(x * x + y * y + z * z);
		return length > 1.0E-12F ? new float[] {x / length, y / length, z / length} : new float[] {0.0F, 1.0F, 0.0F};
	}

	/** Adds {@code weight * delta} to {@code values}; a null delta is no change. */
	static void morph(float[] values, float[] delta, float weight) {
		for (int i = 0; delta != null && i < delta.length; i++) {
			values[i] += delta[i] * weight;
		}
	}

	/** Stores the first three rows of {@code matrix} for {@link #skin} and {@link GpuMesh#writeDeform}. */
	static void writeRows(Matrix4f matrix, float[] rows, int offset) {
		rows[offset] = matrix.m00();
		rows[offset + 1] = matrix.m10();
		rows[offset + 2] = matrix.m20();
		rows[offset + 3] = matrix.m30();
		rows[offset + 4] = matrix.m01();
		rows[offset + 5] = matrix.m11();
		rows[offset + 6] = matrix.m21();
		rows[offset + 7] = matrix.m31();
		rows[offset + 8] = matrix.m02();
		rows[offset + 9] = matrix.m12();
		rows[offset + 10] = matrix.m22();
		rows[offset + 11] = matrix.m32();
	}

	/**
	 * Linear blend skinning in place. The joint matrices are blended once and normals use the cofactor of the result,
	 * which equals its inverse transpose up to scale and, unlike an inverse, stays finite for collapsed joints.
	 */
	static void skin(float[] positions, float[] normals, int influences, int[] joints, float[] weights,
		float[] rows) {
		for (int vertex = 0, p = 0; p < positions.length; vertex++, p += 3) {
			float ax = 0.0F, ay = 0.0F, az = 0.0F, aw = 0.0F;
			float bx = 0.0F, by = 0.0F, bz = 0.0F, bw = 0.0F;
			float cx = 0.0F, cy = 0.0F, cz = 0.0F, cw = 0.0F;
			float total = 0.0F;
			for (int i = vertex * influences, end = i + influences; i < end; i++) {
				float weight = weights[i];
				int m = joints[i] * ROW_FLOATS;
				if (weight <= 0.0F || m < 0 || m >= rows.length) {
					continue;
				}
				ax += weight * rows[m];
				ay += weight * rows[m + 1];
				az += weight * rows[m + 2];
				aw += weight * rows[m + 3];
				bx += weight * rows[m + 4];
				by += weight * rows[m + 5];
				bz += weight * rows[m + 6];
				bw += weight * rows[m + 7];
				cx += weight * rows[m + 8];
				cy += weight * rows[m + 9];
				cz += weight * rows[m + 10];
				cw += weight * rows[m + 11];
				total += weight;
			}
			if (total <= 1.0E-6F) {
				continue;
			}
			float inverse = 1.0F / total;
			float x = positions[p];
			float y = positions[p + 1];
			float z = positions[p + 2];
			positions[p] = (ax * x + ay * y + az * z + aw) * inverse;
			positions[p + 1] = (bx * x + by * y + bz * z + bw) * inverse;
			positions[p + 2] = (cx * x + cy * y + cz * z + cw) * inverse;

			x = normals[p];
			y = normals[p + 1];
			z = normals[p + 2];
			float ux = by * cz - bz * cy;
			float uy = bz * cx - bx * cz;
			float uz = bx * cy - by * cx;
			// A mirrored joint flips the cofactor but must not flip the surface.
			float sign = ax * ux + ay * uy + az * uz < 0.0F ? -1.0F : 1.0F;
			normals[p] = sign * (ux * x + uy * y + uz * z);
			normals[p + 1] = sign * ((cy * az - cz * ay) * x + (cz * ax - cx * az) * y + (cx * ay - cy * ax) * z);
			normals[p + 2] = sign * ((ay * bz - az * by) * x + (az * bx - ax * bz) * y + (ax * by - ay * bx) * z);
		}
	}

	/** Zero vectors point up. */
	static void normalize(float[] normals) {
		for (int n = 0; n < normals.length; n += 3) {
			float x = normals[n];
			float y = normals[n + 1];
			float z = normals[n + 2];
			float square = x * x + y * y + z * z;
			if (square > Float.MIN_NORMAL) {
				float inverse = 1.0F / (float) Math.sqrt(square);
				normals[n] = x * inverse;
				normals[n + 1] = y * inverse;
				normals[n + 2] = z * inverse;
			} else {
				// Collapsed triangles, such as the tips of VRoid Studio hair, come without a direction.
				normals[n] = 0.0F;
				normals[n + 1] = 1.0F;
				normals[n + 2] = 0.0F;
			}
		}
	}

	/** Returns null for a morph delta that moves nothing, so it costs neither time nor memory. */
	static float[] dropZero(float[] delta) {
		for (int i = 0; delta != null && i < delta.length; i++) {
			if (delta[i] != 0.0F) {
				return delta;
			}
		}
		return null;
	}
}
