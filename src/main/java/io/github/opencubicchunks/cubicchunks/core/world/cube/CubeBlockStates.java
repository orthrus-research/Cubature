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

import io.netty.buffer.ByteBuf;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.network.PacketBuffer;
import net.minecraft.util.BitArray;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.BlockStatePaletteRegistry;
import net.minecraft.world.chunk.IBlockStatePalette;

/**
 * A cube's blocks once they have left the game's palettes: each block's state number ({@code Block.BLOCK_STATE_IDS})
 * packed in as many bits as the highest number held needs, and widened when a higher number arrives.
 *
 * <p>The game's own container, past a palette of 256 states, packs state numbers in as many bits as the count of
 * registered states needs. A state's number is its block's id times 16 plus its metadata, so where blocks have few
 * states each the highest number needs more bits than the count does, and the game's container then refuses the
 * number. With block ids up to 65,535 a number takes up to 20 bits. This container sizes itself by the numbers it
 * holds instead, so it is never narrower than its blocks need and no wider than the game's would be where the game's
 * is wide enough.
 *
 * <p>It is a {@link BlockStateContainer}, with the registry palette and a {@link BitArray} in the fields the game
 * reads, so everything that reads a container reads this one. On the wire and in a save it has the game's shape for
 * this mode: the bits, an empty palette, and the packed values.
 */
public final class CubeBlockStates extends BlockStateContainer {
    /** A palette index takes up to 8 bits, so on the wire more bits than that mean state numbers. */
    public static final int MIN_BITS = 9;
    public static final int MAX_BITS = 32;
    private static final int BLOCKS = 4096;
    private static final IBlockStatePalette NUMBERS = new BlockStatePaletteRegistry();

    private int bits;
    /** The highest number the storage takes. */
    private int limit;

    /** An empty container for numbers of this many bits; fewer than {@link #MIN_BITS} are held in that many. */
    CubeBlockStates(int bits) {
        if (bits > MAX_BITS) {
            throw new IllegalArgumentException("A block's state number has at most " + MAX_BITS + " bits, not " + bits);
        }
        this.palette = NUMBERS;
        resize(Math.max(MIN_BITS, bits));
    }

    /** A state's number as this container holds it: a state the registry does not know is held as air. */
    static int number(IBlockState state) {
        int number = Block.BLOCK_STATE_IDS.get(state);
        return number < 0 ? 0 : number;
    }

    /** The bits a container needs for numbers up to this one. */
    static int bitsFor(int highest) {
        return Math.max(MIN_BITS, 32 - Integer.numberOfLeadingZeros(highest));
    }

    private void resize(int bits) {
        this.bits = bits;
        this.limit = bits >= 31 ? Integer.MAX_VALUE : (1 << bits) - 1;
        this.storage = new BitArray(bits, BLOCKS);
    }

    /** How many bits a block takes. */
    public int bits() {
        return this.bits;
    }

    @Override
    protected void set(int index, IBlockState state) {
        int number = number(state);
        if (number > this.limit) {
            BitArray narrow = this.storage;
            resize(bitsFor(number));
            for (int i = 0; i < BLOCKS; i++) {
                this.storage.setAt(i, narrow.getAt(i));
            }
        }
        this.storage.setAt(index, number);
    }

    /** Sets every block's number at once, in the game's order ({@code y << 8 | z << 4 | x}). */
    void fill(int[] numbers) {
        for (int i = 0; i < BLOCKS; i++) {
            this.storage.setAt(i, numbers[i]);
        }
    }

    /** Takes packed values of this container's bits as its own; false if they are not that many longs. */
    boolean take(long[] packed) {
        long[] own = this.storage.getBackingLongArray();
        if (packed.length != own.length) {
            return false;
        }
        System.arraycopy(packed, 0, own, 0, own.length);
        return true;
    }

    /** The game calls this when a palette is full. This container has none, and answers with the state's number. */
    @Override
    public int onResize(int bits, IBlockState state) {
        return number(state);
    }

    @Override
    public void write(PacketBuffer buf) {
        buf.writeByte(this.bits);
        buf.writeVarInt(0); // the registry palette's entry count
        buf.writeLongArray(this.storage.getBackingLongArray());
    }

    /** Reads what {@link #write} wrote, or the game's container wrote in the same mode, at whatever bits it has. */
    @Override
    public void read(PacketBuffer buf) {
        int bits = buf.readByte();
        if (bits < MIN_BITS || bits > MAX_BITS) {
            throw new IllegalArgumentException("Blocks sent with " + bits + " bits each are not state numbers");
        }
        skipPalette(buf);
        if (bits != this.bits) {
            resize(bits);
        }
        long[] longs = this.storage.getBackingLongArray();
        int sent = buf.readVarInt();
        if (sent != longs.length) {
            throw new IllegalArgumentException("Blocks sent as " + sent + " longs for " + bits + " bits each");
        }
        for (int i = 0; i < longs.length; i++) {
            longs[i] = buf.readLong();
        }
    }

    @Override
    public int getSerializedSize() {
        int longs = this.storage.getBackingLongArray().length;
        return 1 + PacketBuffer.getVarIntSize(0) + PacketBuffer.getVarIntSize(longs) + longs * Long.BYTES;
    }

    /** Skips a container's blocks as either container writes them, palette or numbers, without building it. */
    static void skip(PacketBuffer buf) {
        buf.readByte();
        skipPalette(buf);
        int longs = buf.readVarInt();
        ((ByteBuf) buf).skipBytes(longs * Long.BYTES);
    }

    /** Every palette is written as its entry count and then each entry's state number; the registry's count is 0. */
    private static void skipPalette(PacketBuffer buf) {
        for (int entries = buf.readVarInt(); entries > 0; entries--) {
            buf.readVarInt();
        }
    }
}
