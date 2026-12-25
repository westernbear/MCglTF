package com.modularmods.mcgltf;

import java.util.List;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;

public final class RenderedGltfScene {

	private final List<RenderedGltfModel.Primitive> primitives;
	private final ToonShaderModel toonShader;
	private final float[] bounds;
	private final RenderedGltfModel.FrameSnapshots frameSnapshots = new RenderedGltfModel.FrameSnapshots();
	private long snapshotFrameTime = Long.MIN_VALUE;
	private boolean shaderModActive;
	private boolean lastStatic;

	RenderedGltfScene(List<RenderedGltfModel.Primitive> primitives, ToonShaderModel toonShader, float[] bounds) {
		this.primitives = List.copyOf(primitives);
		this.toonShader = toonShader;
		this.bounds = bounds;
	}

	public float[] bounds() {
		return bounds;
	}

	public void submit(PoseStack poseStack, SubmitNodeCollector collector, int packedLight, int packedOverlay) {
		submit(poseStack, collector, packedLight, packedOverlay, RenderedGltfModel.FULL_VIEW);
	}

	public void submit(PoseStack poseStack, SubmitNodeCollector collector, int packedLight, int packedOverlay,
		RenderedGltfModel.RenderView view) {
		submit(poseStack, collector, packedLight, packedOverlay, view, false);
	}

	public void submit(PoseStack poseStack, SubmitNodeCollector collector, int packedLight, int packedOverlay,
		RenderedGltfModel.RenderView view, boolean staticPose) {
		long frameTime = Minecraft.getInstance().getFrameTimeNs();
		if (frameTime != snapshotFrameTime) {
			// ponytail: one shared model pose is snapshotted per Minecraft frame; use separate
			// rendered models if their glTF node state must differ within the same frame.
			snapshotFrameTime = frameTime;
			// A placed avatar stays in its rest pose, so its node transforms and skin palettes
			// are reused across frames instead of rebuilt per frame.
			if (!staticPose || !lastStatic) {
				frameSnapshots.clear();
			}
			lastStatic = staticPose;
			shaderModActive = MCglTFImpl.getInstance().isShaderModActive();
		}
		if (shaderModActive && IrisApiProbe.isRenderingShadowPass()) {
			for (RenderedGltfModel.Primitive primitive : primitives) {
				primitive.submitShadow(poseStack, collector, packedLight, frameSnapshots, view);
			}
			return;
		}
		// The inventory draws its preview after the world, where no shader pack and no toon pass will pick it up.
		boolean shaderModActive = this.shaderModActive
			&& RenderSystem.getProjectionType() != ProjectionType.ORTHOGRAPHIC;
		ToonShaderModel.Frame toonFrame = !shaderModActive || packedOverlay == RenderedGltfModel.MTOON_OVERLAY_REQUEST
			? toonShader.frame(poseStack, frameSnapshots, packedLight, shaderModActive) : null;
		for (RenderedGltfModel.Primitive primitive : primitives) {
			primitive.submit(poseStack, collector, packedLight, packedOverlay, frameSnapshots, shaderModActive,
				toonFrame, view);
		}
	}

	public int getPrimitiveCount() {
		return primitives.size();
	}

	public int getSubmittedVertexCount() {
		return primitives.stream().mapToInt(RenderedGltfModel.Primitive::submittedVertexCount).sum();
	}
}
