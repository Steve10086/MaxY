# P3-A1 Generator Support Boundary

Status: generator-family slice complete for the three vanilla generator families. Custom generators are fail-closed until P3-B defines an explicit capability contract.

## Policy

| Generator | Class | P3 handling |
|---|---|---|
| Noise-based | `NoiseBasedChunkGenerator` and subclasses | Existing section-bounded NOISE/SURFACE/CARVERS/FEATURES path |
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

## Test fixture boundary

`SectionWorldgenEntry.isManaged` returns false for a `GameTestServer` level. The GameTest flat level is a fixture whose templates and manually placed blocks must not be overwritten by P3 section generation. P3 generation in GameTest is exercised through explicit `VanillaSectionGenerationSession` instances instead. This is a test-only exemption, not a production fallback; real supported dimensions are managed.

## Tests added

- `flatGeneratorFillsOnlyTargetSection`: uses the GameTest flat generator on a synthetic column and asserts NOISE fills the bottom section from the world layer index.
- `debugGeneratorWritesOnlyItsSectionBand`: constructs `DebugLevelSource`, runs the debug FEATURES adapter on section Y=3, and asserts the `y=60` barrier appears in that section.
- `unsupportedGeneratorsAreRejectedWithoutFallback`: keeps the custom-generator rejection check and now also asserts the vanilla flat generator is classified as supported.

## Verification

- `gradlew check`: BUILD SUCCESSFUL.
- `checkSectionContract`: `new=0 stale=0 tracked=12`.
- `gradlew runGameTestServer`: **134/134 required tests passed**.
- No `docs/design.md`, README, serializer, packet, registry, or block/item changes.

## Vanilla behavior touched

1. For managed levels, the vanilla `ChunkStatusTasks` NOISE/SURFACE/CARVERS/FEATURES stages remain deferred to P3 (existing behavior).
2. Flat NOISE is reproduced by a section-local layer writer rather than calling `FlatLevelSource.fillFromNoise` with a full column.
3. Flat/debug generator objects, codecs, registration, and class identity are unchanged.
4. Debug FEATURES is invoked through the existing `ChunkGenerator.applyBiomeDecoration` method.
5. The generator class itself is never replaced.

## Remaining P3-A1 work

- Noise FEATURES ownership and generator feature-plan integration are still P3 placement/deferred-write based.
- Custom generator capability contract is P3-B; until then custom generators fail closed.
- Real `maxy_tall` validation is still pending the ensemble/in-game test.
