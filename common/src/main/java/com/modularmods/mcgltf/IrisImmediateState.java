package com.modularmods.mcgltf;

import java.lang.reflect.Field;

import com.modularmods.mcgltf.platform.Services;

final class IrisImmediateState {

	private static final Field SKIP_EXTENSION = resolveSkipExtension();

	private IrisImmediateState() {
	}

	static Boolean skipExtensionGet() {
		if (SKIP_EXTENSION == null) {
			return null;
		}
		try {
			Object value = SKIP_EXTENSION.get(null);
			// Iris >= 1.11 stores skipExtension as ThreadLocal<Boolean>; older builds use a static boolean.
			if (value instanceof ThreadLocal<?> local) {
				value = local.get();
			}
			return value instanceof Boolean b ? b : null;
		} catch (ReflectiveOperationException exception) {
			return null;
		}
	}

	static void skipExtensionSet(Boolean value) {
		if (SKIP_EXTENSION == null || value == null) {
			return;
		}
		try {
			if (ThreadLocal.class.isAssignableFrom(SKIP_EXTENSION.getType())) {
				@SuppressWarnings("unchecked")
				ThreadLocal<Boolean> local = (ThreadLocal<Boolean>) SKIP_EXTENSION.get(null);
				local.set(value);
			} else {
				SKIP_EXTENSION.set(null, value);
			}
		} catch (ReflectiveOperationException | ClassCastException exception) {
			Constants.LOG.debug("Could not restore Iris ImmediateState.skipExtension", exception);
		}
	}

	private static Field resolveSkipExtension() {
		if (!Services.PLATFORM.isModLoaded("iris")) {
			return null;
		}
		try {
			Class<?> immediateState = Class.forName("net.irisshaders.iris.vertices.ImmediateState");
			Field field = immediateState.getField("skipExtension");
			field.setAccessible(true);
			return field;
		} catch (ReflectiveOperationException exception) {
			Constants.LOG.debug("Iris ImmediateState is unavailable", exception);
			return null;
		}
	}
}
