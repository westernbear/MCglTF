package com.modularmods.mcgltf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

class ToonStyleTest {
	/** The uniform block is filled by position, so a reordered or missing member would shift every later value. */
	@Test
	void uniformBlockMatchesTheParameters() throws Exception {
		String source = ShaderCompileTest.source("mcgltf", "include/toon_style.glsl");
		for (ToonStyle style : ToonStyle.values()) {
			List<String> expected = new ArrayList<>();
			for (ToonStyle.Parameter parameter : style.parameters()) {
				expected.add((parameter.isColor() ? "vec4" : "float") + " style"
					+ Character.toUpperCase(parameter.key().charAt(0)) + parameter.key().substring(1));
			}
			List<String> members = new ArrayList<>();
			Matcher matcher = Pattern.compile("^ +((?:vec4|float) \\w+);", Pattern.MULTILINE)
				.matcher(preprocess(source, style));
			while (matcher.find()) {
				members.add(matcher.group(1));
			}
			assertEquals(expected, members, style.name());
		}
	}

	@Test
	void valuesAreCheckedAndPadded() {
		ToonStyle style = ToonStyle.ENDFIELD;
		int size = style.parameters().stream().mapToInt(parameter -> parameter.defaults().size()).sum();
		float[] values = new float[size];
		java.util.Arrays.fill(values, 100.0F);
		values[0] = Float.NaN;
		ToonStyle.Look look = ToonStyle.Look.of(style, values);
		assertEquals(style.parameters().getFirst().defaults().getFirst(), look.uniforms()[0]);
		assertEquals(1.0F, look.uniforms()[1]);
		assertEquals(3.0F, look.lightHeight());
		assertThrows(IllegalArgumentException.class, () -> ToonStyle.Look.of(style, new float[2]));
		for (ToonStyle each : ToonStyle.values()) {
			int floats = each.parameters().stream().mapToInt(parameter -> parameter.isColor() ? 4 : 1).sum();
			assertTrue(floats <= ToonStyle.Look.UNIFORM_FLOATS, each.name());
			for (ToonStyle.Parameter parameter : each.parameters()) {
				for (float value : parameter.defaults()) {
					assertTrue(value >= parameter.min() && value <= parameter.max(), each + " " + parameter.key());
				}
			}
		}
	}

	/** Enough of a preprocessor for one level of {@code #if defined(X)}. */
	private static String preprocess(String source, ToonStyle style) {
		StringBuilder output = new StringBuilder();
		boolean active = true;
		boolean taken = false;
		for (String line : source.split("\n")) {
			if (line.startsWith("#if ") || line.startsWith("#elif ")) {
				taken = line.startsWith("#elif ") && taken;
				active = !taken && line.contains("(" + style.define + ")");
				taken |= active;
			} else if (line.startsWith("#else")) {
				active = !taken;
			} else if (line.startsWith("#endif")) {
				active = true;
			} else if (active) {
				output.append(line).append('\n');
			}
		}
		return output.toString();
	}
}
