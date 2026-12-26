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

/**
 * The far view's tiles, the grid distant terrain is drawn in: a tile of level {@code k} is {@link #CELLS} by
 * {@link #CELLS} cells of {@code 1 << k} blocks, and tile (x, z) of that level starts at block {@code x * CELLS << k}.
 * Four tiles of a level lie exactly under one of the next. A patch also covers a ring of one cell all round its tile,
 * the apron, so it is {@link #SIDE} cells a side; cell (x, z) runs from -1 to {@link #CELLS} on each axis. See
 * docs/CHANGE-BUS.md, milestone 3.
 */
public final class FarTiles {

    /** Cells along a side of a tile. */
    public static final int CELLS = 64;
    /** Cells along a side of a tile with its apron. */
    public static final int SIDE = CELLS + 2;
    /** Levels a tile may have, 0 to 15. */
    public static final int LEVELS = 16;
    /** A level-0 tile is 64 blocks, four cubes, a side. */
    public static final int LEVEL0_CUBES = CELLS / 16;

    private FarTiles() {
    }

    /** The block a tile of a level starts at along one axis. */
    public static long origin(int level, int tile) {
        return (long) tile * CELLS << level;
    }

    /** The index of cell (x, z) of a patch, each from -1 to {@link #CELLS}: {@code (z + 1) * SIDE + x + 1}. */
    public static int cell(int x, int z) {
        return (z + 1) * SIDE + x + 1;
    }

    /** Packs a level-0 tile's position into one long. */
    public static long key(int tileX, int tileZ) {
        return (long) tileX << 32 | (tileZ & 0xFFFFFFFFL);
    }

    public static int keyX(long key) {
        return (int) (key >> 32);
    }

    public static int keyZ(long key) {
        return (int) key;
    }
}
