/*
 *  This file is part of Cubic Chunks Mod, licensed under the MIT License (MIT).
 *
 *  Copyright (c) 2026 Orthrus Research
 *
 *  Permission is hereby granted, free of charge, to any person obtaining a copy
 *  of this software and associated documentation files (the "Software"), to deal
 *  in the Software without restriction, including without limitation the rights
 *  to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 *  copies of the Software, and to permit persons to whom the Software is
 *  furnished to do so, subject to the following conditions:
 *
 *  The above copyright notice and this permission notice shall be included in
 *  all copies or substantial portions of the Software.
 *
 *  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 *  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 *  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 *  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 *  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 *  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 *  THE SOFTWARE.
 */
package io.github.opencubicchunks.cubicchunks.core.world.cube;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.world.word.BlockWords;
import io.github.opencubicchunks.cubicchunks.api.world.word.CubeWordsListener;
import io.github.opencubicchunks.cubicchunks.api.world.word.FoundWords;
import io.github.opencubicchunks.cubicchunks.api.worldgen.CubePrimer;
import io.netty.buffer.Unpooled;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.network.PacketBuffer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.storage.WorldInfo;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Random;

/** Block words: the palette at every width, saves and packets of it, and the rules a cube keeps. */
public class TestBlockWords {

    static final int[] WIDTHS = {0, 1, 2, 4, 8, 16, 32};

    @BeforeClass public static void bootstrap() { Bootstrap.register(); }

    /** Words with as many distinct values as fill a palette of this width; at 0 one nonzero word everywhere. */
    static int[] wordsFor(int bits, long seed) {
        Random random = new Random(seed);
        int distinct = bits == 0 ? 1 : bits == 32 ? WordArray.SIZE : bits == 16 ? WordArray.MOST_AT_16 : 1 << bits;
        int[] values = new int[distinct];
        for (int v = 0; v < distinct; v++) {
            values[v] = bits == 0 ? 0x5EED : v == 0 ? 0 : random.nextInt() | 1 << 30; // zero among them, others not
        }
        int[] words = new int[WordArray.SIZE];
        for (int i = 0; i < WordArray.SIZE; i++) {
            words[i] = values[i < distinct ? i : random.nextInt(distinct)];
        }
        // shuffle, so the palette fills in no particular order
        for (int i = WordArray.SIZE - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            int t = words[i]; words[i] = words[j]; words[j] = t;
        }
        return words;
    }

    static WordArray setOneByOne(int[] words, long seed) {
        WordArray array = new WordArray();
        Random random = new Random(seed);
        int[] order = new int[WordArray.SIZE];
        for (int i = 0; i < order.length; i++) order[i] = i;
        for (int i = order.length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            int t = order[i]; order[i] = order[j]; order[j] = t;
        }
        for (int i : order) array.set(i, words[i]);
        return array;
    }

    @Test public void everyWidthRoundTripsThroughSetsSavesAndPackets() {
        for (int bits : WIDTHS) {
            int[] words = wordsFor(bits, 31 * bits + 7);
            WordArray array = setOneByOne(words, bits);
            assertArrayEquals("set at " + bits, words, array.toArray());
            // Sets only widen: words that all end the same still hold the zero they started from until compacted,
            // and a palette past 8 bits goes straight to 32 rather than carry a lookup index larger than the words.
            assertEquals("width reached by sets", bits == 0 ? 1 : bits == 16 ? 32 : bits, array.bits());
            assertEquals("smallest width", bits, array.compacted().bits());
            assertEquals("packed directly", bits, WordArray.of(words).bits());

            NBTTagCompound nbt = array.toNbt();
            assertEquals(bits, nbt.getByte("B"));
            assertEquals(bits != 32, nbt.hasKey("P"));
            assertEquals(bits != 0, nbt.hasKey("D"));
            assertArrayEquals("save at " + bits, words, WordArray.fromNbt(nbt).toArray());

            PacketBuffer buffer = new PacketBuffer(Unpooled.buffer());
            try {
                array.write(buffer);
                assertEquals("packet size at " + bits, array.encodedSize(), buffer.writerIndex());
                buffer.writeInt(0x12345678);
                assertArrayEquals("packet at " + bits, words, WordArray.read(buffer).toArray());
                assertEquals(0x12345678, buffer.readInt());
            } finally {
                buffer.release();
            }
        }
    }

    @Test public void widthGrowsOnlyPastWhatLivePositionsHold() {
        WordArray array = new WordArray();
        // Many values through one position: stale palette entries are dropped, not grown past.
        for (int v = 1; v <= 1000; v++) {
            array.set(17, v);
        }
        assertEquals(1000, array.get(17));
        assertTrue("width " + array.bits(), array.bits() <= 1);
        array.set(17, 0);
        assertTrue(array.allZero());
    }

    @Test public void aSaveSharesNothingWithTheLiveWords() {
        int[] words = wordsFor(4, 99);
        WordArray live = WordArray.of(words);
        NBTTagCompound nbt = live.toNbt();
        int[] palette = nbt.getIntArray("P").clone();
        long[] data = nbt.getLongArray("D").clone();
        for (int i = 0; i < WordArray.SIZE; i++) live.set(i, i * 7 + 1);
        assertArrayEquals(palette, nbt.getIntArray("P"));
        assertArrayEquals(data, nbt.getLongArray("D"));
        assertArrayEquals(words, WordArray.fromNbt(nbt).toArray());
    }

    @Test public void damagedSavesAreRefused() {
        NBTTagCompound wide = new NBTTagCompound();
        wide.setByte("B", (byte) 3);
        assertRefused(wide);
        NBTTagCompound past = WordArray.of(wordsFor(2, 5)).toNbt();
        past.setIntArray("P", new int[] {1, 2}); // indices up to 3 point past a palette of 2
        assertRefused(past);
        NBTTagCompound shortData = WordArray.of(wordsFor(8, 5)).toNbt();
        shortData.setLongArray("D", new long[3]);
        assertRefused(shortData);
    }

    private static void assertRefused(NBTTagCompound nbt) {
        try {
            WordArray.fromNbt(nbt);
            fail("accepted " + nbt);
        } catch (IllegalArgumentException expected) {
        }
    }

    /** Computed from array lengths: what a cube's words hold at each width. Printed for the record. */
    @Test public void footprintAtEveryWidth() {
        StringBuilder line = new StringBuilder("Block words per cube in memory (computed, bytes):");
        long last = 0;
        for (int bits : WIDTHS) {
            WordArray array = WordArray.of(wordsFor(bits, bits));
            long bytes = array.footprint();
            line.append(' ').append(bits).append("b=").append(bytes);
            assertTrue(bits + " bits cost " + bytes, bytes >= last || bits == 32);
            last = bytes;
            // A width's data is 4096 * bits / 8 bytes.
            assertTrue(bytes >= WordArray.SIZE * (long) bits / 8);
        }
        WordArray grown = setOneByOne(wordsFor(8, 8), 1);
        line.append("; 8b grown by sets, with its lookup index=").append(grown.footprint());
        WordArray loaded16 = WordArray.of(wordsFor(16, 16));
        loaded16.set(0, 12345);
        line.append("; 16b after one set=").append(loaded16.footprint()).append(" (").append(loaded16.bits()).append("b)");
        line.append("; all zero=0 (no array)");
        System.out.println(line);
    }

    // The cube's rules.

    static Cube cube(long tick) throws Exception {
        WorldServer world = withoutConstructor(WorldServer.class);
        WorldInfo info = new WorldInfo(new NBTTagCompound());
        info.setWorldTotalTime(tick);
        Field field = World.class.getDeclaredField("worldInfo");
        field.setAccessible(true);
        field.set(world, info);
        return new Cube(null, world, null, new CubePos(2, -3, 5), null, null, new HashMap<>(), null) { };
    }

    static void tick(Cube cube, long tick) {
        cube.getWorld().getWorldInfo().setWorldTotalTime(tick);
    }

    @SuppressWarnings("unchecked")
    static <T> T withoutConstructor(Class<T> type) throws Exception {
        Class<?> allocatorType = Class.forName("sun.misc.Unsafe");
        Field singleton = allocatorType.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        return type.cast(allocatorType.getMethod("allocateInstance", Class.class).invoke(singleton.get(null), type));
    }

    @Test public void aCubeWithoutWordsHoldsNoArrayAndDropsItWhenAllAreZeroAgain() throws Exception {
        Cube cube = cube(10);
        BlockPos pos = new BlockPos(32 + 3, -48 + 4, 80 + 5);
        assertNull(cube.getWords());
        cube.setWord(pos, 0);
        assertNull("setting zero makes nothing", cube.getWords());
        cube.setWord(pos, 9);
        assertEquals(9, cube.getWord(pos));
        assertNotNull(cube.getWords());
        cube.setWord(pos, 0);
        assertNull("all zero again costs nothing", cube.getWords());
    }

    /** A cube at (2, -3, 5) with stone at every position and gold at the positions given, as local indexes. */
    static Cube cubeOfStone(int... gold) throws Exception {
        Cube cube = cube(10);
        ExtendedBlockStorage storage = new ExtendedBlockStorage(-48, true);
        for (int i = 0; i < WordArray.SIZE; i++) {
            storage.set(i & 15, i >> 8, (i >> 4) & 15, Blocks.STONE.getDefaultState());
        }
        for (int i : gold) {
            storage.set(i & 15, i >> 8, (i >> 4) & 15, Blocks.GOLD_BLOCK.getDefaultState());
        }
        cube.setStorageFromSave(storage);
        return cube;
    }

    @Test public void forEachWordVisitsOnlyTheBlocksNonZeroWordsAtEveryWidth() throws Exception {
        int[] gold = {0, 17, 300, 4095};
        for (int bits : WIDTHS) {
            int[] words = wordsFor(bits, 41 + bits);
            Cube cube = cubeOfStone(gold);
            cube.setWords(WordArray.of(words));
            int[] seen = new int[WordArray.SIZE];
            cube.forEachWord(Blocks.STONE, (x, y, z, state, word) -> {
                int i = WordArray.index(x, y, z);
                assertEquals(Blocks.STONE, state.getBlock());
                assertTrue("never zero", word != 0);
                assertEquals("once each", 0, seen[i]);
                seen[i] = word;
            });
            int[] expected = words.clone();
            for (int i : gold) expected[i] = 0;
            assertArrayEquals("every nonzero word of stone, at " + bits + " bits", expected, seen);
        }
        Cube empty = cubeOfStone();
        empty.forEachWord(Blocks.STONE, (x, y, z, state, word) -> fail("a cube without words visits nothing"));
    }

    @Test public void forEachWordLetsTheVisitorChangeWordsAndBlocks() throws Exception {
        Cube cube = cubeOfStone(WordArray.index(3, 4, 5), WordArray.index(9, 1, 2), WordArray.index(0, 0, 0));
        cube.setWord(WordArray.index(3, 4, 5), 7);
        cube.setWord(WordArray.index(9, 1, 2), 8);
        cube.setWord(WordArray.index(1, 1, 1), 9); // stone
        int[] at = new int[4];
        int[] visits = {0};
        cube.forEachWord(Blocks.GOLD_BLOCK, (x, y, z, state, word) -> {
            visits[0]++;
            cube.setWord(WordArray.index(3, 4, 5), 0);
            cube.setWord(WordArray.index(9, 1, 2), 0);
            if (word == 7) {
                at[0] = x; at[1] = y; at[2] = z; at[3] = word;
            }
        });
        assertEquals("both found before the first visit, though the visitor cleared them", 2, visits[0]);
        assertArrayEquals(new int[] {3, 4, 5, 7}, at);
        assertEquals(9, cube.getWord(WordArray.index(1, 1, 1)));
    }

    @Test public void aCubeWithoutBlocksHoldsWordsOnlyForAir() throws Exception {
        Cube cube = cube(10);
        cube.setWord(WordArray.index(1, 2, 3), 4);
        int[] visits = {0};
        cube.forEachWord(Blocks.STONE, (x, y, z, state, word) -> fail("no stone in a cube without blocks"));
        cube.forEachWord(Blocks.AIR, (x, y, z, state, word) -> visits[0]++);
        assertEquals(1, visits[0]);
    }

    /** What the gold listener was told, by the test that registers it; the registry lasts as long as the JVM. */
    static final List<String> told = new ArrayList<>();
    static boolean failNext;
    private static boolean listening;

    /** Registers the gold listener once; after Bootstrap, as {@code Blocks} needs it. */
    static void listenForGold() {
        if (listening) {
            return;
        }
        listening = true;
        BlockWords.listen(Blocks.GOLD_BLOCK, new CubeWordsListener() {
            @Override public void loaded(ICube cube, FoundWords found) {
                tell("loaded", found);
            }

            @Override public void unloading(ICube cube, FoundWords found) {
                tell("unloading", found);
            }

            private void tell(String what, FoundWords found) {
                if (failNext) {
                    failNext = false;
                    throw new IllegalStateException("a listener that fails");
                }
                List<String> positions = new ArrayList<>();
                for (int i = 0; i < found.size(); i++) {
                    assertEquals(Blocks.GOLD_BLOCK, found.state(i).getBlock());
                    positions.add(found.pos(i) + "=" + found.word(i));
                }
                Collections.sort(positions);
                told.add(what + " " + positions);
                try {
                    found.word(found.size());
                    fail("past the last position is refused");
                } catch (IndexOutOfBoundsException expected) {
                    // valid only within its size
                }
            }
        });
    }

    @Test public void aListeningBlockIsToldOfItsOwnPositionsAsTheCubeLoadsAndUnloads() throws Exception {
        listenForGold();
        told.clear();
        Cube cube = cubeOfStone(WordArray.index(3, 4, 5), WordArray.index(9, 1, 2), WordArray.index(0, 0, 0));
        cube.dispatchWords(true);
        assertEquals("a cube without words is not read", Collections.emptyList(), told);

        cube.setWord(WordArray.index(3, 4, 5), 7);
        cube.setWord(WordArray.index(9, 1, 2), 8);
        cube.setWord(WordArray.index(1, 1, 1), 9); // stone, which does not listen
        cube.dispatchWords(true);
        cube.dispatchWords(false);
        String positions = "[BlockPos{x=35, y=-44, z=85}=7, BlockPos{x=41, y=-47, z=82}=8]";
        assertEquals(Arrays.asList("loaded " + positions, "unloading " + positions), told);

        try {
            BlockWords.listen(Blocks.GOLD_BLOCK, (c, f) -> { });
            fail("a second listener for the same block is refused");
        } catch (IllegalStateException expected) {
            // one per block
        }

        told.clear();
        failNext = true;
        cube.dispatchWords(true); // logged, and the load goes on
        cube.dispatchWords(true);
        assertEquals(Collections.singletonList("loaded " + positions), told);
    }

    @Test public void aStateChangeResetsTheWordAndKeepsItForThisTicksHarvest() throws Exception {
        Cube cube = cube(100);
        BlockPos pos = new BlockPos(32, -48, 80);
        cube.setWord(pos, 0xBEEF);
        cube.onStateWrite(pos);
        assertEquals("reset by a state change", 0, cube.getWord(pos));
        assertEquals("kept for the harvest", 0xBEEF, cube.removedWord(pos, 100));
        assertEquals("only at its position", 0, cube.removedWord(pos.up(), 100));
        // A block placed and broken again in the same tick: the latest change answers, not the first.
        cube.onStateWrite(pos);
        assertEquals(0, cube.removedWord(pos, 100));
        tick(cube, 101);
        assertEquals("gone the next tick", 0, cube.removedWord(pos, 101));
    }

    @Test public void anAtomicSetKeepsItsWordAndLeavesNoOfferBehind() throws Exception {
        Cube cube = cube(5);
        BlockPos pos = new BlockPos(40, -40, 90);
        cube.setWord(pos, 3);
        cube.offerAtomicWord(pos, 7);
        cube.onStateWrite(pos);
        assertEquals("the word given with the state", 7, cube.getWord(pos));
        assertEquals("the word it replaced", 3, cube.removedWord(pos, 5));
        cube.onStateWrite(pos);
        assertEquals("the offer is spent", 0, cube.getWord(pos));
        // An offer refused (no state written) ends with clearAtomicWord, so a later change resets as usual.
        cube.setWord(pos, 4);
        cube.offerAtomicWord(pos, 8);
        cube.clearAtomicWord();
        cube.onStateWrite(pos);
        assertEquals(0, cube.getWord(pos));
        // An offer for another position does not apply here.
        cube.setWord(pos, 4);
        cube.offerAtomicWord(pos.east(), 8);
        cube.onStateWrite(pos);
        assertEquals(0, cube.getWord(pos));
        cube.clearAtomicWord();
    }

    @Test public void primerWordsReachTheCubeAndResetWithThePrimer() {
        CubePrimer primer = new CubePrimer();
        assertNull(Cube.wordsOf(primer));
        primer.setWord(1, 2, 3, 0);
        assertFalse("zero makes nothing", primer.hasWords());
        primer.setWord(1, 2, 3, 42);
        primer.setWord(15, 15, 15, -1);
        WordArray words = Cube.wordsOf(primer);
        assertNotNull(words);
        assertEquals(42, words.get(WordArray.index(1, 2, 3)));
        assertEquals(-1, words.get(WordArray.index(15, 15, 15)));
        primer.reset();
        assertFalse(primer.hasWords());
        assertEquals(0, primer.getWord(1, 2, 3));
    }
}
