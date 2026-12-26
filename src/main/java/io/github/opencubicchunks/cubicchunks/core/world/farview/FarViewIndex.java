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
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A world's edited cubes as the far view keeps them: for each cube its latest edit version, the block columns its
 * edits have touched, and its runs with the exposure rule applied ({@link CubeRuns}), indexed by level-0 tile (64 by
 * 64 blocks) with the highest version in each. A cube joins at its first edit that is not sealed rock and never
 * leaves, so a tile's patch only ever gains spans. The index answers what is edited where and since when, and makes
 * any tile's patch, without reading a cube.
 *
 * <p>Not safe for use from more than one thread: the far view's worker owns it.
 */
public final class FarViewIndex {

    /** One edited cube. */
    static final class Edited {
        final int x;
        final int y;
        final int z;
        long version;
        /** The columns its edits touched, column {@code z * 16 + x} as bit {@code i & 63} of word {@code i >> 6}. */
        final long[] columns = new long[4];
        CubeRuns runs;

        Edited(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    /** A level-0 tile's edited cubes and the highest version among them. */
    static final class Tile {
        long version;
        final ObjectArrayList<Edited> cubes = new ObjectArrayList<>();
    }

    private static final int FORMAT = 1;
    private static final int MAGIC = 0x43465631;

    private final Long2ObjectOpenHashMap<Edited> cubes = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Tile> tiles = new Long2ObjectOpenHashMap<>();
    private boolean dirty;

    static long cubeKey(int x, int y, int z) {
        return ((long) x & 0x1FFFFF) << 43 | ((long) y & 0x3FFFFF) << 21 | ((long) z & 0x1FFFFF);
    }

    /** The level-0 tile a cube column lies in. */
    static long tileOf(int cubeX, int cubeZ) {
        return FarTiles.key(Math.floorDiv(cubeX, FarTiles.LEVEL0_CUBES), Math.floorDiv(cubeZ, FarTiles.LEVEL0_CUBES));
    }

    /** The columns written, from a change's 4x4x4 sub-block mask: each sub-block marks its 4 by 4 columns. */
    static void columnsOf(long mask, long[] into) {
        for (long bits = mask; bits != 0; bits &= bits - 1) {
            int bit = Long.numberOfTrailingZeros(bits);
            int gx = bit & 3;
            int gz = (bit >> 2) & 3;
            for (int z = gz * 4; z < gz * 4 + 4; z++) {
                for (int x = gx * 4; x < gx * 4 + 4; x++) {
                    int c = z << 4 | x;
                    into[c >> 6] |= 1L << (c & 63);
                }
            }
        }
    }

    public int size() {
        return cubes.size();
    }

    public int tileCount() {
        return tiles.size();
    }

    public boolean contains(int x, int y, int z) {
        return cubes.containsKey(cubeKey(x, y, z));
    }

    public boolean dirty() {
        return dirty;
    }

    /**
     * Takes a cube's change in.
     *
     * @param sealed whether the cube's runs are sealed rock under covered ground; such a cube joins only if it is in
     *               already, since what it shows from afar is what generation shows
     * @return the level-0 tile whose version moved, or {@link Long#MIN_VALUE} when nothing moved
     */
    public long put(int x, int y, int z, long version, long mask, CubeRuns runs, boolean sealed) {
        long key = cubeKey(x, y, z);
        Edited edited = cubes.get(key);
        if (edited == null) {
            if (sealed) {
                return Long.MIN_VALUE;
            }
            edited = new Edited(x, y, z);
            cubes.put(key, edited);
            long tileKey = tileOf(x, z);
            Tile tile = tiles.get(tileKey);
            if (tile == null) {
                tile = new Tile();
                tiles.put(tileKey, tile);
            }
            tile.cubes.add(edited);
        }
        if (version < edited.version) {
            return Long.MIN_VALUE;
        }
        edited.version = version;
        columnsOf(mask, edited.columns);
        edited.runs = runs;
        long tileKey = tileOf(x, z);
        Tile tile = tiles.get(tileKey);
        tile.version = Math.max(tile.version, version);
        dirty = true;
        return tileKey;
    }

    /** The highest version of a level-0 tile, 0 for one with no edited cube. */
    public long version(long tileKey) {
        Tile tile = tiles.get(tileKey);
        return tile == null ? 0 : tile.version;
    }

    /** Receives a level-0 tile and its version. */
    @FunctionalInterface
    public interface TileVersions {
        void tile(int tileX, int tileZ, long version);
    }

    /** Every edited level-0 tile in the square of tiles, each inclusive. */
    public void answer(int minTileX, int minTileZ, int maxTileX, int maxTileZ, TileVersions into) {
        long area = ((long) maxTileX - minTileX + 1) * ((long) maxTileZ - minTileZ + 1);
        if (area <= tiles.size()) {
            for (int tz = minTileZ; tz <= maxTileZ; tz++) {
                for (int tx = minTileX; tx <= maxTileX; tx++) {
                    Tile tile = tiles.get(FarTiles.key(tx, tz));
                    if (tile != null) {
                        into.tile(tx, tz, tile.version);
                    }
                }
            }
            return;
        }
        for (Long2ObjectOpenHashMap.Entry<Tile> entry : tiles.long2ObjectEntrySet()) {
            int tx = FarTiles.keyX(entry.getLongKey());
            int tz = FarTiles.keyZ(entry.getLongKey());
            if (tx >= minTileX && tx <= maxTileX && tz >= minTileZ && tz <= maxTileZ) {
                into.tile(tx, tz, entry.getValue().version);
            }
        }
    }

    /** The edited cubes whose columns lie in a box of blocks, min inclusive, max exclusive, and the highest version. */
    long cubesIn(long minX, long minZ, long maxX, long maxZ, List<Edited> into) {
        int minTileX = (int) Math.floorDiv(minX, FarTiles.CELLS);
        int minTileZ = (int) Math.floorDiv(minZ, FarTiles.CELLS);
        int maxTileX = (int) Math.floorDiv(maxX - 1, FarTiles.CELLS);
        int maxTileZ = (int) Math.floorDiv(maxZ - 1, FarTiles.CELLS);
        long[] version = {0};
        answer(minTileX, minTileZ, maxTileX, maxTileZ, (tx, tz, v) -> {
            for (Edited edited : tiles.get(FarTiles.key(tx, tz)).cubes) {
                long bx = (long) edited.x * 16;
                long bz = (long) edited.z * 16;
                if (bx + 16 > minX && bx < maxX && bz + 16 > minZ && bz < maxZ) {
                    into.add(edited);
                    version[0] = Math.max(version[0], edited.version);
                }
            }
        });
        return version[0];
    }

    /**
     * A tile's patch at its level: the data of {@link io.github.opencubicchunks.cubicchunks.api.farview.FarPatch},
     * with its count of cells and its version.
     */
    public Patch patch(int level, int tileX, int tileZ) {
        long cell = 1L << level;
        long originX = FarTiles.origin(level, tileX);
        long originZ = FarTiles.origin(level, tileZ);
        List<Edited> under = new ArrayList<>();
        long version = cubesIn(originX - cell, originZ - cell, originX + (FarTiles.CELLS + 1) * cell,
                originZ + (FarTiles.CELLS + 1) * cell, under);
        return FarPatchBuilder.build(level, originX, originZ, under, version);
    }

    /** A patch as made: its data, cells and version. */
    public record Patch(int[] data, int cells, long version) {
    }

    /** Writes the index. */
    public void write(DataOutput out) throws IOException {
        out.writeInt(MAGIC);
        out.writeInt(FORMAT);
        out.writeInt(cubes.size());
        for (Edited edited : cubes.values()) {
            out.writeInt(edited.x);
            out.writeInt(edited.y);
            out.writeInt(edited.z);
            out.writeLong(edited.version);
            for (long word : edited.columns) {
                out.writeLong(word);
            }
            edited.runs.write(out);
        }
        dirty = false;
    }

    /** Reads an index written by {@link #write} into this empty one. */
    public void read(DataInput in) throws IOException {
        if (in.readInt() != MAGIC) {
            throw new IOException("Not a far view index");
        }
        int format = in.readInt();
        if (format != FORMAT) {
            throw new IOException("Far view index format " + format);
        }
        int count = in.readInt();
        for (int i = 0; i < count; i++) {
            int x = in.readInt();
            int y = in.readInt();
            int z = in.readInt();
            long version = in.readLong();
            long[] columns = new long[4];
            for (int w = 0; w < 4; w++) {
                columns[w] = in.readLong();
            }
            CubeRuns runs = CubeRuns.read(in);
            put(x, y, z, version, 0, runs, false);
            Edited edited = cubes.get(cubeKey(x, y, z));
            System.arraycopy(columns, 0, edited.columns, 0, 4);
        }
        dirty = false;
    }

    /** For tests: the columns a cube's edits touched. */
    long[] columns(int x, int y, int z) {
        Edited edited = cubes.get(cubeKey(x, y, z));
        return edited == null ? null : Arrays.copyOf(edited.columns, 4);
    }
}
