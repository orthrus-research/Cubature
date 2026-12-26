# Block words

A cubic world keeps a 32-bit **block word** beside each block's state. The word belongs to the
block at that position: an ore's grade, a material, a variant. It lets a block hold more than the
16 metadata values its state number allows, without adding block states or block entities.

Zero is the word of every block that was never given another. **Zero must be the safest value**
for the block that owns it: the lowest grade, no material, the first variant. Code that does not
know words reads zero, and moves or copies a block with word zero. Such code can lose value but
cannot make it.

Cubature itself never reads a word for light, opacity or collision. A block may: it reads its
word where the game asks it by position, which is how [kinds](KINDS.md) work. A change of word
alone does not relight, so a block whose light depends on its word calls `World.checkLight`.
Outside a cubic world every word reads zero and none can be set.

## API

The API is the package `io.github.opencubicchunks.cubicchunks.api.world.word`:

| Call | What it does |
|---|---|
| `BlockWords.get(access, pos)` | The word, 0 where none is set. A snapshot (`ICubeSnapshot`) answers from its copy on any thread, and the game's region cache (`ChunkCache`) from the cubes or columns it holds |
| `WordField` | A run of bits of a word, for a block that keeps several values in it |
| `BlockWords.set(world, pos, word, flags)` | Sets the word and leaves the state. Flag 2 sends it to clients. Never a placement: no event names the position, and a cancelled use leaves the word |
| `BlockWords.setWithState(world, pos, state, word, flags)` | Sets a state and its word as one change |
| `BlockWords.setCaptured(world, pos, word, flags)` | `set`, for a change an item's use makes and a refused use must undo: Forge's placement event names the position, and a cancelled use puts the old word back. A block opts in by calling it |
| `WordSnapshot` | The block snapshot `setCaptured` gives Forge. It holds the word that was there (`getWord`) and restores it |
| `BlockWords.removed(world, pos)` | The word the latest state change at the position cleared this tick |
| `BlockWords.worldFormat(world)` | `BlockWords.FORMAT` (2) for a cubic world that keeps words, 0 otherwise |
| `IWordBlock` | Optional, for a block that owns a word: `wordBits()` trims every word set at it, and `sanitize` clamps it |
| `BlockWords.listen(block, listener)` | On the server, tells a block of its positions that hold words as each cube loads (`CubeWordsListener.loaded`, just before `CubeEvent.Load`, with tile entities in place) and as it unloads (`unloading`, just before `CubeEvent.Unload`). Each cube is read once for every block that listens, and each listener gets only its own block's positions, states and words in one batch (`FoundWords`), valid during the call. One listener a block; register at startup |
| `ICube.forEachWord(block, visitor)` | Visits the positions of one block in the cube whose word is not zero, with state and word (`BlockWordVisitor`). Costs nothing for a cube without words |

Existing types gained only additions. `ICube` and `ICubeSnapshot` gained default methods, and
`CubePrimer` gained `setWord`, `getWord` and `hasWords`. A generator writes words into its primer
beside the states, on any generation worker. The cube built from the primer on the server thread
starts with them, and `reset` clears them.

## Rules

- **A state change resets the word to zero.** The reset happens in the column's `setBlockState`,
  at the storage write. That write is reached only when the state really changes. It comes before
  `breakBlock` and `onBlockAdded`, and runs on both sides.
- **`setWithState` is atomic.** The new word is in place at that same write, so `onBlockAdded`,
  the neighbors and the clients never see zero in between. If the state is already in place, it
  sets the word alone.
- **`removed` serves harvests.** The game clears a block before it calls `harvestBlock` and
  `getDrops`, so a block reads its word there through `removed`. Only the latest change at a
  position answers, and only during the same world tick.
- **A word change alone counts as a block change.** It is saved and journaled on the change bus.
  With flag 2 it goes to the cube's watchers. On a client it raises the cube's block version, so
  the cube is copied and meshed again.
- **A word change alone is a placement only if it says so.** While a player uses an item, Forge
  keeps a snapshot of each position whose state the use changes. It posts the placement event
  from those and restores them if the event is cancelled. `set` changes no state, so Forge keeps
  nothing: no event names the position, and a cancelled use leaves the new word. `setCaptured`
  adds a `WordSnapshot` to Forge's list for the position, unless the list has one of it already.
  Then the event names the position (`PlaceEvent` for one position, `MultiPlaceEvent` for
  several), and a cancelled use puts the old word back, sends it to clients, and has the light
  looked at again if the block's light or opacity there differs for the two words. For a use that
  is let through Forge calls the block's `onBlockAdded` at the position once more, as it does for
  every snapshot; the snapshot's flags have it tell no neighbor and no observer, as `set` tells
  none. Outside an item's use, and on a client, `setCaptured` is `set`.
- **Capture is opt-in per block.** Cubature captures for no block by itself, and `set` stays as it
  is: a word block that never calls `setCaptured` posts no event for a change of word alone and
  has none put back. Kinds opt in through `KindBlock.place`. Capturing in every `set` was turned
  down: it would give every word block the second `onBlockAdded`, and turn a placement of one
  block that also writes its neighbors' words (a pipe joining its neighbors) into a placement of
  several. A block of your own opts in where it needs a refused use undone:
  - Call `setCaptured` in place of `set`, on the server, from the code the item's use runs, for
    each change of word alone the refusal must undo. Keep `set` for every other change.
  - Have that use report success. Forge posts the placement event, and restores on its
    cancelling, only for a use that does.
  - Take `onBlockAdded` being called at the position once more when the use is let through.
  - Take a use that changes one state and one word being announced as a `MultiPlaceEvent`.
  - Be an `IWordBlock`. A use the server refuses before the item runs (spawn protection, a
    cancelled right click) reaches no event, so only the client's ask takes its guess back, and a
    client asks only for a block that reads its word (see "A word lost on the client"). That ask
    needs no opting in: a client makes it for every word it sets itself, whichever call set it.
- **Movers drop words.** A block whose word must not be lost should not be pushable.
- **Direct storage writes skip the reset.** Code that writes `ExtendedBlockStorage` directly
  through `ICube.getStorage()` leaves a stale word behind unless it calls
  `ICube.setWord(pos, 0)`.

## Memory

A cube whose words are all zero holds none: no array at all. Otherwise its words are
palette-compressed at 0, 1, 2, 4, 8, 16 or 32 bits a word.

- **Below 32 bits**, the data holds indices into a palette.
- **At 16 bits**, the palette holds at most 1,024 words.
- **At 32 bits**, the data holds the words themselves.

Setting words only widens the array, and it drops palette entries no position uses before it
widens. 16 bits is a form for reading. The first word set in it widens it to 32 bits, because a
lookup index for a palette that long would cost more than the words. A palette of more than 16
words gets its lookup index on the first set, never earlier. A save narrows the array again: it
writes the smallest form, and the live array takes that form too when it is smaller, unless
that form is 16 bits, which the next set would widen straight back to 32.

A position whose word is 0 is not found by a listener or a visit, and neither promises an order.
Both read the whole cube before the first call, so a listener or visitor may change any word or
block. A block that must be found keeps a word other than 0.

## Save

Cube format 2 (`v = 2`, the block layout of December 8 in [MODIFICATIONS.md](../MODIFICATIONS.md))
holds an optional `Words` compound in the cube's `Level`, beside `Sections`. It sits outside the sections because a cube without block storage can still hold
words. The compound is absent when every word is zero:

```
Words: { B: byte width (0, 1, 2, 4, 8, 16, 32), P: int[] palette (absent at 32), D: long[] data (absent at 0) }
```

Data is indexed by `y << 8 | z << 4 | x`, each entry `B` bits wide. No entry crosses a long, and
the low bits come first. The saved form is a compacted copy, so a pending write never shares the
live words, which take the compacted form too when it is smaller.

A cubic world's saved data (`data/cubicChunksData.dat`) carries `cubatureFormat = 2`. Cubature
refuses to open a cubic dimension in three cases:

- its saved data lacks the marker;
- its saved data carries another format;
- it has no saved data but its folder already holds terrain (`region`, `region2d`, `region3d`, `cubes` or
  `columns`).

The check runs when the world is set up, before Cubature writes anything. The refusal goes to
the log and to the startup query. A world made by Cubature 0.1.5.0 holds format 2 cubes but no
marker, so it is refused too. Cube reads accept only format 2; format 1 cubes, which 0.1.5.0
converted as it saved them, are not read.

## Delivery

- **Cube packets.** Flag 8 on a cube means its words follow, as section 7, after the biomes. A
  cube sent without the flag holds no words on the client, whatever it held before.
- **Words section.** It holds a width byte, a varint palette length, the palette as ints (absent
  at 32 bits), then the data longs (absent at 0 bits). `WorldEncoder.getEncodedSize` counts it.
- **Block-change packets.** They carry one word varint after each state id. The client applies
  the state first, which resets the word, and then the word.
- **Word requests.** `PacketWordRequest`, client to server: up to 64 positions, three ints each.
  See the next section.

Client and server must both be 0.2.1.0 or later. The messages carry no version of their own, so
the mod's version stands for them (`ProtocolVersions.FLOOR`): 0.2.0.0 brought the words in cube
packets and block changes, 0.2.1.0 the word request. A client and a server on different sides of
the floor refuse each other at the handshake: the newer one refuses, the older one leaves the
decision to it.

## A word lost on the client

The game's own block change packet (`SPacketBlockChange`) carries a state and no word. The server
sends it to one player when it refuses what that player's client predicted: a break or a use that
a listener cancelled, a position under spawn protection, and a dig the client ended before the
server had counted it done. A client that sets a state resets the word, as the server does. So a
client that had taken a block away in its prediction, and is given it back by that packet, holds
it with word zero while the server holds its word.

A client may also hold a word the server never held. An item's use that changes a word and no
state is guessed by the client as any use is. When the server refuses the use before the item
runs (spawn protection, a cancelled right click), it answers with that same packet, whose state
the client holds already: nothing is written, and the guess would stay.

Cubature mends this in three ways. All end in its own block change, which carries the word.

- **The server sends the position again where Forge announces the refusal.** `WordResend` listens,
  last and for cancelled events too, to `BlockEvent.BreakEvent` and `BlockEvent.PlaceEvent` (which
  `MultiPlaceEvent` extends). When the event is cancelled and a position it names holds a word
  that is not zero, the position is marked as changed, and goes to its watchers at the end of the
  tick as any change does. For a placement Forge puts the old blocks back after the listeners have
  run, and that set is sent anyway; the resend is there so that the word does not depend on it.
- **The client asks where nothing announces it.** `Cube.onStateWrite` runs on a client for every
  state that changes. If the write is not part of Cubature's own block change and brings no word
  with it (`BlockWords.setWithState` brings one), the position is noted (`WordAsks`). At the end
  of the client's tick every noted position that holds an `IWordBlock` with word zero is asked for
  in a `PacketWordRequest`. The server answers the asker alone with a `PacketCubeBlockChange` for
  the positions, and the client applies it as any block change.
- **The client asks for its own guess at a word.** A word alone that is set on a client, and not
  by Cubature's own block change, is a guess. Its position is noted too, and asked for whatever
  word it holds. The ask leaves after the use that was guessed, so the answer is the server's
  word once the use is done with: the guess if the use went through, the old word if not. If no
  answer comes at all, the client takes the guess back itself.

A word that arrives and changes the light or the opacity the block has at its position has the
client look at the light there again. The client had relit the position for its guess, and the
server's own light never changed, so nothing else would tell it.

The ask is wider than the game's packet: the client cannot tell that packet's write from another
without a hook in the game's code, and it does not need to. Any write that leaves a word block
with no word is a word the client does not know, whoever wrote it. A piston the client moves and
a block the client places by its own guess are asked for in the same way.

Limits, so that the asks cannot be made into a load:

| Where | Limit |
|---|---|
| Client | A position waits once. One message a tick, of at most 64 positions. At most 4,096 wait; more are dropped |
| Client | A guess is asked for until the server's word comes, a state is written there, or the position holds no `IWordBlock` at its turn. A guess whose ask is given up, or that finds no room to wait, is set back to the word the position held before it. A guess in a cube the server sends whole, or that is unloaded, ends without that: the cube's words are the server's then |
| Client | After a full message, 8 more positions a tick may be asked for, until 64 are allowed again. No 20 ticks ask for more than 216 positions, under the server's 256 |
| Client | A position asked is not noted again for 40 ticks, unless its answer has come. Cubature's own block change for a position counts as its answer, also before the ask has left |
| Client | An ask unanswered after 40 ticks is made again, four asks a position at most. Then the position is given up, until it is noted again |
| Server | A message that claims more than 64 positions, or more than it carries, asks for nothing |
| Server | 256 positions a player in 20 ticks; the rest are left unanswered |
| Server | It answers only for a cube the player has been sent, that is loaded, at a position whose block is an `IWordBlock`. It loads nothing |

A few lost words are asked for at once. A great many take their time: 640 are back in about 75
ticks, 4,096 in about 25 seconds. A server whose ticks run slower than the client's may still
decline some, and those are the asks made again. With a server at half the client's pace, 640
lost words all come back, 176 of them at a second ask.

**With a full wait and a slow server, some words are given up.** The four asks of a position
span 160 ticks, and a server that slow answers for too few positions in that time. With 4,096
positions waiting and a server at a third of the client's pace, 224 are declined four times and
given up; at a quarter of the pace, 512. With 2,048 waiting none is, at a third of the pace. A
position given up is not asked for again by itself. It is asked for when it is noted again, which
is when a state is written there with no word. Until then its word stays zero on the client (for
a guess, the word from before the guess), unless the server sends the position or its cube again.

A position given up leaves the word at zero on the client, the value a block must treat as its
safest. A guess given up does not stay either: the client puts back the word the position held
before the guess, which is the server's word unless the server changed it, and a change the
server makes it sends itself. The server answers for no position it does not show the player, so such a position is
given up after four asks, 160 ticks.

## Pipes in words, measured

The lab command `cubiclabpipes bench` compares a fluid pipe kept in a tile entity with one kept
in a word. The tile stands in for GTCEuR's fluid pipe tile: it saves the same keys and syncs the
same bytes, but it has no cover holder and no graph node, so its heap is a lower bound. The word
holds a material index, connections, blocked faces and paint in 23 of its 32 bits. Both sides
keep one tile per run of 16 pipes for the run's stored fluid. Runs lie along x in 64 cubes, and
both sides are measured in turn, three rounds each, with the median kept. Two server runs gave
the same sizes and timings within a few percent; a third, with the fluid side added, gave the
same sizes. Nothing is blocked or painted when the cubes are built, on any side.

| Pipes per cube | Save, gzip (tile / word) | Cube packet, deflated | Load, µs per cube | Read, ns per pipe | Change, bytes for 16 pipes |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 504 / 460 | 275 / 275 | cold | cold | — |
| 16 | 593 / 473 | 341 / 287 | 9.1 / 6.6 | 34 / 24 | 575 / 191 |
| 64 | 851 / 491 | 540 / 299 | 9.6 / 7.0 | 19 / 7 | 575 / 191 |
| 256 | 1,734 / 537 | 1,216 / 335 | 40 / 7.9 | 19 / 6 | 575 / 191 |
| 1,024 | 4,968 / 694 | 3,632 / 471 | 104 / 12 | 15 / 5 | 575 / 191 |
| 4,096 | 12,774 / 1,177 | 13,104 / 879 | 414 / 30 | 15 / 5 | 575 / 191 |

- Raw sizes at 4,096 pipes: save 854,954 against 37,076 bytes, cube packet 343,067 against
  21,545 bytes.
- **Heap.** Tiles held about 160 bytes a pipe (655,360 bytes a cube at 4,096 pipes, in both
  runs). Heap is read in steps of 32 KiB a cube, so the word side is not resolved: its words
  cost 1,128 bytes a cube in this layout.
- **One pipe changed.** 50 bytes for a tile (a block change and a tile update packet) against
  26 for a word. 63 pipes: 2,220 against 708.
- **Change time.** About 180 ns a pipe for a tile against 40 to 90 ns for a word, from 256 pipes
  a cube up. The tile side is timed to the bytes GTCEuR queues at the change, not the packet it
  builds at send, and this figure is from the third run alone. Below 256 pipes the runs are too
short to time.
- **Load** counts only what differs: tiles made from their tags, and the word array read.
- No pipe ticks on either side, so the tick is unchanged.
- One pipe per cube is the only case where words lose: the raw save and raw cube packet are
  larger (12,335 against 11,939 bytes, 7,769 against 7,277), because a word array costs more
  than one tile. Timings at one pipe come from the first, cold round.

### Fluid id and level in the word

A third side, `fluidword`, keeps no tile at all. The material moves into the block, and the word
holds connections, blocked faces and paint in 17 bits, an 11-bit fluid id (one of 8 fluids a run) and a 4-bit level
that differs along the run. The level is a pipe's share for display, not the run's count of
quanta, which still needs a saved tile; this side bounds the gain from above. A fill sets the
level of every pipe in a run; on the other two sides it adds to the run tile and marks it dirty.

| Pipes per cube | Save, gzip (word / fluidword) | Cube packet, deflated | Load, µs per cube | Word array, bytes: built / after 16 fills / compacted |
| ---: | ---: | ---: | ---: | ---: |
| 16 | 473 / 447 | 287 / 281 | 7.1 / 5.0 | 4,252 / 5,496 / 4,252 |
| 64 | 491 / 601 | 299 / 423 | 6.8 / 5.0 | 5,496 / 7,272 / 4,444 |
| 256 | 537 / 923 | 335 / 752 | 7.9 / 4.9 | 7,272 / 16,456 / 4,812 |
| 1,024 | 694 / 927 | 471 / 753 | 12 / 4.7 | 7,272 / 16,456 / 4,828 |
| 4,096 | 1,177 / 935 | 879 / 755 | 32 / 5.2 | 7,272 / 16,456 / 4,824 |

- **Fills.** A fill of a 16-pipe run takes about 500 ns and sends 221 bytes to each watching
  player. On a run tile it takes 180 to 260 ns and sends nothing.
- **Palette.** Levels that change widen the word array to 32 bits (16,456 bytes a cube) until a
  save compacts it to about 4.8 KB.
- Fluid in the word wins only at 4,096 pipes a cube, where it drops 256 run tiles; from 64 to
  1,024 it costs more to save and send than words with a tile a run.
- Every figure in this table is from the third server run.
- **After the rebase onto 0.1.5.0.** The tables above were measured before it. One run on the
  rebased build gave the same cube packets, gzip saves within 15 bytes, raw saves 4,060 bytes a
  cube smaller on every side (blocks saved as the game holds them), and timings within about a
  fifth: a tile change about 210 ns a pipe, a fluid fill about 620 ns.
- The palette grows because this word array drops stale palette entries only when it saves;
  a store that compacts on change would not grow, at the cost of the change. These runs were
  measured before the live array took the saved form; until then a cube stayed at 32 bits after
  its save, and only the save was compacted.
