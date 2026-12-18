# Change bus

Status: milestones 1 to 3 are built: the feed, the scopes, the per-tick batches, the edit version saved with each
cube, the public API in package `api.change`, the generation baseline each cube keeps of its surface, and the
far-view stream that sends clients the edits under far tiles as runs. Milestone 4, the interest and policy
registries, is design.

The change bus is the server's one stream of block changes in cubic worlds. Every block change that is not
generation feeds it, and anything that wants to know what changed subscribes to it: distant terrain, maps, claims,
caches. A writer needs no new API to be seen, and a reader needs no hook of its own.

## The feed

| Source | Where | Notes |
|---|---|---|
| `Chunk.setBlockState` (vanilla, WorldEdit for Forge, structures, machines) | `MixinChunk_Cubes`, beside the cube's `markDirty()` | Once for each block that really changes; an unchanged write returns before it |
| Writers that change cube storage directly | `ICube.markEdited(mask, cause)` | The same journal |

Writers that go around both are not seen. A writer through `Chunk.getBlockStorageArray()` already misses cubic
columns, which keep their storage in cubes, so it is broken on Cubature either way.

## Causes

A thread's writes carry the innermost cause pushed with `ChangeScope.push(cause)`, or `cubicchunks:unknown`.

| Cause | Pushed by | Journaled |
|---|---|---|
| `cubicchunks:generation` | Cubature around `cubeGen.populate` and `GameRegistry.generateWorld` in `CubeProviderServer.populateCube`; mods around their own generated content | Never |
| `cubicchunks:natural` | Cubature around the cubic random-tick pass (`MixinWorldServer.updateBlocksCubicChunks`: random ticks, ice and snow) | Only with `changeCountNaturalTicks` |
| `cubicchunks:unknown` | Nobody: the default | Yes |
| a mod's own | The mod, around its writes | Yes |

For `changeSettlingTicks` (200 by default) after a cube is populated, and again after it is first fully
populated, its writes are not journaled: springs, falling sand and mod fluids keep writing for a while after
population. Both starts matter: a cube's own population places springs that flow before its neighbors are
populated, and players are sent a cube only once it is fully populated. The window is not saved, so a cube loaded
from disk is never settling. Writes while a cube settles become part of its baseline, taken when the window ends.

Writes into a cube that is not fully populated yet are not journaled either: no player has it, and its neighbors'
population and fluids are still filling it.

## Baseline

When a fully populated cube's settling window ends, it keeps its surface reduction (`SurfaceReduction`): for each of
its 256 block columns, whether the column's top opaque block, by the opacity height map, lies in the cube, and if so
its height in the cube, its map color and whether it is liquid. Edits are judged against this baseline, not against
the terrain preview, which at full detail differs from native generation in places.

- Plants, snow layers and other blocks of no opacity are never the top, so crops, snow and grass growth do not
  change the reduction. Glass and other clear blocks of no opacity do not show either.
- `CubeBaselines.changedColumns(cube, preview)` answers which columns' tops differ now. A cube saved before the
  baseline existed has none; for it, the server's terrain preview stands in, where the generator has one.
- The window's end is a queue in the world (`SettlingQueue`), worked at the end of each tick before the journal is
  drained. A cube unloaded before its window ends has no baseline and falls back to the preview.
- A cube saves its baseline as `baseline` (256 ints) and `baselineHash`; one whose surface is elsewhere saves the
  hash alone. A baseline whose hash does not match is dropped with a warning. Older builds ignore both tags.

## Journal and dispatch

- The first write to a cube after a drain puts it on its world's queue. Later writes in the same tick only OR a
  64-bit mask of the 4x4x4 sub-blocks written (`CubeChange.subBlockIndex`) and add their cause if it is new, so a
  paste of millions of blocks makes one change per cube.
- At the end of each server tick (`tickCubicWorld`), the queue is drained into one `CubeChange` per cube. Each
  takes the next version of the save's counter, and the cube keeps it with the causes.
- The changes go to each subscriber whose `ChangeFilter` passes some of them, on the server thread. A listener may
  take `CubeChangeBatch.snapshot(pos)`, a copy of the cube's blocks safe to read from any thread, during its call
  only. An exception in one listener is logged and does not reach the others.

## Versions and saving

- The counter is `ChangeVersions`, in the save's shared data (`data/cubicchunks_change_versions.dat`), one for every
  dimension. Loading moves it on by 2^20, so a version handed out after the last save and lost in a crash is not
  handed out again.
- A cube saves its latest change as `editVersion` and `editCauses`, next to `fullyPopulated`. Older builds ignore
  both tags. A cube with no change since the bus existed has no tags and version 0.
- The bus keeps no history. A subscriber that needs history keeps its own.

## Public API (`api.change`, version `ChangeApi.CHANGE_API_VERSION`, 1.0)

| Type | Use |
|---|---|
| `ChangeApi.bus()` | The bus, installed in Cubature's pre-initialization |
| `IWorldChangeBus.subscribe(filter, listener)` | Receive batches; close the returned subscription to stop |
| `ChangeFilter` | `edits()`, `everything()`, `causes(...)`, `.inDimension(dim)` |
| `CubeChangeBatch`, `CubeChange` | One tick's changes in one world: position, version, sub-block mask, causes |
| `ICubeBlockCopy` | A cube's blocks copied on the server thread |
| `ChangeScope`, `ChangeCauses` | Name the cause of a run of writes |
| `ICube.markEdited`, `ICube.getEditVersion` | Report a direct write; read a cube's version |

## Far-view stream (milestone 3)

The far view lets a client's distant terrain show what players built: the client draws the terrain preview and lays
the server's patches over it. It is on unless `farView` is off, and answers within `farViewRadius` blocks of a
player (32,768 by default). Quadrature is its renderer.

### The index

`FarViewServer` subscribes to the bus with `ChangeFilter.edits()`. For each change, on the server thread, it copies the
cube and the surfaces of its 18 by 18 block columns (one above the highest block of any opacity, from the loaded
columns' opacity height maps); its one worker thread, `Cubature far view`, does the rest.

- **Runs** (`CubeRuns`). The cube is reduced to the preview's vocabulary: for each of its 256 columns, the runs of its
  16 blocks from the bottom, each a top and a block state.
- **The exposure rule.** Space is a block whose material is not opaque (air, plants, leaves, glass, liquids). A
  stretch of space in a column counts when part of it is above its column's surface, when it lies on a side of the
  cube and part of it is above the surface of the column beyond, or when it overlaps in height a stretch beside it
  that counts. Space that does not count takes the opaque state under it, or over it, or stone. So a sealed room, a
  buried base or a mine is sent as the rock it lies in; a window or an open door lets the sky in. This is the
  exposure rule of Quadrature's run mesher, with the open sky read from the height map.
- **Touched columns.** The columns a cube's edits wrote, from the changes' 4x4x4 sub-block masks (each sub-block
  marks its 4 by 4 columns), joined over every change.
- **`FarViewIndex`.** Each edited cube's version, touched columns and runs, by level-0 tile (64 by 64 blocks) with
  the highest version in each. A cube joins at its first edit unless its runs are all opaque and every surface over it
  and around it is above its top (sealed rock: generation shows the same); once in, it stays, so a tile's patch only
  gains spans. A cube's runs are made again only when it is written.
- **Saving.** The index is written with the world (`WorldEvent.Save`, and at unload, which waits for it) to
  `cubature_far_view.bin` in the dimension's folder, gzipped, through a temporary file.

### Tiles and the footprint rule

A far tile of level k (`api.farview.FarTiles`) is 64 by 64 cells of 2^k blocks, tile (x, z) starting at block
`x * 64 << k`; a patch also covers one cell all round, the apron. A patch holds, for each cell and each cube layer
where an edited cube's touched columns fall in the cell's footprint, that cube's 16 blocks as runs; elsewhere the
preview stands. In each such layer one block column stands for the cell: of the touched columns in its footprint,
the one nearest the cell's middle (`cell / 2` from its corner on each axis, the column a renderer samples the preview
at), ties to the lower z, then the lower x.

- Where an edit covers a cell's middle, the cell takes the very column the preview stands on there, so it meets the
  preview's cells beside it as generation meets them.
- Where an edit misses the middle, the edit still shows, standing for the whole cell, as a preview cell stands for
  features smaller than it. A structure therefore grows by up to a cell at its edges.
- At one block a cell is its column.

The rule is Cubature's alone and asks nothing of a generator: a preview's own rule for features smaller than a cell
(a stand canopy for trees) stays the generator's, and a patched cell shows the real blocks of its column instead.

### Messages

All four are registered after the earlier messages, so those keep their discriminators.

| Message | Way | Content |
|---|---|---|
| `PacketFarViewIndex` | Server to client | `OFFER` at join: the far view answers in this dimension. `ANSWER`: every edited level-0 tile, with its version, in a square the client stated; tiles of the square not listed have none. `NOTICE`: tiles whose versions moved in the last second |
| `PacketFarViewInterest` | Client to server | The square of blocks the client draws far terrain over, a center and a radius; the server clips it to `farViewRadius` of the player and answers |
| `PacketFarViewRequest` | Client to server | Up to 64 tiles, each a level and a position, whose patches the client wants |
| `PacketFarViewPatch` | Server to client | One tile's patch at its version: for each cell its spans, each a cube Y and its runs |

- **Notices.** Once a second (20 ticks of the world) the worker lists the level-0 tiles whose versions moved and
  sends each player whose square holds some of them a `NOTICE` of those.
- **Requests** for a tile no part of which lies within `farViewRadius` of the player are not answered.
- **One path.** The worker hands what it makes to the server thread, which sends it at the end of the world's tick.
  Single player takes the same messages; the integrated server's stay in the process.
- **Cost on the tick.** The copies and the sending are charged to the tick phase `FAR_VIEW` of the `Cubature tick
  costs` line. The worker logs its own counts once a minute while it works (`Far view: ... cubes reduced`).
  `-Dcubature.farViewLog=true` logs each reduction, patch and index message with the epoch milliseconds, on both
  sides, for timing a build's arrival.

### Client API (`api.farview`)

`ICubeSource.farView()` gives the attached world's `IFarView`, or null from a server that offers none.

| Call | Use |
|---|---|
| `offered()` | Whether the server answers |
| `interest(x, z, radius)` | The square the renderer draws; sent when it first changes, then when its center moves by an eighth of its radius or its radius changes |
| `editVersion(level, x, z)` | The highest version under a tile of any level, from what the server told; 0 for none |
| `stamp()` | Moves whenever a known version moves |
| `request(level, x, z)` | Asks for a tile's patch; sent at the end of the client tick |
| `poll()` | The next `FarPatch` that arrived; `FarPatch.read` hands its spans and runs, with their block states, to a reader |

The renderer chooses which tiles to ask for and when; Cubature keeps no queue of its own beyond the tick's requests.

## Not built yet

- Tile-entity changes (`TileEntity.markDirty` for listed classes), and a `player` cause around player block
  placement and breaking. Today those writes carry `unknown`.
- Interest domains and far-view policies (milestone 4). The baseline API is core-only until milestone 4 makes it
  public. A far-view policy would let a server limit what each player is sent beyond the exposure rule and the
  radius.
- A cube that leaves the far-view index when it equals generation again, and runs made again when only a neighbor
  changes what of a cube the sky reaches.
- A patch's apron follows the edits under it, but a tile's version is that of its own footprint: an edit in a cell
  beside a tile does not move the tile's version, so its apron is brought up to date only with its next patch.
- Side exposure: cliffs and cave mouths are not part of the reduction, which looks only at column tops.
