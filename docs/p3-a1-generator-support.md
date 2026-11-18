# P3-A1 Generator Support Boundary

Status: A1 is complete for the three vanilla generator families. Custom generators, and subclasses that override feature placement, are fail-closed until P3-B defines the explicit feature-ownership/capability adapter.

## Policy

| Generator | Class | P3 handling |
|---|---|---|
| Noise-based | `NoiseBasedChunkGenerator`, and subclasses that do not override `applyBiomeDecoration` | Existing section-bounded NOISE/SURFACE/CARVERS/FEATURES path |
| Flat | exact `FlatLevelSource` | Section-local layer writer; SURFACE/CARVERS are no-ops |
| Debug | exact `DebugLevelSource` | Fixed-Y FEATURES writer through `applyBiomeDecoration` |
| Custom | any other `ChunkGenerator`, including subclasses of flat/debug | Rejected when the runtime is created |

The exact-class restriction for flat/debug is deliberate: their vanilla `fillFromNoise`/`applyBiomeDecoration` methods index world layers or fixed Y values, and a subclass may override those semantics. A subclass is therefore treated as a custom generator and fails closed rather than being silently driven through the wrong adapter.

## Implementation

### Generator classification

`VanillaSectionGeneratorKind` classifies a generator as `NOISE`, `FLAT`, `DEBUG`, or `UNSUPPORTED`. `VanillaSectionGenerationAdapter.supports` and `requireSupported` use that classification.

### Fail-closed custom generators

`SectionRuntime` calls `VanillaSectionGenerationAdapter.requireSupported` in its constructor. A level whose generator is unsupported cannot get a MaxY runtime, so no vanilla column fallback can occur. The diagnostic names the generator class.

### Flat

`VanillaSectionGenerationSession.fillFlatSection` writes only the target section from `FlatLevelSource.settings().getLayers()`. The layer index is `worldY - level.getMinBuildHeight()`, so each section reads the correct part of the world layer list instead of restarting at layer zero. `VanillaSectionGenerationTasks.noise` dispatches to this writer for `FLAT`; SURFACE and CARVERS are skipped because vanilla flat implements them as no-ops.

### Debug

`SectionGeneratorStageInvoker.applyBiomeDecoration` calls the existing generator's `applyBiomeDecoration` through a section-bounded region. `VanillaSectionGenerationTasks.features` dispatches to it for `DEBUG`. Debug's fixed `y=60` barrier and `y=70` block writes are captured only by the owning section and discarded by other target sections.

### Session generalization

`VanillaSectionGenerationSession` and `VanillaSectionColumnReader` now hold `ChunkGenerator` rather than `NoiseBasedChunkGenerator`. Noise-only operations cast through a checked `noiseGenerator()` helper. Existing `NoiseBasedChunkGenerator` overloads remain source-compatible for tests and callers.

### FEATURES ownership boundary

The exact vanilla noise/flat generators do not override `applyBiomeDecoration`; P3's section-owned feature placement is the compatible implementation for them. A generator subclass that overrides `applyBiomeDecoration` carries a different, column-level feature contract. Running the P3 clone for it would silently ignore that override, and running both would double-place features. Such subclasses are therefore rejected by `VanillaSectionGenerationAdapter.requireSupported`.

> 2026-11-17 (P3-A3, section-band decoration): the column feature plan was removed; every section now decorates only its own Y band (see `p3-generation-design.md` 5.6). A generator-owned `applyBiomeDecoration` decorates a whole column in one call, which contradicts section locality, so the planned column-plan-to-section adapter is dropped. Such generators can only be supported through the opt-in section-aware interface (design.md 5.2); unadapted ones stay unsupported.

This is an explicit fail-closed boundary, not a fallback: the unsupported generator never receives a MaxY runtime and never falls back to vanilla column generation.

## Test fixture boundary

`SectionWorldgenEntry.isManaged` returns false for a `GameTestServer` level. The GameTest flat level is a fixture whose templates and manually placed blocks must not be overwritten by P3 section generation. P3 generation in GameTest is exercised through explicit `VanillaSectionGenerationSession` instances instead. This is a test-only exemption, not a production fallback; real supported dimensions are managed.

## Tests added

- `flatGeneratorFillsOnlyTargetSection`: uses the GameTest flat generator on a synthetic column and asserts NOISE fills the bottom section from the world layer index.
- `debugGeneratorWritesOnlyItsSectionBand`: constructs `DebugLevelSource`, runs the debug FEATURES adapter on section Y=3, and asserts the `y=60` barrier appears in that section.
- `unsupportedGeneratorsAreRejectedWithoutFallback`: keeps the custom-generator rejection check and now also asserts the vanilla flat generator is classified as supported.
- `featureOverrideSubclassesAreRejectedUntilP3B`: a noise generator subclass overriding `applyBiomeDecoration` is rejected with a diagnostic naming both the generator and the feature-ownership boundary.

## Verification

- `gradlew check`: BUILD SUCCESSFUL.
- `checkSectionContract`: `new=0 stale=0 tracked=12`.
- `gradlew runGameTestServer`: **135/135 required tests passed**.
- No `docs/design.md`, README, serializer, packet, registry, or block/item changes.

## Vanilla behavior touched

1. For managed levels, the vanilla `ChunkStatusTasks` NOISE/SURFACE/CARVERS/FEATURES stages remain deferred to P3 (existing behavior).
2. Flat NOISE is reproduced by a section-local layer writer rather than calling `FlatLevelSource.fillFromNoise` with a full column.
3. Flat/debug generator objects, codecs, registration, and class identity are unchanged.
4. Debug FEATURES is invoked through the existing `ChunkGenerator.applyBiomeDecoration` method.
5. A generator subclass overriding `applyBiomeDecoration` is rejected at runtime creation; it does not silently use P3's feature clone and does not fall back to vanilla column generation.
6. The generator class itself is never replaced.

## A1 closure and residual dependencies

A1 is closed for the supported vanilla generator families: worldgen entry, NOISE, SURFACE, CARVERS, column metadata, config single-path removal, flat/debug adapters, custom-generator fail-closed, and feature-ownership fail-closed are implemented and gated.

Residual items are dependencies on later tasks or acceptance work, not A1 implementation gaps:

- **P3-B**: generator subclasses that override `applyBiomeDecoration` need an explicit section-aware capability (opt-in interface); the column-plan adapter is no longer an option (see the 2026-11-17 note above).
- **Real-dimension acceptance**: the managed `maxy_tall` worldgen path still needs the ensemble/in-game test; GameTest's flat level is a deliberately non-managed fixture.
- **Noise FEATURES**: exact vanilla noise/flat use P3's section-owned placement; this is the supported A1 behavior. A generator-owned feature override is the P3-B item above.
