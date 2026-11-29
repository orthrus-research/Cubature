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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import io.github.opencubicchunks.cubicchunks.api.farview.FarTiles;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.function.IntPredicate;

public class TestFarView {

    private static final int AIR = 0, STONE = 1, GLASS = 2, GOLD = 3;
    private static final IntPredicate SPACE = id -> id == AIR || id == GLASS;

    /** A cube of stone up to {@code ground} (local, exclusive), air above, with every surface at the ground. */
    private static int[] cube(int ground) {
        int[] states = new int[4096];
        for (int i = 0; i < 4096; i++) {
            states[i] = (i >> 8) < ground ? STONE : AIR;
        }
        return states;
    }

    private static int[] surfaces(int y) {
        int[] surfaces = new int[CubeRuns.SURFACE_SIDE * CubeRuns.SURFACE_SIDE];
        Arrays.fill(surfaces, y);
        return surfaces;
    }

    private static void set(int[] states, int x, int y, int z, int state) {
        states[y << 8 | z << 4 | x] = state;
    }

    /** The state at a height of a column, from its runs. */
    private static int at(CubeRuns runs, int x, int z, int y) {
        int column = CubeRuns.column(x, z);
        for (int r = runs.first(column); r < runs.end(column); r++) {
            if ((runs.run(r) & 15) >= y) {
                return runs.run(r) >>> 4;
            }
        }
        throw new AssertionError("No run at " + y);
    }

    @Test public void openGroundKeepsItsAir() {
        int[] states = cube(8);
        CubeRuns runs = CubeRuns.reduce(states, SPACE, surfaces(8), 0, STONE);
        assertTrue(runs.open());
        for (int c = 0; c < 256; c++) {
            assertEquals("two runs a column", 2, runs.end(c) - runs.first(c));
        }
        assertEquals(AIR, at(runs, 3, 3, 12));
        assertEquals(STONE, at(runs, 3, 3, 2));
    }

    @Test public void aSealedRoomIsSentAsRock() {
        // Ground at 12; a room of air from 4 to 7 inside the rock, its ceiling the rock above it.
        int[] states = cube(12);
        for (int y = 4; y < 8; y++) {
            for (int z = 5; z < 10; z++) {
                for (int x = 5; x < 10; x++) {
                    set(states, x, y, z, AIR);
                }
            }
        }
        CubeRuns runs = CubeRuns.reduce(states, SPACE, surfaces(12), 0, STONE);
        assertEquals(STONE, at(runs, 7, 7, 5));
        assertEquals(1, runs.end(CubeRuns.column(7, 7)) - runs.first(CubeRuns.column(7, 7)) - 1);
        assertEquals(AIR, at(runs, 7, 7, 13));
    }

    @Test public void aRoomUnderARoofCrossingTheCubeSideStaysSealed() {
        // A room open to the cube's west side, where the column beyond is covered to 12 as well.
        int[] states = cube(12);
        for (int y = 4; y < 8; y++) {
            for (int x = 0; x < 6; x++) {
                set(states, x, y, 7, AIR);
            }
        }
        CubeRuns runs = CubeRuns.reduce(states, SPACE, surfaces(12), 0, STONE);
        assertEquals(STONE, at(runs, 0, 7, 5));
    }

    @Test public void aTunnelIntoAHillsideIsReachedFromTheLowGroundBeside() {
        // The hill stands to 12 in the cube; beyond its west side the ground is at 4.
        int[] states = cube(12);
        for (int y = 4; y < 7; y++) {
            for (int x = 0; x < 8; x++) {
                set(states, x, y, 7, AIR);
            }
        }
        int[] surfaces = surfaces(12);
        for (int z = -1; z <= 16; z++) {
            surfaces[CubeRuns.surface(-1, z)] = 4;
        }
        CubeRuns runs = CubeRuns.reduce(states, SPACE, surfaces, 0, STONE);
        assertEquals(AIR, at(runs, 7, 7, 5));
        assertEquals(STONE, at(runs, 9, 7, 5));
    }

    @Test public void aWindowLetsTheSkyIntoAHouse() {
        // Walls and a roof of stone on open ground at 2, a glass pane in the west wall: the room is reached.
        int[] states = cube(2);
        for (int y = 2; y < 9; y++) {
            for (int z = 4; z < 12; z++) {
                for (int x = 4; x < 12; x++) {
                    boolean shell = x == 4 || x == 11 || z == 4 || z == 11 || y == 8;
                    set(states, x, y, z, shell ? STONE : AIR);
                }
            }
        }
        int[] surfaces = surfaces(2);
        for (int z = 4; z < 12; z++) {
            for (int x = 4; x < 12; x++) {
                surfaces[CubeRuns.surface(x, z)] = 9;
            }
        }
        CubeRuns sealed = CubeRuns.reduce(states, SPACE, surfaces, 0, STONE);
        assertEquals(STONE, at(sealed, 7, 7, 4));
        set(states, 4, 4, 7, GLASS);
        CubeRuns windowed = CubeRuns.reduce(states, SPACE, surfaces, 0, STONE);
        assertEquals(AIR, at(windowed, 7, 7, 4));
    }

    @Test public void aBuriedCubeIsSealedAndLeftOut() {
        int[] states = cube(16);
        set(states, 8, 8, 8, AIR);
        int[] surfaces = surfaces(40);
        CubeRuns runs = CubeRuns.reduce(states, SPACE, surfaces, 0, STONE);
        assertTrue(runs.sealed(surfaces, 0));
        FarViewIndex index = new FarViewIndex();
        assertEquals(Long.MIN_VALUE, index.put(0, 0, 0, 5, 1, runs, true));
        assertEquals(0, index.size());
        // A tower's middle is rock too, but the ground beside it is below its top: not sealed.
        assertFalse(runs.sealed(surfaces(0), 0));
    }

    @Test public void writtenSubBlocksMarkTheirColumns() {
        long[] columns = new long[4];
        // Sub-block (1, any y, 2): columns x 4..7, z 8..11.
        FarViewIndex.columnsOf(1L << (3 << 4 | 2 << 2 | 1), columns);
        int count = 0;
        for (int c = 0; c < 256; c++) {
            boolean set = (columns[c >> 6] >>> (c & 63) & 1) != 0;
            int x = c & 15;
            int z = c >> 4;
            assertEquals(x >= 4 && x < 8 && z >= 8 && z < 12, set);
            count += set ? 1 : 0;
        }
        assertEquals(16, count);
    }

    /** An index of one cube at (cubeX, 4, cubeZ), ground at 8 with a gold tower at local column (tx, tz). */
    private static FarViewIndex tower(int cubeX, int cubeZ, int tx, int tz, long mask) {
        int[] states = cube(8);
        for (int y = 8; y < 16; y++) {
            set(states, tx, y, tz, GOLD);
        }
        CubeRuns runs = CubeRuns.reduce(states, SPACE, surfaces(72), 64, STONE);
        FarViewIndex index = new FarViewIndex();
        index.put(cubeX, 4, cubeZ, 7, mask, runs, false);
        return index;
    }

    /** The runs of a patch's cell, or null when the patch has no span there. */
    private static int[] cell(FarViewIndex.Patch patch, int cellX, int cellZ) {
        int[] data = patch.data();
        int at = 0;
        for (int c = 0; c < patch.cells(); c++) {
            int cell = data[at++];
            int spans = data[at++];
            int start = at;
            for (int s = 0; s < spans; s++) {
                at++;
                at += data[at] + 1;
            }
            if (cell == FarTiles.cell(cellX, cellZ)) {
                return Arrays.copyOfRange(data, start, at);
            }
        }
        return null;
    }

    @Test public void atLevelZeroEachTouchedColumnIsItsCell() {
        // Sub-block 0 touches columns 0..3 by 0..3 of cube (1, 4, 1), which lies in level-0 tile (0, 0).
        FarViewIndex index = tower(1, 1, 2, 3, 1L);
        FarViewIndex.Patch patch = index.patch(0, 0, 0);
        assertEquals(7, patch.version());
        assertEquals(16, patch.cells());
        int[] towerCell = cell(patch, 18, 19);
        // One span at cube Y 4: stone to local 8, gold to 16.
        assertArrayEquals(new int[] {4, 2, STONE << 4 | 7, GOLD << 4 | 15}, towerCell);
        assertArrayEquals(new int[] {4, 2, STONE << 4 | 7, AIR << 4 | 15}, cell(patch, 16, 16));
        assertEquals(null, cell(patch, 20, 16));
    }

    @Test public void aWiderCellTakesTheTouchedColumnNearestItsMiddle() {
        // Level 3: 8-block cells. The cube at block 16..31 holds cells 2 and 3; cell 2's middle is block 20.
        // Touched columns are 16..19 by 16..19 (sub-block 0); the tower at local (3, 3), block (19, 19), is nearest.
        FarViewIndex index = tower(1, 1, 3, 3, 1L);
        FarViewIndex.Patch patch = index.patch(3, 0, 0);
        assertEquals(1, patch.cells());
        assertArrayEquals(new int[] {4, 2, STONE << 4 | 7, GOLD << 4 | 15}, cell(patch, 2, 2));
        // The same edit touching the middle column (20, 20) as well: the middle stands, ground without the tower.
        FarViewIndex wide = tower(1, 1, 3, 3, 1L | 1L << 5);
        assertArrayEquals(new int[] {4, 2, STONE << 4 | 7, AIR << 4 | 15}, cell(wide.patch(3, 0, 0), 2, 2));
    }

    @Test public void theApronCarriesTheNeighborsEdits() {
        // Cube (-1, 4, 0) lies in level-0 tile (-1, 0); its touched columns at block x -16..-13 are outside tile
        // (0, 0) and its apron (block -1). Sub-block 3 touches x -4..-1: block -1 is the apron's cell -1.
        FarViewIndex index = tower(-1, 0, 15, 0, 1L << 3);
        FarViewIndex.Patch patch = index.patch(0, 0, 0);
        assertEquals(4, patch.cells());
        assertTrue(cell(patch, -1, 0) != null);
        assertEquals(0, index.patch(0, 2, 0).cells());
    }

    @Test public void theIndexAnswersAndSurvivesASave() throws IOException {
        FarViewIndex index = tower(1, 1, 2, 3, 1L);
        index.put(40, 4, -9, 12, 1L << 63, CubeRuns.reduce(cube(4), SPACE, surfaces(68), 64, STONE), false);
        long[] found = new long[3];
        index.answer(-10, -10, 10, 10, (tx, tz, v) -> {
            found[0] += tx;
            found[1] += tz;
            found[2] += v;
        });
        assertArrayEquals(new long[] {10, -3, 19}, found);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        index.write(new DataOutputStream(bytes));
        assertFalse(index.dirty());
        FarViewIndex read = new FarViewIndex();
        read.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        assertEquals(2, read.size());
        assertArrayEquals(index.columns(40, 4, -9), read.columns(40, 4, -9));
        assertArrayEquals(index.patch(0, 0, 0).data(), read.patch(0, 0, 0).data());
        assertArrayEquals(index.patch(5, 0, -1).data(), read.patch(5, 0, -1).data());
        assertEquals(12, read.version(FarTiles.key(10, -3)));
    }

    @Test public void anOlderVersionDoesNotReplaceANewer() {
        FarViewIndex index = tower(1, 1, 2, 3, 1L);
        assertEquals(Long.MIN_VALUE, index.put(1, 4, 1, 3, 1L, CubeRuns.reduce(cube(2), SPACE, surfaces(66), 64, STONE), false));
        assertArrayEquals(new int[] {4, 2, STONE << 4 | 7, GOLD << 4 | 15}, cell(index.patch(0, 0, 0), 18, 19));
    }
}
