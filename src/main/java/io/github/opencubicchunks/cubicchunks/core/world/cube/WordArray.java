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

import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.network.PacketBuffer;
import net.minecraftforge.common.util.Constants;

import java.util.Arrays;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

/**
 * A cube's 4,096 block words, palette-compressed. Index {@code y << 8 | z << 4 | x}.
 *
 * <p>Widths 0, 1, 2, 4, 8 and 16 index a palette: at 0 every word is the palette's one entry and no data is kept.
 * At 16 bits the palette holds at most {@link #MOST_AT_16} words, so the form stays under the 16 KiB of the words
 * themselves; past it the width is 32 and the data holds the words. {@link #compacted} gives the smallest form, and is
 * what is saved and sent.
 *
 * <p>Setting words only widens. 16 bits is a form for reading (a cube loaded or received); the first word set in it
 * makes it 32 bits, as a palette that long would need a lookup index larger than the words. Below that, a palette
 * longer than 16 words gets a lookup index on the first set, never before, so a cube only read carries none.
 *
 * <p>A cube whose words are all zero keeps none of this: {@link Cube} drops the array when {@link #allZero} holds.
 * One thread at a time; the server thread for a cube of a server world, the client thread for a client cube.
 */
@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public final class WordArray {

    public static final int SIZE = 4096;
    /** The largest palette kept at 16 bits: 8 KiB of indices and 4 KiB of palette, three quarters of the words direct. */
    public static final int MOST_AT_16 = 1024;
    /** Palettes this long or shorter are searched in order; longer ones through {@link #index}. */
    private static final int SCANNED = 16;

    private int bits;
    /** At widths below 32: the words the data indexes, {@code paletteSize} of them in use. */
    @Nullable private int[] palette;
    private int paletteSize;
    /** The packed indices, or at 32 bits the words; null at width 0. */
    @Nullable private long[] data;
    /** Open-addressed palette slots plus one, by word hash, for palettes longer than {@link #SCANNED}. */
    @Nullable private int[] index;
    private int nonZero;

    /** Every word zero. */
    public WordArray() {
        this.bits = 0;
        this.palette = new int[] {0};
        this.paletteSize = 1;
    }

    private WordArray(int bits, @Nullable int[] palette, int paletteSize, @Nullable long[] data) {
        this.bits = bits;
        this.palette = palette;
        this.paletteSize = paletteSize;
        this.data = data;
        int count = 0;
        for (int i = 0; i < SIZE; i++) {
            if (get(i) != 0) {
                count++;
            }
        }
        this.nonZero = count;
    }

    /** The words of an array of 4,096, in their smallest form. */
    public static WordArray of(int[] words) {
        if (words.length != SIZE) {
            throw new IllegalArgumentException("A cube has 4096 words, not " + words.length);
        }
        return pack(words);
    }

    public static int index(int x, int y, int z) {
        return y << 8 | z << 4 | x;
    }

    public int bits() {
        return bits;
    }

    public boolean allZero() {
        return nonZero == 0;
    }

    public int get(int i) {
        switch (bits) {
            case 0:
                return palette[0];
            case 32:
                return (int) (data[i >> 1] >>> ((i & 1) << 5));
            default:
                int bit = i * bits;
                return palette[(int) (data[bit >> 6] >>> (bit & 63)) & ((1 << bits) - 1)];
        }
    }

    /** Sets a word; returns the word it replaced. */
    public int set(int i, int word) {
        int old = get(i);
        if (old == word) {
            return old;
        }
        if (bits == 16) {
            adopt(direct(toArray()));
        }
        nonZero += (word != 0 ? 1 : 0) - (old != 0 ? 1 : 0);
        if (bits == 32) {
            int shift = (i & 1) << 5;
            data[i >> 1] = data[i >> 1] & ~(0xFFFFFFFFL << shift) | (word & 0xFFFFFFFFL) << shift;
            return old;
        }
        int slot = slotOf(word);
        if (slot < 0) {
            if (paletteSize == capacity()) {
                // Full: drop the words no position holds any more before making the array wider.
                int[] all = toArray();
                all[i] = word;
                WordArray fresh = pack(all, bits);
                adopt(fresh.bits == 16 ? direct(all) : fresh);
                return old;
            }
            slot = add(word);
        }
        write(i, slot);
        return old;
    }

    /** Takes the words that are not zero by their index. */
    @FunctionalInterface
    public interface NonZero {
        void accept(int index, int word);
    }

    /** Calls the action for each word that is not zero, by rising index; nothing when all are zero. */
    public void forEachNonZero(NonZero action) {
        if (nonZero == 0) {
            return;
        }
        switch (bits) {
            case 0: {
                int word = palette[0];
                for (int i = 0; i < SIZE; i++) {
                    action.accept(i, word);
                }
                return;
            }
            case 32:
                for (int i = 0; i < SIZE; i++) {
                    int word = (int) (data[i >> 1] >>> ((i & 1) << 5));
                    if (word != 0) {
                        action.accept(i, word);
                    }
                }
                return;
            default:
                int[] p = palette;
                long[] d = data;
                int b = bits;
                int mask = (1 << b) - 1;
                for (int i = 0; i < SIZE; i++) {
                    int bit = i * b;
                    int word = p[(int) (d[bit >> 6] >>> (bit & 63)) & mask];
                    if (word != 0) {
                        action.accept(i, word);
                    }
                }
        }
    }

    /** The words as an array of 4,096. */
    public int[] toArray() {
        int[] out = new int[SIZE];
        for (int i = 0; i < SIZE; i++) {
            out[i] = get(i);
        }
        return out;
    }

    /** A copy in its smallest form; it shares nothing with this array. */
    public WordArray compacted() {
        return pack(toArray());
    }

    /** Bytes of the arrays this holds, computed from their lengths with 16 bytes a header: palette, data, index. */
    public long footprint() {
        long bytes = 16 + 4 * 4 + 8 * 3; // the object, its four ints, its three references
        if (palette != null) bytes += 16 + 4L * palette.length;
        if (data != null) bytes += 16 + 8L * data.length;
        if (index != null) bytes += 16 + 4L * index.length;
        return bytes;
    }

    // Saves and packets.

    /** The {@code Words} compound of a save: B the width, P the palette (none at 32), D the data (none at 0). */
    public NBTTagCompound toNbt() {
        return nbtOf(compacted());
    }

    /**
     * As {@link #toNbt}, and this array takes the smallest form too when that is smaller than its own, so that a cube
     * whose words grew wide and then went back to a few values narrows again at its next save. Not to 16 bits, which
     * the next set would widen straight back to 32. The compound shares nothing with this array, so it may be written
     * on another thread. On the cube's own thread.
     */
    public NBTTagCompound toNbtCompacting() {
        WordArray small = compacted();
        NBTTagCompound nbt = nbtOf(small);
        if (small.bits != 16 && small.footprint() < footprint()) {
            adopt(small);
        }
        return nbt;
    }

    private static NBTTagCompound nbtOf(WordArray small) {
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setByte("B", (byte) small.bits);
        if (small.bits != 32) {
            nbt.setIntArray("P", Arrays.copyOf(small.palette, small.paletteSize));
        }
        if (small.data != null) {
            nbt.setLongArray("D", small.data.clone());
        }
        return nbt;
    }

    public static WordArray fromNbt(NBTTagCompound nbt) {
        int bits = nbt.getByte("B");
        checkBits(bits);
        int[] palette = bits == 32 ? null : nbt.getIntArray("P").clone();
        long[] data = bits == 0 ? null : nbt.hasKey("D", Constants.NBT.TAG_LONG_ARRAY) ? nbt.getLongArray("D").clone() : new long[0];
        return checked(bits, palette, data);
    }

    /** Writes the smallest form: width, palette length and palette as varints and ints, then the data. */
    public void write(PacketBuffer out) {
        WordArray small = compacted();
        out.writeByte(small.bits);
        if (small.bits != 32) {
            out.writeVarInt(small.paletteSize);
            for (int p = 0; p < small.paletteSize; p++) {
                out.writeInt(small.palette[p]);
            }
        }
        if (small.data != null) {
            for (long l : small.data) {
                out.writeLong(l);
            }
        }
    }

    /** The bytes {@link #write} writes. */
    public int encodedSize() {
        WordArray small = compacted();
        int size = 1;
        if (small.bits != 32) {
            size += PacketBuffer.getVarIntSize(small.paletteSize) + 4 * small.paletteSize;
        }
        return size + (small.data == null ? 0 : 8 * small.data.length);
    }

    public static WordArray read(PacketBuffer in) {
        int bits = in.readUnsignedByte();
        checkBits(bits);
        int[] palette = null;
        if (bits != 32) {
            int size = in.readVarInt();
            if (size < 1 || size > (bits == 0 ? 1 : 1 << bits) || size > SIZE) {
                throw new IllegalArgumentException("A palette of " + size + " words at " + bits + " bits");
            }
            palette = new int[size];
            for (int p = 0; p < size; p++) {
                palette[p] = in.readInt();
            }
        }
        long[] data = null;
        if (bits != 0) {
            data = new long[SIZE * bits / 64];
            for (int l = 0; l < data.length; l++) {
                data[l] = in.readLong();
            }
        }
        return checked(bits, palette, data);
    }

    // Packing.

    private static void checkBits(int bits) {
        if (bits != 0 && bits != 1 && bits != 2 && bits != 4 && bits != 8 && bits != 16 && bits != 32) {
            throw new IllegalArgumentException("Words cannot be " + bits + " bits wide");
        }
    }

    private static WordArray checked(int bits, @Nullable int[] palette, @Nullable long[] data) {
        int longs = SIZE * bits / 64;
        if ((bits == 0 ? data != null : data == null || data.length != longs)) {
            throw new IllegalArgumentException("Words at " + bits + " bits need " + longs + " longs");
        }
        if (bits != 32) {
            if (palette == null || palette.length < 1 || bits != 0 && palette.length > 1 << bits || palette.length > SIZE) {
                throw new IllegalArgumentException("Words at " + bits + " bits with a palette of "
                        + (palette == null ? 0 : palette.length));
            }
            if (bits != 0) {
                int mask = (1 << bits) - 1;
                for (int i = 0; i < SIZE; i++) {
                    int bit = i * bits;
                    if (((int) (data[bit >> 6] >>> (bit & 63)) & mask) >= palette.length) {
                        throw new IllegalArgumentException("A word indexes past its palette at " + i);
                    }
                }
            }
        }
        return new WordArray(bits, palette, palette == null ? 0 : palette.length, data);
    }

    /** The smallest form of these words. */
    static WordArray pack(int[] words) {
        return pack(words, 0);
    }

    /** The smallest form at least {@code atLeast} bits wide. */
    private static WordArray pack(int[] words, int atLeast) {
        int[] palette = new int[16];
        int size = 0;
        IntSlots slots = new IntSlots();
        int[] slotOf = new int[SIZE];
        for (int i = 0; i < SIZE; i++) {
            int w = words[i];
            int slot = slots.get(w);
            if (slot < 0) {
                if (size == palette.length) {
                    palette = Arrays.copyOf(palette, size * 2);
                }
                slot = size;
                palette[size++] = w;
                slots.put(w, slot);
            }
            slotOf[i] = slot;
        }
        int bits = widthFor(size);
        bits = Math.max(bits, atLeast);
        if (bits == 16 && size > MOST_AT_16) {
            bits = 32;
        }
        if (bits == 32) {
            return direct(words);
        }
        int[] kept = new int[Math.max(1, bits == 0 ? 1 : Math.min(1 << bits, Math.max(size, 4)))];
        System.arraycopy(palette, 0, kept, 0, size);
        long[] data = bits == 0 ? null : new long[SIZE * bits / 64];
        if (data != null) {
            for (int i = 0; i < SIZE; i++) {
                int bit = i * bits;
                data[bit >> 6] |= (long) slotOf[i] << (bit & 63);
            }
        }
        return new WordArray(bits, kept, size, data);
    }

    /** The words at 32 bits, no palette. */
    private static WordArray direct(int[] words) {
        long[] data = new long[SIZE / 2];
        for (int i = 0; i < SIZE; i++) {
            data[i >> 1] |= (words[i] & 0xFFFFFFFFL) << ((i & 1) << 5);
        }
        return new WordArray(32, null, 0, data);
    }

    /** The narrowest width whose palette holds this many words. */
    static int widthFor(int distinct) {
        if (distinct <= 1) return 0;
        if (distinct <= 2) return 1;
        if (distinct <= 4) return 2;
        if (distinct <= 16) return 4;
        if (distinct <= 256) return 8;
        if (distinct <= MOST_AT_16) return 16;
        return 32;
    }

    /** The most words the palette holds at this width. */
    private int capacity() {
        return bits == 16 ? MOST_AT_16 : 1 << bits;
    }

    private void adopt(WordArray other) {
        this.bits = other.bits;
        this.palette = other.palette;
        this.paletteSize = other.paletteSize;
        this.data = other.data;
        this.index = other.index;
        this.nonZero = other.nonZero;
    }

    private void write(int i, int slot) {
        int bit = i * bits;
        long mask = ((1L << bits) - 1) << (bit & 63);
        data[bit >> 6] = data[bit >> 6] & ~mask | ((long) slot << (bit & 63)) & mask;
    }

    private int slotOf(int word) {
        if (paletteSize <= SCANNED) {
            for (int p = 0; p < paletteSize; p++) {
                if (palette[p] == word) {
                    return p;
                }
            }
            return -1;
        }
        if (index == null) {
            rebuildIndex();
        }
        int m = index.length - 1;
        for (int h = mix(word) & m; ; h = h + 1 & m) {
            int s = index[h];
            if (s == 0) {
                return -1;
            }
            if (palette[s - 1] == word) {
                return s - 1;
            }
        }
    }

    private int add(int word) {
        if (paletteSize == palette.length) {
            palette = Arrays.copyOf(palette, Math.min(palette.length * 2, capacity()));
        }
        int slot = paletteSize++;
        palette[slot] = word;
        if (paletteSize > SCANNED) {
            if (index == null || paletteSize * 2 > index.length) {
                rebuildIndex();
            } else {
                insert(word, slot);
            }
        }
        return slot;
    }

    private void rebuildIndex() {
        int cap = Integer.highestOneBit(Math.max(paletteSize, 16) * 2 - 1) << 1; // at most half full
        index = new int[cap];
        for (int p = 0; p < paletteSize; p++) {
            insert(palette[p], p);
        }
    }

    private void insert(int word, int slot) {
        int m = index.length - 1;
        int h = mix(word) & m;
        while (index[h] != 0) {
            h = h + 1 & m;
        }
        index[h] = slot + 1;
    }

    private static int mix(int word) {
        int h = word * 0x9E3779B9;
        return h ^ h >>> 16;
    }

    /** A small open-addressed map of word to slot, for packing. */
    private static final class IntSlots {
        private int[] keys = new int[64];
        private int[] values = new int[64];
        private boolean[] used = new boolean[64];
        private int size;

        int get(int key) {
            int m = keys.length - 1;
            for (int h = mix(key) & m; used[h]; h = h + 1 & m) {
                if (keys[h] == key) {
                    return values[h];
                }
            }
            return -1;
        }

        void put(int key, int value) {
            if ((size + 1) * 2 > keys.length) {
                int[] k = keys;
                int[] v = values;
                boolean[] u = used;
                keys = new int[k.length * 2];
                values = new int[k.length * 2];
                used = new boolean[k.length * 2];
                size = 0;
                for (int i = 0; i < k.length; i++) {
                    if (u[i]) {
                        put(k[i], v[i]);
                    }
                }
            }
            int m = keys.length - 1;
            int h = mix(key) & m;
            while (used[h]) {
                h = h + 1 & m;
            }
            used[h] = true;
            keys[h] = key;
            values[h] = value;
            size++;
        }
    }
}
