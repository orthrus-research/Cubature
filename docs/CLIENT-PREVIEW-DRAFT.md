# Client terrain preview (contract draft)

Status: draft, not implemented. It answers step 2 of the distant terrain work stack: can a
client run the generator's terrain preview itself, so the server does no preview work. It is
written from a reading of Cubature and Riven as they then stood, and from offline
measurements of Riven's sampler, summarised in section 7.

When this is built, the contract moves into [CUBE-SOURCE.md](CUBE-SOURCE.md) (the client
side) and the generator API's own documentation, and this file goes.

## 1. What exists today

- `ICubicTerrainPreview` (API module, `api.worldgen`) is implemented by a cube generator.
  `createTerrainPreviewSampler()` returns a task-confined sampler;
  `sampleColumn(x, z, footprint, consumer)` emits one column as vertical runs of block
  states with a biome.
- Only server code reaches it. `DistantHorizonsServer.onLevelLoad` and the lab's
  `LabPreviewSurvey` both take it from `ICubicWorldServer.getCubeGenerator()`. A client
  world has no cube generator.
- `PacketCubicWorldData` tells a joining client the height range and one capability bit,
  `terrainPreview`, meaning "this server will answer preview requests".
- The helpers a generator uses to obtain host resources are server-only by contract:
  `WorldBuildPool.request` and `WorldDerivedDataDirectory.request` return null for a
  remote world.
- The client work executor of CUBE-SOURCE section 5 is designed and not built.

## 2. What a client needs in order to build a sampler

A sampler is a pure function of four inputs. None of them is on a client today.

| Input | Where the server has it | On a client today |
|---|---|---|
| World seed | `World.getSeed()` | Not sent. A 1.12 client world's seed is 0 |
| Generator options (Riven: the layout scale) | `WorldInfo.getGeneratorOptions()`, saved in level.dat | Not sent. The join packet carries the world type only |
| The generator's packaged definitions | The mod jar | Present, if client and server run the same build |
| The world's recorded definitions (Riven: `data/riven/definitions.json`, block roles and biome colours resolved at world creation) | The save | Only a fingerprint and the biome colours are sent |

So the join handshake has to carry the first, second and fourth, and prove the third.

## 3. Contract

### 3.1 Server to client, at join

One new message, sent after `PacketCubicWorldData` for each cubic dimension whose
generator offers a client preview. Cubature owns the envelope; the generator owns the
payload.

| Field | Owner | Content |
|---|---|---|
| Dimension | Cubature | The dimension the preview is for |
| Preview identity | Generator | A hash that fixes everything the preview depends on. Riven: its regional identity (terrain version, seed, exact layout scale bits, the fingerprint of every packaged definition) joined with the fingerprint of the world's recorded definitions |
| Seed | Generator | 8 bytes |
| Generator options | Generator | The string the world was created with |
| Recorded definitions | Generator | Opaque bytes. Riven: the canonical snapshot, 3.7 KB as JSON for the packaged defaults |
| Regional store offer | Generator | Optional: the size and checksum of a derived-data bundle the server can send on request (3.4) |

The capability bit in `PacketCubicWorldData` keeps its meaning (the server answers preview
requests) and stays the fallback of last resort.

Sending the seed to every client is a policy change for servers that treat it as secret.
It is a server option, default on; with it off the client falls back to 3.5.

### 3.2 Client: building the preview

A generator registers a factory with Cubature once, at mod construction:

```java
// api.worldgen, new
public interface ICubicTerrainPreviewFactory {
    /**
     * Builds a preview from what the server sent, or returns null to decline (identity
     * mismatch, missing blocks). Runs off the client thread, on Cubature's executor.
     */
    @Nullable ICubicTerrainPreview create(ClientPreviewInputs inputs);
}
```

`ClientPreviewInputs` carries the fields of 3.1, a `ForkJoinPool` for in-build parallelism
(Cubature's, bounded, never the common pool; may be null), and a derived-data directory
for the client (a cache folder keyed by preview identity; may be null).

Rules:

1. **Identity first.** The factory computes its own identity from the seed, the options,
   its packaged definitions and the recorded definitions it was sent, and declines unless
   it equals the server's. A client with a different build of the generator therefore
   never draws terrain the server would not generate.
2. **No world.** The factory receives no `World`. A preview must not read or write a live
   world, a save directory or the game directory.
3. **Registries.** Block states and biomes come from the client's registries. A recorded
   role that resolves to a different block on the client than on the server (an optional
   mod missing on one side) is a decline, not a silent substitution.
4. **Lifetime.** The preview belongs to one client world identity (CUBE-SOURCE section 1).
   Cubature closes it when that identity ends; samplers created from it are void after.
5. **Threads.** The generator starts no threads. Samplers run on Cubature's client
   executor; regional builds a sampler triggers run on the sampling thread or the pool in
   the inputs.
6. **Memory.** The preview's retained heap is the client's cost and is reported to the
   renderer's memory ledger. Bounded memos, as on the server.

A renderer reaches the preview through the cube source:

```java
// api.client.CubeSource, new
/** The client's terrain preview for this world, or null: not offered, declined, or not yet built. */
@Nullable ICubicTerrainPreview terrainPreview();
```

with an event on the listener when it becomes available or is withdrawn.

### 3.3 Single player

The integrated server's generator already is a preview, in the same JVM, with its regional
memos warm from native generation. For a client connected to its own integrated server,
`CubeSource.terrainPreview()` returns that generator's `ICubicTerrainPreview` directly and
no factory runs.

- Samplers are task-confined and the generator's maps are thread-safe by its existing
  contract (the server's preview pool and native workers already share them).
- The client must stop sampling before the integrated server closes the world: Cubature
  withdraws the preview (the event of 3.2) on the server-stopping path, before the
  generator's derived-data store closes, and waits for running sampler tasks.
- The client's sampling competes with the server's native generation for the same regional
  single-flight builds. Riven already marks preview columns to build alone
  (`BuildPool.alone`), so a client preview thread never holds a helper the native path
  waits for; it can still be the thread a native worker waits behind when both need the
  same plan. The governor of LOD-DELIVERY reads the client frame time and the server tick
  for this reason.
- Opening a single-player world to LAN leaves the host on the shared generator; guests
  use 3.2.

### 3.4 Fallback: sending the regional store

If cold regional builds are too slow on a client (section 7), the server offers the
generator's baked regional data instead of having each client rebuild it.

- The bundle is the generator's own derived-data files for this world, the same for every
  player, keyed by the preview identity. Riven's store verifies each file by identity and
  checksum on read, so a damaged or stale bundle degrades to a cold build, never to wrong
  terrain.
- Transfer is pull: the client asks for the bundle (or for named regions of it) after
  join, the server streams it in bounded chunks under a bandwidth cap, and the client
  writes it into its derived-data directory and builds the preview with that directory.
- The server bakes ahead of demand (Riven's region preparation already does, for the
  world's own use), so the bundle is complete for a pre-generated world and grows with
  exploration otherwise. The offer in 3.1 carries the bundle's current size and checksum.
- The client keeps the bundle across sessions, keyed by identity, so it is paid once per
  world.

### 3.5 Fallback of last resort: server tiles

If the factory declines, the seed is withheld or no generator offers a client preview, the
existing server pool samples tiles and sends them over a Cubature packet. The tile format
and everything after it are unchanged; the server pays, as it does today for Distant
Horizons.

## 4. What blocks a client-side construction in Riven today

Read from `RivenWorldType`, `RegionalWorlds`, `Mappings`, `TerrainColumn`, `TreeSites`,
`GroundCover` and `RivenNetwork`. Riven was not changed.

1. **The preview is the cube generator.** `createTerrainPreviewSampler` is a method of the
   private `RivenWorldType.Generator`, which is only made by `createCubeGenerator(World)`.
   That method casts `world.getBiomeProvider()` to `ClimateBiomeProvider`.
2. **Remote worlds get no biome provider.** `RegionalWorlds.biomes` returns a
   single-biome plains provider for `world.isRemote` ("remote clients consume authoritative
   chunk biome arrays, never a guessed seed"), so the cast in 1 fails on a client.
3. **The generator's constructor needs a save directory.** `Mappings.load(world)` reads or
   writes `data/riven/definitions.json` under `world.getSaveHandler().getWorldDirectory()`.
   On a client that directory is null, which Java resolves to a path relative to the
   working directory: the constructor would resolve the client's own mapping layers and
   write a `data/riven` folder into the game directory.
4. **Seed and scale.** `world.getSeed()` and the generator options are not known to a
   client (section 2).
5. **The recorded definitions are not sent.** `RivenNetwork.Definitions` carries the
   fingerprint and biome colours only. Trees need the block roles (`TreeShapes.species`
   reads `snapshot.role("wood.<kind>.log")` and `.leaves`).
6. **The constructor builds server-only parts** the preview does not use: `FirstAnimals`,
   `RealmMap`, cube classification.

What does **not** block it:

- `ClimateBiomeProvider(seed, scale, pool, store)` and everything under it
  (`WorldGenerationContext`, `GenerationMaps`) take no `World`. A null pool means builds
  run on the calling thread; a null store means memory only.
- `TerrainColumn`, `TreeSites` and `GroundCover` read block and biome registries, which a
  client with Riven installed has. `TreeSites` and `GroundCover` take a seed, not a world.
- The sampler itself touches no world: the offline survey ran it from a bare registry
  bootstrap with a fixture `World` whose every chunk, block and biome access throws.
- `WorldBuildPool` returning null on clients is not a blocker for the preview: the sampler
  marks its columns to build alone, so it never uses the pool.

## 5. What each side adds

**Cubature**

1. The client preview message of 3.1 and its handler, with a server option to withhold the
   seed.
2. `ICubicTerrainPreviewFactory`, its registration, and `ClientPreviewInputs` (3.2).
3. `CubeSource.terrainPreview()` and its availability event; the single-player path of 3.3
   with ordered withdrawal at server stop.
4. The client work executor (CUBE-SOURCE section 5), which near terrain also needs.
5. A client derived-data directory per preview identity, with a size cap and eviction of
   identities not used recently.
6. The pull transfer of 3.4: request, bounded chunks, checksum.
7. Keep the server tile path as 3.5.

**Riven**

1. Move the preview sampler out of `Generator` into a class that holds only what it uses
   (`ClimateBiomeProvider`, `TreeSites`, `GroundCover`, the crust assembler, boulders), and
   have `Generator` delegate to it. No content change.
2. A factory that builds that class from seed, scale and a recorded-definitions snapshot
   passed in as bytes (`Mappings.read` already parses the canonical form), with no `World`.
3. Extend `RivenNetwork.Definitions` (or fill Cubature's envelope) with the seed, the
   generator options and the canonical snapshot; compute and compare the identity.
4. Offer the regional store as a bundle: enumerate its files for the world's identity, and
   accept a directory on the client. `RegionalStore` already verifies identity and
   checksum per file.
5. Its own item, from the measurements: make cells of 64 and 128 blocks cheap in a 32 km
   world. Several small feature memos are rebuilt for every such column (section 7); size
   them by the world's area, or give the preview a coarse path that leaves those features
   out.

## 6. Open points

- Whether the identity should refuse or warn when only biome colours differ.
- Bundle granularity: whole world, or per continent on demand.
- Whether a dedicated server should bake the whole world's regional data at creation, so
  the first player does not wait for it.
- The seed-withheld mode costs the server what Distant Horizons costs it today; whether
  that mode is worth keeping is a product decision.

## 7. Measurements

Offline, with Riven's real sampler driven from a bare registry bootstrap (no server, no
client): seed 8675309, i9-13900K, Java 26, 8 GiB heap. Each figure is one to three fresh
JVMs; ranges are the spread between them.

| Measure | 8 km world (layout scale 1) | 32 km world (layout scale 4) |
|---|---|---|
| Ring layout around one camera, clipped to the world (B = 384) | 478 tiles, levels 4 to 0 | 664 tiles, levels 6 to 0 |
| Build the generator's maps | 7 to 10 s; 0.7 s with the store | 5 to 7 s; 0.7 s with the store |
| First tile, nothing built | 5 to 7 s | 22 to 35 s |
| First tile, regional store present | 3 to 5 s | 5 to 6 s |
| Coarsest ring complete, cold, 4 threads | 17 to 25 s | 61 to 77 s (100 s on 2 threads) |
| Coarsest ring complete, store present, 4 threads | 9 s | 26 s (42 s on 2 threads) |
| Whole ring layout, cold | 56 s on 2 threads; 45 to 66 s on 4 | 288 s on 2 threads; 144 to 182 s on 4 |
| Whole ring layout, store present | 51 s on 2 threads; 46 s on 4 | 214 s on 2 threads; 128 s on 4 |
| Sampling CPU for the layout | 97 to 215 s | 407 to 580 s |
| Heap retained after covering the layout, over a no-tile baseline | 42 to 52 MiB | 156 to 166 MiB |
| Regional store, as files / deflated | 7.2 MiB / 3.3 MiB, 36 files | 108.8 MiB / 65.4 MiB, 23 files |

What they say for this contract:

- A client can afford the sampler at both sizes. Section 3.2 is the main path.
- The store (3.4) buys the first half minute at 32 km and little of the total, because after
  the first few tiles the time is sampling, not regional builds. At a 2 Mbit/s cap 65 MiB
  takes 4.5 minutes to send, longer than building cold; it pays over a fast link, in single
  player (where 3.3 makes it moot) and when cached from an earlier session. Offer it; do not
  require it.
- More worker threads help at 32 km (2 to 4 threads: 288 s to 144-182 s) and not at 8 km,
  where the wait is a few single-flight regional builds.
- Budget about 170 MiB of client heap at 32 km for the generator's memos, most of it
  drainage networks (106 MB for 18 continents).
- Cells of 128 blocks are expensive in a 32 km world today (about 2.6 ms a column even
  when repeated) because several of the generator's small feature memos are sized for native
  generation's locality. That is a generator matter (section 5, Riven item 5), and it decides
  whether a renderer can ask for the coarsest level over the whole world first.

Not measured: a client that is also running the game and an integrated server; a camera at
the world's edge; transfer of the store over a real connection.
