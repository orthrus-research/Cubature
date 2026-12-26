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
package io.github.opencubicchunks.cubicchunks.api.world.word;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldProviderSurface;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.util.BlockSnapshot;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;

/** The word snapshot: what it holds, and when Forge's list takes one. */
public class TestWordSnapshot {

    /** Above the game's own build height: a snapshot looks for a tile entity, and there the world has none to ask. */
    private static final BlockPos POS = new BlockPos(3, 300, -5);

    @BeforeClass public static void bootstrap() { Bootstrap.register(); }

    /** A server world with nothing in it but Forge's snapshot list. */
    private static World world(boolean remote) throws Exception {
        Class<?> allocatorType = Class.forName("sun.misc.Unsafe");
        Field singleton = allocatorType.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        WorldServer world = (WorldServer) allocatorType.getMethod("allocateInstance", Class.class)
                .invoke(singleton.get(null), WorldServer.class);
        Field provider = World.class.getDeclaredField("provider");
        provider.setAccessible(true);
        provider.set(world, new WorldProviderSurface());
        Field isRemote = World.class.getDeclaredField("isRemote");
        isRemote.setAccessible(true);
        isRemote.set(world, remote);
        world.capturedBlockSnapshots = new ArrayList<>();
        return world;
    }

    private static WordSnapshot of(World world, BlockPos pos, int word, int flags) {
        return new WordSnapshot(world, pos, Blocks.STONE.getDefaultState(), word, flags);
    }

    @Test public void itHoldsTheWordAndTheStateThatStays() throws Exception {
        WordSnapshot snapshot = of(world(false), POS, 0xBEEF, 3);
        assertEquals(0xBEEF, snapshot.getWord());
        assertEquals(POS, snapshot.getPos());
        assertSame(Blocks.STONE.getDefaultState(), snapshot.getReplacedBlock());
    }

    @Test public void itsFlagsTellNoNeighborAndNoObserver() throws Exception {
        World world = world(false);
        assertEquals("sent to clients, as asked", 2 | 16, of(world, POS, 1, 3).getFlag());
        assertEquals(2 | 16, of(world, POS, 1, 2).getFlag());
        assertEquals("not sent, as asked", 16, of(world, POS, 1, 0).getFlag());
    }

    @Test public void itIsNoPlainSnapshotOfThePosition() throws Exception {
        World world = world(false);
        assertNotEquals(new BlockSnapshot(world, POS, Blocks.STONE.getDefaultState()), of(world, POS, 1, 2));
    }

    @Test public void nothingIsKeptOutsideAnItemsUse() throws Exception {
        World world = world(false);
        assertFalse(WordSnapshot.capturing(world, POS));
        world.captureBlockSnapshots = true;
        assertTrue(WordSnapshot.capturing(world, POS));
    }

    @Test public void nothingIsKeptOnAClientOrWhileSnapshotsAreRestored() throws Exception {
        World client = world(true);
        client.captureBlockSnapshots = true;
        assertFalse(WordSnapshot.capturing(client, POS));
        World server = world(false);
        server.captureBlockSnapshots = true;
        server.restoringBlockSnapshots = true;
        assertFalse(WordSnapshot.capturing(server, POS));
    }

    @Test public void theEarliestSnapshotOfAPositionStands() throws Exception {
        World world = world(false);
        world.captureBlockSnapshots = true;
        world.capturedBlockSnapshots.add(new BlockSnapshot(world, POS, Blocks.DIRT.getDefaultState()));
        assertFalse("the use changed the state there first", WordSnapshot.capturing(world, POS));
        assertTrue(WordSnapshot.capturing(world, POS.up()));
        world.capturedBlockSnapshots.add(of(world, POS.up(), 5, 2));
        assertFalse("the use changed the word there first", WordSnapshot.capturing(world, POS.up()));
    }

    @Test public void releaseTakesOffThatSnapshotAlone() throws Exception {
        World world = world(false);
        WordSnapshot first = of(world, POS, 5, 2), same = of(world, POS, 5, 2), other = of(world, POS.up(), 6, 2);
        assertEquals("equal as snapshots go", first, same);
        world.capturedBlockSnapshots.add(first);
        world.capturedBlockSnapshots.add(same);
        world.capturedBlockSnapshots.add(other);
        WordSnapshot.release(world, same);
        assertEquals(2, world.capturedBlockSnapshots.size());
        assertSame(first, world.capturedBlockSnapshots.get(0));
        assertSame(other, world.capturedBlockSnapshots.get(1));
        WordSnapshot.release(world, same);
        assertEquals("one not on the list changes nothing", 2, world.capturedBlockSnapshots.size());
    }
}
