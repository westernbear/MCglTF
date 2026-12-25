package com.modularmods.mcgltf;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.util.Mth;

/**
 * Per-frame uniform memory. A block advances the cursor only by the bytes it filled, although each binding spans the
 * whole block, so a 5-joint primitive does not cost as much as a 300-joint one. Render thread only.
 */
final class UniformArena {
	private static final List<MappableRingBuffer> OUTGROWN = new ArrayList<>();
	private static MappableRingBuffer ring;
	private static int cursor;
	private static long frameTime = Long.MIN_VALUE;

	private UniformArena() {
	}

	/** Writes one block; the slice stays valid until the next Minecraft frame starts writing. */
	static GpuBufferSlice write(int blockBytes, Consumer<ByteBuffer> writer) {
		long now = Minecraft.getInstance().getFrameTimeNs();
		if (now != frameTime) {
			frameTime = now;
			cursor = 0;
			OUTGROWN.forEach(MappableRingBuffer::close);
			OUTGROWN.clear();
			if (ring != null) {
				ring.rotate();
			}
		}
		if (ring == null || cursor + blockBytes > ring.size()) {
			int size = Math.max(ring == null ? 1 << 18 : ring.size() * 2, blockBytes);
			if (ring != null) {
				OUTGROWN.add(ring);
			}
			ring = new MappableRingBuffer(() -> "MCglTF uniforms",
				GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, size);
			cursor = 0;
		}
		GpuBufferSlice slice = ring.currentBuffer().slice(cursor, blockBytes);
		int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
		try (GpuBufferSlice.MappedView view = slice.map(false, true)) {
			ByteBuffer data = view.data();
			int start = data.position();
			writer.accept(data);
			cursor += Mth.roundToward(data.position() - start, alignment);
		}
		return slice;
	}
}
