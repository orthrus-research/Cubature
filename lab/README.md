# Cubature lab

An optional measurement mod and native test harness for Cubature. It runs a real Minecraft 1.12.2
dedicated server and client on Cubature, drives fixed workloads (generation, save and reload,
storage, full-view delivery) and records tick, frame and delivery timings, optionally with JFR.
The lab is a development tool: it is never installed with Cubature or shipped in a pack.

The full-view render-ready gate, the delivery trace's render events and the render diagnostics
read the game's render chunks, which no longer run in cubic worlds under Quadrature, the renderer
a Cubature client needs there. A client without Quadrature starts only with
`-Dcubature.clientWithoutRenderer=true`, and then does not draw cubic worlds correctly.

## Building

The lab is the subproject `:lab` of Cubature's build, so `./gradlew build` at the repository root builds
and tests it against the Cubature JAR the same build makes (see the
[README](../README.md#building-from-source)). To build only the lab:

```sh
./gradlew :lab:build -Pset.dir=<clone of the Set>
```

`-PcubicArtifact=<frozen.jar>` builds it against another Cubature JAR instead.

## Running

Running the lab needs Workbench, the maintainers' tool, which builds the game instances and holds the
GPU for a run; building and testing it does not. Contributors are not asked to run it. Workbench builds
the instances: `project.toml`'s `[launch.lab]` is Cubature, this lab's observer and Quadrature (on the client)
on the standalone world (`[launch.standalone]`), and its drivers run `tools/cubic_lab.py` in a
Workbench driver session, which holds the GPU lease for the whole run:

```sh
wb play cubature:lab --driver run
```

The driver starts the server and client from the instance's receipt (`tools/lab_session.py`) on a
fresh copy of the instance, and keeps its record (`lab.json`), the copy and every result (`runs/`) in
the session folder, which the report and profile tools take as their `--lab-directory`. Further
options, such as a workload and its scenarios, go in `LAB_DRIVER_ARGS`
(`--workload <file> --scenarios full-view,idle`). Riven's measurement and pregeneration drivers
(`tools/measure_pipeline.py`, `tools/pregenerate_map.py`) use the same runner on Riven's launch (see
Riven's [observability guide](https://github.com/orthrus-research/Riven/blob/main/docs/OBSERVABILITY.md)).

The Python tools and their tests need the packages in `tools/requirements.txt`:

```sh
python -m pip install -r tools/requirements.txt
python -B -m unittest discover -s tools -p "test_*.py"
```

### View distance

Every instance is built at the baseline view distance: 12 cubes for the server's horizontal
and vertical view distances and 12 chunks for the client's render distance, so runs compare. A
session may raise any of the three above the baseline, freely, and nothing goes below it:
`wb play --view horizontal=16` (also `vertical` and `client_render`, the views of
`[launch.standalone]`), and a tour may ask for raised distances itself. The lab's record of a
session's instance (`lab.json`, from `tools/lab_session.py`) takes the distances its files hold
into `viewDistance`, and each capture compares the measured distances with that record. The game clamps the server's distances above 32 and Cubature's render distance above 64,
so those are the highest a run may ask for.

Below the baseline only a named reduced profile is allowed (`near-8`: all three distances 8),
which instances prepared before Workbench's sessions recorded as `viewProfile`, with a label such
as `reduced near-8: horizontal 8, vertical 8, clientRender 8 (baseline 12)`; its values are
enforced exactly. A session's record names no profile, so it is a baseline one, and a session
below the baseline is refused before its JVMs start.
Runs of different profiles, or of a baseline and a raised run, are not compared:
`lab_profiles.require_same_view_profile` refuses them, and the full-view comparison accepts
only baseline runs.

| Path | Contents |
| --- | --- |
| `src/` | The lab mod: scenarios, probes and their Mixins |
| `benchmarks/` | Workload definitions and an example campaign |
| `jfr/` | JFR settings for generation, reload and tail-latency recordings |
| `profiles/` | Client renderer profiles; the runtime the lab launches is the set's platform (`runtime = "cleanroom"` in `[launch.lab]`) |

`cubiclab preview-survey <id> <minX> <minZ> <size> <footprints> <threads>` samples the overworld
generator's `ICubicTerrainPreview` over a square window at each listed footprint (comma-separated
powers of two, in the order given): one column at each cell's integer centre, told the cell width,
one sampler per 64 x 64-cell tile (`LabPreviewSurvey`). It writes
`cubiclab-surveys/<id>/` in the server directory: per footprint, rasters of the top, ground and water
tops and the top run's kind, each tile's thread CPU time, and `summary.json`. It places nothing in the
world; thread names carry the footprint, so a JFR recording separates them.

Some probes live in Cubature's own packages (`core.server`, `core.server.chunkio`) so they can call
package-private members such as `CubeProviderServer.tryUnloadCube` and `cubesIterator`, as unit tests
in the same package do. They are tests: Cubature keeps those members package-private rather than
publishing them for the lab, and a change to them must keep the lab building
(`./gradlew build` builds both).

Results describe the measured machine and runtime; they are diagnostics, not performance claims.

The lab's complete-tick wrapper has priority 1200, above the core phase clock's 1100. CleanMix
applies lower priorities first; MixinExtras wraps the preceding stage, so the lab clock encloses
the core clock. The core publishes every phase vector, including the final tick, before the lab
records its independent duration and freezes the job. Both series must have equal counts and
chronological boundaries; matching the phase sum to its own clock alone does not prove coverage.

The lab also records the first wall-clock minute after the dedicated server's actual `Done`
message, independently of when a client joins or a scenario starts. Only ticks whose start lies
inside that minute count; a tick crossing its end keeps its entire duration. Clean shutdown writes
`cubiclab-startup/<epoch>/startup.json` and its phase-vector CSV in the server directory. The
report is valid only when exactly one ready message was observed synchronously on the server
thread, the minute completed, and no samples were dropped. Shutdown exports the retained data;
the observer does no file work inside a measured tick.

## One-off tours

`tours/` holds tour definitions, kept for a single question each and not part of any suite. Play
one on Cubature's own launch with `wb play cubature:lab --tour lab/tours/<file>`, or on Riven's
with `wb play riven --tour <file>`.

On `cubature:lab` the observer's tour client takes the views. The launch's tour rules
(`[launch.lab.tour]` in `project.toml`) start the client with `-Dcubiclab.tour=true`; without
it nothing of the tour client is registered. Workbench moves the player to each view with the
server's `tp`, and the client takes a view once the player is more than 8 blocks from the last
view it took, has held still 120 ticks (longer than the 5 seconds Workbench pauses on each step
of a long climb or descent) and the view has settled: the cube source reports every cube of the
server's held box arrived and 20 quiet ticks (`ICubeSource.settled`, see
[CUBE-SOURCE.md](../docs/CUBE-SOURCE.md#6-settled)), and the game's renderer has had no chunk
update left for 10 frames in a row. It saves the screenshot before the hand and the HUD are
drawn and prints `CUBICLAB_TOUR_CAPTURED` with the file, whether the view settled, how long the
player held still, the quiet ticks and the held box. A view that has not settled after 1200
ticks of holding still is taken anyway with `settled=false`. `-Dcubiclab.tourStillTicks`,
`tourQuietTicks`, `tourRenderFrames` and `tourLimitTicks` (each `client:` in `--jvm`) change
the four. The launch has no Quadrature, so the game's renderer draws only heights 0 to 255.

`tours/stale-mesh-walk-2485331.json` walks the player 540 blocks east in steps of 9 blocks, 5
seconds at each, then steps back west twice, facing west over the edge the cubes left from (a
tour client takes a view only after the player has moved more than 8 blocks), so cubes leave at
the trailing edge one column at a time instead of all at once as a long teleport makes them. It
asks for a client render distance of 20 against the server's 12, so that the cubes 13 to 20
cubes away leave the server while still inside the client's render distance. Play it with
`--param seed=2485331` and, for 5 seconds at each view, `--jvm client:-Dcubiclab.tourStillTicks=100`
on `cubature:lab` or `--jvm client:-Driven.captureTicks=100` on Riven's launch.

A tour file is a list of views, or an object with `views` and the view distances the tour
asks for: `{"viewDistance": {"horizontal": 12, "vertical": 12, "clientRender": 20}, "views":
[...]}`, any of the three left out staying at the baseline. Options given to `play` win over the
tour's.

## Kinds

`LabKinds` is the proof of [kinds](../docs/KINDS.md): one carrier block (`cubiclab:kind_carrier`)
with 10,000 kinds and its item, and the command `cubiclabkinds <step>`. Each step works on a stone
platform of its own at y 200 and prints `CUBICLAB_KINDS <step> PASS` or `FAIL` with what it read.
The client answers each step with its own report of the same positions (`CUBICLAB_KINDS client`),
over the lab's own channel.

| Step | What it tries |
|---|---|
| `wall` | Builds the platforms, checks the table and its files, and places the first 32 and the last 32 kinds |
| `light` | Changes one block between a dark kind and a kind that gives light 15, by its word alone, and reads the light beside it on both sides |
| `props` | Places one kind of each sort and reads light, hardness, resistance, sound, collision, drops and pick block by position, in the world and through a region cache |
| `rejoin` | After a restart: the same reads again, and the client's words |
| `break` | The client breaks a kind as a click does and picks up its item; the server harvests one that drops two; the client then places one with the item, as a right click does |
| `movers` | Piston, falling sand, a falling block of the carrier, a foreign `setBlockState`, `/clone`, `/setblock`, a restored block snapshot, `World.destroyBlock` and a blast |
| `wire` | The server refuses a break the client predicted, with the client's asks for words off: Cubature's resend after the refusal must leave the client with the kind. Then it refuses a placement of a kind |
| `dig` | The client ends a dig long before the server has counted it done, which nothing announces: the client must hold the kind again while the server still digs, by asking for its word, and the block must go as the kind's item when the server finishes |

| `spawn` | A dig at a position under spawn protection, which a dedicated server refuses without any event: the client's ask must bring the kind back. Then an item's use there that changes a kind and no state, refused the same way: with its asks off the client keeps its guess, with them on it asks for the guess and holds the server's kind again. The step takes the player off the operator list and moves the spawn point for its length, and puts both back |
| `multi` | The lab's pair item sets two blocks at one use (`MultiPlaceEvent`): refused, then let through; then the known limit of a refused placement over a kind; then a refused use that had set a kind over a kind, which must put back the kind that was there |
| `rekind` | An item's use that changes a kind and no state. Alone it is a placement of one block: refused, the kind that was there is back on both sides; let through, the new kind stands. Refused over a kind that gives off light, the light is back too. With another block set by the same use it is a placement of several blocks |
| `burst` | The client writes 640 kinds again without their words in one tick: its asks must stay within what the server answers (a message within 64 positions, any 20 ticks within 256), and every kind must be back at the end |

Two tours run the steps on the `kinds` launch, a dedicated server and one remote client drawn by
Quadrature. The second needs the world of the first:

```sh
wb play cubature:kinds --tour lab/tours/kinds-place.json --name kinds-proof
wb play cubature:kinds --tour lab/tours/kinds-verify.json --name kinds-proof
```

The same steps run in single player, where the client's own integrated server has no console for a
tour to use. The launch's two `single` drivers (`tools/kinds_single.py`) write a plan from the two
tours and the lab client plays it (`-Dcubiclab.single=<plan>`, `LabSingle`). The first game makes
the world, plays the place tour, quits to the title screen, opens the world again and closes; the
second game opens it and plays the verify tour, without the `spawn` view. Each is a session of its
own on the same instance, with its console and `single-<game>.json` in the session folder:

```sh
wb play cubature:kinds --driver single-place --desktop hidden --name kinds-single
wb play cubature:kinds --driver single-verify --desktop hidden --name kinds-single
```
