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

import io.github.opencubicchunks.cubicchunks.core.asm.mixin.core.common.IBlockStateContainer;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.core.common.IBlockStatePaletteHashMap;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.core.common.IExtendedBlockStorage;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.network.PacketBuffer;
import net.minecraft.util.IntIdentityHashBiMap;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.BlockStatePaletteHashMap;
import net.minecraft.world.chunk.BlockStatePaletteLinear;
import net.minecraft.world.chunk.IBlockStatePalette;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.common.property.IExtendedBlockState;

import javax.annotation.Nullable;

/**
 * The blocks and light of a cube: the game's section, with blocks past a palette of 256 states held in Cubature's
 * own {@link CubeBlockStates} and not in the game's container, which cannot hold every state number there
 * (see {@link CubeBlockStates}).
 *
 * <p>Up to 256 states the blocks are in the game's container, palette and all, exactly as the game holds them: no
 * state number is packed there, so any number fits. The set that would fill the palette past 256 moves the blocks
 * to a {@link CubeBlockStates} first, and from then on {@link #get}, {@link #set} and {@link #getData} are that
 * container's. The game's own container is left empty, at its smallest.
 *
 * <p>Cubature makes this section wherever it makes a cube's storage. The game makes its own section when a block or
 * light is first set in a cube that had none; the cube takes that one over into a section of this class once the
 * block is written ({@link #adopt}).
 */
public class CubeSection extends ExtendedBlockStorage {
    /**
     * Whether the core Mixins' accessors are applied, as they always are where the game runs. Outside the game (in
     * unit tests of other parts) a section is then the game's, unless a test gives it another way in.
     */
    private static final boolean ACCESSORS = IExtendedBlockStorage.class.isAssignableFrom(ExtendedBlockStorage.class);
    private static final int BLOCKS = 4096;

    /** The blocks as state numbers, once they have left the game's palettes; null while the game's container has them. */
    @Nullable private CubeBlockStates wide;

    public CubeSection(int minBlockY, boolean skyLight) {
        super(minBlockY, skyLight);
    }

    /**
     * A section of this class with another section's blocks and light. The light arrays are the other section's
     * own, so light set through either reaches both; the other section is to be dropped.
     */
    public static CubeSection adopt(ExtendedBlockStorage other) {
        NibbleArray sky = other.getSkyLight();
        CubeSection section = new CubeSection(other.getYLocation(), sky != null);
        IBlockState air = Blocks.AIR.getDefaultState();
        for (int i = 0; i < BLOCKS; i++) {
            IBlockState state = other.get(i & 15, i >> 8, i >> 4 & 15);
            if (state != air) {
                section.set(i & 15, i >> 8, i >> 4 & 15, state);
            }
        }
        section.setBlockLight(other.getBlockLight());
        if (sky != null) {
            section.setSkyLight(sky);
        }
        return section;
    }

    @Override
    public IBlockState get(int x, int y, int z) {
        CubeBlockStates wide = this.wide;
        return wide == null ? super.get(x, y, z) : wide.get(x, y, z);
    }

    @Override
    public BlockStateContainer getData() {
        CubeBlockStates wide = this.wide;
        return wide == null ? super.getData() : wide;
    }

    /** Whether the blocks have left the game's palettes and are held as state numbers. */
    public boolean isWide() {
        return this.wide != null;
    }

    @Override
    public void set(int x, int y, int z, IBlockState state) {
        if (state instanceof IExtendedBlockState) {
            state = ((IExtendedBlockState) state).getClean();
        }
        CubeBlockStates wide = this.wide;
        if (wide == null) {
            if (!leavesPalette(super.getData(), state)) {
                super.set(x, y, z, state);
                return;
            }
            wide = widen(CubeBlockStates.number(state));
        }
        Block was = wide.get(x, y, z).getBlock();
        Block now = state.getBlock();
        int blocks = 0;
        int ticking = 0;
        if (was != Blocks.AIR) {
            blocks--;
            if (was.getTickRandomly()) {
                ticking--;
            }
        }
        if (now != Blocks.AIR) {
            blocks++;
            if (now.getTickRandomly()) {
                ticking++;
            }
        }
        wide.set(x, y, z, state);
        if (blocks != 0 || ticking != 0) {
            addCounts(blocks, ticking);
        }
    }

    /** Moves the blocks out of the game's container into one wide enough for them and for one more number. */
    private CubeBlockStates widen(int incoming) {
        BlockStateContainer narrow = super.getData();
        int[] numbers = new int[BLOCKS];
        int highest = incoming;
        IBlockState last = null;
        int number = 0;
        for (int i = 0; i < BLOCKS; i++) {
            IBlockState state = narrow.get(i & 15, i >> 8, i >> 4 & 15);
            if (state != last) {
                last = state;
                number = CubeBlockStates.number(state);
                highest = Math.max(highest, number);
            }
            numbers[i] = number;
        }
        CubeBlockStates wide = new CubeBlockStates(CubeBlockStates.bitsFor(highest));
        wide.fill(numbers);
        this.wide = wide;
        empty(narrow);
        return wide;
    }

    /**
     * Takes saved blocks that are state numbers of this many bits, packed as a {@code BitArray} packs them; false,
     * with the section unchanged, if they are not that many longs or the bits are fewer than a container of numbers
     * has. The counts are not set: {@link #recalculateRefCounts} is for the caller.
     */
    public boolean takeNumbers(int bits, long[] packed) {
        if (bits < CubeBlockStates.MIN_BITS || bits > CubeBlockStates.MAX_BITS) {
            return false;
        }
        CubeBlockStates wide = new CubeBlockStates(bits);
        if (!wide.take(packed)) {
            return false;
        }
        this.wide = wide;
        empty(super.getData());
        return true;
    }

    /**
     * Reads the blocks as a section's container writes them, a palette or state numbers. The counts are not set:
     * {@link #recalculateRefCounts} is for the caller.
     */
    public void readBlocks(PacketBuffer buf) {
        int bits = buf.getByte(buf.readerIndex());
        if (bits < CubeBlockStates.MIN_BITS) {
            this.wide = null;
            super.getData().read(buf);
            return;
        }
        CubeBlockStates wide = this.wide;
        if (wide == null) {
            wide = new CubeBlockStates(bits);
            this.wide = wide;
            empty(super.getData());
        }
        wide.read(buf);
    }

    /** Skips the blocks of a section that is not to be read. */
    public static void skipBlocks(PacketBuffer buf) {
        CubeBlockStates.skip(buf);
    }

    /**
     * Whether setting this state would take the game's container out of its palettes: its hash-map palette is full
     * at 256 states and this is none of them, or the container has left its palettes already (a caller set blocks
     * in the container itself).
     */
    private boolean leavesPalette(BlockStateContainer narrow, IBlockState state) {
        IBlockStatePalette palette = paletteOf(narrow);
        if (palette instanceof BlockStatePaletteHashMap) {
            IntIdentityHashBiMap<IBlockState> states = statesOf((BlockStatePaletteHashMap) palette);
            return states.size() >= 256 && states.getId(state) == -1;
        }
        return palette != null && !(palette instanceof BlockStatePaletteLinear);
    }

    // What follows reaches inside the game's section and container. Where the game runs, the core Mixins'
    // accessors do it; a unit test, which runs without Mixin, overrides these.

    /** The container's palette; null outside the game, where the section then stays the game's. */
    @Nullable
    protected IBlockStatePalette paletteOf(BlockStateContainer narrow) {
        return ACCESSORS ? ((IBlockStateContainer) narrow).getPalette() : null;
    }

    /** The states a hash-map palette holds. */
    protected IntIdentityHashBiMap<IBlockState> statesOf(BlockStatePaletteHashMap palette) {
        return ((IBlockStatePaletteHashMap) palette).getStatePaletteMap();
    }

    /** Adds to the section's counts of blocks and of randomly ticking blocks. */
    protected void addCounts(int blocks, int ticking) {
        if (!ACCESSORS) {
            recalculateRefCounts();
            return;
        }
        IExtendedBlockStorage counts = (IExtendedBlockStorage) this;
        counts.setBlockRefCount(counts.getBlockRefCount() + blocks);
        counts.setTickRefCount(counts.getTickRefCount() + ticking);
    }

    /** Leaves the game's container, which no longer holds the blocks, empty and at its smallest. */
    protected void empty(BlockStateContainer narrow) {
        if (ACCESSORS) {
            ((IBlockStateContainer) narrow).invokeSetBits(4);
        }
    }
}
