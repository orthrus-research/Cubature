# Kinds

A **kind** is one of many blocks that share one registered block, the **carrier**. The carrier has
one block ID and one state. Which kind stands at a position is a number, its **slot**, kept in a
bit field of the position's [block word](BLOCK-WORDS.md). The carrier's item says its kind in its
damage value. Ten thousand kinds cost one block ID, one item ID and no block entity.

Kinds need no mixin of their own. A kind answers what the game asks of a block **by position**,
and the carrier reads the word there to find its kind. What the game asks of a state alone, with
no position, is the same for every kind of a carrier.

## API

The API is the package `io.github.opencubicchunks.cubicchunks.api.world.kind`, with `WordField`
in `api.world.word`:

| Type | What it does |
|---|---|
| `WordField` | A run of bits of a word: `low(bits)`, `then(bits)`, `holding(shift, max)`, `get`, `set`. A carrier may keep other fields of its own beside the kind's |
| `Kinds` | The kinds of one carrier: its id, the field, the epoch, and the kind that stands for slot zero. `add` each kind at startup, then `seal` |
| `Kind` | One kind: its stable name and what it answers (`light`, `hardness`, `resistance`, `sound`, `collision`, `bounds`, `drops`). Subclass it for more |
| `KindBlock` | The carrier block. `place(world, pos, state, kind, flags)` sets a kind; `kind(access, pos)` reads it; `stack(kind, count)` is its item |
| `KindItemBlock` | The carrier's item: sub types, no maximum damage, damage is the slot, and it places its kind |
| `KindTable` | The slots of one world: stable name to slot, grow-only. No Minecraft types, so it is tested alone |
| `KindTableFiles` | Reads and writes a table and its backup |

## What a kind answers, and what stays the carrier's

| Asked by position: the kind answers | Asked of the state alone: the carrier's, the same for every kind |
|---|---|
| Light given off (`getLightValue(state, world, pos)`) | Light opacity where the light engine and the height map read it from the state |
| Hardness, and with it how fast a player digs | Material, and with it whether a tool is needed to harvest |
| Explosion resistance | Push reaction: always `BLOCK`, final in `KindBlock` |
| Step and break sound | Harvest tool and level (`getHarvestTool(state)`) |
| Collision box, selection box, face shape, passability | `isOpaqueCube`, `isFullCube`, the render layer |
| Drops, with `BlockWords.removed` once the block is gone | The model's shape: a model belongs to a state |
| Pick block | Silk touch: refused, final in `KindBlock` |
| Color (`IBlockColor`, by position, registered by the mod) | What reads a state number: break particles, a falling block entity |

**Opacity, material and shape are per carrier.** Kinds that differ in light opacity, in material
or in the shape of their model use separate carriers: one carrier for each combination of the
three that the mod needs. Everything in the left column may differ between the kinds of one
carrier; nothing in the right column may.

## Rules

- **Slot zero is no kind.** A table never assigns it. `Kinds` answers it, and every slot the
  running game has no kind for, with the kind given for none. That kind must be the safest one: it
  drops nothing and gives no light. A carrier placed by code that knows nothing of kinds is of this
  kind.
- **A copy made without the word is of no kind.** `/setblock`, `/fill`, `/clone`, a structure
  template, a restored block snapshot, a falling block entity and a piston all set a state and
  leave the word at zero. The source of a copy keeps its kind. `KindBlock` cannot be pushed, so a
  piston never moves one.
- **Setting the carrier's state over a kind changes nothing.** The state is already there, so the
  word stays.
- **A change of kind alone is a change of word alone.** `KindBlock.place` relights the position
  when the two kinds differ in the light they give off. Code that sets the word itself must call
  `World.checkLight`.
- **A block access must hand on the word.** The world does, on both sides. So does the game's
  region cache (`ChunkCache`), which path finding reads through, and a client snapshot
  (`ICubeSnapshot.getWord`). A wrapper around any of these that does not hand on `getWord` reads
  every carrier as of no kind.
- **A remote client has a cube's words when it has the cube.** They arrive in the cube's packet
  and are in place before the cube is announced to the renderer.
- **The game's own block change packet carries no word, and Cubature sends the word after it.**
  The server sends that packet when it refuses a break or a use the client predicted, and when a
  client ends a dig the server has not finished. A client that had taken the carrier away in its
  prediction gets the state back with word zero. Three things mend it, with no code in the mod:
  - Where Forge announces the refusal (a cancelled `BlockEvent.BreakEvent`, `PlaceEvent` or
    `MultiPlaceEvent`), the server sends the position again with its word.
  - Wherever a client writes a state with no word and finds a block there that reads its word, it
    asks the server for that position and is answered with the block and its word. See
    [the words document](BLOCK-WORDS.md#a-word-lost-on-the-client).
  - Wherever a client changes a kind by its own guess and no state with it, it asks the server
    for that position too, whatever kind it holds. A use the server refused before the item ran
    (spawn protection, a cancelled right click) is taken back on the client this way.

  Until the answer comes, a tick or two, the client shows no kind there, or the kind it guessed.
- **A change of kind alone during an item's use is a placement.** `KindBlock.place` on a carrier
  that is already there changes the word and no state. During a player's item use on the server
  it gives Forge a snapshot of the position that holds the word (`WordSnapshot`), as Forge keeps
  one itself where a state changes. So the placement event names the position: a `PlaceEvent`
  when the use changed that kind alone, a `MultiPlaceEvent` when it changed other blocks too. A
  listener reads the kind that was there from the snapshot (`getWord`, then `Kinds.ofWord`). If
  the event is cancelled, the kind that was there is put back with its light, and sent to
  clients. If it is let through, Forge calls the carrier's `onBlockAdded` at the position once
  more, as for every block an item's use changes. This is the carrier's own choice, made in
  `KindBlock.place`: capture is opt-in per block, and `BlockWords.set` gives Forge nothing. A
  word block of another mod (a pipe) is announced and put back only where it calls
  `BlockWords.setCaptured` itself; [the words document](BLOCK-WORDS.md#rules) says what such a
  block must do.

## Known limits

- **A cancelled placement over a kind loses the kind.** Forge keeps a snapshot of every block an
  item's use changes and puts it back if the placement is cancelled. A snapshot holds a state and
  no word, so a kind that the use had replaced comes back as no kind, on the server. This is
  accepted for now, because a lost word reads as the safest kind: it drops nothing and gives no
  light. An ordinary block placement cannot do it, since a carrier is not replaceable. **Revisit
  this when there is an item that sets blocks over existing carriers** (a wand, a paint tool, a
  builder's item): that item should set kinds through `KindBlock.place` and not rely on a
  cancelled use being put back, or the restore must be made to carry the word. A use that sets a
  kind over a carrier is not this case: it changes no state, and is put back in full (see the
  rule above). This limit is the use that replaces a carrier with another block. `WordSnapshot`
  could hold the replaced carrier's word, but Forge makes that snapshot itself when the state
  changes, and Cubature does not swap entries in Forge's list.
- **Only an item's use is announced and put back.** Forge keeps snapshots while a player uses an
  item, and posts the placement event only when the item reports success. A kind changed anywhere
  else (a block that is clicked, a machine, a command), or by a use that does not report
  success, has no event and stays as set, as a state changed there does. The same holds for code
  that writes a carrier's word with `BlockWords.set` and not through `KindBlock.place`: `set` is
  never captured.
- **No kind decides opacity, material or model shape.** See the rule above: separate carriers.
- **A client's table is its own build's.** See the end of the next section.

## The table

Slots are a world's own. A kind is known by its **stable name**, 1 to 255 printable ASCII
characters without a space, and a world's table gives each name it has ever seen a slot.

- **Grow-only.** A new name takes the next slot. A name is never moved, and a slot is never given
  to another name within a world, even after the mod that brought the name is gone. A slot whose
  kind is not running reads as no kind, and comes back when the kind does.
- **Saved per world, with a backup.** `cubature/kinds/<carrier id>.kinds` in the world folder, and
  the same file with `.bak`. Each is written to a temporary file, forced to disk and moved into
  place, the main file first. The table is written when the world opens and has grown, before any
  cube that could hold a new slot is saved.
- **Read back with care.** Both copies carry a SHA-256 of their content. If one is missing or
  damaged, the other is used and the pair is written again. If both are readable they must agree,
  or one must be the other grown. If neither is readable although a file exists, or they
  disagree, the world does not open: slots are never numbered again from nothing.
- **Epoch.** A table carries the epoch of the build that made it. A build names the oldest epoch
  it still reads. A world from a newer epoch, or from one older than that, is refused before
  anything is written. A new major version may ship a compacted table for new worlds under a new
  epoch.
- **Limit.** A carrier holds at most 32,766 kinds, and no more than its field holds: an item's
  damage is the slot, and damage 32,767 is never used.

The file is text: a header line, `epoch`, `count`, one name a line in slot order from slot 1, and
the hash.

A client uses the table its own build ships. That is the server's table only for a world made by
the same build with the same mods. Sending a world's table to a client at login belongs to the
network layer and is not built here.

## What a renderer must do

A renderer draws a kind right if every by-position call it makes goes through a block access that
hands on the word, and if it keeps nothing per state that a kind can change. For Cubature's client
snapshots that means: the access the renderer gives to `IBlockColor`, `getLightValue(state, world,
pos)` and the other by-position calls must answer `ICubeSnapshot.getWord`, and light given off must
not be cached by state number for a block that overrides the by-position call.

## The lab's proof

`lab/` has a carrier with 10,000 kinds and the command `cubiclabkinds`, whose steps print
`CUBICLAB_KINDS <step> PASS` or `FAIL` with what they read. Two tours run them on the `kinds`
launch, a dedicated server with one remote client drawn by Quadrature: `lab/tours/kinds-place.json`
on a new world, then `lab/tours/kinds-verify.json` on the same world after the server has stopped
and started again. See [the lab's README](../lab/README.md#kinds).
