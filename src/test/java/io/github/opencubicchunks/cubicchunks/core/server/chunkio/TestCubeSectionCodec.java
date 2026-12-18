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
package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import io.github.opencubicchunks.cubicchunks.api.world.storage.CubeBlockData;
import io.github.opencubicchunks.cubicchunks.core.world.cube.CubeSection;
import io.github.opencubicchunks.cubicchunks.core.world.cube.HighStates;
import io.github.opencubicchunks.cubicchunks.core.world.cube.ReflectedCubeSection;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.BitArray;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.util.IntIdentityHashBiMap;
import net.minecraft.world.chunk.BlockStatePaletteHashMap;
import net.minecraft.world.chunk.BlockStatePaletteLinear;
import net.minecraft.world.chunk.BlockStatePaletteRegistry;
import net.minecraft.world.chunk.IBlockStatePalette;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.ToIntFunction;

/** Cube sections read back as the blocks and light that were saved, in cube format 2 and from cube format 1. */
public class TestCubeSectionCodec {

    private static List<IBlockState> allStates;
    private static Field storageField;
    private static Field paletteField;
    private static Method setBits;
    private static Field linearSize;
    private static Field hashMapEntries;

    @BeforeClass public static void bootstrap() throws ReflectiveOperationException {
        Bootstrap.register();
        allStates = new ArrayList<>();
        // the states a save can name: a state the registry gives another state's id is saved as that state, in both formats
        for (Block block : Block.REGISTRY) {
            for (IBlockState state : block.getBlockState().getValidStates()) {
                if (Block.BLOCK_STATE_IDS.getByValue(Block.BLOCK_STATE_IDS.get(state)) == state) allStates.add(state);
            }
        }
        // Unit tests run without Mixin, so the container is reached as Cubature's accessor reaches it in game.
        storageField = BlockStateContainer.class.getDeclaredField("storage");
        paletteField = BlockStateContainer.class.getDeclaredField("palette");
        setBits = BlockStateContainer.class.getDeclaredMethod("setBits", int.class);
        linearSize = BlockStatePaletteLinear.class.getDeclaredField("arraySize");
        hashMapEntries = BlockStatePaletteHashMap.class.getDeclaredField("statePaletteMap");
        linearSize.setAccessible(true);
        hashMapEntries.setAccessible(true);
        storageField.setAccessible(true);
        paletteField.setAccessible(true);
        setBits.setAccessible(true);
    }

    private static CubeSectionCodec.Access reflective(BlockStateContainer states) {
        return new CubeSectionCodec.Access() {
            @Override public IBlockStatePalette palette() {
                return (IBlockStatePalette) get(paletteField, states);
            }

            @Override public BitArray storage() {
                return (BitArray) get(storageField, states);
            }

            @Override public int paletteSize() {
                IBlockStatePalette palette = palette();
                if (palette instanceof BlockStatePaletteLinear) return (Integer) get(linearSize, palette);
                if (palette instanceof BlockStatePaletteHashMap) return ((IntIdentityHashBiMap<?>) get(hashMapEntries, palette)).size();
                return -1;
            }

            @Override public void setBits(int bits) {
                try {
                    setBits.invoke(states, bits);
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
            }
        };
    }

    private static Object get(Field field, Object owner) {
        try {
            return field.get(owner);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    private static NBTTagCompound write(ExtendedBlockStorage ebs, boolean skyLight) {
        return CubeSectionCodec.write(ebs, skyLight, TestCubeSectionCodec::reflective);
    }

    private static ExtendedBlockStorage read(NBTTagCompound section, boolean skyLight, int format) {
        return CubeSectionCodec.read(section, 0, skyLight, format, TestCubeSectionCodec::reflective, ReflectedCubeSection::new);
    }

    /** A section as cube format 1 saved it: one id lookup per block, split over Blocks, Data, Add and Add2. */
    static NBTTagCompound formatOne(ExtendedBlockStorage ebs, boolean skyLight, ToIntFunction<IBlockState> ids) {
        NBTTagCompound section = new NBTTagCompound();
        byte[] abyte = new byte[4096];
        NibbleArray data = new NibbleArray();
        NibbleArray add = null;
        NibbleArray add2 = null;
        for (int i = 0; i < 4096; ++i) {
            int id = ids.applyAsInt(ebs.getData().get(i & 15, i >> 8 & 15, i >> 4 & 15));
            int in1 = (id >> 12) & 0xF;
            int in2 = (id >> 16) & 0xF;
            if (in1 != 0) {
                if (add == null) add = new NibbleArray();
                add.setIndex(i, in1);
            }
            if (in2 != 0) {
                if (add2 == null) add2 = new NibbleArray();
                add2.setIndex(i, in2);
            }
            abyte[i] = (byte) (id >> 4 & 255);
            data.setIndex(i, id & 15);
        }
        section.setByteArray("Blocks", abyte);
        section.setByteArray("Data", data.getData());
        if (add != null) section.setByteArray("Add", add.getData());
        if (add2 != null) section.setByteArray("Add2", add2.getData());
        section.setByteArray("BlockLight", ebs.getBlockLight().getData().clone());
        if (skyLight) section.setByteArray("SkyLight", ebs.getSkyLight().getData().clone());
        return section;
    }

    private static ExtendedBlockStorage storage(boolean skyLight, long seed, int distinct) {
        Random random = new Random(seed);
        ExtendedBlockStorage ebs = new ExtendedBlockStorage(0, skyLight);
        List<IBlockState> palette = new ArrayList<>();
        for (int i = 0; i < distinct; i++) palette.add(allStates.get(random.nextInt(allStates.size())));
        for (int i = 0; i < 4096; i++) {
            int x = i & 15, y = i >> 8 & 15, z = i >> 4 & 15;
            ebs.set(x, y, z, palette.get(random.nextInt(palette.size())));
            ebs.setBlockLight(x, y, z, random.nextInt(16));
            if (skyLight) ebs.setSkyLight(x, y, z, random.nextInt(16));
        }
        return ebs;
    }

    private static void assertSameCube(String what, ExtendedBlockStorage expected, ExtendedBlockStorage actual, boolean skyLight) {
        for (int i = 0; i < 4096; i++) {
            int x = i & 15, y = i >> 8 & 15, z = i >> 4 & 15;
            assertSame(what + " block " + i, expected.get(x, y, z), actual.get(x, y, z));
        }
        assertArrayEquals(what + " block light", expected.getBlockLight().getData(), actual.getBlockLight().getData());
        if (skyLight) assertArrayEquals(what + " sky light", expected.getSkyLight().getData(), actual.getSkyLight().getData());
        assertEquals(what + " empty", expected.isEmpty(), actual.isEmpty());
    }

    /** A section of these state ids, with light, as a data fixer or tool would write it. */
    private static NBTTagCompound section(int[] ids) {
        NBTTagCompound section = new NBTTagCompound();
        CubeBlockData.writeIds(section, ids);
        section.setByteArray("BlockLight", new byte[2048]);
        section.setByteArray("SkyLight", new byte[2048]);
        return section;
    }

    private static int id(IBlockState state) {
        return Block.BLOCK_STATE_IDS.get(state);
    }

    @Test public void formatTwoRoundTripsEachPalette() {
        // one state, the most a linear palette holds, a hash map palette, and more than 8 bits hold
        for (int distinct : new int[] {1, 3, 15, 16, 40, 200, 255, 1000}) {
            for (long seed = 0; seed < 3; seed++) {
                for (boolean skyLight : new boolean[] {true, false}) {
                    String what = "distinct " + distinct + " seed " + seed + " sky " + skyLight;
                    ExtendedBlockStorage ebs = storage(skyLight, seed * 31 + distinct, distinct);
                    NBTTagCompound section = write(ebs, skyLight);
                    IBlockStatePalette written = reflective(ebs.getData()).palette();
                    assertEquals(what, !(written instanceof BlockStatePaletteRegistry), section.hasKey("Palette"));
                    assertFalse(what, section.hasKey("Blocks"));
                    assertEquals(what, skyLight, section.hasKey("SkyLight"));

                    ExtendedBlockStorage back = read(section, skyLight, 2);
                    assertSameCube(what, ebs, back, skyLight);
                    // read back by copying, into the same kind of palette
                    assertSame(what, written.getClass(), reflective(back.getData()).palette().getClass());
                    assertArrayEquals(what, reflective(ebs.getData()).storage().getBackingLongArray(),
                            reflective(back.getData()).storage().getBackingLongArray());
                    assertEquals(what, section, write(back, skyLight));
                }
            }
        }
    }

    @Test public void highNumbersRoundTripHoweverTheSectionHoldsThem() {
        // in a linear palette, in a hash map palette, and as numbers past the palettes
        for (int distinct : new int[] {10, 200, 600}) {
            String what = "distinct " + distinct;
            IBlockState[] blocks = HighStates.blocks(distinct, true);
            CubeSection ebs = new ReflectedCubeSection(0, true);
            for (int i = 0; i < 4096; i++) ebs.set(i & 15, i >> 8 & 15, i >> 4 & 15, blocks[i]);
            NBTTagCompound section = write(ebs, true);
            assertEquals(what, !ebs.isWide(), section.hasKey("Palette"));
            if (ebs.isWide()) assertEquals(what + ": the highest number is 1,048,574", 20, section.getByte("Bits"));

            ExtendedBlockStorage back = read(section, true, 2);
            for (int i = 0; i < 4096; i++) assertSame(what + " block " + i, blocks[i], back.get(i & 15, i >> 8 & 15, i >> 4 & 15));
            assertSameCube(what, ebs, back, true);
            assertEquals(what, ebs.isWide(), ((CubeSection) back).isWide());
            assertEquals(what, section, write(back, true));
        }
    }

    @Test public void numbersSavedInAnyBitsAreRead() {
        // as the game's container saved them, in the bits the count of states gave it, and in too few bits to be
        // held as numbers, which are then set block by block
        for (int bits : new int[] {13, 16, 8}) {
            BitArray values = new BitArray(bits, 4096);
            IBlockState[] blocks = new IBlockState[4096];
            for (int i = 0; i < 4096; i++) {
                IBlockState state = allStates.get(i % 700);
                if (id(state) >= 1 << bits) state = Blocks.AIR.getDefaultState();
                blocks[i] = state;
                values.setAt(i, id(state));
            }
            NBTTagCompound section = section(new int[4096]);
            section.removeTag("Palette");
            section.setByte("Bits", (byte) bits);
            section.setLongArray("BlockStates", values.getBackingLongArray());
            ExtendedBlockStorage back = read(section, true, 2);
            for (int i = 0; i < 4096; i++) assertSame("bits " + bits + " block " + i, blocks[i], back.get(i & 15, i >> 8 & 15, i >> 4 & 15));
            if (bits >= 9) assertArrayEquals(values.getBackingLongArray(), reflective(back.getData()).storage().getBackingLongArray());
        }
    }

    @Test public void emptyCubeRoundTrips() {
        ExtendedBlockStorage ebs = new ExtendedBlockStorage(0, true);
        ExtendedBlockStorage back = read(write(ebs, true), true, 2);
        assertSameCube("empty", ebs, back, true);
        assertTrue(back.isEmpty());
    }

    @Test public void writtenSectionSharesNothingWithTheCube() {
        ExtendedBlockStorage ebs = storage(true, 7, 5);
        NBTTagCompound section = write(ebs, true);
        NBTTagCompound before = section.copy();
        ebs.set(0, 0, 0, ebs.get(0, 0, 0) == Blocks.STONE.getDefaultState() ? Blocks.DIRT.getDefaultState() : Blocks.STONE.getDefaultState());
        ebs.setBlockLight(0, 0, 0, (ebs.getBlockLight(0, 0, 0) + 1) & 15);
        ebs.setSkyLight(0, 0, 0, (ebs.getSkyLight(0, 0, 0) + 1) & 15);
        assertEquals(before, section);
        assertNotSame(reflective(ebs.getData()).storage().getBackingLongArray(), section.getLongArray("BlockStates"));
    }

    @Test public void formatOneSectionsReadTheSame() {
        for (int distinct : new int[] {1, 3, 40, 1000}) {
            for (boolean skyLight : new boolean[] {true, false}) {
                ExtendedBlockStorage ebs = storage(skyLight, distinct, distinct);
                assertSameCube("distinct " + distinct, ebs, read(formatOne(ebs, skyLight, TestCubeSectionCodec::id), skyLight, 1), skyLight);
            }
        }
    }

    @Test public void formatOneWideIdsDecode() {
        Map<IBlockState, Integer> wide = new IdentityHashMap<>();
        for (int i = 0; i < allStates.size(); i++) wide.putIfAbsent(allStates.get(i), 70_000 + i * 4_099 % 900_000);
        ToIntFunction<IBlockState> ids = state -> wide.getOrDefault(state, -1);
        ExtendedBlockStorage ebs = storage(true, 3, 300);
        NBTTagCompound section = formatOne(ebs, true, ids);
        assertTrue(section.hasKey("Add") && section.hasKey("Add2"));
        int[] read = CubeBlockData.readIds(section);
        for (int i = 0; i < 4096; i++) {
            assertEquals("block " + i, ids.applyAsInt(ebs.getData().get(i & 15, i >> 8 & 15, i >> 4 & 15)), read[i]);
        }
    }

    @Test public void idsRoundTripThroughCubeBlockData() {
        Random random = new Random(11);
        for (int distinct : new int[] {1, 16, 17, 256, 257, 4096}) {
            int[] choices = new int[distinct];
            for (int i = 0; i < distinct; i++) choices[i] = i == 0 ? -1 : random.nextInt(2_000_000);
            int[] ids = new int[4096];
            for (int i = 0; i < 4096; i++) ids[i] = choices[i < distinct ? i : random.nextInt(distinct)];
            NBTTagCompound section = new NBTTagCompound();
            section.setByteArray("Blocks", new byte[4096]);
            section.setByteArray("BlockLight", new byte[] {1, 2, 3});
            CubeBlockData.writeIds(section, ids);
            assertArrayEquals("distinct " + distinct, ids, CubeBlockData.readIds(section));
            assertFalse(section.hasKey("Blocks"));
            assertArrayEquals(new byte[] {1, 2, 3}, section.getByteArray("BlockLight"));
        }
    }

    @Test public void unknownIdsReadAsAir() {
        int[] ids = new int[4096];
        for (int i = 0; i < 4096; i++) ids[i] = i % 3 == 0 ? 0xFFFFF : i % 3 == 1 ? -1 : id(Blocks.STONE.getDefaultState());
        ExtendedBlockStorage ebs = read(section(ids), true, 2);
        for (int i = 0; i < 4096; i++) {
            IBlockState expected = i % 3 == 2 ? Blocks.STONE.getDefaultState() : Blocks.AIR.getDefaultState();
            assertSame("block " + i, expected, ebs.get(i & 15, i >> 8 & 15, i >> 4 & 15));
        }
    }

    @Test public void palettesTheContainerCannotTakeReadBlockByBlock() {
        int stone = id(Blocks.STONE.getDefaultState()), dirt = id(Blocks.DIRT.getDefaultState()), air = id(Blocks.AIR.getDefaultState());
        // a duplicate entry, a palette not starting with air, and a palette too wide for the game's own
        int[][] palettes = {{air, stone, stone, dirt}, {stone, air, dirt}, new int[300]};
        for (int i = 0; i < 300; i++) palettes[2][i] = i < 3 ? new int[] {air, stone, dirt}[i] : id(allStates.get(i));
        for (int[] palette : palettes) {
            int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(palette.length - 1));
            BitArray values = new BitArray(bits, 4096);
            for (int i = 0; i < 4096; i++) values.setAt(i, i % palette.length);
            NBTTagCompound section = section(new int[4096]);
            section.setIntArray("Palette", palette);
            section.setByte("Bits", (byte) bits);
            section.setLongArray("BlockStates", values.getBackingLongArray());
            ExtendedBlockStorage ebs = read(section, true, 2);
            for (int i = 0; i < 4096; i++) {
                assertSame("palette " + palette.length + " block " + i,
                        Block.BLOCK_STATE_IDS.getByValue(palette[i % palette.length]), ebs.get(i & 15, i >> 8 & 15, i >> 4 & 15));
            }
        }
    }

    @Test public void nullPaletteEntriesAreSavedAsAir() {
        // the container takes null as a palette entry, and reads it as air: between entries, last, and in a hash map palette
        for (int others : new int[] {1, 30}) {
            for (boolean last : new boolean[] {false, true}) {
                ExtendedBlockStorage ebs = new ExtendedBlockStorage(0, true);
                if (!last) ebs.getData().set(0, 0, 0, null);
                for (int i = 1; i < 4096; i++) ebs.set(i & 15, i >> 8 & 15, i >> 4 & 15, allStates.get(1 + i % others));
                if (last) ebs.getData().set(0, 0, 0, null);
                NBTTagCompound section = write(ebs, true);
                assertEquals(reflective(ebs.getData()).paletteSize(), section.getIntArray("Palette").length);
                assertSameCube("others " + others + " last " + last, ebs, read(section, true, 2), true);
            }
        }
    }

    @Test public void damagedSectionsAreRefused() {
        int stone = id(Blocks.STONE.getDefaultState());
        int[] ids = new int[4096];
        ids[5] = stone;

        NBTTagCompound shortStates = section(ids);
        shortStates.setLongArray("BlockStates", new long[10]);
        assertRefused("short block states", shortStates, 2);

        NBTTagCompound pastPalette = section(ids);
        BitArray values = new BitArray(4, 4096);
        values.setAt(9, 7);
        pastPalette.setLongArray("BlockStates", values.getBackingLongArray());
        assertRefused("index past the palette", pastPalette, 2);

        NBTTagCompound noStates = section(ids);
        CubeBlockData.clear(noStates);
        assertRefused("no block states", noStates, 2);

        NBTTagCompound shortLegacy = section(ids);
        CubeBlockData.clear(shortLegacy);
        shortLegacy.setByteArray("Blocks", new byte[100]);
        shortLegacy.setByteArray("Data", new byte[2048]);
        assertRefused("short format 1 blocks", shortLegacy, 1);
    }

    private static void assertRefused(String what, NBTTagCompound section, int format) {
        try {
            read(section, true, format);
            fail(what + " was read");
        } catch (IllegalArgumentException expected) {
            // refused
        }
    }
}
