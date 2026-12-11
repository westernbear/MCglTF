package com.modularmods.mcgltf;

import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;

import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;

final class MToonRenderTypes {
	private static final RenderPipeline SOLID = pipeline("mtoon_entity_solid", false, false);
	private static final RenderPipeline CUTOUT = pipeline("mtoon_entity_cutout", true, false);
	private static final RenderPipeline TRANSLUCENT = pipeline("mtoon_entity_translucent", true, true);

	private MToonRenderTypes() {
	}

	static void bootstrap() {
		// Forces registration before Minecraft loads its shader resources.
	}

	static RenderType create(Identifier texture, boolean cutout, boolean translucent) {
		RenderPipeline pipeline = translucent ? TRANSLUCENT : cutout ? CUTOUT : SOLID;
		RenderSetup.RenderSetupBuilder setup = RenderSetup.builder(pipeline)
			.withTexture("Sampler0", texture)
			.useLightmap();
		if (translucent) {
			setup.sortOnUpload();
		}
		return RenderType.create("mcgltf_mtoon", setup.createRenderSetup());
	}

	private static RenderPipeline pipeline(String name, boolean cutout, boolean translucent) {
		RenderPipeline.Builder builder = RenderPipeline.builder(RenderPipelines.ENTITY_SNIPPET)
			.withLocation(Identifier.fromNamespaceAndPath(Constants.MOD_ID, "pipeline/" + name))
			.withVertexShader(Identifier.fromNamespaceAndPath(Constants.MOD_ID, "core/mtoon_entity"))
			.withFragmentShader(Identifier.fromNamespaceAndPath(Constants.MOD_ID, "core/mtoon_entity"))
			.withColorTargetState(translucent ? new ColorTargetState(BlendFunction.TRANSLUCENT)
				: ColorTargetState.DEFAULT)
			.withCull(false);
		if (cutout) {
			builder.withShaderDefine("ALPHA_CUTOUT", 0.1F);
		}
		return builder.build();
	}
}
