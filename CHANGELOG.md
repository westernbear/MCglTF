# Changelog

## 26.3-2.6.1

### Fixed

- ToonShader: characters are part of the scene depth. Depth of field, ambient occlusion, and other screen effects that run after the level no longer see through them, which blurred faces and drew the edges of the background across them.

## 26.3-2.6.0

### Added

- ToonShader: three shading models, `GENSHIN`, `ZENLESS_ZONE_ZERO`, and `ENDFIELD`, chosen with `ToonShader.setStyle(ToonStyle, float...)` and tuned with the parameters each style lists.
- ToonShader: `renderFrame(GpuTextureView)` takes the depth of opaque blocks, so water and glass in front of a character cover it instead of cutting it off.
- ToonShader: characters follow the light, dusk, and shade of the scene around them, and cast a shadow in the shadow pass of every ShaderPack.
- `RenderedGltfModel.upload()` uploads a model that was prepared on another thread.

### Changed

- Skinning, morph targets, and outlines run in the vertex shader. The CPU path remains for primitives a ShaderPack lights itself.
- All primitives of a model share their skinning buffers, and shared state is bound once per pass.
- Face materials take their shading normals from a sphere around the head.

### Fixed

- ToonShader: ramp lookups no longer mix the darkest and brightest ends, nor the rows of other materials at dusk, at night, and in rain.
- ToonShader: orthographic views such as the inventory preview draw the character under a ShaderPack.
- MToon surfaces with a black base color under a matcap, such as metal, take the color of the matcap instead of plain black.
- ToonShader: normal-mapped materials without tangents, such as the shoes of VRoid Studio characters, are no longer left out. Their generated tangents are averaged where faces share a vertex.
- Models exported by older versions of VRoid Studio no longer lose their body and hair. MToon materials ignore vertex colors, as the specification asks.
- MToon base colors keep their hue. The toon pass read the sRGB colors of older VRoid Studio exports as linear, so tinted hair looked washed out; without the toon pass, newer exports were too dark. Generated outline colors now include the tint.
- ToonShader: hair whose tips are closed with collapsed triangles keeps its toon shading.
- ToonShader: close-ups no longer cut the character off at a rectangle.

## 26.3-2.5.4

### Fixed

- ToonShader: render character targets (color, depth, rim, rim params and rim mask) at 4x supersampling and resolve down into the main target with linear filtering, eliminating stair-stepped outline silhouettes and aliased rim edges. Rim mask now matches the supersampled depth target and keeps its authored screen-space width.

## 26.3-2.5.3

### Fixed

- Bundle the public API classes (`com.modularmods.mcgltf.api.*`, including `MCglTFApi` and `GltfRenderable`) into the Fabric and NeoForge loader JARs. Previously only the separate `mcgltf-api` compile-time JAR contained them, so installing just the loader JAR caused `NoClassDefFoundError` in mods such as Celerant.

## 26.3-2.5.2

### Fixed

- ToonShader: use the smoothed normal for interior ramp shading as well as outlines and rebuild the tangent frame around it, so low-poly or split-normal meshes no longer show triangle facets.
- ToonShader: expand screen-space outlines in pixels using the `ToonViewport` uniform and stop back-face culling the inverted-hull outline pass so single-sided materials keep their outlines.
- ToonShader: anti-alias the face SDF terminator with `fwidth` instead of a fixed SDF band.
- ToonAssetGenerator: emit `faceShadowOffset` (`-0.15`) for face materials so generated profiles match the offline Celerant tool and `ToonAssetParityTest`.

## 26.3-2.5.0

### Changed

- Port to Minecraft 26.3: rendering APIs moved from Blaze3D to Renderpearl (`com.mojang.renderpearl`), pipelines compile on demand through the pipeline cache (`RenderPipelines.register` is now private), samplers are declared as `COMBINED_IMAGE_SAMPLER` uniforms, and custom shaders use `#include` with explicit `layout(location = ...)` attributes/varyings.
- **Breaking:** `DynamicUniformStorage` replaced by `DynamicGpuDataStorageMapped` (`writeUniform` to `writeData`).
- Fabric Loader 0.19.5, Fabric API 0.169.0+26.3, Iris 1.12.3+26.3, Sodium 0.9.4+mc26.3, NeoForge 26.3.0.119, Loom 1.17.21, ModDevGradle 2.0.150, Gradle 9.6.0.

## 26.2-2.4.0

### Added

- Multi-loader project layout (`api`, `common`, `fabric`, `neoforge`) based on MultiLoader-Template 26.2
- Stable public api module (`com.modularmods.mcgltf.api`) for dependent mods
- NeoForge 26.2 support with client resource reload and shader-mod probing
- NeoForge client GameTest smoke harness (`runClientGameTest`)

### Changed

- **Breaking:** entry point is now `MCglTFApi.get()` instead of `MCglTF.getInstance()`
- **Breaking:** `GltfModelHandle.renderable()` replaces `GltfModelHandle.get()`
- **Breaking:** `IGltfModelReceiver` replaced by `GltfModelReceiver` in the api module
- Implementation types (`RenderedGltfModel`, `MCglTFImpl`, JglTF classes) are internal to `common`
- Release artifacts are split into api, Fabric, and NeoForge JARs

### Migration

Update [MCglTF-Example](https://github.com/ModularMods/MCglTF-Example) to depend on `mcgltf-api` at compile time and the loader-specific runtime JAR for your platform.
