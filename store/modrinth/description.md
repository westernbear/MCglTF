# MCglTF — glTF / GLB / VRM model loader for Minecraft 26.3

A **client-side library mod** that loads glTF, GLB and VRM models inside Minecraft 26.3 on **Fabric** and **NeoForge**. Models are submitted through Minecraft's own render pipeline, so vanilla rendering, Iris 1.12.x, entity passes and first-person hand passes all share the same state management — no raw OpenGL hooks.

![The same character without the ToonShader and in its three styles while the sun crosses the sky](https://raw.githubusercontent.com/westernbear/MCglTF/26.3/docs/images/styles.webp)

*One VRM, one ShaderPack (BSL), four renderings: the pack's own lighting, then the `GENSHIN`, `ZENLESS_ZONE_ZERO`, and `ENDFIELD` styles.*

![An avatar rendered by MCglTF in twelve ShaderPacks](https://raw.githubusercontent.com/westernbear/MCglTF/26.3/docs/images/shaderpacks.webp)

*The same renderer in twelve ShaderPacks, with no code or settings for any of them.*

*Model: Sendagaya Shino, a VRoid Project sample ([CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)). Recorded in Minecraft 26.3 through [Celerant](https://github.com/westernbear/celerant), which draws its avatars with MCglTF.*

> **Please note:** MCglTF is a library for other mods. It does not add any models, avatars or characters by itself — mods built on MCglTF depend on it, so keep it installed alongside them.

## Features

- **glTF 2.0, binary GLB, VRM 0.x and VRM 1.0** models, loaded from embedded resources or by `Identifier`
- Base-color textures with sampler filtering/wrapping and glTF alpha modes, per-material texture-coordinate sets, UVs, normals and vertex colors
- **Skinning** with up to eight joint influences, **morph targets** and runtime node transforms
- **On the GPU**: skinning, morph targets, and outlines run in the vertex shader, and all parts of a model share one skinning buffer
- Vanilla- and **Iris-compatible** first-person, third-person and entity rendering
- **MToon shading** for VRM 0.x and 1.0 — base/shade textures mixed at the material's `_ShadeShift`/`_ShadeToony` boundary, with rim light and smooth angle-limited normals
- **Three ToonShader styles** after Genshin Impact, Zenless Zone Zero, and Arknights: Endfield, each with its own tunable parameters. Characters follow the light of the scene, cast the shadow of the ShaderPack, and are covered by water and glass
- Optional **ToonShader sidecar** (`model.vrm.toon.json`): LightMap ramps, face SDF with derivative anti-aliasing, smooth-normal shading, viewport-scaled screen-space outlines, matcap/specular, emission, blush and day/night ramps
- Clean, stable public API: register a model once, re-submit it every frame through the returned handle

## Requirements

| | |
|---|---|
| Minecraft | 26.3 |
| Java | 25 |
| Fabric | Fabric Loader 0.19.5+, Fabric API 0.169.0+26.3 |
| NeoForge | NeoForge 26.3.0.119+ |
| Optional | Iris 1.12.x / a shader pack (fully supported), Sodium |

Client-side only — no server install needed.

## For mod developers

Register a model once during client initialization, then submit it wherever you render:

```java
import com.modularmods.mcgltf.api.GltfModelHandle;
import com.modularmods.mcgltf.api.MCglTFApi;

GltfModelHandle handle = MCglTFApi.get().registerModel(
    Identifier.fromNamespaceAndPath("example", "models/avatar.vrm"));

if (handle.isReady()) {
    handle.renderable().submit(sceneIndex, poseStack, submitNodeCollector, packedLight, packedOverlay);
}
```

Keep the handle (not the renderable) across resource reloads, and call `handle.close()` when you no longer need the model. See the [example mod](https://github.com/ModularMods/MCglTF-Example) for a complete integration.

## Source & license

- Source: https://github.com/westernbear/MCglTF
- Also on [CurseForge](https://www.curseforge.com/minecraft/mc-mods/mcgltf)
- License: MIT
- Authors: TimLee9024, Protoxy
- Credits: [JglTF](https://github.com/javagl/JglTF) by javagl; Mikk Tangent Generator by jMonkeyEngine
