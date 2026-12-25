package com.modularmods.mcgltf.platform;

import java.util.function.Supplier;

import com.modularmods.mcgltf.Constants;
import com.modularmods.mcgltf.platform.services.IPlatformHelper;

import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.neoforge.client.event.RegisterFeatureRenderersEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.minecraft.client.renderer.feature.FeatureRenderer;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.feature.submit.SubmitNode;

public final class NeoForgePlatformHelper implements IPlatformHelper {

	@Override
	public String getPlatformName() {
		return "NeoForge";
	}

	@Override
	public boolean isModLoaded(String modId) {
		return ModList.get().isLoaded(modId);
	}

	@Override
	public boolean isDevelopmentEnvironment() {
		return !FMLLoader.getCurrent().isProduction();
	}

	@Override
	public void registerClientResourceReloadListener(ResourceReloadBridge bridge) {
		// Registered from MCglTFNeoForge via RegisterClientReloadListenersEvent.
	}

	@Override
	public <T extends SubmitNode> void registerFeatureRenderer(FeatureRendererType<T> type,
		Supplier<FeatureRenderer<T>> renderer) {
		NeoForge.EVENT_BUS.addListener(RegisterFeatureRenderersEvent.class,
			event -> event.register(type, renderer.get()));
	}
}
