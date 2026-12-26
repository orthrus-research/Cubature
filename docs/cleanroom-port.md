# Cleanroom and Java development

This fork targets Minecraft 1.12.2 on the Cleanroom and Java the set's platform names (Cleanroom
0.7.14-alpha and Java 26 at the time of writing), with the upstream CubicChunks API and source tree,
including the earlier asynchronous completion ownership fix. The Forge 14.23.5.2860 / Java 8
fallback was retired on October 30, 2026.

The CleanroomGradle build at the repository root is the only build, with the lab as its subproject
`:lab`; upstream's ForgeGradle project was removed on November 10, 2026, and the Unimined build that
compiled against Cleanroom 0.6.13-alpha on November 11, 2026. Both projects build from the set: the
settings apply `set.base`, which reads `set.json` and names the CleanroomGradle version, and both builds
apply `set.cleanroom`, which sets the Cleanroom version, packs archives reproducibly and sorts CleanMix's
compatibility table. Build on the JDK the set names, as the README's
[Building from source](../README.md#building-from-source) describes:

```sh
./gradlew build -Pset.dir=<clone of the Set>
```

Use `gradlew.bat` on Windows. The remapped runtime JAR is `build/libs/cubature-<version>.jar`. The
`*-mcp.jar` files are development outputs with MCP names, not native runtime artifacts.

The port does not bundle Mixin into Cleanroom. Minecraft mods are compile-only `deobf(...)` inputs; ordinary
Java libraries remain separate. Native world mutation, lighting, event
publication and saving keep their existing thread ownership.

The only embedded library is orthlib-storage, the region storage of
`cubature:regions`; `verifyEmbeddedLibraries` checks that it is the one embedded
and that its notice names the artifact's SHA-256. The old flow-noise embed
has no uses in the mod or API and is omitted.

### RegionLib (removed 2026-12-19)

Until 2026-12-19 the port embedded RegionLib, the region file library of the
`cubicchunks:cubature` layout (`region2d/` and `region3d/`), unchanged: the
maintainer publication `io.github.opencubicchunks:regionlib:0.78.0-20210527.114505-2`
from `maven.daporkchop.net` (SHA-256
`9b4d0f3c6dcb26694f7d347e2ddd4166d76db98f2c9df0dd500add2fd8aa71cd`), built from
[OpenCubicChunks/RegionLib](https://github.com/OpenCubicChunks/RegionLib) at
`e34ec6505cd435d100508a15876dce2314cbd557`, MIT licensed, copyright (c) 2016
contributors. Cubature's own shadow-paging writer and handle cache for that layout
were built on it. All of it was removed when `cubature:regions` became the only
storage format: the JAR no longer carries RegionLib's classes or its licence, and
worlds saved in that layout are refused with their reason, never read or converted. Addons that implicitly relied
on that bundled library have not been qualified.

The port supplies MCP nullability metadata for compilation only. It does
not bundle that shim, Minecraft classes, or Mixin. Soft-interface bridges
preserve the public CubicChunks names while vanilla methods are remapped;
the overloaded pathfinding injection now identifies its exact target.

## Watchdog without `Thread.stop()`

The vanilla compatibility generator's watchdog previously called
`Thread.stop()`, which throws on Java 20 and later, so on Java 26. It now records one diagnostic per
active nested generation operation and keeps at most 32 recent stack
samples. Reports remain available to Minecraft's crash-report callable.
The watchdog does not stop or
interrupt the generation thread. Fatal recovery from a truly stuck
generator requires the server's watchdog or external supervision.

The Riven cube generator does not use this vanilla compatibility watchdog.
Its state transitions have focused tests; native timeout recovery is not
qualified by Riven's generation tests.

## Build validation

The source-built remapped artifact passes the focused async-completion,
hash-distribution and watchdog tests on Java 26, the set's. Build checks
also verify Java 26 bytecode (`verifyReobfJar`), the seven mixin configurations and
generated refmaps, public API naming, library checksums and packaging.
The original LaunchWrapper-based upstream test suite is not part of this
new test task and has not passed here.

A later persistence pass added region-file and heightmap-format regressions,
canceled-load ownership and callback identity coverage, and native
generation/save/restart checks.

## Cube lookup hash

The old queued-cube hash multiplied Y by Z. At Z=0, every Y for a fixed X
and world had the same hash; at Y=0, every Z had the same hash. Mixing each
coordinate independently removes these predictable collision planes in
the async cube task map. Equality and saved-world keys are unchanged.

The synthetic diagnostic
measures hash and bucket distributions for fixed coordinate sets. It does
not measure lookup latency, native generation, disk I/O, server throughput
or frame rate.

## Map items

Upstream's `cubicchunks.mixins.fixes.json` listed `common.MixinItemMap` from its "Update
buildSrc" commit (2025-02-21) on, but no commit of CubicChunks ever held that class, so every
start logged a non-fatal error for the missing mixin on both sides; startup continued. The
entry was removed on 2026-11-05. Held maps in cubic worlds remain unqualified: no fix for them
exists to port.

## Native validation

The port was first validated natively on Cleanroom 0.6.13-alpha with Temurin 25.0.3, using
Riven as the generator. That record predates the move to the set's platform; Cubature now builds
and tests on Java 26 only:

| Check | Cleanroom 0.6.13-alpha / Temurin 25.0.3 (first validation) |
| --- | --- |
| Source build and focused regressions | Pass |
| Native generation and restart | Pass |
| Writes at -128, -1, 256, 383; reject -129 and 384 | Pass |
| Block light at -120 and 272 | Source 15, neighbor 14 retained |
| Furnace inventories at -120 and 272 | Three diamonds each retained |
| Independent saved-file fixture inspection | Pass; 4,638 saved cubes |
| Shutdown | Exit 0, no shutdown exception |

The saved-cube count describes those test worlds and is not a coverage, memory or performance
guarantee. Current native checks run through the [lab](../lab/README.md).

Still unqualified: client launch/rendering, network play, the full upstream LaunchWrapper test suite,
long-running load/unload and concurrent native I/O stress, complete addon
compatibility, terrain/content/progression parity and native performance.
Wildcard-selector remap warnings remain
visible. The prior synchronous load-event recursion limitation remains.
The port keeps native world mutation on its existing owner thread; it
does not introduce concurrent chunk generation or virtual-thread I/O.
