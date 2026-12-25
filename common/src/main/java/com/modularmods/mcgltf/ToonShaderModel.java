package com.modularmods.mcgltf;

import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4fc;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;

import de.javagl.jgltf.model.GltfModel;
import de.javagl.jgltf.model.MaterialModel;
import de.javagl.jgltf.model.MeshPrimitiveModel;
import de.javagl.jgltf.model.SkinModel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

final class ToonShaderModel {
	/**
	 * Tilt of the sun path when no shader pack sets one. Straight overhead is the one direction
	 * character shading cannot use: at noon it splits every face down the middle and leaves the
	 * whole front of the body exactly on the shadow edge.
	 */
	private static final float DEFAULT_SUN_PATH_ROTATION = -30.0F;
	/** How far away a block still shades an avatar. */
	private static final double SUN_RAY = 64.0D;
	/** Per second; a change of light is nine tenths done after a quarter second. */
	private static final float SUN_ADAPTION = 9.0F;
	private static final float DUSK_COLOR = 0.4F;
	private static final float DUSK_BRIGHTNESS = 0.85F;

	private final ToonShaderProfile profile;
	private final ToonVrmData vrm;
	private final Map<MaterialModel, ToonShaderProfile.MaterialOverride> materials = new IdentityHashMap<>();
	private final Map<MeshPrimitiveModel, ToonShaderProfile.MaterialOverride> primitives = new IdentityHashMap<>();
	private Identifier ramp;
	private Identifier defaultLightMap;
	private Identifier defaultFaceTexture;
	// ponytail: like the node pose, one value for all avatars drawn from this model; key it by avatar if that shows.
	private float sunlight = 1.0F;
	private long sunlightTime;

	private ToonShaderModel(GltfModel model, Path profilePath) {
		profile = ToonShaderProfile.load(model, profilePath);
		vrm = ToonVrmData.of(model);
		profile.materials.forEach((index, material) -> materials.put(model.getMaterialModels().get(index), material));
		primitives.putAll(profile.primitives);
	}

	static ToonShaderModel load(GltfModel model, Path profilePath) {
		return new ToonShaderModel(model, profilePath);
	}

	boolean applies(MeshPrimitiveModel primitive, MaterialModel material, RenderedGltfModel.MToonProfile mtoon) {
		return mtoon.enabled() || primitives.containsKey(primitive) || materials.containsKey(material);
	}

	ToonShaderMaterial material(MeshPrimitiveModel primitive, MaterialModel material,
		RenderedGltfModel.TextureRegistry textures,
		RenderedGltfModel.MToonProfile mtoon, ToonShaderMaterial.Inputs inputs) {
		ToonShaderProfile.MaterialOverride override = primitives.getOrDefault(primitive, materials.get(material));
		return applies(primitive, material, mtoon)
			? ToonShaderMaterial.create(this, textures, mtoon, override, inputs) : null;
	}

	/** @param toonPass whether the toon pass will draw this; every other path only needs the light direction */
	Frame frame(PoseStack poseStack, RenderedGltfModel.FrameSnapshots snapshots, int packedLight, boolean toonPass) {
		Matrix4f transform = new Matrix4f(poseStack.last().pose());
		if (profile.head != null) {
			transform.mul(snapshots.nodeTransform(profile.head));
		}
		Vector3f forward = transform.transformDirection(new Vector3f(profile.headForward)).normalize();
		Vector3f right = transform.transformDirection(new Vector3f(profile.headRight)).normalize();
		Minecraft minecraft = Minecraft.getInstance();
		float night = minecraft.level == null ? 0.0F
			: Math.max(0.0F, Math.min(1.0F, minecraft.level.getSkyDarken() / 15.0F));
		Vector3f mainLight = new Vector3f(0.0F, 1.0F, 0.0F);
		Vector3f dusk = new Vector3f(1.0F);
		float duskAmount = 0.0F;
		boolean inWater = false;
		if (minecraft.level != null && minecraft.gameRenderer.mainCamera().isInitialized()) {
			float partialTick = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
			var probe = minecraft.gameRenderer.mainCamera().attributeProbe();
			float packRotation = IrisApiProbe.sunPathRotation();
			float rotation = packRotation == 0.0F ? DEFAULT_SUN_PATH_ROTATION : packRotation;
			Vector3f sun = celestialDirection(probe.getValue(EnvironmentAttributes.SUN_ANGLE, partialTick), rotation);
			Vector3f moon = celestialDirection(probe.getValue(EnvironmentAttributes.MOON_ANGLE, partialTick), rotation);
			mainLight.set(sun.y >= moon.y ? sun : moon);
			if (toonPass) {
				Vec3 origin = minecraft.gameRenderer.mainCamera().position()
					.add(new Vec3(poseStack.last().pose().getTranslation(new Vector3f())));
				// Caves and rooms keep the full light and shade, as games light their characters there too.
				float outdoors = Math.clamp((LightCoordsUtil.sky(packedLight) - 4) / 8.0F, 0.0F, 1.0F);
				boolean lit = outdoors == 0.0F || sunReaches(minecraft.level, origin, mainLight);
				updateSunlight(minecraft, lit ? 1.0F : 1.0F - outdoors);
				// Minecraft's light map turns blue at dusk, long before the low sun stops colouring everything it reaches.
				Vector4fc glow = probe.getValue(EnvironmentAttributes.SUNRISE_SUNSET_COLOR, partialTick);
				dusk.set(1.0F).lerp(new Vector3f(glow.x(), glow.y(), glow.z()), DUSK_COLOR).mul(DUSK_BRIGHTNESS);
				duskAmount = outdoors * glow.w() * Math.clamp(sun.y * 10.0F + 0.5F, 0.0F, 1.0F);
				inWater = minecraft.level.getFluidState(BlockPos.containing(origin.add(0.0D, 0.1D, 0.0D)))
					.is(FluidTags.WATER);
			}
		}
		mainLight.mul(profile.lightDirectionMultiplier);
		if (profile.version > 0) {
			mainLight.y *= ToonShaderRenderer.look.lightHeight();
		}
		mainLight.normalize();
		return new Frame(forward, right, mainLight, night, sunlight, dusk, duskAmount, inWater);
	}

	/** Whether nothing solid stands between the chest of an avatar at {@code origin} and the light. */
	private static boolean sunReaches(ClientLevel level, Vec3 origin, Vector3f light) {
		Vec3 chest = origin.add(0.0D, 1.2D, 0.0D);
		return level.clip(new ClipContext(chest, chest.add(new Vec3(light).scale(SUN_RAY)), ClipContext.Block.VISUAL,
			ClipContext.Fluid.NONE, CollisionContext.empty())).getType() == HitResult.Type.MISS;
	}

	/** Moves towards {@code target} over a few frames, so walking past a pillar does not flicker. */
	private void updateSunlight(Minecraft minecraft, float target) {
		long now = minecraft.getFrameTimeNs();
		float seconds = (now - sunlightTime) * 1.0E-9F;
		sunlight = sunlightTime == 0L ? target
			: target + (sunlight - target) * (float) Math.exp(-SUN_ADAPTION * Math.max(0.0F, seconds));
		sunlightTime = now;
	}

	/** Where a shader pack with this {@code sunPathRotation} puts a celestial body at this sky angle. */
	static Vector3f celestialDirection(float degrees, float sunPathRotation) {
		float radians = degrees * Mth.DEG_TO_RAD;
		float tilt = sunPathRotation * Mth.DEG_TO_RAD;
		return new Vector3f(-Mth.sin(radians), Mth.cos(radians) * Mth.cos(tilt), -Mth.cos(radians) * Mth.sin(tilt));
	}

	boolean isFace(MeshPrimitiveModel primitive, MaterialModel material) {
		ToonShaderProfile.MaterialOverride override = primitives.getOrDefault(primitive, materials.get(material));
		return override != null && override.face();
	}

	/** How much of each vertex follows the head. */
	float[] headWeights(MeshPrimitiveModel primitive, SkinModel skin, int vertexCount) {
		return ToonMaterialClassifier.headWeights(primitive, vertexCount, vrm.headJointSlots(skin));
	}

	/**
	 * Replaces the normals of a face with those of a sphere around it, so light crosses the face in one
	 * clean sweep instead of catching on the nose and the eye sockets. The shape itself stays, and the
	 * sphere fades out where the mesh leaves the head so the neck still meets the body.
	 */
	void applyFaceProxy(float[] positions, float[] normals, float[] headWeights) {
		applyFaceProxy(positions, normals, headWeights, profile.headForward);
	}

	static void applyFaceProxy(float[] positions, float[] normals, float[] headWeights, Vector3f forward) {
		Vector3f minimum = new Vector3f(Float.POSITIVE_INFINITY);
		Vector3f maximum = new Vector3f(Float.NEGATIVE_INFINITY);
		Vector3f point = new Vector3f();
		float front = Float.NEGATIVE_INFINITY;
		for (int vertex = 0; vertex < headWeights.length; vertex++) {
			if (headWeights[vertex] > 0.5F) {
				point.set(positions[vertex * 3], positions[vertex * 3 + 1], positions[vertex * 3 + 2]);
				minimum.min(point);
				maximum.max(point);
				front = Math.max(front, point.dot(forward));
			}
		}
		if (front == Float.NEGATIVE_INFINITY) {
			return;
		}
		Vector3f center = minimum.add(maximum, new Vector3f()).mul(0.5F);
		float radius = 0.5F * (maximum.x - minimum.x);
		center.fma(front - radius - center.dot(forward), forward);
		Vector3f normal = new Vector3f();
		for (int vertex = 0; vertex < headWeights.length; vertex++) {
			int offset = vertex * 3;
			point.set(positions[offset], positions[offset + 1], positions[offset + 2]).sub(center);
			if (headWeights[vertex] <= 0.0F || point.lengthSquared() < 1.0E-12F) {
				continue;
			}
			normal.set(normals[offset], normals[offset + 1], normals[offset + 2])
				.lerp(point.normalize(), Math.min(headWeights[vertex], 1.0F));
			if (normal.lengthSquared() > 1.0E-12F) {
				normal.normalize();
				normals[offset] = normal.x;
				normals[offset + 1] = normal.y;
				normals[offset + 2] = normal.z;
			}
		}
	}

	Identifier ramp(RenderedGltfModel.TextureRegistry textures) {
		if (ramp == null) {
			ramp = profile.rampTexture == null
				? textures.register(defaultRamp(), null, true) : textures.resolve(profile.rampTexture, textures.white());
		}
		return ramp;
	}

	/**
	 * Neutral light map for models that ship no authored one. Following the Genshin
	 * channel convention this is no specular, a green shadow threshold of one half so
	 * the Lambert term alone decides where the terminator falls, no highlight, and an
	 * alpha that selects the shader's fallback ramp band. A fully green pixel would
	 * read as "always lit" and leave every unprofiled model unshaded.
	 */
	Identifier defaultLightMap(RenderedGltfModel.TextureRegistry textures) {
		if (defaultLightMap == null) {
			defaultLightMap = textures.solid(0x00008000);
		}
		return defaultLightMap;
	}

	Identifier defaultFaceTexture(RenderedGltfModel.TextureRegistry textures) {
		if (defaultFaceTexture == null) {
			defaultFaceTexture = textures.white();
		}
		return defaultFaceTexture;
	}

	boolean officialFaceInputs() {
		return profile.version >= 2;
	}

	boolean allowGeneratedSmoothNormals() {
		return profile.generateSmoothNormals;
	}

	float smoothNormalCosine() {
		return profile.smoothNormalCosine;
	}

	float baseColorScale() {
		return profile.baseColorScale;
	}

	/**
	 * Fallback shadow ramp laid out like the official Genshin ramp sheets: five
	 * material bands per daylight state, ordered for Unity's bottom-up V axis so the
	 * daylight bands sit in the top half. Band order follows the material index the
	 * shader derives from the light map alpha, which is soft cloth, skin, hair, metal
	 * and then everything else.
	 */
	private static NativeImage defaultRamp() {
		int[][] day = {{132, 116, 126}, {160, 112, 112}, {120, 116, 148}, {100, 106, 134},
			{130, 126, 138}};
		int[][] night = {{86, 82, 116}, {102, 78, 100}, {76, 80, 130}, {64, 74, 116}, {84, 88, 122}};
		NativeImage image = new NativeImage(256, 10, false);
		for (int band = 0; band < 5; band++) {
			writeRampRow(image, 4 - band, day[band]);
			writeRampRow(image, 9 - band, night[band]);
		}
		return image;
	}

	private static void writeRampRow(NativeImage image, int y, int[] shadow) {
		for (int x = 0; x < 256; x++) {
			// Official sheets hold the shadow colour flat and only lift to white near
			// the right edge, which keeps the terminator readable at any smoothness.
			float t = x / 255.0F;
			float lift = Mth.clamp((t - 0.72F) / 0.28F, 0.0F, 1.0F);
			lift = lift * lift * (3.0F - 2.0F * lift);
			int red = Math.round(shadow[0] + (255 - shadow[0]) * lift);
			int green = Math.round(shadow[1] + (255 - shadow[1]) * lift);
			int blue = Math.round(shadow[2] + (255 - shadow[2]) * lift);
			image.setPixel(x, y, 0xFF000000 | red << 16 | green << 8 | blue);
		}
	}

	record Frame(Vector3f headForward, Vector3f headRight, Vector3f mainLightDirection, float night,
		float sunlight, Vector3f dusk, float duskAmount, boolean inWater) {
	}
}
