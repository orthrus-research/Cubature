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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import io.github.opencubicchunks.cubicchunks.api.farview.FarPatch;
import io.github.opencubicchunks.cubicchunks.api.farview.FarTiles;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The far view numbers states as saves and block packets do, the 20-bit {@code Block.BLOCK_STATE_IDS}: ids above
 * 65,535, which the game cannot reach until block ids are lifted, pass through runs and patches whole.
 */
public class TestFarViewStateIds {

    @BeforeClass public static void bootstrap() { Bootstrap.register(); }

    @SuppressWarnings("deprecation")
    @Test public void theFarViewUsesTheSaveNumbering() {
        for (IBlockState state : new IBlockState[] {Blocks.STONE.getDefaultState(), Blocks.IRON_ORE.getDefaultState(),
                Blocks.WOOL.getStateFromMeta(14)}) {
            assertEquals(Block.BLOCK_STATE_IDS.get(state), FarViewServer.stateId(state));
            assertSame(state, FarViewServer.stateById(FarViewServer.stateId(state)));
        }
        assertSame("an id no state has reads as air", Blocks.AIR.getDefaultState(), FarViewServer.stateById(0xABCDE));
    }

    @Test public void runsAndPatchesKeepTwentyBitIds() {
        int wide = 0xFFFFF; // the highest 20-bit id
        int[] states = new int[4096];
        Arrays.fill(states, wide);
        int[] surfaces = new int[CubeRuns.SURFACE_SIDE * CubeRuns.SURFACE_SIDE];
        Arrays.fill(surfaces, CubeRuns.UNKNOWN);
        CubeRuns runs = CubeRuns.reduce(states, id -> false, surfaces, 0, wide);
        int column = CubeRuns.column(3, 4);
        assertEquals(1, runs.end(column) - runs.first(column));
        assertEquals(wide, runs.run(runs.first(column)) >>> 4);

        @SuppressWarnings("deprecation")
        int stone = Block.BLOCK_STATE_IDS.get(Blocks.STONE.getDefaultState());
        int[] data = {FarTiles.cell(0, 0), 2, 0, 1, stone << 4 | 15, 1, 1, wide << 4 | 15};
        FarPatch patch = new FarPatch(0, 0, 0, 0, 1, 1, data);
        List<IBlockState> read = new ArrayList<>();
        patch.read(new FarPatch.Reader() {
            @Override public void span(int cellX, int cellZ, int bottomY, int topYExclusive) { }
            @Override public void run(int bottomY, int topYExclusive, IBlockState state) { read.add(state); }
        });
        assertEquals(Arrays.asList(Blocks.STONE.getDefaultState(), Blocks.AIR.getDefaultState()), read);
    }
}
