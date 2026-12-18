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
package io.github.opencubicchunks.cubicchunks.api.farview;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;

import java.util.Objects;

/**
 * The edits under one far tile, reduced to the terrain preview's vocabulary of runs (docs/CHANGE-BUS.md, milestone 3).
 * For each cell of the tile and its apron that holds an edit, one or more spans, each a cube's 16 blocks from its
 * bottom, with the runs that fill the span bottom to top. A renderer replaces the preview's runs within each span and
 * keeps the preview's above and below it. A patch is complete for its tile at its version: a later patch of the same
 * tile holds every span an earlier one did.
 *
 * <p>Immutable, and safe to read from any thread.
 */
public final class FarPatch {

    /** Reads a patch: cells in order of {@link FarTiles#cell}, spans in each from the bottom, runs in each from the bottom. */
    public interface Reader {

        /** A span of cell (x, z), each -1 to {@link FarTiles#CELLS}, from {@code bottomY} up to {@code topYExclusive}. */
        void span(int cellX, int cellZ, int bottomY, int topYExclusive);

        /** The next run of the span, from {@code bottomY} up to {@code topYExclusive}. */
        void run(int bottomY, int topYExclusive, IBlockState state);
    }

    private final int dimension;
    private final int level;
    private final int tileX;
    private final int tileZ;
    private final long version;
    private final int cells;
    private final int[] data;

    @SuppressWarnings("deprecation")
    private static IBlockState state(int id) {
        IBlockState state = Block.BLOCK_STATE_IDS.getByValue(id);
        return state == null ? net.minecraft.init.Blocks.AIR.getDefaultState() : state;
    }

    /**
     * @param data the cells as written by the server: for each cell its index ({@link FarTiles#cell}) and its count of
     *             spans, for each span its cube Y and its count of runs, and each run as
     *             {@code stateId << 4 | (top - 1)}, its top within the cube, 1 to 16; the state id is the game's 20-bit
     *             state numbering, {@code Block.BLOCK_STATE_IDS}, as saves and block packets use
     */
    public FarPatch(int dimension, int level, int tileX, int tileZ, long version, int cells, int[] data) {
        if (level < 0 || level >= FarTiles.LEVELS) {
            throw new IllegalArgumentException("Level " + level);
        }
        this.dimension = dimension;
        this.level = level;
        this.tileX = tileX;
        this.tileZ = tileZ;
        this.version = version;
        this.cells = cells;
        this.data = Objects.requireNonNull(data, "data");
    }

    public int dimension() {
        return dimension;
    }

    public int level() {
        return level;
    }

    public int tileX() {
        return tileX;
    }

    public int tileZ() {
        return tileZ;
    }

    /** The highest edit version of the cubes the patch was reduced from; 0 for a tile with none. */
    public long version() {
        return version;
    }

    /** Cells that hold a span. */
    public int cells() {
        return cells;
    }

    /** The data as the server wrote it, for sending on; not to be changed. */
    public int[] data() {
        return data;
    }

    /** Hands every span and run to the reader. */
    public void read(Reader reader) {
        int at = 0;
        for (int c = 0; c < cells; c++) {
            int cell = data[at++];
            int spans = data[at++];
            int cellX = cell % FarTiles.SIDE - 1;
            int cellZ = cell / FarTiles.SIDE - 1;
            for (int s = 0; s < spans; s++) {
                int bottom = data[at++] << 4;
                int runs = data[at++];
                reader.span(cellX, cellZ, bottom, bottom + 16);
                int y = bottom;
                for (int r = 0; r < runs; r++) {
                    int run = data[at++];
                    int top = bottom + (run & 15) + 1;
                    reader.run(y, top, state(run >>> 4));
                    y = top;
                }
            }
        }
    }

    @Override public String toString() {
        return "FarPatch{level " + level + " at " + tileX + ", " + tileZ + ", v" + version + ", " + cells + " cells}";
    }
}
