package com.modularmods.mcgltf;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

class ToonShaderGeometryTest {
	@Test
	void generatesMikkTangentWithoutReplacingForwardNormal() {
		float[] positions = {0, 0, 0, 1, 0, 0, 0, 1, 0};
		float[] normals = {0, 0, 1, 0, 0, 1, 0, 0, 1};
		float[] originalNormals = normals.clone();
		float[] texcoords = {0, 0, 1, 0, 0, 1};

		float[] tangents = ToonShaderGeometry.generateTangents(positions, normals, texcoords,
			new int[] {0, 1, 2});

		assertNotNull(tangents);
		assertArrayEquals(originalNormals, normals);
		assertArrayEquals(new float[] {1, 0, 0, 1},
			new float[] {tangents[0], tangents[1], tangents[2], tangents[3]}, 1.0E-6F);
	}

	@Test
	void averagesTheTangentsOfFacesThatShareAVertex() {
		// A ridge along y: its left face climbs, its right face descends, both mapped along x.
		float[] positions = {-1, 0, 0, 0, 0, 1, 0, 1, 1, 1, 0, 0};
		float[] normals = {0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1};
		float[] texcoords = {0, 0, 0.5F, 0, 0.5F, 1, 1, 0.1F};
		var geometry = ToonShaderGeometry.create(positions, normals, texcoords, new int[] {0, 1, 2, 1, 3, 2},
			null, null, true, true, 0.5F);

		assertNotNull(geometry);
		assertEquals(1.0F, Math.hypot(geometry.tangents()[4], geometry.tangents()[5]), 1.0E-5F);
	}

	@Test
	void collapsedTrianglesWithoutNormalsKeepTheirPrimitive() {
		// VRoid Studio closes a strand of hair with zero-area triangles whose normals are zero.
		float[] positions = {0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0};
		float[] normals = {0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0};
		float[] texcoords = {0, 0, 1, 0, 0, 1, 0, 1, 0, 1, 0, 1};
		MeshKernels.normalize(normals);

		assertNotNull(ToonShaderGeometry.create(positions, normals, texcoords, new int[] {0, 1, 2, 3, 4, 5},
			null, null, true, true, 0.5F));
	}

	@Test
	void convertsGeneratedSmoothNormalIntoTangentSpace() {
		float[] smooth = ToonShaderGeometry.toTangentSpace(new float[] {0, 1, 0},
			new float[] {0, 0, 1}, new float[] {1, 0, 0, 1});

		assertArrayEquals(new float[] {0, 1, 0}, smooth, 1.0E-6F);
	}

	@Test
	void smoothsMatchingVerticesAcrossPrimitiveSlicesWithoutFlatteningHardEdges() {
		float[] smoothed = RenderedGltfModel.Primitive.smoothSplitNormals(
			new float[] {0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0},
			new float[] {0, 0, 1, 0, 0, 1, 0, 0.6F, 0.8F, 0, 1, 0}, 0.70710677F);

		assertArrayEquals(new float[] {0, 0.31622776F, 0.9486833F},
			new float[] {smoothed[0], smoothed[1], smoothed[2]}, 1.0E-6F);
		assertArrayEquals(new float[] {0, 0.31622776F, 0.9486833F},
			new float[] {smoothed[6], smoothed[7], smoothed[8]}, 1.0E-6F);
		assertArrayEquals(new float[] {0, 1, 0},
			new float[] {smoothed[9], smoothed[10], smoothed[11]}, 1.0E-6F);
	}

	@Test
	void honorsModelSmoothNormalAngle() {
		float[] positions = {0, 0, 0, 0, 0, 0};
		float[] normals = {0, 0, 1, 0.76604444F, 0, 0.64278764F};

		float[] preserved = RenderedGltfModel.Primitive.smoothSplitNormals(
			positions, normals, 0.70710677F);
		float[] smoothed = RenderedGltfModel.Primitive.smoothSplitNormals(positions, normals, 0.5F);

		assertArrayEquals(new float[] {0, 0, 1}, new float[] {preserved[0], preserved[1], preserved[2]}, 1.0E-6F);
		assertArrayEquals(new float[] {0.42261827F, 0, 0.9063078F},
			new float[] {smoothed[0], smoothed[1], smoothed[2]}, 1.0E-6F);
	}

	@Test
	void decodesOfficialEncodedSmoothNormal() {
		float[] smooth = ToonShaderGeometry.decodeSmoothNormals(new float[] {0.5F, 1.0F, 0.5F});

		assertArrayEquals(new float[] {0, 1, 0}, smooth, 1.0E-6F);
	}

	@Test
	void usesAnOrthogonalBasisOnlyWhenNoNormalMapNeedsUvTangents() {
		float[] positions = {0, 0, 0, 1, 0, 0, 0, 1, 0};
		float[] normals = {0, 0, 1, 0, 0, 1, 0, 0, 1};
		float[] degenerateUv = {0, 0, 0, 0, 0, 0};
		int[] indices = {0, 0, 0};

		assertNotNull(ToonShaderGeometry.create(positions, normals, degenerateUv, indices, null, null,
			false, true, 0.70710677F));
		assertNull(ToonShaderGeometry.create(positions, normals, degenerateUv, indices, null, null,
			true, true, 0.70710677F));
		assertNull(ToonShaderGeometry.create(positions, normals, degenerateUv, indices, null, null,
			false, false, 0.70710677F));
		assertNull(ToonShaderGeometry.create(positions, normals, degenerateUv, indices, null,
			new float[] {0.5F, 0.5F, 1.0F, 0.5F, 0.5F, 1.0F, 0.5F, 0.5F, 1.0F},
			false, true, 0.70710677F));
	}

	@Test
	void screenBoundsHoldEveryPointOfTheSphere() {
		int width = 854;
		int height = 480;
		Matrix4f near = new Matrix4f().perspective(1.2F, (float) width / height, 0.05F, 100.0F)
			.rotateX(0.2F).rotateY(0.3F).scale(1.4F);
		Matrix4f flat = new Matrix4f().ortho(-3.0F, 3.0F, -2.0F, 2.0F, -50.0F, 50.0F).rotateY(0.5F);
		// The first centre fills most of the picture from one block away, the way a close-up does.
		for (Matrix4f clip : new Matrix4f[] {near, flat}) {
			for (Vector3f center : new Vector3f[] {new Vector3f(0.3F, -0.6F, -1.3F), new Vector3f(-1.0F, 0.4F, -4.0F)}) {
				float[] reached = {Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
				for (int i = 0; i < 20_000; i++) {
					double z = 1.0 - 2.0 * (i + 0.5) / 20_000;
					double angle = i * 2.399963;
					double ring = Math.sqrt(1.0 - z * z);
					Vector4f p = new Vector4f((float) (Math.cos(angle) * ring), (float) (Math.sin(angle) * ring),
						(float) z, 0.0F).mul(0.8F).add(center.x, center.y, center.z, 1.0F).mul(clip);
					float x = (p.x / p.w * 0.5F + 0.5F) * width;
					float y = (p.y / p.w * 0.5F + 0.5F) * height;
					reached = new float[] {Math.min(reached[0], x), Math.min(reached[1], y),
						Math.max(reached[2], x), Math.max(reached[3], y)};
				}
				int[] bounds = ToonShaderGeometry.screenBounds(clip, center, 0.8, 0, width, height);
				assertEquals(Math.max(0.0F, reached[0]), bounds[0], 3.0F);
				assertEquals(Math.max(0.0F, reached[1]), bounds[1], 3.0F);
				assertEquals(Math.min(width, reached[2]), bounds[2], 3.0F);
				assertEquals(Math.min(height, reached[3]), bounds[3], 3.0F);
			}
		}
		assertArrayEquals(new int[] {0, 0, width, height},
			ToonShaderGeometry.screenBounds(near, new Vector3f(0.0F, 0.0F, -0.5F), 0.8, 0, width, height));
	}
}
