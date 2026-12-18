<p align="center"><img src=".github/assets/banner.svg" alt="Cubature by Orthrus Research" width="100%"></p>

<p align="center">
<a href="#status"><img alt="Status: research preview" src="https://img.shields.io/badge/status-research%20preview-000000?style=flat-square&labelColor=000000"></a>
<a href="NOTICE.md"><img alt="License: MIT and LGPL-2.1" src="https://img.shields.io/badge/license-MIT%20%2F%20LGPL--2.1-000000?style=flat-square&labelColor=000000"></a>
<a href="https://discord.gg/qCVqhXtSzR"><img alt="Discord" src="https://img.shields.io/badge/discord-join-000000?style=flat-square&labelColor=000000"></a>
</p>

Cubature is a maintained fork of [CubicChunks](https://github.com/OpenCubicChunks/CubicChunks) for
Minecraft 1.12.2, developed by Orthrus Research alongside
[Riven](https://github.com/orthrus-research/Riven). It owns the infrastructure of cubic worlds:
scheduling, lighting, cube lifetime, storage and delivery to clients, and the cube source that
client renderers read. Riven supplies terrain and biome content.

Cubature is not an official OpenCubicChunks release and implies no endorsement by its authors.

## Status

Research preview: public for study and testing. Releases are published as pre-releases on this
repository's releases page; the first is an in-dev build (its JAR is marked DEV). Existing
CubicChunks identities are kept (see below), but its save format is not: Cubature has one cube
format, format 2, and refuses a cubic world saved by CubicChunks or an earlier Cubature ([MODIFICATIONS.md](MODIFICATIONS.md), [docs/BLOCK-WORDS.md](docs/BLOCK-WORDS.md#save)).
No release yet promises compatibility guarantees of its own.

## Changes from CubicChunks

The fork began at upstream commit `53847757c7998f3541fccc8c9b5d23dd23e4077d`.
[MODIFICATIONS.md](MODIFICATIONS.md) records its changes; in summary:

- Cleanroom support and modern Java: built and tested on Java 26, the set's platform. The
  Forge 14.23.5.2860 / Java 8 fallback was retired on October 30, 2026.
- Asynchronous load completion with clear ownership; persistence, storage-recovery, lighting and
  scheduled-tick fixes.
- A delivery scheduler: bounded worker threads generate cubes and prepare columns off the server
  thread for generators that declare concurrent generation, and the server thread installs them
  within a per-tick budget.
- A cube source for client-side renderers: cube events, versions and immutable snapshots, and
  the generator's terrain preview built on the client from the seed
  ([docs/CUBE-SOURCE.md](docs/CUBE-SOURCE.md)).

## For players and pack makers

Cubature replaces CubicChunks: install one or the other, never both. It keeps the `cubicchunks`
and `cubicchunkscore` mod IDs, the `io.github.opencubicchunks` packages, and command and config
identifiers, so addons built for CubicChunks find what they expect. It does not keep the
CubicChunks save format: cubic worlds are saved as Cubature format 2, which CubicChunks cannot
read, and Cubature refuses to open a cubic world saved by CubicChunks or an earlier Cubature,
leaving its files as they were. A client draws cubic worlds through Quadrature, which takes over the game's chunk system
there; a client without it stops at loading. The tested runtime is official Cleanroom (the version
Riven pins) on Java 26; Riven's
[runtime profile](https://github.com/orthrus-research/Riven/blob/main/docs/RUNTIME.md) lists the
exact files.

## For addon and mod developers

The public API is `CubicChunksAPI/`, unchanged in its packages. A world generator that is a pure
function of seed and coordinates can declare concurrent generation
(`concurrentGenerationThreads`, `concurrentGenerationQueue`, `concurrentGenerationTickMillis`) to
have cubes generated off the server thread. It can also take the server's build pool through
`ICubeGenerator.useBuildPool` (`generatorBuildThreads`) for its own parallel work, so that work
stays inside the worker budget instead of the JVM's common pool. Every pool is sized from one
budget (`serverWorkerThreads`: the processors less the server thread and the collector's
concurrent threads) and shared by every dimension, so more dimensions add no threads; the server
logs its shares at start (`Cubature worker budget`). A generator can also prepare its regional plans
ahead of the players there (`preparationRegionBlocks`, `prepareRegion`,
`regionalPreparationReachBlocks`). The `deliveryMode` config option selects how cubes
are unloaded, saved and prefetched; its last stage, `SETTLE`, saves a changed cube in the background
once it has gone quiet (`settleSaveQuietTicks`), and one that never does at most once a while
(`settleSaveMaxDelayTicks`), so a cube that keeps changing, or holds entities, is saved once a
while rather than on every pass. Unloading saves as in every mode: a cube that changed since its
last save, or holds block entities, entities or scheduled ticks, is saved as it unloads. The server times each phase of its tick and logs a summary a
minute (`Cubature tick costs`, `TickDiagnostics`), each of the ticks since the last, and one more
when the server stops, marked `(at stop)`, for the ticks after the last minute's.

With concurrent generation active, `NetHandlerPlayServer.setPlayerLocation` into a column that is
neither loaded nor saved is held, for at most 600 ticks, while the workers prepare that column. The
player stays where they are meanwhile, so code that reads the player's position right after the call
still sees the old one. A later teleport that moves the player replaces a held one. Vanilla's
corrections of the client's moves (`processPlayer` re-sending an unconfirmed teleport or putting the
player back after a rejected move) apply without replacing it, and so does a teleport to where the
player already is. `PlayerCubeMap.arrivals().teleportNow` moves a player at once, generating
the column on the server thread if it must.

## Compatibility

Compatibility is a contract:

- The `cubicchunks` and `cubicchunkscore` mod IDs, the `io.github.opencubicchunks` packages,
  command and config identifiers and registry IDs stay as they are. Renaming any of them needs an
  explicit migration and its own discussion. The save format is Cubature's own (format 2, the
  world's `cubatureFormat`): a change to it raises the format, and worlds of another format are
  refused at load, not converted.
- Worker threads may change when a cube is ready, never what it contains.

## Building from source

You need JDK 26 (the project builds with Temurin 26.0.2.1+1) and Git; the Gradle wrapper fetches Gradle.
The platform (the JDK, Cleanroom, CleanroomGradle and the build plugins) comes from
[orthrus-set](https://github.com/orthrus-research/orthrus-set), the shared build settings of Orthrus
Research's mods. This repository commits a `set.pin` naming the revision of the Set to use, so a plain
clone builds with one command, and Gradle clones that revision into its user home by itself (this needs Git):

```sh
./gradlew build
```

To build against a clone of the Set of your own instead, pass it with `-Pset.dir`:

```sh
git clone https://github.com/orthrus-research/orthrus-set.git ../orthrus-set
./gradlew build -Pset.dir=../orthrus-set
```

Use `gradlew.bat` on Windows.

`./gradlew build` compiles Cubature and runs its focused regressions on Java 26, checks the mod JAR
(class versions, the embedded RegionLib, the Mixin configurations and the remapped names), and builds
and tests the measurement lab ([lab/README.md](lab/README.md)) against it. It writes:

| File | Contents |
| --- | --- |
| `build/libs/cubature-<version>.jar` | The mod, with the component license texts |
| `build/libs/cubature-<version>-sources.jar` | Its sources, with the same license texts |
| `build/libs/cubature-<version>-mcp.jar` | The same classes with development (MCP) names, to compile other mods against; not for a game |
| `lab/build/libs/cubature-lab-<version>.jar` | The measurement lab, a development tool never installed with Cubature |

The version is `version` in `gradle.properties`. `./gradlew build -PcubicDevBuild` labels a development
build: the version and the JAR names gain `-DEV` (`cubature-<version>-DEV.jar`) and the mod list shows
"Cubature (DEV build)". [docs/cleanroom-port.md](docs/cleanroom-port.md) describes the port.

The Python tools have their own tests (Python 3.12 or newer):

```sh
python -m pip install -r tools/requirements.txt
python -B -m unittest discover -s tools -p "test_*.py"
```

The build and the tool tests are the checks a change must pass; CI runs both on every pull request.
Maintainers land changes with Workbench, which runs the same checks (they are listed in
[project.toml](project.toml)), and also check changes to scheduling, storage, lighting or delivery in
the game itself with the lab.

## Documentation

| Document | Contents |
| --- | --- |
| [MODIFICATIONS.md](MODIFICATIONS.md) | Fork changes and the source and distribution requirements |
| [docs/cleanroom-port.md](docs/cleanroom-port.md) | Cleanroom and Java support |
| [docs/CUBE-SOURCE.md](docs/CUBE-SOURCE.md) | The cube source for client-side renderers |
| [lab/README.md](lab/README.md) | The optional in-game measurement lab |

- One reviewed change per commit. The message says what was run and what it showed.
- Describe a change in the document that owns its area (`docs/`), and add it to
  [MODIFICATIONS.md](MODIFICATIONS.md) when it changes behavior.
- Run output, evidence and editor configuration stay out of the repository (see `.gitignore`).

## Community

Questions and discussion: [Discord](https://discord.gg/qCVqhXtSzR). Bugs and requests for
Cubature: this repository's issues, not upstream's. Security and private matters:
admin@orthrus.cc. Pull requests are welcome; see [CONTRIBUTING.md](CONTRIBUTING.md). More about
Cubature: [orthrus.cc/projects/cubature](https://orthrus.cc/projects/cubature).

## License

Cubature keeps CubicChunks' terms: MIT, with the Forge-derived asynchronous I/O package under
LGPL-2.1. [NOTICE.md](NOTICE.md) gives the full statements and [MODIFICATIONS.md](MODIFICATIONS.md)
the modified files. Original authorship and copyright headers are intact. Binary and sources JARs
include every component license and notice. Riven's license does not apply to Cubature.

Upstream authorship, copyright headers and license notices stay intact. Files under the
Forge-derived asynchronous I/O package keep LGPL-2.1; record changes to them in
[MODIFICATIONS.md](MODIFICATIONS.md).

## Upstream

CubicChunks extends Minecraft's world height and depth to the limits of a 32-bit integer. It is the
work of OpenCubicChunks and its contributors, and Cubature builds on all of it. The upstream
project, its downloads and its community are theirs:

- [OpenCubicChunks/CubicChunks](https://github.com/OpenCubicChunks/CubicChunks) (1.12.2 and earlier)
  and [CubicChunks2](https://github.com/OpenCubicChunks/CubicChunks2) (later versions)
- [CubicChunks on CurseForge](https://www.curseforge.com/minecraft/mc-mods/opencubicchunks)
- The [Cubic Chunks Discord](https://discord.gg/kMfWg9m)

Cubature's public history begins with its own first commit, so upstream's authors are named here.
CubicChunks began from Cuchaz's Tall Worlds mod and Robinton's first implementation. Its
contributors up to the fork point, by number of commits: Barteks2x (Bartosz Skrzypczak), Razaekel,
Foghrye4, jeff, Cuchaz, Cyclonit, DaPorkchop_, xcube, Malte Schütze, Niko, Andrew Athalye,
SirSavary, Babbaj, Thorin Stonehelm, MineCrak, Shad0wlife, Tom Martin, NotStirred, Blueberry,
Boreeas, Creeam, CursedFlames, Santiago Castro, Technoturnovers, ThisTestUser, notoriousgtw and
sirati97. The full history is in the
[upstream repository](https://github.com/OpenCubicChunks/CubicChunks/commits/53847757c7998f3541fccc8c9b5d23dd23e4077d).

The upstream logo is not used for Cubature.

---

<sub>Thanks to [Niko-sk2x](https://github.com/Niko-sk2x) for her stewardship of and continued work
on Cubic Chunks, and to [NotStirred](https://github.com/NotStirred),
[CursedFlames](https://github.com/CursedFlames), thatsalamander and DaPorkchop_ for their work on
it.</sub>

<sub>Cubature is an [Orthrus Research](https://orthrus.cc) project ·
[All projects](https://orthrus.cc/projects) · [Texts](https://orthrus.cc/texts) ·
[Discord](https://discord.gg/qCVqhXtSzR)</sub>
