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
package io.github.opencubicchunks.cubicchunks.core.client.source;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import io.github.opencubicchunks.cubicchunks.core.world.cube.WordArray;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldType;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Random;

/** A snapshot reads the words its cube held when it was copied, and a word change makes a new copy. */
public class TestCubeSnapshotWords {

    @BeforeClass public static void bootstrap() { Bootstrap.register(); }

    @Test public void snapshotsReadTheCubesWords() {
        CubePos pos = new CubePos(1, 2, 3);
        Cube cube = new Cube(null, null, null, pos, new ExtendedBlockStorage(pos.getMinBlockY(), true), null,
                new HashMap<>(), null) { };
        cube.setBiomeArray(new byte[64]);
        Random random = new Random(12);
        for (int i = 0; i < WordArray.SIZE; i++) cube.setWord(i, random.nextInt(300));
        cube.sourceVersion = 1;

        CubeCopy copy = CubeCopy.of(cube, true);
        assertNull(copy.difference(cube, true));
        CubeCopy[] copies = new CubeCopy[27];
        Arrays.fill(copies, CubeCopy.NOTHING);
        copies[13] = copy;
        CubeSnapshot snapshot = new CubeSnapshot(1, 2, 3, 1, true, WorldType.DEFAULT, copies);
        for (int i = 0; i < WordArray.SIZE; i++) {
            BlockPos at = new BlockPos(16 + (i & 15), 32 + (i >> 8), 48 + (i >> 4 & 15));
            assertEquals(cube.getWord(i), snapshot.getWord(at));
        }
        assertEquals("outside the neighborhood", 0, snapshot.getWord(new BlockPos(100, 32, 48)));

        // A word changes: the copy no longer matches, and the next version copies again.
        cube.setWord(7, cube.getWord(7) + 1);
        assertTrue(String.valueOf(copy.difference(cube, true)), copy.difference(cube, true).startsWith("word at"));
        cube.sourceVersion = 2;
        CubeCopy again = CubeCopy.of(cube, true);
        assertNotSame(copy, again);
        assertNull(again.difference(cube, true));
        // The copy is its own: changing the cube later does not change it.
        int before = again.word(7, 0, 0);
        cube.setWord(7, before + 5);
        assertEquals(before, again.word(7, 0, 0));
    }
}
