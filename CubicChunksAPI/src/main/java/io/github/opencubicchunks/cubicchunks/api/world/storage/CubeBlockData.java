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
package io.github.opencubicchunks.cubicchunks.api.world.storage;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.BitArray;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraftforge.common.util.Constants;

import java.util.Arrays;

/**
 * The blocks of a saved cube's section, as the block state ids of its 4,096 blocks, whichever cube format saved it.
 * A block's index is {@code y << 8 | z << 4 | x} in the cube. For data fixers and tools that read or rewrite blocks in
 * saved cubes; the game reads and writes sections through faster paths that produce the same data.
 *
 * <p>Cube format 2 saves a section's blocks as the game holds them: {@value #PALETTE}, the block state id of each
 * palette entry in palette order (absent when the values are block state ids themselves), {@value #BITS}, the bits of
 * each block's value, and {@value #BLOCK_STATES}, the values packed as {@link BitArray} packs them, 64 longs per bit.
 * Cube format 1 saved {@value #LEGACY_BLOCKS}, {@value #LEGACY_DATA}, {@value #LEGACY_ADD} and {@value #LEGACY_ADD2}.
 * A state id of -1 stands for a state the registry did not know when the cube was saved.
 */
public final class CubeBlockData {
    public static final String PALETTE = "Palette";
    public static final String BITS = "Bits";
    public static final String BLOCK_STATES = "BlockStates";
    public static final String LEGACY_BLOCKS = "Blocks";
    public static final String LEGACY_DATA = "Data";
    public static final String LEGACY_ADD = "Add";
    public static final String LEGACY_ADD2 = "Add2";
    public static final int BLOCKS = 4096;

    private CubeBlockData() { }

    /** Whether the section holds its blocks in cube format 2. */
    public static boolean isPaletted(NBTTagCompound section) {
        return section.hasKey(BLOCK_STATES, Constants.NBT.TAG_LONG_ARRAY);
    }

    /** Whether the section holds blocks in either format. */
    public static boolean hasBlocks(NBTTagCompound section) {
        return isPaletted(section) || section.hasKey(LEGACY_BLOCKS, Constants.NBT.TAG_BYTE_ARRAY);
    }

    /** The block state id of each block of the section; throws if the section's block data is malformed. */
    public static int[] readIds(NBTTagCompound section) {
        return isPaletted(section) ? readPaletted(section) : readLegacy(section);
    }

    /**
     * Replaces the section's blocks with these block state ids, in cube format 2, and leaves its light and anything
     * else in it as it was.
     */
    public static void writeIds(NBTTagCompound section, int[] ids) {
        if (ids.length != BLOCKS) throw new IllegalArgumentException("A section has 4096 blocks, not " + ids.length);
        int[] palette = new int[16];
        int size = 0;
        int[] indices = new int[BLOCKS];
        // a section rarely has more than a few dozen ids: a linear search beats hashing until it grows
        for (int i = 0; i < BLOCKS; i++) {
            int id = ids[i], index = -1;
            for (int p = 0; p < size; p++) if (palette[p] == id) { index = p; break; }
            if (index < 0) {
                if (size == palette.length) palette = Arrays.copyOf(palette, size * 2);
                palette[index = size++] = id;
            }
            indices[i] = index;
        }
        int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(size - 1));
        BitArray packed = new BitArray(bits, BLOCKS);
        for (int i = 0; i < BLOCKS; i++) packed.setAt(i, indices[i]);
        clear(section);
        section.setIntArray(PALETTE, Arrays.copyOf(palette, size));
        section.setByte(BITS, (byte) bits);
        section.setLongArray(BLOCK_STATES, packed.getBackingLongArray());
    }

    /** Removes the section's blocks in either format. */
    public static void clear(NBTTagCompound section) {
        for (String key : new String[] {PALETTE, BITS, BLOCK_STATES, LEGACY_BLOCKS, LEGACY_DATA, LEGACY_ADD, LEGACY_ADD2}) {
            section.removeTag(key);
        }
    }

    /**
     * The section's packed values unpacked, one a block: palette indices, or block state ids when the section has no
     * palette. Throws if the bits and the packed longs disagree.
     */
    public static int[] readValues(NBTTagCompound section) {
        int bits = section.getByte(BITS);
        long[] longs = section.getLongArray(BLOCK_STATES);
        if (bits < 1 || bits > 32 || longs.length != bits * BLOCKS / 64) {
            throw new IllegalArgumentException("Malformed cube section: " + longs.length + " longs for " + bits + " bits a block");
        }
        BitArray packed = new BitArray(bits, BLOCKS);
        System.arraycopy(longs, 0, packed.getBackingLongArray(), 0, longs.length);
        int[] values = new int[BLOCKS];
        for (int i = 0; i < BLOCKS; i++) values[i] = packed.getAt(i);
        return values;
    }

    private static int[] readPaletted(NBTTagCompound section) {
        int[] values = readValues(section);
        if (!section.hasKey(PALETTE, Constants.NBT.TAG_INT_ARRAY)) return values;
        int[] palette = section.getIntArray(PALETTE);
        for (int i = 0; i < BLOCKS; i++) {
            if (values[i] >= palette.length) {
                throw new IllegalArgumentException("Malformed cube section: palette index " + values[i] + " of " + palette.length);
            }
            values[i] = palette[values[i]];
        }
        return values;
    }

    private static int[] readLegacy(NBTTagCompound section) {
        byte[] blocks = section.getByteArray(LEGACY_BLOCKS);
        byte[] data = section.getByteArray(LEGACY_DATA);
        if (blocks.length != BLOCKS || data.length != BLOCKS / 2) {
            throw new IllegalArgumentException("Malformed cube section: " + blocks.length + " block ids, " + data.length + " data bytes");
        }
        NibbleArray meta = new NibbleArray(data);
        NibbleArray add = section.hasKey(LEGACY_ADD, Constants.NBT.TAG_BYTE_ARRAY) ? new NibbleArray(section.getByteArray(LEGACY_ADD)) : null;
        NibbleArray add2 = section.hasKey(LEGACY_ADD2, Constants.NBT.TAG_BYTE_ARRAY) ? new NibbleArray(section.getByteArray(LEGACY_ADD2)) : null;
        int[] ids = new int[BLOCKS];
        for (int i = 0; i < BLOCKS; i++) {
            int high = (add == null ? 0 : add.getFromIndex(i)) | (add2 == null ? 0 : add2.getFromIndex(i) << 4);
            ids[i] = high << 12 | (blocks[i] & 0xFF) << 4 | meta.getFromIndex(i);
        }
        return ids;
    }
}
