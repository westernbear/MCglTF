package com.modularmods.mcgltf;

import java.lang.reflect.Method;

/** What Iris, or Oculus, reports through its public API. Every answer is neutral without either. */
final class IrisApiProbe {
	private static final Object API = instance();
	private static final Method PACK_IN_USE = method("isShaderPackInUse");
	private static final Method SHADOW_PASS = method("isRenderingShadowPass");
	private static final Method SUN_PATH_ROTATION = method("getSunPathRotation");

	private IrisApiProbe() {
	}

	static boolean isShaderPackInUse() {
		return call(PACK_IN_USE) instanceof Boolean active && active;
	}

	/** Whether entities are being submitted for the shader pack's shadow map right now. */
	static boolean isRenderingShadowPass() {
		return call(SHADOW_PASS) instanceof Boolean active && active;
	}

	/** Degrees the active shader pack tilts the path of the sun and the moon. */
	static float sunPathRotation() {
		return call(SUN_PATH_ROTATION) instanceof Float degrees ? degrees : 0.0F;
	}

	private static Object instance() {
		try {
			return Class.forName("net.irisshaders.iris.api.v0.IrisApi").getMethod("getInstance").invoke(null);
		} catch (ReflectiveOperationException | LinkageError exception) {
			Constants.LOG.debug("The Iris API is unavailable", exception);
			return null;
		}
	}

	private static Method method(String name) {
		try {
			return API == null ? null
				: Class.forName("net.irisshaders.iris.api.v0.IrisApi").getMethod(name);
		} catch (ReflectiveOperationException exception) {
			Constants.LOG.debug("The Iris API has no {}", name, exception);
			return null;
		}
	}

	private static Object call(Method method) {
		try {
			return method == null ? null : method.invoke(API);
		} catch (ReflectiveOperationException exception) {
			return null;
		}
	}
}
