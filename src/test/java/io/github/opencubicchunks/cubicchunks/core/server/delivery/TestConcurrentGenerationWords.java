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
package io.github.opencubicchunks.cubicchunks.core.server.delivery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import io.github.opencubicchunks.cubicchunks.api.util.Box;
import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.worldgen.CubePrimer;
import io.github.opencubicchunks.cubicchunks.api.worldgen.ICubeGenerator;
import io.github.opencubicchunks.cubicchunks.api.worldgen.ICubeGenerator.GeneratorReadyState;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import io.github.opencubicchunks.cubicchunks.core.world.cube.WordArray;
import net.minecraft.entity.EnumCreatureType;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.chunk.Chunk;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * Words a generator writes into its primers on the generation workers are the same with one worker and with several,
 * in whatever order the cubes are asked for: they ride in the primer the server thread takes with the cube's blocks.
 */
public class TestConcurrentGenerationWords {

    @BeforeClass public static void bootstrap() { Bootstrap.register(); }

    /** A generator that writes ore with a band in its word, from the cube's position alone. */
    private static final class OreBands implements ICubeGenerator {
        @Override public boolean supportsConcurrentCubeGeneration() { return true; }
        @Override public void prepareColumn(int columnX, int columnZ) { }
        @Override public Optional<CubePrimer> tryGenerateCube(int x, int y, int z, CubePrimer primer, boolean force) {
            Random random = new Random(((long) x * 341873128712L) ^ ((long) y * 132897987541L) ^ z);
            for (int i = 0; i < 4096; i++) {
                if (random.nextInt(8) == 0) {
                    primer.setBlockState(i & 15, i >> 8, i >> 4 & 15, Blocks.IRON_ORE.getDefaultState());
                    primer.setWord(i & 15, i >> 8, i >> 4 & 15, random.nextInt(10));
                } else {
                    primer.setBlockState(i & 15, i >> 8, i >> 4 & 15, Blocks.STONE.getDefaultState());
                }
            }
            return Optional.of(primer);
        }
        @Override public CubePrimer generateCube(int cubeX, int cubeY, int cubeZ) { throw new AssertionError("not used"); }
        @Override public void generateColumn(Chunk column) { throw new AssertionError("not used"); }
        @Override public void populate(ICube cube) { throw new AssertionError("not used"); }
        @Override public Box getFullPopulationRequirements(ICube cube) { throw new AssertionError("not used"); }
        @Override public Box getPopulationPregenerationRequirements(ICube cube) { throw new AssertionError("not used"); }
        @Override public void recreateStructures(ICube cube) { }
        @Override public void recreateStructures(Chunk column) { }
        @Override public List<Biome.SpawnListEntry> getPossibleCreatures(EnumCreatureType type, BlockPos pos) { throw new AssertionError("not used"); }
        @Override public BlockPos getClosestStructure(String name, BlockPos pos, boolean findUnexplored) { throw new AssertionError("not used"); }
    }

    private static List<int[]> cubes(long orderSeed) {
        List<int[]> out = new ArrayList<>();
        for (int x = -2; x < 2; x++) for (int y = -2; y < 2; y++) for (int z = -2; z < 2; z++) out.add(new int[] {x, y, z});
        if (orderSeed != 0) Collections.shuffle(out, new Random(orderSeed)); // another player, another order
        return out;
    }

    /** Generates every cube on the workers, in the given order, and hashes their words in coordinate order. */
    private static long wordHash(int threads, long orderSeed) throws InterruptedException {
        int kept = CubicChunksConfig.concurrentGenerationThreads;
        CubicChunksConfig.concurrentGenerationThreads = threads;
        ConcurrentGeneration generation = ConcurrentGeneration.create(new OreBands(), "words-" + threads);
        try {
            assertNotNull(generation);
            List<int[]> order = cubes(orderSeed);
            for (int[] c : order) generation.pollCube(c[0], c[1], c[2], true);
            long[] hashes = new long[order.size()];
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            for (int[] c : order) {
                while (generation.pollCube(c[0], c[1], c[2], false) != GeneratorReadyState.READY) {
                    assertTrue("generation timed out", System.nanoTime() < deadline);
                    Thread.sleep(1);
                }
                CubePrimer primer = generation.takeCube(c[0], c[1], c[2]);
                assertNotNull(primer);
                // As the server thread builds the cube: its words packed from the primer.
                WordArray words = Cube.wordsOf(primer);
                long h = 0xcbf29ce484222325L;
                for (int i = 0; i < WordArray.SIZE; i++) h = (h ^ (words == null ? 0 : words.get(i))) * 0x100000001b3L;
                hashes[((c[0] + 2) * 4 + c[1] + 2) * 4 + c[2] + 2] = h;
            }
            long all = 17;
            for (long h : hashes) all = all * 31 + h;
            return all;
        } finally {
            if (generation != null) generation.close();
            CubicChunksConfig.concurrentGenerationThreads = kept;
        }
    }

    @Test public void wordsHashTheSameWithOneWorkerAndWithSeveral() throws InterruptedException {
        long one = wordHash(1, 0);
        assertEquals("four workers, another order", one, wordHash(4, 99));
        assertEquals("eight workers, a third order", one, wordHash(8, 12345));
        System.out.println("Block words hash over 64 generated cubes: " + Long.toHexString(one) + " with 1, 4 and 8 workers");
    }
}
