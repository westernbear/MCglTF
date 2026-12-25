package com.modularmods.mcgltf;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.buffers.Std140SizeCalculator;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.ScissorState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderer;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.oit.OitPipelineSet;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;

/**
 * Draws {@link GpuMesh}es inside Minecraft's own entity passes, so ordering, GUI previews and order-independent
 * transparency behave as for any entity while skinning, morphing and the outline hull run in the vertex shader.
 */
public final class GltfFeatureRenderer implements FeatureRenderer<GltfFeatureRenderer.Submit> {
	public static final FeatureRendererType<Submit> TYPE = FeatureRendererType.create("MCglTF");

	private static final int DRAW_BYTES = new Std140SizeCalculator().putMat4f().putMat4f().putVec4().putVec4()
		.putVec4().putVec4().get();
	private static final BindGroupLayout DRAW_LAYOUT = BindGroupLayout.builder()
		.withUniform("GltfDraw", UniformType.UNIFORM_BUFFER)
		.build();
	private static final RenderPipeline SOLID = opaque("solid", builder -> { });
	private static final RenderPipeline SOLID_NO_CULL = opaque("solid_no_cull", builder -> builder.withCull(false));
	private static final RenderPipeline CUTOUT = opaque("cutout", GltfFeatureRenderer::cutout);
	private static final RenderPipeline CUTOUT_NO_CULL = opaque("cutout_no_cull",
		builder -> cutout(builder.withCull(false)));
	private static final RenderPipeline OUTLINE = opaque("outline",
		builder -> cutout(builder.withShaderDefine("GLTF_OUTLINE")));
	private static final RenderPipeline TRANSLUCENT = entity("translucent").withBindGroupLayout(BindGroupLayouts.PROJECTION)
		.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
		.withShaderDefine("ALPHA_CUTOUT", 0.1F).withCull(false).build();
	private static final OitPipelineSet TRANSLUCENT_OIT = OitPipelineSet.builder("mcgltf_entity",
		entity("translucent_oit").withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false))
			.withShaderDefine("ALPHA_CUTOUT", 0.1F).withCull(false)).build();

	private final List<Group> groups = new ArrayList<>();

	private static RenderPipeline.Builder entity(String name) {
		Identifier shader = Identifier.fromNamespaceAndPath(Constants.MOD_ID, "core/gltf_entity");
		return RenderPipeline.builder()
			.withLocation(Identifier.fromNamespaceAndPath(Constants.MOD_ID, "pipeline/gltf_entity_" + name))
			.withVertexShader(shader).withFragmentShader(shader)
			.withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
			.withBindGroupLayout(BindGroupLayouts.FOG)
			.withBindGroupLayout(BindGroupLayouts.LIGHTING)
			.withBindGroupLayout(BindGroupLayouts.SAMPLER0_SAMPLER1_SAMPLER2)
			.withBindGroupLayout(GpuMesh.LAYOUT)
			.withBindGroupLayout(DRAW_LAYOUT)
			.withVertexBinding(0, GpuMesh.FORMAT)
			.withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
			.withDepthStencilState(DepthStencilState.DEFAULT);
	}

	private static RenderPipeline opaque(String name, Consumer<RenderPipeline.Builder> options) {
		RenderPipeline.Builder builder = entity(name).withBindGroupLayout(BindGroupLayouts.PROJECTION)
			.withColorTargetState(ColorTargetState.DEFAULT);
		options.accept(builder);
		return builder.build();
	}

	private static void cutout(RenderPipeline.Builder builder) {
		builder.withShaderDefine("ALPHA_CUTOUT", 0.1F);
	}

	/** Returns false when {@code collector} is not Minecraft's own storage, which leaves the draw to the caller. */
	static boolean submit(SubmitNodeCollector collector, Submit submit) {
		SubmitNodeCollection collection = collector instanceof SubmitNodeStorage storage ? storage.order(0)
			: collector instanceof SubmitNodeCollection ordered ? ordered : null;
		if (collection == null) {
			return false;
		}
		(submit.material.blend ? collection.translucentCustomGeometry : collection.solid).submit(submit);
		return true;
	}

	@Override
	public void prepareGroup(FeatureFrameContext context, List<Submit> submits, boolean strictlyOrdered) {
		// Uniforms are written per group because the model view matrix differs between level, hand and GUI.
		GpuBufferSlice transforms = RenderSystem.getDynamicUniforms()
			.writeTransform(RenderSystem.getModelViewMatrixCopy(), new Matrix4f());
		ScissorState scissor = new ScissorState(RenderSystem.getScissorStateForRenderTypeDraws());
		boolean gui = RenderSystem.getProjectionType() == ProjectionType.ORTHOGRAPHIC;
		List<Prepared> draws = new ArrayList<>(submits.size());
		for (Submit submit : submits) {
			submit.mesh.prepareIndices(submit.triangles, false);
			if (submit.outline) {
				submit.mesh.prepareIndices(submit.triangles, true);
			}
			draws.add(new Prepared(submit,
				submit.mesh.writeDeform(submit.skinRows, submit.morphWeights),
				UniformArena.write(DRAW_BYTES, data -> submit.write(Std140Builder.intoBuffer(data), gui)),
				context.textureManager().getTexture(submit.material.texture)));
		}
		groups.add(new Group(transforms, scissor, draws));
	}

	@Override
	public void executeGroup(FeatureFrameContext context, OitStage stage, RenderPass pass, int groupIndex,
		List<Submit> submits, boolean strictlyOrdered) {
		Group group = groups.get(groupIndex);
		if (group.scissor.enabled()) {
			pass.enableScissor(group.scissor.x(), group.scissor.y(), group.scissor.width(), group.scissor.height());
		}
		// A pass keeps uniforms by name across pipelines, so what the group shares is bound once.
		GpuSampler linear = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
		RenderSystem.bindDefaultUniforms(pass);
		pass.setUniform("DynamicTransforms", group.transforms);
		pass.setUniform("Sampler1", Minecraft.getInstance().gameRenderer.overlayTexture().getTextureView(), linear);
		pass.setUniform("Sampler2", context.lightmap(), linear);
		drawAll(pass, group.draws, stage, false);
		if (stage == null) {
			drawAll(pass, group.draws, null, true);
		}
	}

	/** Draws in order, rebinding only what differs from the previous draw; {@code outline} draws the hulls. */
	private static void drawAll(RenderPass pass, List<Prepared> draws, OitStage stage, boolean outline) {
		RenderPipeline bound = null;
		Prepared previous = null;
		for (Prepared draw : draws) {
			Submit submit = draw.submit;
			if (outline && !submit.outline) {
				continue;
			}
			RenderPipeline pipeline = outline ? OUTLINE
				: stage != null ? TRANSLUCENT_OIT.getPipeline(stage) : submit.material.pipeline();
			if (pipeline != bound) {
				pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline));
				bound = pipeline;
			}
			if (previous == null || draw.texture != previous.texture) {
				pass.setUniform("Sampler0", draw.texture.getTextureView(), draw.texture.getSampler());
			}
			pass.setUniform("GltfDraw", draw.uniforms);
			submit.mesh.draw(pass, draw.deform, submit.triangles, outline, previous == null ? null : previous.submit.mesh);
			previous = draw;
		}
	}

	@Override
	public void finishExecute(FeatureFrameContext context) {
		groups.clear();
	}

	/**
	 * Material inputs of the entity shader. {@code atlas} is the MToon atlas V mapping (scale, offset), whose lower half
	 * stores the shade texture, or null for vanilla entity lighting.
	 */
	record Material(Identifier texture, float[] colorFactor, float[] atlas, boolean repeatV, boolean cutout,
		boolean blend, boolean cull) {
		private RenderPipeline pipeline() {
			return blend ? TRANSLUCENT : cutout ? cull ? CUTOUT : CUTOUT_NO_CULL : cull ? SOLID : SOLID_NO_CULL;
		}
	}

	/** One primitive; {@code lightDirection} is the sun or moon in pose space, or null to use the entity lights. */
	record Submit(PoseStack.Pose pose, Material material, GpuMesh mesh, int[] triangles, float[] skinRows,
		float[] morphWeights, int light, int overlay, Vector3f lightDirection, boolean outline) implements SubmitNode {
		@Override
		public FeatureRendererType<Submit> featureType() {
			return TYPE;
		}

		private void write(Std140Builder builder, boolean gui) {
			float[] color = material.colorFactor;
			float[] atlas = material.atlas;
			Vector3f direction = gui || lightDirection == null ? new Vector3f() : lightDirection;
			builder.putMat4f(pose.pose()).putMat4f(new Matrix4f().set(pose.normal()))
				.putVec4(color[0], color[1], color[2], color[3])
				.putVec4(atlas == null ? 0.0F : atlas[0], atlas == null ? 0.0F : atlas[1], material.repeatV ? 1.0F : 0.0F,
					atlas == null ? 0.0F : 1.0F)
				.putVec4(light & 0xFFFF, light >>> 16, overlay & 0xFFFF, overlay >>> 16)
				.putVec4(direction.x, direction.y, direction.z, 0.0F);
		}
	}

	private record Group(GpuBufferSlice transforms, ScissorState scissor, List<Prepared> draws) {
	}

	private record Prepared(Submit submit, GpuBufferSlice deform, GpuBufferSlice uniforms, AbstractTexture texture) {
	}
}
