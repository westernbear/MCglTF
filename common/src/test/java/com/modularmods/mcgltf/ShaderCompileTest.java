package com.modularmods.mcgltf;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.lwjgl.util.shaderc.Shaderc;

import net.minecraft.client.renderer.LevelRenderer;

/**
 * Compiles every shader variant with the compiler and options Minecraft uses. One broken variant
 * otherwise only shows up in game, as an avatar that is not drawn at all.
 */
class ShaderCompileTest {
	private static final Pattern INCLUDE = Pattern.compile("#include <(\\w+):([\\w/.]+)>");
	private static final List<String> TOON_FLAGS = List.of("TOON_NO_SHADE", "TOON_NO_EMISSION", "TOON_NO_MATCAP",
		"TOON_NO_FACE", "TOON_NO_NORMAL", "TOON_NO_RIM", "TOON_NO_ALPHA");

	@Test
	void everyVariantCompiles() throws IOException {
		List<String> errors = new ArrayList<>();
		for (ToonStyle style : ToonStyle.values()) {
			for (boolean outline : new boolean[] {false, true}) {
				List<String> base = new ArrayList<>();
				if (style.define != null) {
					base.add(style.define);
				}
				if (outline) {
					base.add("TOON_SHADER_OUTLINE");
				}
				compile("toon_shader_entity", base, errors);
				List<String> all = new ArrayList<>(base);
				all.addAll(TOON_FLAGS);
				compile("toon_shader_entity", all, errors);
				for (String flag : TOON_FLAGS) {
					List<String> single = new ArrayList<>(base);
					single.add(flag);
					compile("toon_shader_entity", single, errors);
				}
			}
		}
		for (List<String> defines : List.of(List.<String>of(), List.of("ALPHA_CUTOUT=0.1"),
			List.of("ALPHA_CUTOUT=0.1", "GLTF_OUTLINE"), oit("OIT_ALPHA_ONLY", "OIT_DEPTH_BOUNDS"),
			oit("OIT_ALPHA_ONLY", "OIT_TRANSMITTANCE"), oit("OIT_ACCUMULATE"))) {
			compile("gltf_entity", defines, errors);
		}
		for (List<String> defines : List.of(List.<String>of(), List.of("TOON_HORIZONTAL"),
			List.of("TOON_HORIZONTAL", "TOON_DOUBLE_RADIUS"))) {
			compile("toon_bloom_blur.fsh", defines, errors);
		}
		for (String shader : List.of("toon_bloom_prefilter.fsh", "toon_bloom_upsample.fsh", "toon_post_resolve.fsh",
			"toon_rim_mask.fsh", "toon_rim_composite.fsh")) {
			compile(shader, List.of(), errors);
		}
		compile("toon_post_resolve.fsh", List.of("TOON_NO_BLOOM"), errors);
		assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
	}

	/** The defines {@code OitPipelineSet} adds for one stage. */
	private static List<String> oit(String... stage) {
		List<String> defines = new ArrayList<>(List.of("ALPHA_CUTOUT=0.1", "OIT", "OIT_WAVELET_RANK=2",
			"OIT_COEFF_COUNT=" + LevelRenderer.OIT_COEFFICIENT_COUNT,
			"OIT_COEFF_ATTACHMENT_COUNT=" + LevelRenderer.OIT_TRANSMITTANCE_TARGET_COUNT));
		defines.addAll(List.of(stage));
		return defines;
	}

	private static void compile(String shader, List<String> defines, List<String> errors) throws IOException {
		if (!shader.endsWith("sh")) {
			compile(shader + ".vsh", defines, errors);
			compile(shader + ".fsh", defines, errors);
			return;
		}
		long compiler = Shaderc.shaderc_compiler_initialize();
		long options = Shaderc.shaderc_compile_options_initialize();
		Shaderc.shaderc_compile_options_set_target_env(options, Shaderc.shaderc_target_env_vulkan,
			Shaderc.shaderc_env_version_vulkan_1_2);
		Shaderc.shaderc_compile_options_set_auto_bind_uniforms(options, true);
		Shaderc.shaderc_compile_options_add_macro_definition(options, "RENDERPEARL_DEPTH_IS_ZERO_TO_ONE", "");
		for (String define : defines) {
			String[] pair = define.split("=", 2);
			Shaderc.shaderc_compile_options_add_macro_definition(options, pair[0], pair.length > 1 ? pair[1] : "");
		}
		long result = Shaderc.shaderc_compile_into_spv(compiler, source("mcgltf", "core/" + shader),
			shader.endsWith(".vsh") ? Shaderc.shaderc_vertex_shader : Shaderc.shaderc_fragment_shader,
			shader, "main", options);
		if (Shaderc.shaderc_result_get_compilation_status(result) != Shaderc.shaderc_compilation_status_success) {
			errors.add(defines + " " + Shaderc.shaderc_result_get_error_message(result));
		}
		Shaderc.shaderc_result_release(result);
		Shaderc.shaderc_compile_options_release(options);
		Shaderc.shaderc_compiler_release(compiler);
	}

	static String source(String namespace, String path) throws IOException {
		String text;
		try (var stream = ShaderCompileTest.class.getResourceAsStream(
			"/assets/" + namespace + "/shaders/" + path)) {
			assertTrue(stream != null, () -> "missing shader " + namespace + ":" + path);
			text = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
		}
		Matcher matcher = INCLUDE.matcher(text);
		StringBuilder output = new StringBuilder();
		while (matcher.find()) {
			matcher.appendReplacement(output, "");
			output.append(source(matcher.group(1), "include/" + matcher.group(2)));
		}
		return matcher.appendTail(output).toString();
	}
}
