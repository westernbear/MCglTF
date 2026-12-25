package com.modularmods.mcgltf;

import static de.javagl.jgltf.model.GltfConstants.GL_TRIANGLES;
import static de.javagl.jgltf.model.GltfConstants.GL_TRIANGLE_FAN;
import static de.javagl.jgltf.model.GltfConstants.GL_TRIANGLE_STRIP;
import static de.javagl.jgltf.model.GltfConstants.GL_CLAMP_TO_EDGE;
import static de.javagl.jgltf.model.GltfConstants.GL_NEAREST;
import static de.javagl.jgltf.model.GltfConstants.GL_NEAREST_MIPMAP_LINEAR;
import static de.javagl.jgltf.model.GltfConstants.GL_NEAREST_MIPMAP_NEAREST;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import com.modularmods.mcgltf.api.GltfRenderable;
import com.modularmods.mcgltf.api.GltfRenderView;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import de.javagl.jgltf.model.AccessorByteData;
import de.javagl.jgltf.model.AccessorData;
import de.javagl.jgltf.model.AccessorFloatData;
import de.javagl.jgltf.model.AccessorIntData;
import de.javagl.jgltf.model.AccessorModel;
import de.javagl.jgltf.model.AccessorShortData;
import de.javagl.jgltf.model.GltfModel;
import de.javagl.jgltf.model.MaterialModel;
import de.javagl.jgltf.model.MeshModel;
import de.javagl.jgltf.model.MeshPrimitiveModel;
import de.javagl.jgltf.model.NodeModel;
import de.javagl.jgltf.model.SceneModel;
import de.javagl.jgltf.model.SkinModel;
import de.javagl.jgltf.model.TextureModel;
import de.javagl.jgltf.model.v2.MaterialModelV2;
import de.javagl.jgltf.model.v2.MaterialModelV2.AlphaMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;

/**
 * Minecraft 26.3 renderer that submits ordinary entity geometry. Iris can
 * therefore select its entity or hand pipeline without MCglTF touching GL state.
 */
public class RenderedGltfModel implements GltfRenderable {

	private static final AtomicInteger NEXT_MODEL_ID = new AtomicInteger();
	private static final float[] EMPTY_FLOATS = new float[0];
	/** Opts this submission into the optional MToon/ToonShader material path. */
	public static final int MTOON_OVERLAY_REQUEST = 15 << 16;
	/** Detail of the mesh that casts the shadow, as a share of the model's size: 2.5 cm on an avatar. */
	private static final float SHADOW_CELL = 1.0F / 64.0F;
	/** The darkest surface colour that survives the rounding of a shader pack's buffers. */
	private static final float DARKEST = 4.0F / 255.0F;
	public static final RenderView FULL_VIEW = new RenderView(Set.of(), Set.of(), Set.of(), Set.of(), Set.of());

	public final GltfModel gltfModel;
	public final List<RenderedGltfScene> renderedGltfScenes;
	private final List<Runnable> uploads = new ArrayList<>();

	public RenderedGltfModel(List<Runnable> cleanup, GltfModel gltfModel) {
		this(cleanup, gltfModel, null);
	}

	/**
	 * Decoding images and generating tangents takes seconds for a large avatar, so this may run on any thread. A model
	 * built off the render thread needs {@link #upload} there before it renders. {@code cleanup} receives tasks for the
	 * render thread, which are safe to run whether or not the model was uploaded.
	 */
	public RenderedGltfModel(List<Runnable> cleanup, GltfModel gltfModel, Path toonShaderProfilePath) {
		this.gltfModel = gltfModel;
		if (gltfModel.getSceneModels().isEmpty()) {
			this.renderedGltfScenes = List.of();
			return;
		}
		ToonShaderModel toonShader = ToonShaderModel.load(gltfModel, toonShaderProfilePath);
		TextureRegistry textures = new TextureRegistry(cleanup, uploads, NEXT_MODEL_ID.getAndIncrement(), gltfModel);
		Map<MaterialModel, MToonProfile> mtoonMaterials = mtoonMaterials(gltfModel);
		List<RenderedGltfScene> scenes = new ArrayList<>(gltfModel.getSceneModels().size());
		for (SceneModel sceneModel : gltfModel.getSceneModels()) {
			List<Primitive> primitives = new ArrayList<>();
			IdentityHashMap<NodeModel, Boolean> visited = new IdentityHashMap<>();
			for (NodeModel nodeModel : sceneModel.getNodeModels()) {
				collectPrimitives(nodeModel, textures, mtoonMaterials, toonShader, primitives, visited);
			}
			primitives.sort(Comparator.comparingInt(Primitive::sortOrder)
				.thenComparing(primitive -> primitive.sortOrder() == 0 ? primitive.textureKey() : ""));
			primitives.forEach(Primitive::createGpuMesh);
			float[] bounds = boundsOf(primitives);
			if (bounds != null) {
				float size = Math.max(bounds[3] - bounds[0], Math.max(bounds[4] - bounds[1], bounds[5] - bounds[2]));
				primitives.forEach(primitive -> primitive.createShadowCaster(size * SHADOW_CELL));
			}
			uploads.add(() -> GpuMesh.upload(primitives.stream().map(primitive -> primitive.gpuMesh)
				.filter(Objects::nonNull).toList()));
			scenes.add(new RenderedGltfScene(primitives, toonShader, bounds));
		}
		this.renderedGltfScenes = List.copyOf(scenes);
		if (RenderSystem.isOnRenderThread()) {
			upload();
		}
	}

	/** Moves textures and meshes to the GPU; render thread only. Does nothing once uploaded. */
	public void upload() {
		uploads.forEach(Runnable::run);
		uploads.clear();
	}

	private static float[] boundsOf(List<Primitive> primitives) {
		float minX = Float.POSITIVE_INFINITY;
		float minY = Float.POSITIVE_INFINITY;
		float minZ = Float.POSITIVE_INFINITY;
		float maxX = Float.NEGATIVE_INFINITY;
		float maxY = Float.NEGATIVE_INFINITY;
		float maxZ = Float.NEGATIVE_INFINITY;
		for (Primitive primitive : primitives) {
			float[] bounds = primitive.objectBounds;
			if (bounds == null) {
				continue;
			}
			minX = Math.min(minX, bounds[0]);
			minY = Math.min(minY, bounds[1]);
			minZ = Math.min(minZ, bounds[2]);
			maxX = Math.max(maxX, bounds[3]);
			maxY = Math.max(maxY, bounds[4]);
			maxZ = Math.max(maxZ, bounds[5]);
		}
		return minX > maxX ? null : new float[] {minX, minY, minZ, maxX, maxY, maxZ};
	}

	private static float[] boundsOfPositions(float[] positions) {
		float minX = Float.POSITIVE_INFINITY;
		float minY = Float.POSITIVE_INFINITY;
		float minZ = Float.POSITIVE_INFINITY;
		float maxX = Float.NEGATIVE_INFINITY;
		float maxY = Float.NEGATIVE_INFINITY;
		float maxZ = Float.NEGATIVE_INFINITY;
		for (int i = 0; i < positions.length; i += 3) {
			minX = Math.min(minX, positions[i]);
			minY = Math.min(minY, positions[i + 1]);
			minZ = Math.min(minZ, positions[i + 2]);
			maxX = Math.max(maxX, positions[i]);
			maxY = Math.max(maxY, positions[i + 1]);
			maxZ = Math.max(maxZ, positions[i + 2]);
		}
		return minX > maxX ? null : new float[] {minX, minY, minZ, maxX, maxY, maxZ};
	}

	public float[] sceneBounds(int sceneIndex) {
		return renderedGltfScenes.get(sceneIndex).bounds();
	}

	@Override
	public void submit(int sceneIndex, PoseStack poseStack, SubmitNodeCollector collector, int packedLight, int packedOverlay) {
		submit(sceneIndex, poseStack, collector, packedLight, packedOverlay, GltfRenderView.FULL);
	}

	public void submit(int sceneIndex, PoseStack poseStack, SubmitNodeCollector collector, int packedLight,
		int packedOverlay, boolean staticPose) {
		renderedGltfScenes.get(sceneIndex).submit(poseStack, collector, packedLight, packedOverlay, FULL_VIEW,
			staticPose);
	}

	@Override
	public void submit(int sceneIndex, PoseStack poseStack, SubmitNodeCollector collector, int packedLight,
		int packedOverlay, GltfRenderView view) {
		renderedGltfScenes.get(sceneIndex).submit(poseStack, collector, packedLight, packedOverlay, toInternal(view));
	}

	static RenderView toInternal(GltfRenderView view) {
		if (view == GltfRenderView.FULL) {
			return FULL_VIEW;
		}
		throw new IllegalArgumentException("Unsupported render view: " + view);
	}

	public record RenderView(Set<NodeModel> hiddenJoints, Set<NodeModel> hiddenNodes, Set<MeshModel> hiddenMeshes,
		Set<NodeModel> weightFilteredNodes, Set<MeshModel> weightFilteredMeshes) {
		public RenderView {
			hiddenJoints = identityCopy(hiddenJoints);
			hiddenNodes = identityCopy(hiddenNodes);
			hiddenMeshes = identityCopy(hiddenMeshes);
			weightFilteredNodes = identityCopy(weightFilteredNodes);
			weightFilteredMeshes = identityCopy(weightFilteredMeshes);
		}

		private static <T> Set<T> identityCopy(Set<T> source) {
			Set<T> copy = Collections.newSetFromMap(new IdentityHashMap<>());
			copy.addAll(source);
			return Collections.unmodifiableSet(copy);
		}
	}

	private static void collectPrimitives(NodeModel node, TextureRegistry textures,
		Map<MaterialModel, MToonProfile> mtoonMaterials,
		ToonShaderModel toonShader, List<Primitive> output,
		IdentityHashMap<NodeModel, Boolean> visited) {
		if (visited.put(node, Boolean.TRUE) != null) {
			return;
		}
		for (MeshModel mesh : node.getMeshModels()) {
			List<Primitive> meshPrimitives = new ArrayList<>();
			for (MeshPrimitiveModel primitive : mesh.getMeshPrimitiveModels()) {
				Primitive prepared = Primitive.create(node, mesh, primitive, textures,
					mtoonMaterials.getOrDefault(primitive.getMaterialModel(), MToonProfile.NONE),
					toonShader);
				if (prepared != null) {
					meshPrimitives.add(prepared);
				}
			}
			Primitive.smoothGeneratedNormals(meshPrimitives, toonShader.smoothNormalCosine());
			output.addAll(meshPrimitives);
		}
		for (NodeModel child : node.getChildren()) {
			collectPrimitives(child, textures, mtoonMaterials, toonShader, output, visited);
		}
	}

	static Map<MaterialModel, MToonProfile> mtoonMaterials(GltfModel gltfModel) {
		Map<MaterialModel, MToonProfile> result = new IdentityHashMap<>();
		Map<String, Object> extensions = gltfModel.getExtensions();
		List<MaterialModel> materials = gltfModel.getMaterialModels();
		if (extensions != null && extensions.get("VRM") instanceof Map<?, ?> vrm
			&& vrm.get("materialProperties") instanceof List<?> properties) {
			for (int i = 0; i < Math.min(materials.size(), properties.size()); i++) {
				MToonProfile profile = MToonProfile.from(properties.get(i));
				if (profile.enabled()) {
					result.put(materials.get(i), profile);
				}
			}
		}
		for (MaterialModel material : materials) {
			if (material.getExtensions() != null
				&& material.getExtensions().get("VRMC_materials_mtoon") instanceof Map<?, ?> mtoon) {
				result.put(material, MToonProfile.fromVrm1(mtoon));
			}
		}
		return result;
	}

	static int[] filterTriangles(int[] indices, boolean[] hiddenVertices) {
		int[] kept = new int[indices.length];
		int count = 0;
		for (int i = 0; i < indices.length; i += 3) {
			int a = indices[i];
			int b = indices[i + 1];
			int c = indices[i + 2];
			if (!hiddenVertices[a] && !hiddenVertices[b] && !hiddenVertices[c]) {
				kept[count++] = a;
				kept[count++] = b;
				kept[count++] = c;
			}
		}
		return count == indices.length ? indices : Arrays.copyOf(kept, count);
	}

	static final class FrameSnapshots {
		private final IdentityHashMap<NodeModel, Matrix4f> nodeTransforms = new IdentityHashMap<>();
		private final IdentityHashMap<NodeModel, SkinPalette> skinPalettes = new IdentityHashMap<>();
		private final IdentityHashMap<NodeModel, float[]> morphWeights = new IdentityHashMap<>();
		private final float[] transformScratch = new float[16];
		private final float[] matrixScratch = new float[16];

		void clear() {
			nodeTransforms.clear();
			skinPalettes.clear();
			morphWeights.clear();
		}

		Matrix4f nodeTransform(NodeModel node) {
			Matrix4f known = nodeTransforms.get(node);
			if (known != null) {
				return known;
			}
			NodeModel parent = node.getParent();
			Matrix4f parentTransform = parent == null ? null : nodeTransform(parent);
			Matrix4f transform = new Matrix4f().set(node.computeLocalTransform(transformScratch));
			if (parentTransform != null) {
				parentTransform.mul(transform, transform);
			}
			nodeTransforms.put(node, transform);
			return transform;
		}

		SkinPalette skinPalette(NodeModel node, SkinModel skin) {
			return skinPalettes.computeIfAbsent(node,
				ignored -> SkinPalette.capture(nodeTransform(node), skin, this));
		}

		float[] morphWeights(NodeModel node, MeshModel mesh) {
			// Live weights (no clone): Primitive.deform clones into its cache when it recomputes,
			// and Arrays.equals against that clone still detects in-place expression updates.
			return morphWeights.computeIfAbsent(node, ignored -> {
				float[] weights = node.getWeights();
				if (weights == null) {
					weights = mesh.getWeights();
				}
				return weights == null ? EMPTY_FLOATS : weights;
			});
		}
	}

	static final class Primitive {
		private static final int POSED_FLOATS = 6;
		/** Render-thread scratch shared by all primitives; valid only inside one {@link #render} call. */
		private static float[] posedScratch = new float[0];

		private final NodeModel node;
		private final MeshModel mesh;
		private final SkinModel skin;
		private final int vertexCount;
		private final int[] indices;
		private final float[] positions;
		private final float[] normals;
		private final boolean flatShaded;
		private final float[] texcoords;
		private final float[] entityTexcoords;
		private final float[] backTexcoords;
		private final int[] vertexColors;
		private final int[] toonVertexColors;
		private final float[][] morphPositions;
		private final float[][] morphNormals;
		private ToonShaderGeometry toonGeometry;
		private final boolean generatedSmoothNormals;
		private final int influences;
		private final int[] joints;
		private final float[] weights;
		private final PreparedMaterial material;
		private final IdentityHashMap<RenderView, int[]> viewIndices = new IdentityHashMap<>();
		private final IdentityHashMap<int[], int[]> quads = new IdentityHashMap<>();
		private GpuMesh gpuMesh;
		private Primitive shadowCaster;
		private DeformedGeometry cachedGeometry;
		private float[] cachedSkinRows;
		private float[] cachedMorphWeights;
		private final float[] objectBounds;

		private Primitive(NodeModel node, MeshModel mesh, SkinModel skin, int vertexCount, int[] indices,
			float[] positions, float[] normals, float[] texcoords, float[] backTexcoords, float[] colors,
			float[][] morphPositions,
			float[][] morphNormals, ToonShaderGeometry toonGeometry, boolean generatedSmoothNormals,
			int influences, int[] joints, float[] weights,
			PreparedMaterial material) {
			this.node = node;
			this.mesh = mesh;
			this.skin = skin;
			this.vertexCount = vertexCount;
			this.indices = indices;
			this.positions = positions;
			this.flatShaded = normals == null;
			this.normals = flatShaded ? upNormals(vertexCount) : normals;
			this.texcoords = texcoords;
			this.entityTexcoords = texcoords.clone();
			for (int v = 1; v < entityTexcoords.length; v += 2) {
				entityTexcoords[v] = material.textureV(entityTexcoords[v]);
			}
			this.backTexcoords = backTexcoords;
			this.vertexColors = new int[vertexCount];
			this.toonVertexColors = new int[vertexCount];
			for (int vertex = 0; vertex < vertexCount; vertex++) {
				int color = vertex * 4;
				toonVertexColors[vertex] = ARGB.color(toChannel(colors[color + 3]), toChannel(colors[color]),
					toChannel(colors[color + 1]), toChannel(colors[color + 2]));
				vertexColors[vertex] = ARGB.color(
					toChannel(colors[color + 3] * material.colorFactor()[3]),
					toChannel(colors[color] * material.colorFactor()[0]),
					toChannel(colors[color + 1] * material.colorFactor()[1]),
					toChannel(colors[color + 2] * material.colorFactor()[2]));
			}
			this.morphPositions = morphPositions;
			this.morphNormals = morphNormals;
			this.toonGeometry = toonGeometry;
			this.generatedSmoothNormals = generatedSmoothNormals;
			this.influences = influences;
			this.joints = joints;
			this.weights = weights;
			this.material = material;
			this.objectBounds = boundsOfPositions(positions);
		}

		private static float[] upNormals(int vertexCount) {
			float[] normals = new float[vertexCount * 3];
			for (int y = 1; y < normals.length; y += 3) {
				normals[y] = 1.0F;
			}
			return normals;
		}

		static Primitive create(NodeModel node, MeshModel mesh, MeshPrimitiveModel source, TextureRegistry textures,
			MToonProfile mtoon, ToonShaderModel toonShader) {
			AccessorModel positionAccessor = source.getAttributes().get("POSITION");
			if (positionAccessor == null || positionAccessor.getCount() == 0) {
				return null;
			}
			int sourceCount = positionAccessor.getCount();
			int[] indices = triangulate(source, sourceCount);
			if (indices.length == 0) {
				Constants.LOG.warn("Skipping unsupported or empty glTF primitive mode {}", source.getMode());
				return null;
			}

			// Exporters such as VRoid share one vertex stream between dozens of primitives. Keep only the vertices
			// this primitive draws, or every one of them would deform and upload the whole stream.
			int[] used = MeshKernels.compactIndices(indices, sourceCount);
			int vertexCount = used.length;
			Map<String, AccessorModel> attributes = source.getAttributes();
			float[] positions = readUsed(positionAccessor, sourceCount, 3, used);
			float[] normals = readUsed(attributes.get("NORMAL"), sourceCount, 3, used);
			if (normals != null) {
				MeshKernels.normalize(normals);
			}
			boolean faceProxy = normals != null && toonShader.isFace(source, source.getMaterialModel());
			if (faceProxy) {
				toonShader.applyFaceProxy(positions, normals, MeshKernels.gather(
					toonShader.headWeights(source, node.getSkinModel(), sourceCount), 1, used));
			}
			PreparedMaterial material = PreparedMaterial.create(source, source.getMaterialModel(), textures, mtoon, toonShader);
			AccessorModel texcoordAccessor = attributes.get("TEXCOORD_" + material.texCoordSet());
			float[] texcoords = texcoordAccessor == null
				? new float[vertexCount * 2] : readUsed(texcoordAccessor, sourceCount, 2, used);
			AccessorModel backTexcoordAccessor = attributes.get("TEXCOORD_1");
			float[] backTexcoords = backTexcoordAccessor == null
				? texcoords : readUsed(backTexcoordAccessor, sourceCount, 2, used);
			// The MToon specification ignores vertex colors; old VRoid Studio exports fill them with transparent black.
			float[] colors = MeshKernels.gather(
				readColors(mtoon.enabled() ? null : attributes.get("COLOR_0"), sourceCount), 4, used);
			boolean toon = toonShader.applies(source, source.getMaterialModel(), mtoon);
			AccessorModel tangentAccessor = attributes.get("TANGENT");
			float[] tangents = toon && tangentAccessor != null
				&& tangentAccessor.getAccessorData().getNumComponentsPerElement() >= 4
				? readUsed(tangentAccessor, sourceCount, 4, used) : null;
			AccessorModel smoothNormalAccessor = attributes.get("TEXCOORD_7");
			float[] encodedSmoothNormals = toon && smoothNormalAccessor != null
				&& smoothNormalAccessor.getAccessorData().getNumComponentsPerElement() >= 3
				? readUsed(smoothNormalAccessor, sourceCount, 3, used) : null;

			List<Map<String, AccessorModel>> targets = source.getTargets();
			float[][] morphPositions = new float[targets.size()][];
			float[][] morphNormals = new float[targets.size()][];
			for (int i = 0; i < targets.size(); i++) {
				morphPositions[i] = MeshKernels.dropZero(readUsed(targets.get(i).get("POSITION"), sourceCount, 3, used));
				// An expression must not bend the proxy back into the shape it hides.
				morphNormals[i] = faceProxy ? null
					: MeshKernels.dropZero(readUsed(targets.get(i).get("NORMAL"), sourceCount, 3, used));
			}

			SkinData skinData = SkinData.create(attributes, sourceCount, node.getSkinModel(), used);
			ToonShaderGeometry toonGeometry = toon
				? ToonShaderGeometry.create(positions, normals, texcoords, indices, tangents, encodedSmoothNormals,
					material.toonMaterial().requiresMappedTangents(),
					toonShader.allowGeneratedSmoothNormals(), toonShader.smoothNormalCosine()) : null;
			boolean generatedSmoothNormals = toon && encodedSmoothNormals == null
				&& toonShader.allowGeneratedSmoothNormals();
			if (material.toonMaterial() != null && toonGeometry == null) {
				Constants.LOG.warn("Skipping ToonShader for glTF material {} because NORMAL/TANGENT/smooth-normal data is invalid",
					source.getMaterialModel() == null ? "<default>" : source.getMaterialModel().getName());
			}

			Primitive primitive = new Primitive(node, mesh, node.getSkinModel(), vertexCount, indices, positions, normals,
				texcoords, backTexcoords, colors, morphPositions, morphNormals, toonGeometry,
				generatedSmoothNormals, skinData.influences(), skinData.joints(), skinData.weights(), material);
			textures.cleanup.add(primitive::releaseGpuMesh);
			return primitive;
		}

		static void smoothGeneratedNormals(List<Primitive> primitives, float smoothNormalCosine) {
			int componentCount = 0;
			boolean needed = false;
			for (Primitive primitive : primitives) {
				if (primitive.toonGeometry != null) {
					componentCount += primitive.positions.length;
					needed |= primitive.generatedSmoothNormals;
				}
			}
			if (!needed) {
				return;
			}

			float[] positions = new float[componentCount];
			float[] normals = new float[componentCount];
			int offset = 0;
			for (Primitive primitive : primitives) {
				if (primitive.toonGeometry == null) {
					continue;
				}
				System.arraycopy(primitive.positions, 0, positions, offset, primitive.positions.length);
				System.arraycopy(primitive.normals, 0, normals, offset, primitive.normals.length);
				offset += primitive.positions.length;
			}

			float[] smoothed = smoothSplitNormals(positions, normals, smoothNormalCosine);
			offset = 0;
			for (Primitive primitive : primitives) {
				if (primitive.toonGeometry == null) {
					continue;
				}
				int length = primitive.positions.length;
				if (primitive.generatedSmoothNormals) {
					float[] tangentSpace = ToonShaderGeometry.toTangentSpace(
						Arrays.copyOfRange(smoothed, offset, offset + length), primitive.normals,
						primitive.toonGeometry.tangents());
					if (tangentSpace != null) {
						primitive.toonGeometry = new ToonShaderGeometry(primitive.toonGeometry.tangents(),
							tangentSpace);
					}
				}
				offset += length;
			}
		}

		static float[] smoothSplitNormals(float[] positions, float[] normals, float smoothNormalCosine) {
			if (normals == null) {
				return null;
			}
			Map<PositionKey, List<Integer>> verticesByPosition = new HashMap<>();
			for (int vertex = 0; vertex < positions.length / 3; vertex++) {
				int offset = vertex * 3;
				PositionKey key = new PositionKey(Float.floatToIntBits(positions[offset]),
					Float.floatToIntBits(positions[offset + 1]), Float.floatToIntBits(positions[offset + 2]));
				verticesByPosition.computeIfAbsent(key, ignored -> new ArrayList<>()).add(vertex);
			}

			float[] smoothed = normals.clone();
			for (List<Integer> group : verticesByPosition.values()) {
				if (group.size() < 2) {
					continue;
				}
				for (int vertex : group) {
					int target = vertex * 3;
					float x = 0.0F;
					float y = 0.0F;
					float z = 0.0F;
					for (int neighbor : group) {
						int source = neighbor * 3;
						float dot = normals[target] * normals[source]
							+ normals[target + 1] * normals[source + 1]
							+ normals[target + 2] * normals[source + 2];
						if (dot >= smoothNormalCosine) {
							x += normals[source];
							y += normals[source + 1];
							z += normals[source + 2];
						}
					}
					float length = (float) Math.sqrt(x * x + y * y + z * z);
					if (length > 1.0E-6F) {
						smoothed[target] = x / length;
						smoothed[target + 1] = y / length;
						smoothed[target + 2] = z / length;
					}
				}
			}
			return smoothed;
		}

		void submit(PoseStack poseStack, SubmitNodeCollector collector, int packedLight, int packedOverlay,
			FrameSnapshots snapshots, boolean shaderModActive, ToonShaderModel.Frame toonFrame, RenderView view) {
			float[] scale = node.getScale();
			if (scale != null && scale[0] == 0.0F && scale[1] == 0.0F && scale[2] == 0.0F) {
				return;
			}
			int[] submittedIndices = indicesFor(view);
			if (submittedIndices.length == 0) {
				return;
			}

			Matrix4f nodeTransform = snapshots.nodeTransform(node);
			SkinPalette palette = skin == null || influences == 0 ? null : snapshots.skinPalette(node, skin);
			float[] currentMorphWeights = morphPositions.length == 0 ? EMPTY_FLOATS : snapshots.morphWeights(node, mesh);
			boolean mtoonRequested = packedOverlay == MTOON_OVERLAY_REQUEST;
			boolean toonPath = shaderModActive && mtoonRequested && material.toonMaterial() != null
				&& toonGeometry != null;
			// ponytail: Iris shader packs can overexpose a full-bright lightmap; use scene light until
			// the standard submission API exposes an explicit unlit-material flag.
			int light = material.unlit() && !shaderModActive ? LightCoordsUtil.FULL_BRIGHT : packedLight;
			int overlay = mtoonRequested ? OverlayTexture.NO_OVERLAY : packedOverlay;

			poseStack.pushPose();
			poseStack.mulPose(nodeTransform);
			// A shader pack only lights vertices it receives in Minecraft's own entity format, so a primitive it
			// shades itself is the one case that still deforms on the CPU.
			if (!(toonPath || !shaderModActive) || !submitGpu(poseStack, collector, submittedIndices, palette,
				currentMorphWeights, light, overlay, toonPath, mtoonRequested, toonFrame)) {
				DeformedGeometry geometry = deform(palette, currentMorphWeights);
				collector.submitCustomGeometry(poseStack, material.renderType(),
					(pose, consumer) -> render(pose, consumer, light, overlay, geometry, submittedIndices));
			}
			poseStack.popPose();
		}

		/**
		 * Submits a coarse copy to the shadow map of a shader pack. A texel of that map covers several centimetres, and
		 * the pack only reads vertices in Minecraft's own format, so the full mesh would cost much and show nothing.
		 */
		void submitShadow(PoseStack poseStack, SubmitNodeCollector collector, int packedLight,
			FrameSnapshots snapshots, RenderView view) {
			if (shadowCaster != null) {
				shadowCaster.submit(poseStack, collector, packedLight, OverlayTexture.NO_OVERLAY, snapshots, true, null,
					view);
			}
		}

		// ponytail: expressions do not move the shadow; keep the morph targets if a model reshapes its body with them.
		private void createShadowCaster(float cell) {
			int[] triangles = MeshKernels.simplify(indices, positions, texcoords, influences, joints, weights, cell);
			if (triangles.length == 0) {
				return;
			}
			int[] used = MeshKernels.compactIndices(triangles, vertexCount);
			float[] white = new float[used.length * 4];
			Arrays.fill(white, 1.0F);
			float[] uv = MeshKernels.gather(texcoords, 2, used);
			shadowCaster = new Primitive(node, mesh, skin, used.length, triangles, MeshKernels.gather(positions, 3, used),
				MeshKernels.gather(normals, 3, used), uv, uv, white, new float[0][], new float[0][], null, false,
				influences, influences == 0 ? joints : MeshKernels.gather(joints, influences, used),
				influences == 0 ? weights : MeshKernels.gather(weights, influences, used), material);
		}

		/** Submits the resident mesh, or returns false when this pose or collector needs the CPU path. */
		private boolean submitGpu(PoseStack poseStack, SubmitNodeCollector collector, int[] submittedIndices,
			SkinPalette palette, float[] currentMorphWeights, int light, int overlay, boolean toonPath,
			boolean mtoonRequested, ToonShaderModel.Frame toonFrame) {
			// A receiver may still hold this model after a resource reload that could not replace it.
			if (gpuMesh == null || !gpuMesh.canDeform(currentMorphWeights)) {
				return false;
			}
			GpuMesh mesh = gpuMesh;
			float[] skinRows = palette == null ? null : palette.rows();
			float[] morphWeights = currentMorphWeights.clone();
			if (toonPath) {
				collector.submitCustomGeometry(poseStack, material.renderType(),
					(pose, consumer) -> material.toonMaterial().queue(pose, mesh, submittedIndices, skinRows,
						morphWeights, light, toonFrame, objectBounds));
				return true;
			}
			boolean outline = mtoonRequested && !material.gpu().blend()
				&& (material.toonMaterial() == null || material.toonMaterial().hasOutline());
			return GltfFeatureRenderer.submit(collector, new GltfFeatureRenderer.Submit(poseStack.last().copy(),
				material.gpu(), mesh, submittedIndices, skinRows, morphWeights, light, overlay,
				toonFrame == null ? null : toonFrame.mainLightDirection(), outline));
		}

		private void createGpuMesh() {
			gpuMesh = new GpuMesh(positions, flatShaded ? null : normals, texcoords, backTexcoords, toonVertexColors,
				toonGeometry, influences, joints, weights, morphPositions, morphNormals);
		}

		private void releaseGpuMesh() {
			if (gpuMesh != null) {
				gpuMesh.close();
				gpuMesh = null;
			}
		}

		private void render(PoseStack.Pose pose, VertexConsumer consumer, int packedLight, int packedOverlay,
			DeformedGeometry geometry, int[] submittedIndices) {
			int[] corners = quads.computeIfAbsent(submittedIndices,
				triangles -> MeshKernels.quads(triangles, positions, !flatShaded));
			// Each vertex is shared by about six corners, so pose it once instead of once per corner.
			float[] posed = posedVertices(pose, geometry);
			Vector3f faceNormal = new Vector3f();
			for (int quad = 0; quad < corners.length; quad += 4) {
				if (flatShaded) {
					float[] normal = MeshKernels.faceNormal(geometry.positions, corners[quad], corners[quad + 1],
						corners[quad + 2]);
					pose.transformNormal(normal[0], normal[1], normal[2], faceNormal);
				}
				for (int corner = quad; corner < quad + 4; corner++) {
					int vertex = corners[corner];
					int p = vertex * POSED_FLOATS;
					consumer.addVertex(posed[p], posed[p + 1], posed[p + 2], vertexColors[vertex],
						entityTexcoords[vertex * 2], entityTexcoords[vertex * 2 + 1], packedOverlay, packedLight,
						flatShaded ? faceNormal.x : posed[p + 3], flatShaded ? faceNormal.y : posed[p + 4],
						flatShaded ? faceNormal.z : posed[p + 5]);
				}
			}
		}

		private float[] posedVertices(PoseStack.Pose pose, DeformedGeometry geometry) {
			if (posedScratch.length < vertexCount * POSED_FLOATS) {
				posedScratch = new float[vertexCount * POSED_FLOATS];
			}
			float[] posed = posedScratch;
			float[] source = geometry.positions;
			float[] sourceNormals = geometry.normals;
			Matrix4f matrix = pose.pose();
			float m00 = matrix.m00(), m01 = matrix.m01(), m02 = matrix.m02();
			float m10 = matrix.m10(), m11 = matrix.m11(), m12 = matrix.m12();
			float m20 = matrix.m20(), m21 = matrix.m21(), m22 = matrix.m22();
			float m30 = matrix.m30(), m31 = matrix.m31(), m32 = matrix.m32();
			Vector3f normal = new Vector3f();
			for (int vertex = 0, p = 0, out = 0; vertex < vertexCount; vertex++, p += 3, out += POSED_FLOATS) {
				float nx = sourceNormals[p];
				float ny = sourceNormals[p + 1];
				float nz = sourceNormals[p + 2];
				float x = source[p];
				float y = source[p + 1];
				float z = source[p + 2];
				posed[out] = m00 * x + m10 * y + m20 * z + m30;
				posed[out + 1] = m01 * x + m11 * y + m21 * z + m31;
				posed[out + 2] = m02 * x + m12 * y + m22 * z + m32;
				pose.transformNormal(nx, ny, nz, normal);
				posed[out + 3] = normal.x;
				posed[out + 4] = normal.y;
				posed[out + 5] = normal.z;
			}
			return posed;
		}

		private int[] indicesFor(RenderView view) {
			if (view == FULL_VIEW) {
				return indices;
			}
			return viewIndices.computeIfAbsent(view, this::buildViewIndices);
		}

		private int[] buildViewIndices(RenderView view) {
			if (view.hiddenNodes().contains(node) || view.hiddenMeshes().contains(mesh)) {
				return new int[0];
			}
			if (!view.weightFilteredNodes().contains(node) && !view.weightFilteredMeshes().contains(mesh)) {
				return indices;
			}
			if (view.hiddenJoints().contains(node)) {
				return new int[0];
			}
			if (skin == null || influences == 0) {
				return indices;
			}

			List<NodeModel> skinJoints = skin.getJoints();
			boolean[] hiddenVertices = new boolean[vertexCount];
			for (int vertex = 0; vertex < vertexCount; vertex++) {
				int offset = vertex * influences;
				for (int influence = 0; influence < influences; influence++) {
					int joint = joints[offset + influence];
					if (weights[offset + influence] > 0.0F && joint >= 0 && joint < skinJoints.size()
						&& view.hiddenJoints().contains(skinJoints.get(joint))) {
						hiddenVertices[vertex] = true;
						break;
					}
				}
			}
			return filterTriangles(indices, hiddenVertices);
		}

		private DeformedGeometry deform(SkinPalette palette, float[] currentMorphWeights) {
			float[] skinRows = palette == null ? null : palette.rows();
			if (cachedGeometry != null && Arrays.equals(cachedMorphWeights, currentMorphWeights)
				&& (skinRows == cachedSkinRows || Arrays.equals(skinRows, cachedSkinRows))) {
				return cachedGeometry;
			}
			float[] deformedPositions = positions.clone();
			float[] deformedNormals = normals.clone();
			for (int i = 0; i < Math.min(currentMorphWeights.length, morphPositions.length); i++) {
				if (currentMorphWeights[i] != 0.0F) {
					MeshKernels.morph(deformedPositions, morphPositions[i], currentMorphWeights[i]);
					MeshKernels.morph(deformedNormals, morphNormals[i], currentMorphWeights[i]);
				}
			}
			if (skinRows != null) {
				MeshKernels.skin(deformedPositions, deformedNormals, influences, joints, weights, skinRows);
			}
			MeshKernels.normalize(deformedNormals);
			cachedGeometry = new DeformedGeometry(deformedPositions, deformedNormals);
			cachedMorphWeights = currentMorphWeights.clone();
			cachedSkinRows = skinRows;
			return cachedGeometry;
		}

		int submittedVertexCount() {
			return quads.computeIfAbsent(indices,
				triangles -> MeshKernels.quads(triangles, positions, !flatShaded)).length;
		}

		int sortOrder() {
			return material.gpu().blend() ? 1 : 0;
		}

		String textureKey() {
			return material.gpu().texture().toString();
		}
	}

	private record PositionKey(int x, int y, int z) {
	}

	private record DeformedGeometry(float[] positions, float[] normals) {
	}

	private record SkinData(int influences, int[] joints, float[] weights) {
		static SkinData create(Map<String, AccessorModel> attributes, int vertexCount, SkinModel skin, int[] used) {
			if (skin == null || !attributes.containsKey("JOINTS_0") || !attributes.containsKey("WEIGHTS_0")) {
				return new SkinData(0, new int[0], new float[0]);
			}
			boolean secondSet = attributes.containsKey("JOINTS_1") && attributes.containsKey("WEIGHTS_1");
			int influences = secondSet ? 8 : 4;
			int[] joints = new int[vertexCount * influences];
			float[] weights = new float[vertexCount * influences];
			readInfluences(attributes.get("JOINTS_0"), attributes.get("WEIGHTS_0"), vertexCount, 0, influences,
				joints, weights);
			if (secondSet) {
				readInfluences(attributes.get("JOINTS_1"), attributes.get("WEIGHTS_1"), vertexCount, 4, influences,
					joints, weights);
			}
			for (int vertex = 0; vertex < vertexCount; vertex++) {
				int offset = vertex * influences;
				float sum = 0.0F;
				for (int i = 0; i < influences; i++) {
					sum += weights[offset + i];
				}
				if (sum > 1.0E-6F && sum != 1.0F) {
					for (int i = 0; i < influences; i++) {
						weights[offset + i] /= sum;
					}
				}
			}
			return new SkinData(influences, MeshKernels.gather(joints, influences, used),
				MeshKernels.gather(weights, influences, used));
		}

		private static void readInfluences(AccessorModel jointAccessor, AccessorModel weightAccessor, int vertexCount,
			int destinationComponent, int influences, int[] joints, float[] weights) {
			AccessorData jointData = jointAccessor.getAccessorData();
			AccessorData weightData = weightAccessor.getAccessorData();
			int count = Math.min(vertexCount, Math.min(jointAccessor.getCount(), weightAccessor.getCount()));
			for (int vertex = 0; vertex < count; vertex++) {
				for (int component = 0; component < 4; component++) {
					int destination = vertex * influences + destinationComponent + component;
					joints[destination] = readInt(jointData, vertex, component);
					weights[destination] = readFloat(weightAccessor, weightData, vertex, component);
				}
			}
		}
	}

	/** Joint matrices of one pose as {@link MeshKernels#ROW_FLOATS} floats each; never mutated after capture. */
	private record SkinPalette(float[] rows) {
		static SkinPalette capture(Matrix4f nodeTransform, SkinModel skin, FrameSnapshots snapshots) {
			Matrix4f inverseNode = nodeTransform.invert(new Matrix4f());
			Matrix4f bindShape = new Matrix4f().set(skin.getBindShapeMatrix(snapshots.matrixScratch));
			List<NodeModel> jointNodes = skin.getJoints();
			float[] rows = new float[jointNodes.size() * MeshKernels.ROW_FLOATS];
			Matrix4f matrix = new Matrix4f();
			Matrix4f inverseBind = new Matrix4f();
			for (int joint = 0; joint < jointNodes.size(); joint++) {
				inverseNode.mul(snapshots.nodeTransform(jointNodes.get(joint)), matrix)
					.mul(inverseBind.set(skin.getInverseBindMatrix(joint, snapshots.matrixScratch)))
					.mul(bindShape);
				MeshKernels.writeRows(matrix, rows, joint * MeshKernels.ROW_FLOATS);
			}
			return new SkinPalette(rows);
		}
	}

	static record MToonProfile(boolean enabled, int shadeTextureIndex, int shadeTint, int toonControl,
		float shadeShift, float shadingToony, float giEqualization, int normalTextureIndex,
		int emissionTextureIndex, int matcapTextureIndex,
		int rimTextureIndex, int outlineWidthTextureIndex, Vector4f shadeColor, Vector4f emissionColor,
		Vector4f rimColor, Vector4f outlineColor, float rimLightingMix, float rimFresnelPower, float rimLift,
		boolean outline, boolean outlineScreenSpace, float outlineWidth, float outlineDistanceFar,
		float outlineLightingMix, boolean outlineDistanceFade, Vector4f mainColor) {
		static final MToonProfile NONE = new MToonProfile(false, -1, 0xFFFFFFFF, 0,
			0.0F, 0.9F, 0.0F, -1, -1, -1, -1, -1, new Vector4f(1.0F), new Vector4f(), new Vector4f(),
			new Vector4f(0.1F, 0.08F, 0.12F, 1.0F), 0.0F, 3.0F, 0.0F, false, false,
			0.0F, 1.0F, 1.0F, false, null);

		/**
		 * The base color as sRGB. VRM 0.x stores it beside the glTF factor, which its old exporters did not convert
		 * to linear.
		 */
		float[] baseColor(float[] factor) {
			if (mainColor != null) {
				return new float[] {mainColor.x, mainColor.y, mainColor.z, mainColor.w};
			}
			float[] color = factor.clone();
			for (int channel = 0; enabled && channel < 3; channel++) {
				color[channel] = (float) Math.pow(color[channel], 1.0 / 2.2);
			}
			return color;
		}

		static MToonProfile from(Object value) {
			if (!(value instanceof Map<?, ?> material) || !"VRM/MToon".equals(material.get("shader"))) {
				return NONE;
			}
			int textureIndex = integer(mapValue(material, "textureProperties", "_ShadeTexture"), -1);
			float shadeShift = number(mapValue(material, "floatProperties", "_ShadeShift"), 0.0F);
			float shadeToony = number(mapValue(material, "floatProperties", "_ShadeToony"), 0.5F);
			float rimFresnelPower = number(mapValue(material, "floatProperties", "_RimFresnelPower"), 3.0F);
			Vector4f shadeColor = color(mapValue(material, "vectorProperties", "_ShadeColor"), new Vector4f(1.0F));
			int outlineMode = integer(mapValue(material, "floatProperties", "_OutlineWidthMode"), 0);
			return new MToonProfile(true, textureIndex, packed(shadeColor),
				toonControl(shadeShift, shadeToony, rimFresnelPower), shadeShift, shadeToony,
				number(mapValue(material, "floatProperties", "_IndirectLightIntensity"), 0.0F),
				integer(mapValue(material, "textureProperties", "_BumpMap"), -1),
				integer(mapValue(material, "textureProperties", "_EmissionMap"), -1),
				integer(mapValue(material, "textureProperties", "_SphereAdd"), -1),
				integer(mapValue(material, "textureProperties", "_RimTexture"), -1),
				integer(mapValue(material, "textureProperties", "_OutlineWidthTexture"), -1), shadeColor,
				color(mapValue(material, "vectorProperties", "_EmissionColor"), new Vector4f()),
				color(mapValue(material, "vectorProperties", "_RimColor"), new Vector4f()),
				color(mapValue(material, "vectorProperties", "_OutlineColor"),
					new Vector4f(0.1F, 0.08F, 0.12F, 1.0F)),
				number(mapValue(material, "floatProperties", "_RimLightingMix"), 0.0F), rimFresnelPower,
				number(mapValue(material, "floatProperties", "_RimLift"), 0.0F), outlineMode != 0,
				outlineMode == 2, number(mapValue(material, "floatProperties", "_OutlineWidth"), 0.0F),
				number(mapValue(material, "floatProperties", "_OutlineScaledMaxDistance"), 1.0F),
				number(mapValue(material, "floatProperties", "_OutlineLightingMix"), 1.0F), true,
				mapValue(material, "vectorProperties", "_Color") instanceof List<?> color
					? color(color, new Vector4f(1.0F)) : null);
		}

		static MToonProfile fromVrm1(Map<?, ?> material) {
			float shadeShift = number(material.get("shadingShiftFactor"), 0.0F);
			float shadeToony = number(material.get("shadingToonyFactor"), 0.9F);
			float rimFresnelPower = number(material.get("parametricRimFresnelPowerFactor"), 5.0F);
			Vector4f shadeColor = color(material.get("shadeColorFactor"), new Vector4f(1.0F));
			String outlineMode = material.get("outlineWidthMode") instanceof String value ? value : "none";
			return new MToonProfile(true, textureInfo(material.get("shadeMultiplyTexture")), packed(shadeColor),
				toonControl(shadeShift, shadeToony, rimFresnelPower), shadeShift, shadeToony,
				number(material.get("giEqualizationFactor"), 0.9F), -1, -1,
				textureInfo(material.get("matcapTexture")),
				textureInfo(material.get("rimMultiplyTexture")), textureInfo(material.get("outlineWidthMultiplyTexture")),
				shadeColor, new Vector4f(),
				color(material.get("parametricRimColorFactor"), new Vector4f()),
				color(material.get("outlineColorFactor"), new Vector4f(0.1F, 0.08F, 0.12F, 1.0F)),
				number(material.get("rimLightingMixFactor"), 0.0F), rimFresnelPower,
				number(material.get("parametricRimLiftFactor"), 0.0F), !"none".equals(outlineMode),
				"screenCoordinates".equals(outlineMode), number(material.get("outlineWidthFactor"), 0.0F) * 100.0F,
				1.0F, number(material.get("outlineLightingMixFactor"), 1.0F), false, null);
		}

		private static Object mapValue(Map<?, ?> source, String key, String nestedKey) {
			Object nested = source.get(key);
			return nested instanceof Map<?, ?> map ? map.get(nestedKey) : null;
		}

		private static int integer(Object value, int fallback) {
			return value instanceof Number number ? number.intValue() : fallback;
		}

		private static float number(Object value, float fallback) {
			return value instanceof Number number ? number.floatValue() : fallback;
		}

		private static int textureInfo(Object value) {
			return value instanceof Map<?, ?> texture ? integer(texture.get("index"), -1) : -1;
		}

		private static int toonControl(float shadeShift, float shadeToony, float rimFresnelPower) {
			int toony = Math.round(Math.max(0.0F, Math.min(1.0F, shadeToony)) * 7.0F);
			int shift = Math.round(Math.max(-1.0F, Math.min(1.0F, shadeShift)) * 3.0F) + 3;
			int rim = rimFresnelPower < 1.5F ? 0 : rimFresnelPower < 3.0F ? 1
				: rimFresnelPower < 6.0F ? 2 : 3;
			return (toony << 5) | (shift << 2) | rim;
		}

		private static Vector4f color(Object value, Vector4f fallback) {
			if (!(value instanceof List<?> color) || color.size() < 3) {
				return new Vector4f(fallback);
			}
			return new Vector4f(component(color, 0, fallback.x), component(color, 1, fallback.y),
				component(color, 2, fallback.z), component(color, 3, fallback.w));
		}

		private static float component(List<?> values, int index, float fallback) {
			return index < values.size() && values.get(index) instanceof Number number
				? Math.max(0.0F, Math.min(1.0F, number.floatValue())) : fallback;
		}

		private static int packed(Vector4f color) {
			return ARGB.color(toChannel(color.w), toChannel(color.x), toChannel(color.y), toChannel(color.z));
		}
	}

	/** {@code renderType} draws CPU vertices with Minecraft's or a shader pack's entity shader, {@code gpu} the resident mesh. */
	private record PreparedMaterial(RenderType renderType, GltfFeatureRenderer.Material gpu, float[] colorFactor,
		boolean unlit, int texCoordSet, MToonAtlas mtoonAtlas, ToonShaderMaterial toonMaterial) {
		float textureV(float v) {
			if (mtoonAtlas == null) {
				return v;
			}
			float normalized = mtoonAtlas.repeatV() ? v - (float) Math.floor(v) : Math.max(0.0F, Math.min(1.0F, v));
			return mtoonAtlas.vOffset() + normalized * mtoonAtlas.vScale();
		}

		static PreparedMaterial create(MeshPrimitiveModel primitive, MaterialModel source, TextureRegistry textures,
			MToonProfile mtoon,
			ToonShaderModel toonShader) {
			TextureModel baseTexture = null;
			TextureModel normalTexture = null;
			TextureModel emissionTexture = null;
			float normalScale = 1.0F;
			float[] colorFactor = new float[] {1.0F, 1.0F, 1.0F, 1.0F};
			Vector4f emissionColor = new Vector4f(mtoon.emissionColor());
			AlphaMode alphaMode = AlphaMode.OPAQUE;
			float alphaCutoff = 0.5F;
			boolean doubleSided = false;
			int texCoordSet = 0;
			boolean unlit = source != null && source.getExtensions() != null
				&& source.getExtensions().containsKey("KHR_materials_unlit");
			if (source instanceof MaterialModelV2 material) {
				baseTexture = material.getBaseColorTexture();
				normalTexture = material.getNormalTexture();
				normalScale = material.getNormalScale();
				emissionTexture = material.getEmissiveTexture();
				colorFactor = mtoon.baseColor(material.getBaseColorFactor());
				float[] factor = material.getEmissiveFactor();
				if (factor != null && factor.length >= 3) {
					emissionColor.set(factor[0], factor[1], factor[2], 1.0F);
				}
				alphaMode = material.getAlphaMode();
				alphaCutoff = material.getAlphaCutoff();
				doubleSided = material.isDoubleSided();
				texCoordSet = material.getBaseColorTexcoord() == null ? 0 : material.getBaseColorTexcoord();
			}
			boolean black = colorFactor[0] + colorFactor[1] + colorFactor[2] <= 0.0F;
			if (black) {
				// Black times any texture is black, so only the matcap shows; a cut-out still needs the alpha.
				baseTexture = alphaMode == AlphaMode.OPAQUE ? null : baseTexture;
				TextureModel matcap = textures.textureAt(mtoon.matcapTextureIndex());
				try (NativeImage image = matcap == null ? null : TextureRegistry.readImage(matcap)) {
					colorFactor = matcapColor(colorFactor[3], image);
				}
			}
			// The toon pass takes linear colours. The factor of a plain glTF material already is one.
			double power = mtoon.enabled() || black ? 2.2 : 1.0;
			Vector4f toonColor = new Vector4f((float) Math.pow(colorFactor[0], power),
				(float) Math.pow(colorFactor[1], power), (float) Math.pow(colorFactor[2], power), colorFactor[3]);

			AlphaPolicy policy = switch (alphaMode) {
				case OPAQUE -> doubleSided || unlit ? AlphaPolicy.OPAQUE : AlphaPolicy.NONE;
				case MASK -> new AlphaPolicy(Math.max(0, Math.min(255,
					Math.round(alphaCutoff / Math.max(colorFactor[3], 1.0E-6F) * 255.0F))), false);
				case BLEND -> AlphaPolicy.NONE;
			};
			TextureModel shadeTexture = mtoon.enabled() && mtoon.shadeTextureIndex() >= 0 && !black
				? textures.textureAt(mtoon.shadeTextureIndex()) : baseTexture;
			MToonAtlas mtoonAtlas = mtoon.enabled()
				? textures.resolveMToonAtlas(baseTexture, shadeTexture, policy, black ? -1 : mtoon.shadeTint(),
					mtoon.toonControl()) : null;
			Identifier texture = mtoonAtlas == null ? textures.resolve(baseTexture, policy) : mtoonAtlas.texture();
			RenderType renderType = switch (alphaMode) {
				case OPAQUE -> doubleSided ? RenderTypes.entityCutout(texture) : RenderTypes.entitySolid(texture);
				case MASK -> doubleSided ? RenderTypes.entityCutout(texture) : RenderTypes.entityCutoutCull(texture);
				case BLEND -> RenderTypes.entityTranslucent(texture);
			};
			GltfFeatureRenderer.Material gpu = new GltfFeatureRenderer.Material(texture, colorFactor,
				mtoonAtlas == null ? null : new float[] {mtoonAtlas.vScale(), mtoonAtlas.vOffset()},
				mtoonAtlas != null && mtoonAtlas.repeatV(), alphaMode == AlphaMode.MASK, alphaMode == AlphaMode.BLEND,
				!doubleSided);
			ToonShaderMaterial toonMaterial = toonShader.material(primitive, source, textures, mtoon,
				new ToonShaderMaterial.Inputs(baseTexture, shadeTexture, normalTexture, emissionTexture,
					policy, alphaMode, alphaCutoff, doubleSided, toonColor, emissionColor, normalScale));
			return new PreparedMaterial(renderType, gpu, colorFactor, unlit, texCoordSet, mtoonAtlas, toonMaterial);
		}
	}

	/**
	 * The colour of a surface that is plain black under its matcap, as metal often is: the matcap's median, so that
	 * a matcap which only lights the rim leaves black cloth black. Never quite black, because shader packs that
	 * normalize the surface colour turn that into glare.
	 */
	static float[] matcapColor(float alpha, NativeImage matcap) {
		float[] color = {DARKEST, DARKEST, DARKEST, alpha};
		for (int channel = 0; matcap != null && channel < 3; channel++) {
			int[] histogram = new int[256];
			int count = matcap.getWidth() * matcap.getHeight();
			for (int pixel = 0; pixel < count; pixel++) {
				histogram[matcap.getPixel(pixel % matcap.getWidth(), pixel / matcap.getWidth())
					>> 16 - 8 * channel & 0xFF]++;
			}
			int median = 0;
			for (int seen = histogram[0]; 2 * seen < count; seen += histogram[median]) {
				median++;
			}
			color[channel] = Math.max(median / 255.0F, DARKEST);
		}
		return color;
	}

	private record MToonAtlas(Identifier texture, float vScale, float vOffset, boolean repeatV) {
	}

	static record AlphaPolicy(int cutoff, boolean forceOpaque) {
		static final AlphaPolicy NONE = new AlphaPolicy(-1, false);
		static final AlphaPolicy OPAQUE = new AlphaPolicy(-1, true);
	}

	static final class TextureRegistry {
		private final List<Runnable> cleanup;
		private final List<Runnable> uploads;
		private final int modelId;
		private final TextureManager textureManager = Minecraft.getInstance().getTextureManager();
		private final List<TextureModel> sourceTextures;
		private final Map<TextureKey, Identifier> textures = new HashMap<>();
		private final Map<Path, Identifier> externalTextures = new HashMap<>();
		private final Map<MToonAtlasKey, MToonAtlas> mtoonAtlases = new HashMap<>();
		private int nextTextureId;
		private Identifier white;
		private Identifier flatNormal;

		TextureRegistry(List<Runnable> cleanup, List<Runnable> uploads, int modelId, GltfModel gltfModel) {
			this.cleanup = cleanup;
			this.uploads = uploads;
			this.modelId = modelId;
			this.sourceTextures = gltfModel.getTextureModels();
		}

		Identifier resolve(TextureModel texture, AlphaPolicy policy) {
			TextureKey key = new TextureKey(texture, policy);
			Identifier existing = textures.get(key);
			if (existing != null) {
				return existing;
			}

			NativeImage image = readImage(texture);
			applyAlphaPolicy(image, policy);
			Identifier identifier = register(image, texture, false);
			textures.put(key, identifier);
			return identifier;
		}

		Identifier resolve(TextureModel texture, AlphaPolicy policy, Identifier fallback) {
			return texture == null ? fallback : resolve(texture, policy);
		}

		Identifier resolve(Path path, Identifier fallback) {
			if (path == null) {
				return fallback;
			}
			return externalTextures.computeIfAbsent(path, key -> {
				try (var input = Files.newInputStream(key)) {
					return register(NativeImage.read(input), null, false);
				} catch (IOException exception) {
					throw new IllegalArgumentException("Could not decode external texture " + key.getFileName(), exception);
				}
			});
		}

		Identifier white() {
			if (white == null) {
				white = solid(0xFFFFFFFF);
			}
			return white;
		}

		Identifier flatNormal() {
			if (flatNormal == null) {
				flatNormal = solid(0xFF8080FF);
			}
			return flatNormal;
		}

		Identifier solid(int pixel) {
			NativeImage image = new NativeImage(1, 1, false);
			image.setPixel(0, 0, pixel);
			return register(image, null, true);
		}

		Identifier register(NativeImage image, TextureModel source, boolean clampV) {
			Identifier identifier = Identifier.fromNamespaceAndPath(Constants.MOD_ID,
				"generated/" + modelId + "/texture_" + nextTextureId++ + ".png");
			uploads.add(() -> textureManager.register(identifier,
				new GltfTexture(identifier::toString, image, source, clampV)));
			cleanup.add(() -> {
				textureManager.release(identifier);
				image.close();
			});
			return identifier;
		}

		MToonAtlas resolveMToonAtlas(TextureModel baseTexture, TextureModel shadeTexture, AlphaPolicy policy,
			int shadeTint, int toonControl) {
			MToonAtlasKey key = new MToonAtlasKey(baseTexture, shadeTexture, policy, shadeTint, toonControl);
			MToonAtlas existing = mtoonAtlases.get(key);
			if (existing != null) {
				return existing;
			}

			NativeImage base = readImage(baseTexture);
			NativeImage shade = readImage(shadeTexture);
			applyAlphaPolicy(base, policy);
			applyTint(shade, shadeTint);
			applyToonControl(shade, toonControl);
			int halfHeight = Math.max(base.getHeight(), shade.getHeight());
			NativeImage image = stackMToonAtlas(base, shade);
			base.close();
			shade.close();

			Identifier identifier = register(image, baseTexture, true);
			boolean repeatV = baseTexture == null
				|| !Integer.valueOf(GL_CLAMP_TO_EDGE).equals(baseTexture.getWrapT());
			MToonAtlas atlas = new MToonAtlas(identifier, (halfHeight - 1.0F) / (halfHeight * 2.0F),
				0.5F / (halfHeight * 2.0F), repeatV);
			mtoonAtlases.put(key, atlas);
			return atlas;
		}

		TextureModel textureAt(int index) {
			return index >= 0 && index < sourceTextures.size() ? sourceTextures.get(index) : null;
		}

		static NativeImage readImage(TextureModel texture) {
			if (texture == null || texture.getImageModel() == null || texture.getImageModel().getImageData() == null) {
				NativeImage image = new NativeImage(1, 1, false);
				image.setPixel(0, 0, 0xFFFFFFFF);
				return image;
			}
			ByteBuffer data = texture.getImageModel().getImageData().duplicate();
			try {
				return NativeImage.read(data);
			} catch (IOException exception) {
				Constants.LOG.warn("Could not decode glTF texture", exception);
				NativeImage image = new NativeImage(1, 1, false);
				image.setPixel(0, 0, 0xFFFF00FF);
				return image;
			}
		}

		private static void applyToonControl(NativeImage image, int control) {
			for (int y = 0; y < image.getHeight(); y++) {
				for (int x = 0; x < image.getWidth(); x++) {
					image.setPixel(x, y, (image.getPixel(x, y) & 0x00FFFFFF) | (control << 24));
				}
			}
		}

		private static void applyAlphaPolicy(NativeImage image, AlphaPolicy policy) {
			if (!policy.forceOpaque() && policy.cutoff() < 0) {
				return;
			}
			for (int y = 0; y < image.getHeight(); y++) {
				for (int x = 0; x < image.getWidth(); x++) {
					int pixel = image.getPixel(x, y);
					int alpha = policy.forceOpaque() ? 255 : ((pixel >>> 24) & 255) >= policy.cutoff() ? 255 : 0;
					image.setPixel(x, y, (pixel & 0x00FFFFFF) | (alpha << 24));
				}
			}
		}

		private static void applyTint(NativeImage image, int tint) {
			if (tint == 0xFFFFFFFF) {
				return;
			}
			for (int y = 0; y < image.getHeight(); y++) {
				for (int x = 0; x < image.getWidth(); x++) {
					int pixel = image.getPixel(x, y);
					image.setPixel(x, y, ARGB.color(ARGB.alpha(pixel),
						ARGB.red(pixel) * ARGB.red(tint) / 255,
						ARGB.green(pixel) * ARGB.green(tint) / 255,
						ARGB.blue(pixel) * ARGB.blue(tint) / 255));
				}
			}
		}
	}

	static NativeImage stackMToonAtlas(NativeImage base, NativeImage shade) {
		int width = Math.max(base.getWidth(), shade.getWidth());
		int halfHeight = Math.max(base.getHeight(), shade.getHeight());
		NativeImage atlas = new NativeImage(width, halfHeight * 2, false);
		copyScaled(base, atlas, 0, width, halfHeight);
		copyScaled(shade, atlas, halfHeight, width, halfHeight);
		return atlas;
	}

	private static void copyScaled(NativeImage source, NativeImage target, int targetY, int width, int height) {
		for (int y = 0; y < height; y++) {
			int sourceY = y * source.getHeight() / height;
			for (int x = 0; x < width; x++) {
				int sourceX = x * source.getWidth() / width;
				target.setPixel(x, targetY + y, source.getPixel(sourceX, sourceY));
			}
		}
	}

	private static final class GltfTexture extends DynamicTexture {
		GltfTexture(java.util.function.Supplier<String> label, NativeImage image, TextureModel source,
			boolean clampV) {
			super(label, image);
			AddressMode wrapS = source != null && Integer.valueOf(GL_CLAMP_TO_EDGE).equals(source.getWrapS())
				? AddressMode.CLAMP_TO_EDGE : AddressMode.REPEAT;
			AddressMode wrapT = clampV || source != null && Integer.valueOf(GL_CLAMP_TO_EDGE).equals(source.getWrapT())
				? AddressMode.CLAMP_TO_EDGE : AddressMode.REPEAT;
			FilterMode min = source == null ? FilterMode.LINEAR : filter(source.getMinFilter());
			FilterMode mag = source != null && Integer.valueOf(GL_NEAREST).equals(source.getMagFilter())
				? FilterMode.NEAREST : FilterMode.LINEAR;
			sampler = RenderSystem.getSamplerCache().getSampler(wrapS, wrapT, min, mag, false);
		}

		private static FilterMode filter(Integer value) {
			return Integer.valueOf(GL_NEAREST).equals(value)
				|| Integer.valueOf(GL_NEAREST_MIPMAP_NEAREST).equals(value)
				|| Integer.valueOf(GL_NEAREST_MIPMAP_LINEAR).equals(value)
				? FilterMode.NEAREST : FilterMode.LINEAR;
		}
	}

	private record TextureKey(TextureModel texture, AlphaPolicy alphaPolicy) {
	}

	private record MToonAtlasKey(TextureModel base, TextureModel shade, AlphaPolicy alphaPolicy, int shadeTint,
		int toonControl) {
	}

	static int[] triangulate(MeshPrimitiveModel primitive, int vertexCount) {
		int[] source;
		if (primitive.getIndices() == null) {
			source = new int[vertexCount];
			for (int i = 0; i < source.length; i++) {
				source[i] = i;
			}
		} else {
			source = AccessorDataUtils.readInts(primitive.getIndices().getAccessorData());
		}

		List<Integer> triangles = new ArrayList<>();
		switch (primitive.getMode()) {
			case GL_TRIANGLES -> {
				for (int i = 0; i + 2 < source.length; i += 3) {
					addTriangle(triangles, source[i], source[i + 1], source[i + 2], vertexCount);
				}
			}
			case GL_TRIANGLE_STRIP -> {
				for (int i = 0; i + 2 < source.length; i++) {
					if ((i & 1) == 0) {
						addTriangle(triangles, source[i], source[i + 1], source[i + 2], vertexCount);
					} else {
						addTriangle(triangles, source[i + 1], source[i], source[i + 2], vertexCount);
					}
				}
			}
			case GL_TRIANGLE_FAN -> {
				for (int i = 1; i + 1 < source.length; i++) {
					addTriangle(triangles, source[0], source[i], source[i + 1], vertexCount);
				}
			}
			default -> {
				return new int[0];
			}
		}
		int[] result = new int[triangles.size()];
		for (int i = 0; i < result.length; i++) {
			result[i] = triangles.get(i);
		}
		return result;
	}

	private static void addTriangle(List<Integer> output, int a, int b, int c, int vertexCount) {
		if (a < 0 || b < 0 || c < 0 || a >= vertexCount || b >= vertexCount || c >= vertexCount
			|| a == b || b == c || c == a) {
			return;
		}
		output.add(a);
		output.add(b);
		output.add(c);
	}

	static float[] readVectors(AccessorModel accessor, int expectedCount, int components, float defaultValue) {
		float[] output = new float[expectedCount * components];
		if (defaultValue != 0.0F) {
			java.util.Arrays.fill(output, defaultValue);
		}
		AccessorData data = accessor.getAccessorData();
		int count = Math.min(expectedCount, accessor.getCount());
		int sourceComponents = Math.min(components, data.getNumComponentsPerElement());
		for (int element = 0; element < count; element++) {
			for (int component = 0; component < sourceComponents; component++) {
				output[element * components + component] = readFloat(accessor, data, element, component);
			}
		}
		return output;
	}

	private static float[] readUsed(AccessorModel accessor, int sourceCount, int components, int[] used) {
		return accessor == null ? null
			: MeshKernels.gather(readVectors(accessor, sourceCount, components, 0.0F), components, used);
	}

	private static float[] readColors(AccessorModel accessor, int vertexCount) {
		float[] output = new float[vertexCount * 4];
		for (int vertex = 0; vertex < vertexCount; vertex++) {
			output[vertex * 4] = 1.0F;
			output[vertex * 4 + 1] = 1.0F;
			output[vertex * 4 + 2] = 1.0F;
			output[vertex * 4 + 3] = 1.0F;
		}
		if (accessor == null) {
			return output;
		}
		AccessorData data = accessor.getAccessorData();
		int count = Math.min(vertexCount, accessor.getCount());
		int components = Math.min(4, data.getNumComponentsPerElement());
		for (int vertex = 0; vertex < count; vertex++) {
			for (int component = 0; component < components; component++) {
				output[vertex * 4 + component] = readFloat(accessor, data, vertex, component);
			}
		}
		return output;
	}

	private static float readFloat(AccessorModel accessor, AccessorData data, int element, int component) {
		if (data instanceof AccessorFloatData floats) {
			return floats.get(element, component);
		}
		if (data instanceof AccessorByteData bytes) {
			return accessor.isNormalized() ? bytes.getFloat(element, component) : bytes.getInt(element, component);
		}
		if (data instanceof AccessorShortData shorts) {
			return accessor.isNormalized() ? shorts.getFloat(element, component) : shorts.getInt(element, component);
		}
		if (data instanceof AccessorIntData ints) {
			return accessor.isNormalized() ? ints.getFloat(element, component) : ints.get(element, component);
		}
		throw new IllegalArgumentException("Unsupported accessor data " + data.getClass().getName());
	}

	private static int readInt(AccessorData data, int element, int component) {
		if (data instanceof AccessorByteData bytes) {
			return bytes.getInt(element, component);
		}
		if (data instanceof AccessorShortData shorts) {
			return shorts.getInt(element, component);
		}
		if (data instanceof AccessorIntData ints) {
			return ints.get(element, component);
		}
		if (data instanceof AccessorFloatData floats) {
			return Math.round(floats.get(element, component));
		}
		throw new IllegalArgumentException("Unsupported accessor data " + data.getClass().getName());
	}

	private static int toChannel(float value) {
		return Math.max(0, Math.min(255, Math.round(value * 255.0F)));
	}
}
