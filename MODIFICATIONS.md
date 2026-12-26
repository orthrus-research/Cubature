# Cubature modifications and source

Cubature is an independent fork of OpenCubicChunks/CubicChunks, beginning at
upstream revision `53847757c7998f3541fccc8c9b5d23dd23e4077d`. It is developed
alongside Riven and does not imply endorsement by the upstream authors.
The public name is Cubature; compatibility IDs and API packages retain their
existing names. Cubic worlds are saved in Cubature's own format, not CubicChunks'.

On December 23, 2026, a cube the server sends again whole, as it does when 64 or more of its blocks change in one
tick, stopped leaving the client with tile entities of the blocks it replaced. The client decodes such a cube into the
one it already has; each tile entity that asks to be refreshed for its new block, or whose new block has none, is now
removed before the new tags are applied, as for the game's own chunk packet. Until then the new block's tag went to
the old block's tile entity, which could crash the client.

Later on December 19, 2026, `cubature:regions` became the only storage format and RegionLib was removed: the
dependency, its classes and licence in the JAR, its hash check, Cubature's shadow-paging writer and handle cache
built on it, and the RegionLib lab probes. The options `storageFormat`, `useShadowPagingIO`, `storageBatchCubes` and
`storageBatchColumns` are gone; every new world is `cubature:regions`. A world whose record names the RegionLib
layout, as `cubicchunks:cubature` or `cubicchunks:anvil3d`, is refused at the start with a message that names that
layout, and left untouched; both names stay registered only so Forge does not stop such a world over a missing
registry entry before Cubature can say why. A cubic dimension whose folder holds `region2d/` or `region3d/` files
beside a `cubature:regions` record, as a restored or merged folder can, is refused the same way, before its record
or anything else is written. Where RegionLib came from is recorded in
[docs/cleanroom-port.md](docs/cleanroom-port.md).

On December 19, 2026, new worlds are saved as `cubature:regions`, through the region storage of OrthLib
(orthlib-storage, embedded in the Cubature JAR, so no other mod is needed at run time). Each dimension's folder holds
`regions.manifest`, `regions.lock`, `region-dicts/` and the stores `cubes/` (16 × 16 × 16 cubes a file) and
`columns/` (32 × 32 columns a file). New records are zstd frames (codec 2) from OrthLib's pure-Java encoder, level 5,
against a dictionary trained on regenerated test worlds, which the JAR carries and each world keeps a copy of under
its SHA-256. A small record stays raw deflate against the same dictionary (codec 1) when that takes less space, and a
record whose frame would not be smaller is written as codec 1 or stored; both are counted, and logged when the
storage closes. Every frame is decoded and compared with its value before it is committed; a frame that fails that
check, or an encoder error, is a fallback: the record is written as codec 1 or stored, and the first fallback of each
dimension is logged as a warning. No native code is shipped. The option `storageCodec` (`ZSTD` by default, or
`DEFLATE`, in any case; any other value is read as `ZSTD` with a warning) chooses what new records are written with;
records of either codec stay readable in both settings, and a record changes codec only when it is saved again, so
worlds saved as codec 1 before need no conversion. One round of the storage writer is
one commit across every region it touches: each file is written once and the files are forced together, so a
gather window's saves cost one force per file instead of two per region batch. After a crash each entry is either
its old or its new value. A file whose write or force fails costs only its own entries, which the writer keeps for
the next flush; a cube or column over the 16 MiB record limit is refused, kept in memory and logged, and is written
once it shrinks. Worlds in the RegionLib layout (`cubicchunks:cubature`) are refused at the start with a clear
message and left untouched; nothing reads or converts them. The new options `storageRoundEntries` (4,096) and `storageRoundMegabytes` (32) bound how
many entries of a kind a round takes, and how much serialized NBT; entries past either wait for the next round. A
folder whose region storage belongs to another owner is refused after a read-only look, so nothing in it changes. A
storage whose close failed after a failed flush keeps its folder's lock, so the same folder cannot be opened again in
that game session while that storage is still reachable.

On December 17, 2026, Cubature prepared its first in-dev release. The release JAR is the DEV build
(`-PcubicDevBuild`, which appends `-DEV` to the version and the JAR name and marks the mod list), declared
as its own release artifact so the ordinary build and its checks are unchanged. Releases are published as
pre-releases on this repository's releases page. The build no longer reads `Task.project` while it
runs (a Gradle 10 error), and the tests that set final `World` fields now run with final field mutation
enabled on Java 26 and later. No game behavior or save format changed.

Also on December 17, 2026, the build moved to the repository root: one Gradle build, with the lab as its
subproject `:lab`, so `./gradlew build` from a clone builds and tests both. The lab now compiles against the
build's own mod JAR instead of a copy made while Gradle configured it, and shares Cubature's version
(`version` in `gradle.properties`). The JARs are now `cubature-<version>.jar`, `-sources.jar` and `-mcp.jar`
(the development-named classes, formerly `-cleanroom-dev.jar`), `cubature-<version>-DEV.jar` for the DEV build
and `cubature-lab-<version>.jar`; their contents are unchanged, except that the lab's manifest carries the
shared version. The settings take the set from `-Pset.dir`, or from the revision a committed `set.pin` names.

On December 11, 2026, version 0.2.1.0 added kinds ([docs/KINDS.md](docs/KINDS.md)): one carrier block
whose block word names what each block of it is, through the new API package `api.world.kind`, with a
grow-only table of kinds saved with the world. The game's own block change packet carries no word, so
the server sends a position again after a break or a placement it refused, and a client asks for a word
it has lost with a new message (`PacketWordRequest`); clients and servers must therefore both be 0.2.1.0
or later, and refuse each other at the handshake otherwise. A change of kind alone that an item's use
makes is given to Forge as a block snapshot that holds the word (`WordSnapshot`), so a cancelled
placement puts the old kind back, and a client asks the server about a word it set by its own guess.
That capture is opt-in per block: kinds opt in through `KindBlock.place`, `BlockWords.set` is as it
was, and any other word block calls `BlockWords.setCaptured` where a refused use must be undone.

On December 11, 2026, cubic worlds gained block words ([docs/BLOCK-WORDS.md](docs/BLOCK-WORDS.md)):
a 32-bit value per block, palette-compressed per cube, kept, saved and sent with the blocks, and read
through the new API package `api.world.word`. Cubes keep cube format 2 (December 8, below) and gain an
optional `Words` compound, and a cubic world's saved data carries `cubatureFormat = 2`; a cubic world
without it (saved by CubicChunks or an earlier Cubature, 0.1.5.0 included) is refused at load with its
files as they were. Format 1 cubes are no longer read or converted: a cube read accepts only format 2. Cube packets
carry words under flag 8 and block-change packets one word per change, so clients and servers must
both be 0.2.0.0 or later. The far view and the light checksum number block states by the game's
20-bit `Block.BLOCK_STATE_IDS`, as saves do, instead of the 16-bit `Block.getStateId`.

Also on December 11, 2026, the loader's registry caps were raised: block ids reach 65,535 (from
4,095) and item ids 65,534 (from 31,999). A fifth Mixin configuration,
`cubicchunks.mixins.registry.json`, holds the nine mixins that do it, registered by the same
connector: the two constants in the loader's `GameData.init`; `Block.getStateId` and
`getStateById`, which keep the game's 16-bit number for ids up to 4,095 and use `id << 4 | meta`
above; the statistics arrays; the block-action packet's 12-bit id; `ChunkPrimer`'s 16-bit array; the
enderman's carried block, saved by name above id 4,095; the item id of a stack on the wire, read
unsigned with 65,535 as the empty stack; the break event's data and the falling block's spawn data
on the client. A cube's section is now Cubature's own `CubeSection`: it keeps the game's container
while a cube has at most 256 states and past that holds state numbers in its own container, as wide
as the highest number it holds, because the game's container sizes itself by how many states are
registered and cannot hold a number above that count. Cube format 2 and the cube packet are
unchanged in shape; both now read a section's numbers at the width they were written. `CubePrimer`
kept stale high bits when a short number replaced a long one and dropped the high bits of a filled
primer; both are fixed. A world that is not cubic keeps the game's own sections, which hold block
ids only up to 4,095. So with a higher id registered, a server refuses to start unless every
registered dimension is cubic, and it checks that three times. As the first world opens, when the
block ids are the save's own, it goes once over every registered dimension without opening any, and
refuses the start if one would not open cubic: because of its saved state
(`data/cubicChunksData.dat` in its folder, read without its world), because the world itself is not
cubic, or because the configuration excludes it. The message names each such dimension with what
would make it cubic, and nothing is written. An excluded dimension that opens cubic all the same
does not refuse the start: one under `forceLoadCubicChunks=ALWAYS`, one saved cubic while
`forceDimensionExcludes` is off, and one a cubic world type has a generator for. Only the
dimension's world knows of such a generator, so in a world of a cubic type the pass does not name
an excluded dimension and leaves it to the second check; one with no generator that the start
opens is refused there, when the overworld has already been made and is saved. The second check is
each dimension as it opens, for what the pass cannot tell: a saved state that cannot be read, a
world of a class Cubature does not take over, or a dimension registered after the pass. There the
message names the dimension, nothing of that dimension is written, and the cubic worlds opened
before it are saved whole. A world a mod makes without the capabilities event, where Cubature takes
a world over, gets that check at `WorldEvent.Load` instead. The third check is the pass again at
`FMLServerStartedEvent`, for the dimensions registered since the first: mods register theirs as
late as the server's starting event, after the worlds are loaded. With one that would not be cubic
the server stops there, right after it has said it is done and before its first tick, and the stop
saves the worlds it holds. The pass can tell no more the second time than the first. A dimension
registered that late whose saved state cannot be read, whose world class Cubature does not take
over, or which is excluded in a world of a cubic type does not stop the server: nothing opens it in
the start, so it first opens under the running server and is treated as below.

A server that is already running is not stopped, and what it does about a dimension that is not
cubic is after the fact. One registered while the server runs that would not be cubic is warned of
in the log and to the operators online. One that opens stays open as the game's own; the log has an
error each time it opens, and the operators online are told once for each dimension. Travel into it
is cancelled through Forge's `EntityTravelToDimensionEvent`, with a message to the player. To ask
what a dimension is, that handler opens one that is not open, as the game would for the traveller.
Once nobody is in it, Cubature asks the game to unload it (`DimensionManager.unloadWorld`), and
from then on, until the server stops, it refuses travel into it without opening it again. The game
does not unload a dimension that keeps its spawn loaded or one a mod holds chunks loaded in. A mod
that moves a player with the player list's own methods asks no travel event, and that move is not
stopped. Instead, a living player who is in a dimension that is not cubic is moved to the
overworld's spawn point and told why, on the tick after `PlayerLoggedInEvent`,
`PlayerChangedDimensionEvent` or `PlayerRespawnEvent` names them. Once a second the server also
looks at every player, for a move that fired none of these, at the registered dimensions, for one
to warn of, and at its worlds, for one to unload. Until they are moved, players are in that
dimension. A dead player is left there and is moved after their respawn, on the tick after its
event.

What decides whether a dimension is cubic does not change under a running server.
`excludedDimensions`, `forceDimensionExcludes` and `forceLoadCubicChunks` are held from
`FMLServerAboutToStartEvent` to `FMLServerStoppedEvent`, on a dedicated server as in single player.
The rule reads what the server holds and not the configuration's fields, and so does the default
of a new world's settings. `/cubicchunks config set` refuses each of the three and says what it
stays. Every sync of the configuration (`/cubicchunks config reload`, the settings screen, any
other caller) puts the three fields back and logs that it did, and the reload tells whoever ran
it. The next start holds what the configuration says then. A reload does not read the file again, since the loader reads a
configuration file once in a game's run, and it writes the file from the fields: a file edited
under a running server is written over by a reload, so edit it while the server is stopped. The
three are also marked `@Config.RequiresWorldRestart`, which keeps the settings screen from changing
them while a world is open.

The older refusal of a world saved in a format this build does not open (with the block words,
above) is made in a start as the check of the block ids is. As the first world opens, and whatever
the block ids are, the save of every other registered dimension is looked at without opening it:
its `data/cubicChunksData.dat`, and whether its folder holds terrain. The start is refused if one
is of an earlier format, of a newer format, or was played without Cubature. The message gives each
such dimension with its own reason, in the words that refusal always had, and nothing is written:
every world leaves the server before the stop, so a new overworld is not left half written and a
made world is not saved. This pass refuses only what the check of a dimension as it opens would
refuse. It takes whether a dimension will be cubic without its world type's generator, which only
its world knows. So a dimension that is cubic by that generator alone, one whose saved state cannot
be read, and one registered after the pass are left to the check as the dimension opens. There only
that dimension leaves the server: nothing of it is written, the overworld opened before it is saved
whole by the stop, and the message names the dimension and says so.

Under a running server that refusal does not stop the server. The dimension opens as the game's own
with its saving turned off (`WorldServer.disableLevelSaving`, set again at each look, since the
game's `save-on` command turns it back on); the log has an error each time it opens and the
operators online are told once; travel into it is refused, a player found in it is moved out, and
it is unloaded once it is empty, whatever the block ids are. A server that stops while it is open
closes it at `FMLServerStoppingEvent` without saving it, because the stop turns every world's
saving on before it saves. No file in the dimension's folder is changed. The refusal uses no mixin,
transformer or core plugin.

What can still add files to such a folder is accepted and stays:

- The game's region reader makes an empty region file, a header of 8,192 zero bytes with no chunk,
  in a `region` folder for each region a chunk is asked from. Those files stay.
- The game's `save-all` command turns each world's saving on for its own save, so it writes the
  chunks of the game's own world into that `region` folder.
- After a `save-on`, the game can save that world until Cubature's next look turns its saving off
  again, which is at most a second.
- A stop that does not pass `FMLServerStoppingEvent` saves every world the server holds at that
  moment, that one too if it is open then: a crash of the server thread, and the game's shutdown
  hook when the process is told to end.

One more limit is known and stays. Under a running server, blocks placed in a dimension that is not
cubic by something that travels nowhere (a command, another mod, the dimension's own generator)
are not stopped: a block above id 4,095 placed so is saved as another block. The unload only
shortens the time such a dimension is open.

A dedicated server that Cubature stops exits with code 78, the number `sysexits.h` gives a
configuration error, so that a host can tell that stop from one an operator asked for. That is
every stop Cubature asks for: a start refused at the first world, for the block ids or for a
dimension's save; a dimension refused as it opens or loads in a start; the third check, which stops
a server that has started; and the two older stops for a cube format or a storage format this build
does not know. Those two are asked of the overworld's saved record as the first world of a start
opens, before the pass over the dimensions' saves and before anything is written, with their texts
unchanged: every cube provider takes both formats from that record, and before they once stopped a
cubic world only as it opened, after the overworld's record was written. They refuse only where a
world will be cubic. The cube provider keeps both stops for what the start check cannot see: a start
whose overworld is not cubic and whose one cubic dimension is cubic by its world type's generator
alone. Every other stop exits with the game's own 0. Each of those stops goes through
`ServerRefusal.stop`, and the code is given by one handler in `MixinDedicatedServer`, the existing
server-side mixin on `DedicatedServer`, renamed from `MixinDedicatedServer_HeightLimits`: a
`@ModifyArg` on the one `System.exit(I)V` call in `DedicatedServer.systemExitNow()`, which returns
78 once such a stop was asked for and the given 0 otherwise. It is a mixin because that method
hard-codes `System.exit(0)` and every way out of the server's run ends in it. The loader's
`FMLCommonHandler.exitJava` gives a code without a mixin, but called from Cubature's stopped handler
it ends the process before the mods loaded after Cubature get `FMLServerStoppedEvent`. Single
player has no such exit: the client goes back to its menu with the message.

The lab gained an id filler (`lab/.../lab/ids`), idle unless asked for, the launch `ids` with its driver
`tools/id_caps_proof.py`, and the launch `ids-quadrature`, which adds Quadrature on the client; the
driver's `draw` stages give the probe's states models of their own and take screenshots of them, its
`travel` and `runtime` stages register a dimension while the server runs, its `refusal` stages
register one as the game loads, while the first world opens or at the server's starting event, or
make a world without the capabilities event, its `exclusion-cubic` stage starts a server with an
excluded dimension that is cubic all the same, its `config-fixed` stage sets and reloads the three
settings under a running server, and its `refusal-format` stage rewrites dimensions' saved data as
an earlier and as a newer format and leaves another dimension with the game's own terrain and no
saved state of Cubature's, and its `refusal-cubes` stage gives the overworld's record a newer cube
format and an unknown storage format. The stages read the exit code of each server from its process.

On November 9, 2026, always-on exclusive server-tick phase counters, a bounded
history and minute summaries were added; the lab records their vectors, cube
installation costs and no-storage counts without changing delivery admission.
The lab's complete-tick wrapper encloses the core phase clock, so the final phase vector is
published before the job's independent duration is recorded and its report is frozen.

On November 10, 2026, the server-tick phases also separate a cubic world's block ticking (column
weather and light checks and random ticks of tickable cubes) and the player cube map's own
bookkeeping, both inside Cubature's own methods. Phases for queued packet handlers with the network
tick and for Forge's server and world tick events are charged only by the lab, which wraps those
vanilla call sites; the mod itself adds no mixin to them, since other mods may overwrite or move
them. The provider's per-cube tick is gone: every tick it walked every tickable cube watcher (and
every loaded cube on the client) to drain a tile-entity creation queue that nothing fills, since
tile entities queue on their column, and set a flag nothing reads. Random ticks run in the world's
own block-tick pass and are unchanged.
Also on November 10, 2026, the public API gained `ICubicRandomTickListener`, registered on a server
world with `ICubicWorldServer.addRandomTickListener`. The cubic random-tick pass asks each listener
whether to give a cube its draws, then tells it every drawn position and state, and skips a block's
random tick when any listener declines. The cubes, their order and the drawn positions stay the
owner's; with no listener the pass runs as before, and listener time is its own nested phase.
The selectable `MixinWorldServer_UpdateBlocks`, which redirected `randomTickSpeed` to 0 inside
`WorldServer.updateBlocks` for cubic worlds, is removed: cubic worlds cancel that method at its head,
so the redirect never acted, and as a `@Redirect` it would have collided with another mod's redirect
of the same call in non-cubic worlds.
Also on November 10, 2026, upstream code that nothing in Cubature, its lab, Riven or OrthLib calls
was removed. From the API: the cube population and ore, decoration and structure-initialization
events, which nothing posted; `CubicPopulatorList` and `WorldGenEntitySpawner`; the cubic structure
framework (`ICubicStructureGenerator`, `ICubicFeatureGenerator`, `CubicFeatureGenerator`,
`CubicFeatureData`); and `CubeGeneratorsRegistry.register` with `generateWorld`, whose populators
nothing ran. The vanilla-compatibility populator list and the asynchronous loading callbacks stay.
From the core: the field-based block-state containers and their state classes, the old sky-light
update queue and selector, the light block-access interface, a newer server height map draft, the
global generator configuration, the debug tracer, the mapping table, an abstract server message
handler, a watcher player entry, the generic `WatchersSortingList` with its test, the column's
tick-storage cache, a BetterPortals accessor on the column watcher, debug dumps, and setters and
overloads without callers. The structure-start Mixin and `ICubicFeatureStart` are removed as well:
nothing marked a structure start cubic, so every saved start carried a `ChunkY` of 0 that nothing
read. New saves omit the tag; vanilla ignores it in existing ones.
Also on November 10, 2026, upstream's ForgeGradle build was removed: the root and API Gradle
scripts, properties and wrappers, and the two `buildSrc` submodules pointing at CubicGradle. The
Unimined project in `cleanroom/` compiles the same sources and is the only build.
On November 11, 2026, that project moved from Unimined to CleanroomGradle so it compiles against
Cleanroom 0.7.14-alpha, which publishes no Unimined userdev. Sources and artifact names are unchanged.
Also on November 10, 2026, entity chunk-loading tickets keep their entity's cube. Forge saves the
column its entity is stored in; upstream's `entityCubeY` came from a ticket field nothing set,
was written only when the ticket also forced cubes, and was dropped on load, so a cubic world
reloaded every entity ticket's cube Y 0 and then looked for the entity there. The ticket now saves the
entity's `chunkCoordY` in a cubic world whether or not it forces cubes, and loading restores it.
A ticket saved before this keeps the cube Y it stored, as before.
Also on November 10, 2026, compatibility code for mods and platforms outside Cubature's runtime
(official Cleanroom with Distant Horizons, and Demonica with its bundled Celeritas) was removed:
Forge+Bukkit hybrid mixins and the hybrid check, OptiFine's render mixins, interfaces and version
detection, BetterFps' fast-beacon mixin, the WorldEdit class transformer, the per-mod world-height
faking and fake chunk-load events for other mods' generators, ForgeEssentials' world class and
Geyser (Bedrock) client detection. The vanilla-sided mixins that were the hybrid check's
alternative now load with the core configuration under descriptive names. A cubic world reports its
own height, and the client and server cap view distance at 32 chunks. Unmodded Java clients keep
their default of no horizontal slices; the slice option now applies to them when enabled.
On November 11, 2026, support for clients without Cubature was removed: the `allowVanillaClients`
option and its horizontal-slice settings, `VanillaNetworkHandler`, the vanilla column and block
packets in delivery, and the 33 packet mixins that shifted positions for such clients. The option
was off by default and the connection check already refused those clients, so no delivery path
changes for a client that has Cubature.
Also on November 11, 2026, the height fixes for vanilla feature generators that only a biome
decorator or chunk generator calls were removed (lakes, dungeons, ice spikes and paths, boulders,
desert wells, dead bush, tall grass, flowers, double plants, shrub, swamp tree and the taiga pine),
with four mixins on such generators that had never held code. The fixes for generators a player
can start at any height stay: trees grown from saplings and the huge mushroom.
Also on November 11, 2026, `config/cubicchunks_mixin_config.json` and its four choices were removed.
Each choice is now fixed at what had been its default: cube arrays in the chunk cache, the
height-aware collision check and the vertical render distance stay; the path-navigator
optimisation, the fast collision check and the vanilla chunk-cache biome lookup, which only applied
when a choice was changed, are gone. An existing file is ignored.
Also on November 11, 2026, the fixes for a cubic End were removed: the dragon's vanilla top-block
lookup and the End gateway's exit search. The End is excluded from cubic worlds by default.
Also on November 11, 2026, the Mixin injectors were rewritten for CleanMix and MixinExtras:
redirects became `@WrapOperation`, constant modifications became `@ModifyExpressionValue`, and
array accesses and comparisons with zero are targeted through MixinExtras Expressions. Mixin
configurations are registered by a CleanMix connector. Two behaviours changed with the rewrite,
both upstream slips: in a cubic world a lily pad could stay on any block, and the huge mushroom
skipped its obstruction check below Y 0. Both now behave as their height checks intend.
Also on November 10, 2026, initial sky light and surface tracking return early for a cube without
storage that lies above every staged column top in a sky-lit world: its 4,096 sky checks
changed nothing, and the column's dirtying, staging removal and surface notifications still run.
A missing cube that a generator classifies EMPTY is installed as an all-air cube on the server
thread without a worker task or primer, marked modified as a generated cube is; a worker task
already running for it is retired, and its late result is dropped.
Cubes to generate, send and add players to are ordered visible-first: the 5 x 5 x 5 cubes around
each player, then cubes inside their column's surface band (or with no known band), then cubes
between a player's level and the band, then the rest, each class by distance. A hidden cube that
has waited 200 ticks may move ahead of the surface class, one per queue every 20 ticks. Bands
come from the generator's optional classification; without them the order is distance order.
Regional preparation in a world players respawn in ranks regions around its spawn point while no
player is present, so the time before the first join prepares what that join needs.
An explicit flush or close writes each region's whole backlog as one storage batch, so a region
file takes one data force and one header force per flush instead of two per 64-entry batch; the
background writer keeps its bounded batches.
Storage compression reuses one deflater per thread, writing the same gzip bytes as
CompressedStreamTools, and compresses a batch of more than 64 entries on up to four shared
workers.
A cube generated this session is not saved while it holds no blocks, biomes, entities, tile
entities, capabilities or pending neighbour light checks and its generator reports it
`regenerable` (the new optional `ICubeClassification.regenerable`, asked when saving is
considered); reloading it generates it again. Once saved, it saves like any other cube.

The lab fetcher publishes verified dependencies through short, unique temporary basenames beside
their destinations, so cached and downloaded libraries fit legacy Windows path limits.

Fork changes by Orthrus Research, October 12-19, 2026, include Cleanroom
and Java compatibility, asynchronous loading ownership, persistence and
lighting fixes, delivery pacing, and optional Distant Horizons integration.
On October 20, 2026, an optional packet cube-count ceiling was added for
delivery experiments; the default remains 1024 complete cubes per packet.
On October 23, 2026, a delivery scheduler was added: bounded worker threads generate cubes and
prepare columns off the server thread for generators that declare concurrent generation
(`concurrentGenerationThreads`, `concurrentGenerationQueue`, `concurrentGenerationTickMillis`),
a `deliveryMode` option selects the opt-in delivery stages, and the storage writer lock is fair.
On October 29, 2026, `deliveryMode` became the only delivery input: it is read when the server
starts and shared by every dimension, the `incrementalMaintenance` option and the
`cubature.deliveryExperiment` system property were removed, and `maintenanceUnloadsPerTick`
(now 64 by default) applies in every incremental stage. The same day the periodic autosave became
a named provider call reached only from vanilla's periodic save, so `saveChunks` always saves at
once; only watcher and ahead-preparation requests schedule generation on the workers, and other
requests never see work in flight as absent; and `PacketCubes` sorts a copy of its batch and is
told by its sender whether to compute an exact size. The provider and lighting no longer name
`PlayerCubeMap`: they read the world's player chunk map as `CubeDemand` (the cubes to tick, and
whether delivery still holds a cube) and `SurfaceHeightListener` (column heights changed), which the
map implements; `TestLayerBoundary` keeps it so. A teleport that leaves the player where they are
(vanilla re-sending an unconfirmed teleport, or correcting a rejected move) no longer cancels a held
teleport; before, one arriving during a hold dropped it and left the player where they stood.
On October 30, 2026, `ICubeGenerator` gained a default `useBuildPool`: each world opens a
ForkJoin build pool (`generatorBuildThreads`, by default a quarter of the processors, 1 to 4,
holding at most twice that while tasks block) and offers it to its generator for the generator's
own parallel work, then withdraws it when the world closes, so that work stays inside the worker
budget instead of the JVM's common pool.
The world type can request that same pool before constructing its biome provider through
`WorldBuildPool.request`; the cube provider then adopts it. A failed construction can release an
unadopted pool through `WorldBuildPool.abandon`. Cubature closes requested pools on failed or skipped
world initialization, world unload and server stop, and rejects requests from closed worlds or a
retired server. Adoption and withdrawal happen once, including when a generator callback fails.
Abandonment retires only unadopted pools; after adoption, a failed early request leaves the live
generator's pool in place until world/provider shutdown or server stop.
World types can also request a host-owned directory for discardable derived data before their biome
provider exists. The save-level path is a sibling named `<save>.cubature-cache`; it does not depend on
provider initialization and resolving it opens or creates no cache files. Clients and worlds without
a usable save location receive no directory. Consumers namespace files below the shared root by
kind and generation inputs and release their opened resources with the world's lifecycle.
An optional `ICubeClassification` contract exposes cached cube classes and inclusive surface bands
in cube-Y units. Queries read only immutable data already held by a generator and return UNKNOWN
or no band when required data is missing. EMPTY certifies that generation into a fresh primer
produces only Minecraft air and no 3D biomes, including decorations rooted in neighbouring columns.
Saved data, population and normal cube lifecycle work remain authoritative.
The same day the Forge 14.23.5.2860 / Java 8 fallback build was retired: Cubature builds for
Cleanroom only; it now compiles to Java 26 bytecode and tests on Java 26, the set's platform.
`ICubeGenerator` also gained `preparationRegionBlocks` and `prepareRegion`: each world prepares its
generator's regional plans ahead of the players on the build pool (`RegionalPreparation`), within
`regionalPreparationReachBlocks`, nearest by time to reach first. Regions within the native view
run up to the pool's size; those beyond run under `PreparationGovernor`, which reads CPU
contention rather than tick time alone. Ordinary preparation waits while more than one face of the
native view waits to generate or be sent, and the generator declines when its caches lack room.
The same day `processPlayer`'s own `setPlayerLocation` calls began running through
`DeferredArrivals.correct`, so they never replace a held teleport. A held player keeps moving, and
vanilla puts a move it rejects for colliding back where the player stood before it, after
`processPlayer` has already moved the player to where the client claimed; read as a teleport
elsewhere, that dropped the hold, and the player never arrived.
Held teleports now register their destination region ahead of ordinary preparation, without a reach
or governor limit, within the same bounded build pool. The hold ends when the destination is ready,
replaced, forced or abandoned; elapsed time produces a watchdog report instead of synchronous
generation. A translatable action-bar message reports preparation at most once a second. The optional
`IRetainedColumnPreparation` capability lets generation workers retain immutable column data through
server-thread installation: held arrivals own shared, capacity-bounded leases whose successes cannot
be evicted and whose failures remain diagnosable until cancellation or explicit retry. Other concurrent
generators keep their existing readiness path; worlds without generation workers still arrive at once.
Departures and world shutdown release held requests and leases, including late worker results. The
lab distinguishes a genuinely lost teleport from a destination that is still held for preparation.
On November 25, 2026, the server gained a change bus ([docs/CHANGE-BUS.md](docs/CHANGE-BUS.md)). Every block that
`setBlockState` really changes in a cubic world, and every write reported with the new `ICube.markEdited`, is
journaled on its cube: writes under population (`cubeGen.populate`, `GameRegistry.generateWorld`), for a settling
window after a cube is populated and again after it is first fully populated, and from the random-tick pass (unless
`changeCountNaturalTicks`) are not. At the end of each tick a world's journal becomes one change per cube, stamped
from a counter in the save's shared data and dispatched to subscribers of the new public package `api.change`.
Cubes save their latest change as `editVersion` and `editCauses`, which older builds ignore. Nothing is sent to
clients, and the world's contents are unchanged.
On November 26, 2026, the change bus stopped journaling writes into cubes that are not fully populated yet, and
each cube gained a generation baseline: when its settling window ends, a fully populated cube keeps its surface
reduction (for each block column whose top opaque block lies in it: that block's height, map color and kind), saved
as `baseline` and `baselineHash`, which older builds ignore. Edits are judged against it; a cube without one falls
back to the server's terrain preview. Nothing is sent to clients.
On December 8, 2026, a cube read from the save goes through the game's data fixers (`FixTypes.CHUNK`) as a
column does. A cube has always been saved with the data versions of the game and of each mod, but only columns
were fixed on load, and a column of a cubic world holds no blocks, block entities or entities: a mod's migration
of what it saved in the world never ran. A cube still queued for writing was made by the running session and is
not fixed again.
The Cubature name and license packaging were adopted on October 19, 2026;
that change added no terrain or scheduling algorithm.

## Forge-derived asynchronous I/O

The package `io.github.opencubicchunks.cubicchunks.core.server.chunkio.async.forge`
retains the LGPL-2.1 terms identified in [NOTICE.md](NOTICE.md), including
the following covered files and their fork changes:

| File | Last implementation change | Change area |
| --- | --- | --- |
| `AsyncColumnIOProvider.java` | 2026-10-18 | Column loading and completion ownership |
| `AsyncCubeIOProvider.java` | 2026-10-18 | Cube loading and completion ownership |
| `AsyncIOProvider.java` | 2026-10-18 | Task state and callback lifecycle |
| `AsyncTaskCompletion.java` | 2026-10-18 | Completion publication and cleanup; added in this fork |
| `AsyncWorldIOExecutor.java` | 2026-10-18 | Scheduling, cancellation and world shutdown |
| `QueuedColumn.java` | 2026-10-14 | Column task keys |
| `QueuedCube.java` | 2026-10-14 | Cube task keys and coordinate hashing |

Modification notices were added to these files on October 19, 2026. The fork also adds
`AsyncCompletionQueue`, `AsyncTaskExecution`, `AsyncTaskQuiescence`,
`AsyncTaskRetirement` and `WeakWorldClosures` in the same package; its
LGPL-2.1 notice applies to these helpers as well. No NRR grant replaces it.

The full LGPL-2.1 text is in `licenses/forge/LGPL-2.1.txt`.
Original copyright and license notices remain in the covered source.

## Distant Horizons

From October 12 to November 28, 2026, Cubature carried an optional integration with the official
Distant Horizons 3.3.3 release for Minecraft 1.12.2, applied at runtime through Mixins: its levels
were given a cubic world's bounds and light, fed snapshots of received, relit and edited columns,
and given distant tiles sampled from the generator's terrain preview on a server pool of Cubature's
own; a cubic world's requests followed an arrival plan, finer columns were kept from coarse answers,
and several of its queues and messages were patched (those patches under LGPL-3.0-only terms). On
November 28, 2026 it was removed with `core/compat/distanthorizons`, the `MixinDistantHorizons*`
Mixins of the selectable configuration, the server's preview pool and its governor, the options
`distantHorizonsNativeFeed`, `previewThreads`, `distantHorizonsArrivalPlan` and
`distantHorizonsKeepFineColumns`, the server-tick phase of its native feed, the world message's
preview capability byte, the license texts it needed, the build's Distant Horizons input and the
lab's traces of it: Quadrature draws distant terrain itself from the cube source and the terrain
preview, and Distant Horizons is not supported beside it. The generator's terrain preview
(`ICubicTerrainPreview`) and the client's preview pool are unchanged.

## Celeritas and Demonica

From October 25 to November 19, 2026, Cubature carried optional client support for Celeritas as
bundled by Demonica 0.9.0 (its section manager given the world's height and fed sections from
cubes) and for Demonica's Iris pipeline (the `bedrockLevel` and `cubicSurfaceDepth` shader
uniforms and the opt-in `complementaryCaveFog` rewrite). On November 19, 2026 it was removed with
the `selectable.celeritas` and `selectable.demonica` Mixin configurations, `core/compat/celeritas`,
`core/compat/demonica`, the client option `complementaryCaveFog` and the build's Demonica input:
Demonica is no longer a target, and a client with Celeritas or Demonica installed is not supported.

## Chunk rendering in cubic worlds

On November 21, 2026, Cubature's integration of the game's chunk renderer for cubic worlds was
removed: the render-chunk grid placed by cube (`MixinViewFrustum_RenderHeightFix`), the visibility
search without height limits and its reload on a changed vertical distance (the
`selectable.vanillaterrain` Mixin configuration and `vertviewdist.MixinRenderGlobal`), the cube-backed
render cache (`RenderCubeCache`, `MixinRenderChunk`), the render worker's build of a chunk whose cube
had left (`MixinRenderWorker`), the smaller chunk-mesh buffers (`MixinRegionRenderCacheBuilder`), the
entity pass's lookup of a render chunk's cube with each column's count of cubes holding entities,
and the client's requests for render updates when a cube's light arrives. A client draws a cubic
world through a renderer that takes over the game's chunk system there (its terrain setup, chunk
updates and entity pass) and reads the cube source: Quadrature, mod id `quadrature`. A client
without it stops at loading with a message saying so; `-Dcubature.clientWithoutRenderer=true`
skips the check, for runs that only time the server, and the game's renderer then draws only heights
0 to 255 of a cubic world, with the entities and block entities there: in a cubic world the render
grid keeps the game's own 16 render chunks, since the entity pass reads a column's 16 entity lists by
render chunk. Dedicated servers are not checked. In worlds that are not cubic the
game's renderer draws as before: the entity pass indexes a column's entity lists from the world's
minimum height, the render grid and its updates follow the world's height, and the world border is
drawn around the viewer's height.

## Biomes by height

On October 26, 2026, `CubePrimer` began storing one biome per 4x4x4 section, as cubes do;
upstream stored 2x16x2-block columns, so every section of a generated cube took the biome last
set at its X and Z. Two vanilla column-biome lookups were moved off Y 0 for cubic worlds, where a
generator may give each cube below the surface its own 3D biome:
`fixes.client.MixinEntityRenderer_RainBiome` decides a column's rain or snow from the biome at
its precipitation height, and `fixes.common.MixinEntitySnowman_MeltBiome` melts a snow golem by
the biome where it stands. Vanilla worlds are unchanged.

## Client lighting after small edits

On October 28, 2026, `PacketCubeBlockChange` began applying a cube's changed blocks before taking
the server's column heights. Vanilla's `Chunk.setBlockState` relights a column when a block lands at
or above the column's top, judged by the height the client holds. With the server's heights already
in place the client never relit the column. Storage created for a cube that had none also started
with the sky light of the new heights, so the edited columns stayed unlit above the edit: sky light
0 over a placed slab where the server held 15, and a dark band on smooth-lit faces beside it. The
client now applies the blocks against its own heights, then takes the server's heights and relights
any column whose height still differs. Edits of 64 or more blocks in a cube resend the whole cube,
which already relit from the old heights.

## Source and distribution

On November 5, 2026, the background storage writer began gathering saves for
`storageGatherMillis` (250 ms by default; 0 writes at once) before a round
writes them, so each region's two durability forces cover a fuller batch; saves
made during a round wait for the next window. Explicit flushes, close and
tick-driven writes do not wait. A crash or killed process loses up to one
window of saves plus the round in progress; a clean shutdown writes them.

On November 14, 2026, the public API gained a cube source for client-side
renderers (`api.client`, described in `docs/CUBE-SOURCE.md`): events for cubes
arriving, leaving and changing, a version per cube, and immutable snapshots of
a cube with its 26 neighbors. It is additive; the vanilla, Celeritas, Demonica
and Distant Horizons paths do not use it. Each client cube carries a version
number and a reference to its latest snapshot copy.

On November 15, 2026, a client gained the generator's terrain preview through
the cube source (`ICubeSource.terrainPreview`, `docs/CUBE-SOURCE.md` section
8). A server whose generator offers it sends each joining player one more
message with the seed, the generator options, the world's recorded definitions
and an identity hash; the new server option `sendSeedForClientPreview` (default
on) withholds all of them. The generator's registered factory builds the
preview on the client; a client of its own integrated server borrows that
server's generator, which the server takes back before it closes the world. It
is additive: the vanilla, Celeritas, Demonica and Distant Horizons paths do not
use it, and a server whose generator offers nothing sends nothing.

Also on November 15, 2026, the cube source gained further additive defaults,
all read on the client thread (`docs/CUBE-SOURCE.md`): `surfaceHeights` can
leave the preview unsampled, `cubeContent` says whether a cube is loaded and
holds any block, and `blockVersion` and `lightVersion` split a cube's version
so that a change of light alone can be told from a change of blocks. Each
client cube carries the two halves beside its version. The bounds that cube
change events carry are now a stated contract.

Also on November 15, 2026, a column unload on the client first unloads every
cube the client still holds in it, as a cube unload would, instead of leaving
those cubes in the client's cube map.

Also on November 15, 2026, the cube source gained `lightChecksum`, a diagnostic
hash of a loaded cube's light (default -1), and Cubature gained two diagnostic
switches, off by default: `cubicchunks.lightChecksumDump` writes each side's
checksums to files, and `cubicchunks.noClientBoundaryRelight` skips the client's
relight of a cube's boundaries on arrival.

Also on November 15, 2026, the cube source gained `previewWork`, a pool of
Cubature's threads on which a renderer samples the client terrain preview
instead of starting threads of its own (default null; nothing uses it yet). Its
threads exist only while a preview is attached, run below normal priority, and
take fewer jobs at once while frames or the integrated server's ticks run long.
Two client options size and govern it: `clientPreviewThreads` and
`clientPreviewFrameBudgetMs`.

On November 16, 2026, the cube source gained more reads, all additive defaults
on the client thread except the snapshot's, which any thread may make:
`loadedNeighbors` (a mask of which of a cube and its 26 neighbors are loaded),
`light` (one block's light, packed), `snapshotCenter` (a snapshot of the cube
alone), `maxBlockStates`, and on snapshots `getLightFor` (light as stored) and
`blockVersion` and `lightVersion` per offset. Each snapshot copy carries the two
version halves. At server start Cubature now warns in the log when a block state
id reaches 1,048,576, the most that cube saves keep.

Also on November 16, 2026, the server states to each player the box of cubes it
keeps sent (a new client message, PacketHeldBox: the player's cube and the
horizontal and vertical view distances it applies), when the player joins, when
the player moves to another cube and when the distances change. The cube source
answers it with `heldBox` and `inHeldBox`, and its listener hears
`heldBoxChanged`. A client built before this message is disconnected when it
receives it; both sides need this build or later.

Also on November 16, 2026, the cube source gained a settled signal for frame
captures (`quietTicks`, `heldBoxSent`, `settled`, and the listener's
`heldBoxSent`). The server walks each player's held box after sending cubes, at
most 4,096 look-ups a player a tick while the box is not all sent, and says once
per box that every cube of it has been sent (another new client message,
PacketHeldBoxSent). The client counts the ticks in which nothing arrived, left or
changed and its light engine had no work queued.

Also on November 16, 2026, the cube source gained `buildWork`, a pool of
Cubature's threads for work on cube snapshots such as background meshing (a new
client option, `clientBuildThreads`). Waiting tasks sit in a priority queue on
the client thread that can be reordered cheaply, take their snapshot only when a
thread is about to be free, go stale when their cube leaves or changes as their
mask says, and release their snapshot whatever way they end. The pool shares its
running jobs with the preview pool under the preview pool's governor.

Also on November 16, 2026, the server sends a cube's light again when it changes
the light of a cube a player already has and no block changed with it (a new
client message, PacketCubeLight: the cube's block light and sky light, 4,109
bytes), at most every 10 ticks a cube, and the client raises a light change for
it. Before, the client kept the light it was first sent: measured, 405 cubes
near the edge of what was loaded differed from the server's, against 19 with the
change. The new server option `deliverLightChanges` (default on) turns it off.
Every cube records whether its light was written since the server's last tick.

Also on November 16, 2026, the server records block by block which blocks' light
it wrote in a cube already sent, and sends nothing when none was. The new server
option `deliverOnlyChangedLight` (default off) sends only those blocks' light (a
new client message, PacketCubeLightChanges, 3 bytes a block). The diagnostic
light dumps gained periodic server dumps (`cubicchunks.lightChecksumEvery`),
per-block light for listed cubes (`cubicchunks.lightDetail`) and each cube's
pending boundary checks, and `lab/tours` holds a one-off walking tour.

Also on November 16, 2026, the lab's view distances became a baseline instead of a fixed
value: instances are prepared at 12, a run may raise the server's view distances (up to 32)
or the client's render distance (up to 64) by exception, and the run's distances are recorded
with a label that marks a raised run. Lower than 12 is still refused.

On November 16, 2026, the column message released the buffers that wrap its
bytes when it is written on the server and read on the client; before, both were
left to the garbage collector, and Netty's leak detector could report them.

Also on November 16, 2026, the client preview pool and the client build pool log
one line when they stop their threads, and both report their live threads
through a new default, `liveThreads()`.

Also on November 16, 2026, the governor of the client pools counts work queued
and a pool running full as demand, not only a job that waited for a permit, so
a renderer that hands in no more jobs than may run still lets the pool grow, and
it logs each change of the permits with what decided it.

Also on November 16, 2026, `ICubicTerrainPreview` states its threading contract:
a preview is shared across threads, a sampler is confined to one thread at a time
and may serve many tasks there, and what either keeps between calls is a pure
function of the preview's inputs and the coordinates. The interface is unchanged.

Also on November 16, 2026, the lab gained named reduced view profiles below the
baseline (`near-8`), chosen when an instance is prepared and fixed for its life;
such an instance is never raised, and its runs are not compared with others.

Also on November 16, 2026, a client that builds a terrain preview gives the
factory a build pool of its own (`ClientPreviewInputs.buildPool()`, before null):
a small ForkJoinPool of 1 or 2 low-priority daemon threads, shut down with the
preview, separate from the sampling pool's threads and permits.

Also on November 16, 2026, the governor of the client pools does nothing while
no world is attached, and drops what the pools flagged meanwhile; and a second
after each client pool's stop line the log counts the pool's threads still
alive. The stale-mesh tour ends looking back over the edge the cubes left from.

Also on November 16, 2026, a client pool whose threads are not all gone a second
after its stop is counted again at 2, 5 and 10 seconds, so a thread that ends
late is told from one that never ends.

Both supported builds include `NOTICE.md`, this file, the upstream MIT text,
the full LGPL-2.1 text and component notices in binary and matching sources
JARs. The sources JAR includes the mod and API Java sources. It is not by
itself the complete buildable repository or a source archive for Minecraft,
Cleanroom or every external library.

Build from the repository root as described in the README's
"Building from source". This repository is the complete modified source of
each build; the upstream base commit alone is not.

Before distributing a binary, provide its matching covered source and all
required build inputs and patches, with component notices. Keep the LGPL
replacement/relinking and reverse-engineering permissions intact, and review
the actual distribution's combination terms. Do not use an NRR notice as a
substitute for these obligations.

On November 18, 2026, the client build pool takes snapshots ahead of its threads for as many
jobs as the running permits finish between two frames, measured from a moving average of a job's
time and of the time between frames, at least one and at most 16 a thread; before, it took one a
thread, so its threads stood idle between frames. A submission to the pool, and a poll, now only
admit waiting tasks (a poll still checks the task it hands back); the staleness check of the tasks
already held is left to the pumps of each tick and frame, and the pool counts the snapshots it holds
as it takes and releases them. The
cube source counts the cube copies its snapshots make and the pool the snapshots it takes, each
with the client thread's time, readable through the API and logged as the world goes.

Also on November 18, 2026, the client lets go of a cube's copy for snapshots once no snapshot has
asked for it in `clientKeptCopyTicks` ticks (default 200; 0 keeps every copy as before); before,
a copy stayed until its cube changed or left, which held about 640 MiB at a view distance of 20.

Also on November 18, 2026, newly prepared lab instances run ZGC on a fixed 8 GiB heap, server and
client (`zgc-fixed`, with `zgc-fixed-nmt` for native memory tracking), in place of the shipping G1
profile (`g1-ship8`, still a variant). With a renderer meshing on the client build pool at a view
distance of 20, the client's longest collection pause went from 179 ms to 0.07 ms and the server's
from 140 ms to 0.03 ms, with the same meshing speed and client CPU and no allocation stalls.

On November 19, 2026, first light finds a cube's block light sources by reading its storage once,
block by block, and asks a state for its light without the world when the state's block takes its
light from the state: the block's world-aware method is Forge's own, which asks the state, and the
state's is the game's, which asks the block. Before, it asked every block of the cube with the
world and its position. A block that overrides the world-aware method is still asked with the
world, and a cube without storage whose air gives no light is not scanned. The blocks found are
the same: with `-Dcubature.checkFirstLightSources=true` the scan also asks every block with the
world and logs each block where the two answers disagree, and over 86,016 cubes of a generating
cave tour none did. On that tour first light's server-thread cost fell from 69.0 to 45.3
microseconds a cube.

Also on November 19, 2026, a cube built from a generator's primer asks a block's material once for
each run of one state, not at every one of its 4,096 blocks, to leave blocks of air material as the
storage's air. Blocks are copied in the same order, so the storage, its palette and its bytes are
the same. With `-Dcubature.checkCubeConstruction=true` every block is also asked, and a block that
parts from its run is logged; over 114,688 cubes of a generating cave tour none did. On that tour
construction's server-thread cost fell from 87.3 to 72.0 microseconds a cube.

Also on November 19, 2026, first light skips its scan for block light sources when no state in the
cube's storage palette gives light from itself and air gives none: the game's linear and hash-map
palettes hold every state their storage has stored, and a block the palette does not name reads as
air. A registry palette, which holds every state there is, is never read, and its cube is scanned.
On a generating cave tour 73,149 of 86,016 cubes were skipped so; with
`-Dcubature.checkFirstLightSources=true` they are scanned anyway, and none held a block giving
light. On that tour first light's server-thread cost fell from 45.3 to 24.7 microseconds a cube.

Also on November 19, 2026, a cube built from a generator's primer writes each run of one state a run
at a time. The run's first block goes through the storage's own `set`, so a state enters the palette,
and the palette grows, where the per-block copy does it; the rest of the run is written as that
state's number straight into the container's bits, and the storage's counts of blocks and of
randomly ticking blocks are added once (accessor `IExtendedBlockStorage`). The blocks, the palette,
the bits and both counts are the per-block copy's, as the primer copy's tests hold, counts included.
With `-Dcubature.checkCubeConstruction=true` every cube is also copied a block at a time and the two
are compared. Over 110,592 cubes of a generating cave tour no copy parted. On that tour, on fresh
instances with the same client, construction's server-thread cost was 39.3 microseconds a cube
against 67.0 for the commit before; the other install phases were the same within a few percent.

Also on November 19, 2026, a cube's surface is tracked a block column at a time: the 16 opacities of
each column, a state's opacity asked once for each run of it, go to the server height map's new
`onOpacityRun`, which leaves the map as the 16 calls of `onOpacityChange` top down would. Where those
calls would leave the column one range with no segments, or unchanged, it does so at once: a column
with no blocks yet given 16 opaque ones, 16 opaque ones inside its range or ending where it begins
below, 16 open ones outside it; otherwise it makes the 16 calls. The column is marked modified once a
cube instead of at each block. With `-Dcubature.checkSurfaceRuns=true` every cube is also tracked a
block at a time into a copy of the map taken before, and the two maps' saved bytes are compared. Over 86,016 cubes of a generating
cave tour none parted. On that tour, on fresh instances with the same client, surface tracking's
server-thread cost was 41.8 microseconds a cube against 50.3 before it; the other install phases
were the same within a few percent.

On November 22, 2026, the Cleanroom build began sorting the Mixin compatibility table CleanMix writes
from a hash map, whose order followed the build machine's file listing, so a commit's JAR is the same
built on Windows or Linux; and the JAR began carrying `version.properties`, where FML looks for the
mod's version before it warns and falls back to `mcmod.info`.

On November 28, 2026, the server gained the far-view stream (docs/CHANGE-BUS.md, milestone 3): an index of edited
cubes kept as runs with the exposure rule, saved with each dimension as `cubature_far_view.bin`, four messages
registered after the earlier ones (index, interest, request, patch), the client's `IFarView` through
`ICubeSource.farView()`, the options `farView` and `farViewRadius`, and the tick phase `FAR_VIEW`.

On December 8, 2026, the public API gained three questions a server world answers through `ICubicWorldServer`:
`isCubeWatched(cubeX, cubeY, cubeZ)`, whether the cube is in any player's view; `isPlayerWatchingCube(player, cubeX,
cubeY, cubeZ)`, whether the cube was sent to that player and is still in view, the cubic counterpart of
`PlayerChunkMap.isPlayerWatchingChunk`; and `getVerticalViewDistance()`. A mod could ask these of a column only, and a
column is watched while most of its cubes are not; the answers existed in the player cube map, which is not API.

Also on December 8, 2026, a chunk loading ticket lets go of every cube it holds when it is released. Forge unforces a
released ticket's columns, and the cubes taken with them, but knew nothing of cubes forced by position
(`ICubicWorldServer.forceChunk(ticket, CubePos)`): those kept the ticket and were never unloaded. They are let go after
Forge's release. Unforcing a cube takes the ticket off the loaded cube only: a cube that is not loaded holds no ticket,
and is no longer read from the save or generated to be told so. The cubes a ticket was asked for by position are kept
in order (`ForcedCubeRecord`), so `modMaxCubesPerChunkloadingTicket` and `reorderChunk` take effect; until now the
list they read was never written. A world without players keeps updating its entities and block entities while a
mod's ticket holds a cube of it, as it does while one holds a column.

Also on December 8, 2026, cubes and columns that nothing holds are collected once per world tick in every delivery
mode. In `BASELINE`, the default, the collector ran only when a player moved into another cube, so `chunkGCInterval`
counted cube crossings and a world whose players stood still, or that had none, never unloaded anything. It now counts
ticks, as its description says. The question the provider asks before it unloads a cube, whether delivery still holds
it, is asked in every mode: it covers the two moments the old placement was there for, a cube made after its watcher
gave up waiting and a player who teleported before the player map heard of it.

Also on December 8, 2026, a cube that holds a block entity is written when it is unloaded and when the server stops,
whether or not anything marked it. The game writes every chunk it unloads, and block entities lean on that for what
they change between two marks (a furnace's progress, a mod's tank); Cubature wrote an unloading cube only if it was
marked, so such a change was lost when the cube left memory. Autosave is unchanged and still writes marked cubes only.

Also on December 8, 2026, a block in a cube that is not loaded is not told that its neighbour changed
(`World.neighborChanged`, `World.observedNeighborChanged`). The game reads the block it tells, and that read loaded the
cube from the save or generated it, so a change at the face of a loaded cube made the cube behind it. Reading or
writing a block still loads its cube.

On December 8, 2026, Cubature's version is 0.1.5.0, so that a mod can require what this version adds by a version
range. No dimension is excluded by default (`excludedDimensions`), so a new world's End is cubic too. A config file
that already lists a dimension keeps it, and a world whose End was made in columns keeps it so: Cubature does not
convert a dimension between the two.

Also on December 8, 2026, a loaded cube runs only when something asks for it. A cube runs while it lies within the new
`simulationDistance` (cubes, default 8, the distance random ticks already used) of a player who is not a spectator,
while a ticket that ticks holds it, while Forge keeps its column, or while it settles after its population, so that
generation's own springs and fluids finish when the cube is made. A loaded cube that does not run keeps all of its
data and waits: its block entities do not update, its entities do not move, and a scheduled tick that comes due there
waits outside the world's tick lists until the cube runs, when it happens, or unloads, when it is saved with the cube.
Before, every loaded cube updated its block entities and entities, so cubes loaded only for generation, light or
delivery ran as if a player stood there. A cube with a scheduled tick is now saved when it unloads even if nothing
else in it changed, and a block waits with one scheduled tick at most however often it asks again. Cubes of a column
Forge keeps take random ticks, as such a column does without Cubature. Players themselves always update. When cubes
start running, the ticks that waited in them come back spread over the next ticks, at most
`wakingScheduledTicksPerTick` (default 4096) due at each, so a player arriving does not run them all in one tick. A cube
that unloads takes its scheduled ticks out of the world once they are saved with it; vanilla left them in the world's
lists until they came due and then dropped them one by one, which cost whole ticks when many cubes unloaded together.

The API gained `ICubicWorldServer.isCubeRunning` and `ICubicWorldServer.newCubeHold`. An `ICubeHold` keeps cubes
loaded, and one made to run keeps them running; a hold can load a cube from disk without ever generating it, load it
off the server thread, and hold it for a lease of ticks that ends by itself. Holds live in memory and end with their
world. A cube a ticket keeps running updates its entities without the loaded margin around it, as Forge already did
for a column it keeps. A world without players now counts every cube a ticking ticket holds, a hold's included, when
it decides whether to keep updating entities, instead of counting only Forge tickets placed by cube position.

Also on December 8, 2026, cubes unload a little at a time by default: `deliveryMode` defaults to `MAINTENANCE`, where it
was `BASELINE`, which every `chunkGCInterval` ticks swept every loaded cube in a single tick and saved each one it let
go, a tick that grew with the number of loaded cubes. `BASELINE` is retired with its sweeps: a config file that names
it is read as `MAINTENANCE`, and every mode now unloads and finds dirty cubes a little at a time. `unloadOldCubes`
still unloads everything that may go at once, for the callers that ask for it. The incremental
pass is now paced by time, not by a count: each tick inspects at least its share of what the pass has left, so the pass
ends within the interval it began in, going past `maintenanceTimeMillis` up to four times it while behind. Before, at
most 64 cubes left each tick (`maintenanceUnloadsPerTick`, now 4096 by default), fewer than a moving player loads, so the
loaded cubes grew without bound; `maintenanceInspectionsPerTick` now bounds only autosave discovery. Under `MAINTENANCE` the
periodic save also finds dirty cubes a few at a time (`maintenanceInspectionsPerTick` a tick) instead of all in one
tick, so a cube changed just before a periodic save can wait a little longer to be written: with N cubes loaded, about
N/256 ticks more by default. Explicit saves and unloads still write at once.

Also on December 8, 2026, cubes are saved in cube format 2, a break with every earlier save. A cube's blocks are saved
as the game holds them: the block state id of each palette entry (`Palette`, absent when the values are state ids),
the bits of each block's value (`Bits`), and the values packed as the game packs them (`BlockStates`). Saving copies
the cube's palette and packed values instead of looking up and splitting the id of each of its 4,096 blocks, and
loading copies them back in instead of setting each block; a palette the game cannot take back as it was is read block
by block, to the same blocks. A cube with no blocks is saved marked `Empty`. Format 1 cubes still loaded, and were
rewritten in format 2 as they were saved, until December 11 (above). Data fixers and tools read and write either format through the API's
`CubeBlockData`.

Loading now refuses a damaged cube instead of reading it as missing blocks: a format 2 cube with neither blocks nor the
`Empty` mark, a section whose packed values disagree with its bits or point past its palette, or a cube saved under
other coordinates stops the load, where before some of these loaded as air or generated the cube again.

A world now records its cube format (`cubeFormat` in `cubicChunksData`), and its storage format is named
`cubicchunks:cubature`. A world opened by this build is moved from `cubicchunks:anvil3d` to the new name and to cube
format 2, and that record is replaced whole and read back before any cube is written. A build from before format 2
then refuses the world rather than reading its new cubes as empty: Forge first reports `cubicchunks:cubature` as a
missing registry entry, and if told to continue, Cubature stops at the unsupported storage format, leaving the cubes
as they were. `cubicchunks:anvil3d` stays registered, as the same storage, so worlds made before format 2 open without
Forge asking about a missing entry. A build refuses a world whose cube format is newer than it reads, and a cube whose
format is newer than it reads. Moving a world back to an older build is not supported.
