package com.modularmods.mcgltf.gametest.mixin;

import com.modularmods.mcgltf.gametest.MCglTFGameTestClient;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FirstPersonHandsAndItemsRenderer.class)
abstract class ItemInHandRendererMixin {

	@Inject(method = "submitHandsWithItems", at = @At("RETURN"))
	private void mcgltf$submitTestVrm(float partialTick, PoseStack poseStack, SubmitNodeCollector collector,
		PlayerRenderState playerState, FirstPersonHandsAndItemsRenderState state, CallbackInfo callbackInfo) {
		MCglTFGameTestClient.submitHand(poseStack, collector, playerState.avatarRenderState.lightCoords);
	}
}
