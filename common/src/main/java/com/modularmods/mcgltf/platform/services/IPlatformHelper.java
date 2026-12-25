package com.modularmods.mcgltf.platform.services;

import java.util.function.Supplier;

import com.modularmods.mcgltf.platform.ResourceReloadBridge;

import net.minecraft.client.renderer.feature.FeatureRenderer;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.feature.submit.SubmitNode;

public interface IPlatformHelper {

	String getPlatformName();

	boolean isModLoaded(String modId);

	boolean isDevelopmentEnvironment();

	default String getEnvironmentName() {
		return isDevelopmentEnvironment() ? "development" : "production";
	}

	void registerClientResourceReloadListener(ResourceReloadBridge bridge);

	<T extends SubmitNode> void registerFeatureRenderer(FeatureRendererType<T> type,
		Supplier<FeatureRenderer<T>> renderer);
}
