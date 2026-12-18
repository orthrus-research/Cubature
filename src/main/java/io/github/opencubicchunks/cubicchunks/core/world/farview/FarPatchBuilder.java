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

import io.github.opencubicchunks.cubicchunks.api.farview.FarTiles;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.Arrays;
import java.util.List;

/**
 * Reduces edited cubes to one far tile's cells: the footprint rule for cells wider than a block (docs/CHANGE-BUS.md,
 * milestone 3).
 *
 * <p>A cell is patched in each cube layer where an edited cube's touched columns fall in its footprint; elsewhere the
 * preview stands. In such a layer one block column stands for the cell: of the touched columns in its footprint, the
 * one nearest the column the preview samples for the cell, its middle ({@code cell / 2} from its corner along each
 * axis), ties going to the lower z and then the lower x. That column's runs for the cube's 16 blocks are the cell's.
 * At one block a cell is its column. Where an edit covers the middle the cell takes the very column the preview
 * samples, so a cell meets the preview's cells beside it as generation meets it; where an edit misses the middle the
 * edit still shows, standing for the whole cell, as a cell of the preview stands for features smaller than it.
 */
final class FarPatchBuilder {

    private FarPatchBuilder() {
    }

    private static final class Pick {
        long distance;
        long blockX;
        long blockZ;
        FarViewIndex.Edited cube;
        int column;
    }

    static FarViewIndex.Patch build(int level, long originX, long originZ, List<FarViewIndex.Edited> cubes, long version) {
        long cell = 1L << level;
        long half = cell / 2;
        long minX = originX - cell;
        long minZ = originZ - cell;
        long maxX = originX + (FarTiles.CELLS + 1) * cell;
        long maxZ = originZ + (FarTiles.CELLS + 1) * cell;
        Long2ObjectOpenHashMap<Pick> picks = new Long2ObjectOpenHashMap<>();
        for (FarViewIndex.Edited cube : cubes) {
            long baseX = (long) cube.x * 16;
            long baseZ = (long) cube.z * 16;
            for (int word = 0; word < 4; word++) {
                for (long bits = cube.columns[word]; bits != 0; bits &= bits - 1) {
                    int column = word << 6 | Long.numberOfTrailingZeros(bits);
                    long bx = baseX + (column & 15);
                    long bz = baseZ + (column >> 4);
                    if (bx < minX || bx >= maxX || bz < minZ || bz >= maxZ) {
                        continue;
                    }
                    int cx = (int) Math.floorDiv(bx - originX, cell);
                    int cz = (int) Math.floorDiv(bz - originZ, cell);
                    long mx = originX + cx * cell + half;
                    long mz = originZ + cz * cell + half;
                    long distance = (bx - mx) * (bx - mx) + (bz - mz) * (bz - mz);
                    long key = (long) FarTiles.cell(cx, cz) << 32 | ((cube.y ^ 0x80000000L) & 0xFFFFFFFFL);
                    Pick pick = picks.get(key);
                    if (pick == null) {
                        pick = new Pick();
                        picks.put(key, pick);
                    } else if (distance > pick.distance || distance == pick.distance
                            && (bz > pick.blockZ || bz == pick.blockZ && bx > pick.blockX)) {
                        continue;
                    }
                    pick.distance = distance;
                    pick.blockX = bx;
                    pick.blockZ = bz;
                    pick.cube = cube;
                    pick.column = column;
                }
            }
        }
        long[] keys = picks.keySet().toLongArray();
        Arrays.sort(keys);
        IntArrayList data = new IntArrayList(keys.length * 6);
        int cells = 0;
        int i = 0;
        while (i < keys.length) {
            int cellIndex = (int) (keys[i] >>> 32);
            int end = i;
            while (end < keys.length && (int) (keys[end] >>> 32) == cellIndex) {
                end++;
            }
            data.add(cellIndex);
            data.add(end - i);
            for (; i < end; i++) {
                Pick pick = picks.get(keys[i]);
                CubeRuns runs = pick.cube.runs;
                data.add(pick.cube.y);
                data.add(runs.end(pick.column) - runs.first(pick.column));
                for (int r = runs.first(pick.column); r < runs.end(pick.column); r++) {
                    data.add(runs.run(r));
                }
            }
            cells++;
        }
        return new FarViewIndex.Patch(data.toIntArray(), cells, version);
    }
}
