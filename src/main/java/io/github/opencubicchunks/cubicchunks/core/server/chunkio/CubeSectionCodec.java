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

import static io.github.opencubicchunks.cubicchunks.api.world.storage.CubeBlockData.BITS;
import static io.github.opencubicchunks.cubicchunks.api.world.storage.CubeBlockData.BLOCKS;
import static io.github.opencubicchunks.cubicchunks.api.world.storage.CubeBlockData.BLOCK_STATES;
import static io.github.opencubicchunks.cubicchunks.api.world.storage.CubeBlockData.PALETTE;

import io.github.opencubicchunks.cubicchunks.api.world.storage.CubeBlockData;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.core.common.IBlockStateContainer;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.core.common.IBlockStatePaletteHashMap;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.core.common.IBlockStatePaletteLinear;
import io.github.opencubicchunks.cubicchunks.core.world.cube.CubeSection;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.BitArray;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.BlockStatePaletteHashMap;
import net.minecraft.world.chunk.BlockStatePaletteLinear;
import net.minecraft.world.chunk.BlockStatePaletteRegistry;
import net.minecraft.world.chunk.IBlockStatePalette;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.common.util.Constants;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * A cube's blocks and light as its saved section. Cube format 2 ({@link CubeBlockData}) saves blocks as the game holds
 * them, so a vanilla container is saved by copying its palette's ids and its packed values, and read back by copying
 * them in: no block is looked up or set one at a time. A container whose palette or storage this does not know, and a
 * saved palette the container cannot take back index for index, go block by block instead, to the same result.
 *
 * <p>A section past a palette of 256 states is saved without a palette, as each block's state number in the bits its
 * container has, and read into a {@link CubeSection} at those same bits, whatever they are: the bits Cubature's
 * container chose, or the bits the game's container had in a cube saved before Cubature had its own.
 */
public final class CubeSectionCodec {
    /** The cube format this build writes, and the newest one it reads. */
    public static final int FORMAT = 2;
    static final String BLOCK_LIGHT = "BlockLight";
    static final String SKY_LIGHT = "SkyLight";
    private static final IBlockState AIR = Blocks.AIR.getDefaultState();
    private static final int AIR_ID = Block.BLOCK_STATE_IDS.get(AIR);

    private CubeSectionCodec() { }

    /** What the codec needs of a block state container beyond its public methods. */
    interface Access {
        IBlockStatePalette palette();

        BitArray storage();

        /** How many entries the palette holds, an entry set to null included; -1 if this does not know the palette. */
        int paletteSize();

        /** Gives the container an empty palette and storage for values of this many bits, as the game resizes it. */
        void setBits(int bits);
    }

    /** The game's container, through Cubature's accessor. */
    static Access access(BlockStateContainer states) {
        IBlockStateContainer container = (IBlockStateContainer) states;
        return new Access() {
            @Override public IBlockStatePalette palette() {
                return container.getPalette();
            }

            @Override public BitArray storage() {
                return container.getStorage();
            }

            @Override public int paletteSize() {
                IBlockStatePalette palette = container.getPalette();
                if (palette instanceof BlockStatePaletteLinear) return ((IBlockStatePaletteLinear) palette).getArraySize();
                if (palette instanceof BlockStatePaletteHashMap) return ((IBlockStatePaletteHashMap) palette).getStatePaletteMap().size();
                return -1;
            }

            @Override public void setBits(int bits) {
                container.invokeSetBits(bits);
            }
        };
    }

    /** The section of a cube's blocks and light. Nothing in it shares an array with the cube. */
    static NBTTagCompound write(ExtendedBlockStorage ebs, boolean skyLight) {
        return write(ebs, skyLight, CubeSectionCodec::access);
    }

    static NBTTagCompound write(ExtendedBlockStorage ebs, boolean skyLight, Function<BlockStateContainer, Access> access) {
        NBTTagCompound section = new NBTTagCompound();
        if (!copyContainer(access.apply(ebs.getData()), section)) CubeBlockData.writeIds(section, idsOf(ebs.getData()));
        section.setByteArray(BLOCK_LIGHT, ebs.getBlockLight().getData().clone());
        if (skyLight) section.setByteArray(SKY_LIGHT, ebs.getSkyLight().getData().clone());
        return section;
    }

    /** Copies a vanilla container's palette ids and packed values into the section; false if it is not one. */
    static boolean copyContainer(Access container, NBTTagCompound section) {
        IBlockStatePalette palette = container.palette();
        long[] longs = container.storage().getBackingLongArray();
        int bits = longs.length / 64; // a BitArray of 4096 values holds exactly 64 longs a bit
        if (bits < 1 || longs.length != bits * 64) return false;
        if (palette instanceof BlockStatePaletteLinear || palette instanceof BlockStatePaletteHashMap) {
            int size = container.paletteSize();
            if (size < 1 || size > 1 << bits) return false;
            int[] ids = new int[size];
            for (int i = 0; i < size; i++) {
                // an entry the container set to null reads as air, so it is saved as air
                IBlockState state = palette.getBlockState(i);
                ids[i] = state == null ? AIR_ID : Block.BLOCK_STATE_IDS.get(state);
            }
            section.setIntArray(PALETTE, ids);
        } else if (!(palette instanceof BlockStatePaletteRegistry)) {
            return false;
        }
        section.setByte(BITS, (byte) bits);
        section.setLongArray(BLOCK_STATES, longs.clone());
        return true;
    }

    /** Each block's state id, read block by block: for a container {@link #copyContainer} does not know. */
    static int[] idsOf(BlockStateContainer states) {
        Map<IBlockState, Integer> seen = new IdentityHashMap<>();
        int[] ids = new int[BLOCKS];
        for (int i = 0; i < BLOCKS; i++) {
            ids[i] = seen.computeIfAbsent(states.get(i & 15, i >> 8 & 15, i >> 4 & 15), Block.BLOCK_STATE_IDS::get);
        }
        return ids;
    }

    /**
     * The blocks and light of a saved section, in the cube format the cube was saved in. Throws if the section has no
     * blocks or they are malformed.
     */
    static ExtendedBlockStorage read(NBTTagCompound section, int minBlockY, boolean skyLight, int format) {
        return read(section, minBlockY, skyLight, format, CubeSectionCodec::access, CubeSection::new);
    }

    static ExtendedBlockStorage read(NBTTagCompound section, int minBlockY, boolean skyLight, int format,
            Function<BlockStateContainer, Access> access, BiFunction<Integer, Boolean, CubeSection> newSection) {
        CubeSection ebs = newSection.apply(minBlockY, skyLight);
        if (format >= 2) {
            if (!CubeBlockData.isPaletted(section)) throw new IllegalArgumentException("Cube section has no block states");
            if (!fillSection(section, ebs, access)) {
                ebs = newSection.apply(minBlockY, skyLight);
                setEach(ebs, CubeBlockData.readIds(section));
            }
        } else {
            setEach(ebs, CubeBlockData.readIds(section));
        }
        ebs.setBlockLight(new NibbleArray(section.getByteArray(BLOCK_LIGHT)));
        if (skyLight) ebs.setSkyLight(new NibbleArray(section.getByteArray(SKY_LIGHT)));
        ebs.recalculateRefCounts();
        return ebs;
    }

    /**
     * Fills a new section with the saved palette and packed values, or with the saved state numbers, by copying them
     * in; false, leaving the section to be discarded, if it cannot hold them as they were saved.
     */
    static boolean fillSection(NBTTagCompound section, CubeSection ebs, Function<BlockStateContainer, Access> access) {
        int bits = section.getByte(BITS);
        long[] longs = section.getLongArray(BLOCK_STATES);
        if (bits < 1 || longs.length != bits * 64) {
            throw new IllegalArgumentException("Malformed cube section: " + longs.length + " longs for " + bits + " bits a block");
        }
        if (!section.hasKey(PALETTE, Constants.NBT.TAG_INT_ARRAY)) {
            // values are state numbers: a section holds them in whatever bits they were saved in
            return ebs.takeNumbers(bits, longs);
        }
        int[] ids = section.getIntArray(PALETTE);
        // the game keeps a palette of 4 to 8 bits, and starts each with air at index 0
        if (bits < 4 || bits > 8 || ids.length == 0 || ids.length > 1 << bits) return false;
        Access container = access.apply(ebs.getData());
        container.setBits(bits);
        IBlockStatePalette palette = container.palette();
        if (!(palette instanceof BlockStatePaletteLinear || palette instanceof BlockStatePaletteHashMap)) return false;
        for (int i = 0; i < ids.length; i++) {
            IBlockState state = Block.BLOCK_STATE_IDS.getByValue(ids[i]);
            if (state == null || palette.idFor(state) != i) return false;
        }
        BitArray storage = container.storage();
        long[] target = storage.getBackingLongArray();
        if (target.length != longs.length) return false;
        System.arraycopy(longs, 0, target, 0, longs.length);
        // an index past the palette would read as air: a damaged section is refused, not read as missing blocks
        if (ids.length < 1 << bits) {
            for (int i = 0; i < BLOCKS; i++) {
                if (storage.getAt(i) >= ids.length) {
                    throw new IllegalArgumentException("Malformed cube section: palette index " + storage.getAt(i) + " of " + ids.length);
                }
            }
        }
        return true;
    }

    /**
     * Sets each block from its state id, through the section, so it leaves the game's palettes where it must; an id
     * no state has reads as air, as the game reads it.
     */
    private static void setEach(CubeSection ebs, int[] ids) {
        for (int i = 0; i < BLOCKS; i++) {
            IBlockState state = Block.BLOCK_STATE_IDS.getByValue(ids[i]);
            if (state != null && state != AIR) ebs.set(i & 15, i >> 8 & 15, i >> 4 & 15, state);
        }
    }
}
