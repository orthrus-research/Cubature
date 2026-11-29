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
package io.github.opencubicchunks.cubicchunks.core.world.farview;

import java.util.Arrays;
import java.util.function.IntPredicate;

/**
 * A cube reduced to the terrain preview's vocabulary: for each of its 256 block columns, the runs of its 16 blocks from
 * the bottom up, each a top and a block state id. The exposure rule is applied first, so space that cannot be reached
 * from the open sky is sent as the rock around it: a sealed room, a buried base or a mine shows from afar as the
 * ground it lies in (docs/CHANGE-BUS.md, milestone 3).
 *
 * <p>Space is a block whose material is not opaque: air, plants, leaves, glass, liquids. A stretch of space in a
 * column is reached when part of it lies above the column's surface (one above its highest block of any opacity, by
 * the opacity height map); when it lies on a side of the cube and part of it is above the surface of the column
 * beyond that side; or when it overlaps in height a reached stretch in a column beside it. That is the exposure rule
 * of Quadrature's run mesher, with the open sky given by the height map in place of a tile's top and sides.
 * Unreached space takes the state of the opaque block under it in its column, or over it, or {@code rock} in a column
 * with none.
 *
 * <p>Immutable once made.
 */
public final class CubeRuns {

    public static final int COLUMNS = 256;
    /** In the surfaces: a column whose surface is not known; the cube's own column's stands in for it. */
    public static final int UNKNOWN = Integer.MIN_VALUE;
    /** Columns along a side of the surfaces: the cube's 16 and one more all round. */
    public static final int SURFACE_SIDE = 18;

    private static final int[] DX = {0, 0, -1, 1};
    private static final int[] DZ = {-1, 1, 0, 0};

    private final short[] start;
    private final int[] runs;
    private final boolean open;

    CubeRuns(short[] start, int[] runs, boolean open) {
        this.start = start;
        this.runs = runs;
        this.open = open;
    }

    /** The index of column (x, z), each 0 to 15. */
    public static int column(int x, int z) {
        return z << 4 | x;
    }

    /** The index of a column in the surfaces, x and z each -1 to 16. */
    public static int surface(int x, int z) {
        return (z + 1) * SURFACE_SIDE + x + 1;
    }

    /** The first run of a column; its runs follow it, to {@link #end}. */
    public int first(int column) {
        return start[column];
    }

    public int end(int column) {
        return start[column + 1];
    }

    /** A run as {@code stateId << 4 | (top - 1)}, its top within the cube, 1 to 16. */
    public int run(int run) {
        return runs[run];
    }

    public int runCount() {
        return runs.length;
    }

    /** Whether any space in the cube is reached from the open sky. */
    public boolean open() {
        return open;
    }

    /**
     * Reduces a cube.
     *
     * @param states   the cube's state ids, index {@code y << 8 | z << 4 | x}
     * @param space    whether a state id is space
     * @param surfaces for the 18 by 18 columns of the cube and around it ({@link #surface}), the absolute Y one above
     *                 the highest block of any opacity, or {@link #UNKNOWN}
     * @param minY     the cube's lowest block
     * @param rock     the state unreached space takes in a column with no opaque block
     */
    public static CubeRuns reduce(int[] states, IntPredicate space, int[] surfaces, int minY, int rock) {
        if (states.length != 4096 || surfaces.length != SURFACE_SIDE * SURFACE_SIDE) {
            throw new IllegalArgumentException("A cube is 4096 states with 324 surfaces");
        }
        // Stretches of space, at most eight a column of sixteen blocks.
        int[] low = new int[COLUMNS * 8];
        int[] high = new int[COLUMNS * 8];
        int[] owner = new int[COLUMNS * 8];
        int[] stretchStart = new int[COLUMNS + 1];
        boolean[] isSpace = new boolean[4096];
        int count = 0;
        for (int c = 0; c < COLUMNS; c++) {
            stretchStart[c] = count;
            int x = c & 15;
            int z = c >> 4;
            int open = -1;
            for (int y = 0; y < 16; y++) {
                int i = y << 8 | z << 4 | x;
                boolean s = space.test(states[i]);
                isSpace[i] = s;
                if (!s) {
                    open = -1;
                    continue;
                }
                if (open < 0) {
                    open = count++;
                    low[open] = y;
                    owner[open] = c;
                }
                high[open] = y + 1;
            }
        }
        stretchStart[COLUMNS] = count;
        boolean[] reached = new boolean[count];
        int[] stack = new int[count];
        int depth = 0;
        for (int c = 0; c < COLUMNS; c++) {
            int x = c & 15;
            int z = c >> 4;
            int own = surfaces[surface(x, z)];
            for (int s = stretchStart[c]; s < stretchStart[c + 1]; s++) {
                int top = minY + high[s];
                boolean seed = own != UNKNOWN && top > own;
                for (int d = 0; d < 4 && !seed; d++) {
                    int nx = x + DX[d];
                    int nz = z + DZ[d];
                    if (nx >= 0 && nx < 16 && nz >= 0 && nz < 16) {
                        continue;
                    }
                    int beyond = surfaces[surface(nx, nz)];
                    if (beyond == UNKNOWN) {
                        beyond = own;
                    }
                    seed = beyond != UNKNOWN && top > beyond;
                }
                if (seed) {
                    reached[s] = true;
                    stack[depth++] = s;
                }
            }
        }
        boolean anyReached = depth > 0;
        while (depth > 0) {
            int s = stack[--depth];
            int c = owner[s];
            int x = c & 15;
            int z = c >> 4;
            for (int d = 0; d < 4; d++) {
                int nx = x + DX[d];
                int nz = z + DZ[d];
                if (nx < 0 || nx >= 16 || nz < 0 || nz >= 16) {
                    continue;
                }
                int n = column(nx, nz);
                for (int m = stretchStart[n]; m < stretchStart[n + 1]; m++) {
                    if (!reached[m] && low[m] < high[s] && low[s] < high[m]) {
                        reached[m] = true;
                        stack[depth++] = m;
                    }
                }
            }
        }
        short[] runStart = new short[COLUMNS + 1];
        int[] runs = new int[COLUMNS * 2];
        int written = 0;
        for (int c = 0; c < COLUMNS; c++) {
            runStart[c] = (short) written;
            int x = c & 15;
            int z = c >> 4;
            int s = stretchStart[c];
            int last = -1;
            for (int y = 0; y < 16; y++) {
                int i = y << 8 | z << 4 | x;
                int state = states[i];
                if (isSpace[i]) {
                    while (high[s] <= y) {
                        s++;
                    }
                    if (!reached[s]) {
                        state = fill(states, isSpace, x, z, low[s], high[s], rock);
                    }
                }
                if (last >= 0 && runs[written - 1] >>> 4 == state) {
                    runs[written - 1] = state << 4 | y;
                    continue;
                }
                if (written == runs.length) {
                    runs = Arrays.copyOf(runs, written * 2);
                }
                runs[written++] = state << 4 | y;
                last = state;
            }
        }
        runStart[COLUMNS] = (short) written;
        return new CubeRuns(runStart, Arrays.copyOf(runs, written), anyReached);
    }

    /** The opaque state under a stretch of space, or over it, or the rock. */
    private static int fill(int[] states, boolean[] isSpace, int x, int z, int low, int high, int rock) {
        if (low > 0) {
            return states[(low - 1) << 8 | z << 4 | x];
        }
        if (high < 16) {
            return states[high << 8 | z << 4 | x];
        }
        return rock;
    }

    /** Whether the cube is all opaque after the rule and every surface over it and around it is above its top. */
    public boolean sealed(int[] surfaces, int minY) {
        if (open) {
            return false;
        }
        for (int i = 0; i < surfaces.length; i++) {
            int x = i % SURFACE_SIDE;
            int z = i / SURFACE_SIDE;
            boolean corner = (x == 0 || x == SURFACE_SIDE - 1) && (z == 0 || z == SURFACE_SIDE - 1);
            if (!corner && (surfaces[i] == UNKNOWN || surfaces[i] <= minY + 16)) {
                return false;
            }
        }
        return true;
    }

    /** Writes the runs: the 257 column starts, then the runs. */
    void write(java.io.DataOutput out) throws java.io.IOException {
        out.writeBoolean(open);
        out.writeShort(runs.length);
        for (int c = 0; c < COLUMNS; c++) {
            out.writeByte(start[c + 1] - start[c]);
        }
        for (int run : runs) {
            out.writeInt(run);
        }
    }

    static CubeRuns read(java.io.DataInput in) throws java.io.IOException {
        boolean open = in.readBoolean();
        int total = in.readUnsignedShort();
        short[] start = new short[COLUMNS + 1];
        int at = 0;
        for (int c = 0; c < COLUMNS; c++) {
            start[c] = (short) at;
            at += in.readUnsignedByte();
        }
        start[COLUMNS] = (short) at;
        if (at != total) {
            throw new java.io.IOException("Cube runs count " + at + " against " + total);
        }
        int[] runs = new int[total];
        for (int i = 0; i < total; i++) {
            runs[i] = in.readInt();
        }
        return new CubeRuns(start, runs, open);
    }
}
