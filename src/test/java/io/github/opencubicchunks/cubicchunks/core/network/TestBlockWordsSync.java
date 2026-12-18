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
package io.github.opencubicchunks.cubicchunks.core.network;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.core.util.AddressTools;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import io.github.opencubicchunks.cubicchunks.core.world.cube.WordArray;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldProviderSurface;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Random;

/**
 * A client's cube words equal the server's after a whole cube, after changes sent one by one below the clumping
 * threshold, after a whole cube resent above it, and after a change of a word alone.
 */
public class TestBlockWordsSync {

    private static final int[] WIDTHS = {0, 1, 2, 4, 8, 16, 32};

    @BeforeClass public static void bootstrap() { Bootstrap.register(); }

    private static World world() throws Exception {
        Class<?> allocatorType = Class.forName("sun.misc.Unsafe");
        Field singleton = allocatorType.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        WorldServer world = (WorldServer) allocatorType.getMethod("allocateInstance", Class.class)
                .invoke(singleton.get(null), WorldServer.class);
        Field provider = World.class.getDeclaredField("provider");
        provider.setAccessible(true);
        provider.set(world, new WorldProviderSurface());
        Field info = World.class.getDeclaredField("worldInfo");
        info.setAccessible(true);
        info.set(world, new net.minecraft.world.storage.WorldInfo(new net.minecraft.nbt.NBTTagCompound()));
        Field listeners = World.class.getDeclaredField("eventListeners");
        listeners.setAccessible(true);
        listeners.set(world, new java.util.ArrayList<>());
        return world;
    }

    /** A cube of air with storage, its own biomes and the given words. */
    private static Cube cube(World world, CubePos pos, int[] words) {
        Cube cube = new Cube(null, world, null, pos, new ExtendedBlockStorage(pos.getMinBlockY(), true), null,
                new HashMap<>(), null) { };
        cube.setBiomeArray(new byte[64]);
        if (words != null) {
            for (int i = 0; i < words.length; i++) cube.setWord(i, words[i]);
        }
        return cube;
    }

    private static int[] words(Cube cube) {
        int[] out = new int[WordArray.SIZE];
        for (int i = 0; i < out.length; i++) out[i] = cube.getWord(i);
        return out;
    }

    private static int[] randomWords(int bits, long seed) {
        Random random = new Random(seed);
        int distinct = bits == 0 ? 1 : bits == 32 ? WordArray.SIZE : bits == 16 ? WordArray.MOST_AT_16 : 1 << bits;
        int[] values = new int[distinct];
        for (int v = 0; v < distinct; v++) values[v] = bits == 0 ? 3 : random.nextInt();
        int[] words = new int[WordArray.SIZE];
        for (int i = 0; i < words.length; i++) words[i] = values[i < distinct ? i : random.nextInt(distinct)];
        return words;
    }

    /** Encodes cubes as a cube packet does, into a buffer of exactly its computed size, and decodes them. */
    private static int send(List<Cube> from, List<Cube> to) {
        int size = WorldEncoder.getEncodedSize(from);
        byte[] data = new byte[size];
        ByteBuf written = WorldEncoder.writeInto(data, out -> WorldEncoder.encodeCubes(out, from));
        assertEquals("the computed size is the size written", size, written.writerIndex());
        WorldEncoder.readFrom(data, in -> {
            WorldEncoder.decodeCube(in, to, from.get(0).getWorld().provider.hasSkyLight());
            assertFalse("everything read", in.isReadable());
        });
        return size;
    }

    @Test public void wholeCubesCarryTheirWordsAtEveryWidth() throws Exception {
        World world = world();
        StringBuilder line = new StringBuilder("Cube packet bytes for one cube of air with light and biomes:");
        int without = send(Collections.singletonList(cube(world, new CubePos(0, 0, 0), null)),
                Collections.singletonList(cube(world, new CubePos(0, 0, 0), null)));
        line.append(" no words=").append(without);
        for (int bits : WIDTHS) {
            int[] expected = randomWords(bits, bits);
            Cube server = cube(world, new CubePos(1, bits, 2), expected);
            Cube client = cube(world, new CubePos(1, bits, 2), null);
            int size = send(Collections.singletonList(server), Collections.singletonList(client));
            assertArrayEquals("width " + bits, expected, words(client));
            line.append(", ").append(bits).append("b=+").append(size - without);
        }
        System.out.println(line);
    }

    @Test public void aCubeResentWithoutWordsClearsTheClientsAndANullCubeKeepsAlignment() throws Exception {
        World world = world();
        Cube client = cube(world, new CubePos(0, 0, 0), randomWords(4, 1));
        Cube server = cube(world, new CubePos(0, 0, 0), null);
        send(Collections.singletonList(server), Collections.singletonList(client));
        assertNull("the client holds no stale words", client.getWords());

        // Words for a cube whose column is gone before the packet is applied are read past, not into the next cube.
        int[] second = randomWords(8, 2);
        Cube target = cube(world, new CubePos(0, 1, 0), null);
        send(Arrays.asList(cube(world, new CubePos(0, 0, 0), randomWords(16, 3)), cube(world, new CubePos(0, 1, 0), second)),
                Arrays.asList(null, target));
        assertArrayEquals(second, words(target));
    }

    private static PacketCubeBlockChange changes(Cube server, int[] addresses) {
        PacketCubeBlockChange packet = new PacketCubeBlockChange();
        packet.cubePos = server.getCoords();
        packet.localAddresses = new short[addresses.length];
        packet.blockStates = new IBlockState[addresses.length];
        packet.words = new int[addresses.length];
        for (int i = 0; i < addresses.length; i++) {
            int a = addresses[i];
            int x = AddressTools.getLocalX(a), y = AddressTools.getLocalY(a), z = AddressTools.getLocalZ(a);
            packet.localAddresses[i] = (short) a;
            packet.blockStates[i] = server.getBlockState(x, y, z);
            packet.words[i] = server.getWord(WordArray.index(x, y, z));
        }
        packet.heightValues = new int[0];
        return packet;
    }

    private static PacketCubeBlockChange overTheWire(PacketCubeBlockChange packet) {
        ByteBuf buffer = Unpooled.buffer();
        try {
            packet.toBytes(buffer);
            PacketCubeBlockChange read = new PacketCubeBlockChange();
            read.fromBytes(buffer);
            assertFalse(buffer.isReadable());
            return read;
        } finally {
            buffer.release();
        }
    }

    /** The client side of a change: the state (which resets the word when it changes), then the word. */
    private static void apply(Cube client, PacketCubeBlockChange packet) {
        for (int i = 0; i < packet.localAddresses.length; i++) {
            BlockPos pos = client.localAddressToBlockPos(packet.localAddresses[i]);
            if (client.getBlockState(pos) != packet.blockStates[i]) {
                client.onStateWrite(pos);
                client.getStorage().set(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, packet.blockStates[i]);
            }
            PacketCubeBlockChange.applyWord(client, pos, packet.words[i]);
        }
    }

    @Test public void changesBelowTheThresholdAndWordOnlyChangesReachTheClient() throws Exception {
        World world = world();
        int[] start = randomWords(4, 9);
        Cube server = cube(world, new CubePos(0, 0, 0), start);
        Cube client = cube(world, new CubePos(0, 0, 0), null);
        send(Collections.singletonList(server), Collections.singletonList(client));
        assertArrayEquals(start, words(client));

        Random random = new Random(4);
        int[] addresses = new int[40];
        for (int i = 0; i < addresses.length; i++) {
            int x = random.nextInt(16), y = random.nextInt(16), z = random.nextInt(16);
            addresses[i] = AddressTools.getLocalAddress(x, y, z);
            BlockPos pos = new BlockPos(x, y, z);
            switch (i % 4) {
                case 0: // a state change: the word resets
                    server.onStateWrite(pos);
                    server.getStorage().set(x, y, z, Blocks.STONE.getDefaultState());
                    break;
                case 1: // a state change with its word, set atomically
                    server.offerAtomicWord(pos, 0x7000 + i);
                    server.onStateWrite(pos);
                    server.getStorage().set(x, y, z, Blocks.IRON_ORE.getDefaultState());
                    break;
                default: // a word alone, the state as it was
                    server.setWord(pos, random.nextInt());
            }
        }
        PacketCubeBlockChange packet = overTheWire(changes(server, addresses));
        apply(client, packet);
        assertArrayEquals(words(server), words(client));
        for (int a : addresses) {
            BlockPos pos = client.localAddressToBlockPos(a);
            assertEquals(server.getBlockState(pos), client.getBlockState(pos));
        }
        java.util.List<BlockPos> notified = new java.util.ArrayList<>();
        world.addEventListener((net.minecraft.world.IWorldEventListener) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {net.minecraft.world.IWorldEventListener.class}, (proxy, method, args) -> {
                    if (method.getName().equals("notifyBlockUpdate")) notified.add((BlockPos) args[1]);
                    return null;
                }));
        assertTrue("a word change alone is a change", PacketCubeBlockChange.applyWord(client, new BlockPos(0, 0, 0),
                ~client.getWord(new BlockPos(0, 0, 0))));
        assertEquals("and reaches the cube source as a block update", java.util.Collections.singletonList(new BlockPos(0, 0, 0)),
                notified);
        assertFalse("the same word again is none", PacketCubeBlockChange.applyWord(client, new BlockPos(0, 0, 0),
                client.getWord(new BlockPos(0, 0, 0))));
        assertEquals(1, notified.size());

        ByteBuf sized = Unpooled.buffer();
        try {
            changes(server, new int[] {addresses[0]}).toBytes(sized);
            int zeroWord = sized.writerIndex();
            sized.clear();
            server.setWord(client.localAddressToBlockPos(addresses[0]), -1);
            changes(server, new int[] {addresses[0]}).toBytes(sized);
            System.out.println("Block change packet bytes for one change: word 0=" + zeroWord + ", word -1="
                    + sized.writerIndex() + " (a word varint is 1 to 5 bytes)");
        } finally {
            sized.release();
        }
    }

    @Test public void aWholeCubeResentAboveTheThresholdBringsEveryChange() throws Exception {
        World world = world();
        Cube server = cube(world, new CubePos(0, 0, 0), randomWords(2, 5));
        Cube client = cube(world, new CubePos(0, 0, 0), null);
        send(Collections.singletonList(server), Collections.singletonList(client));
        for (int i = 0; i < 600; i++) server.setWord(i * 6, i); // past any clumping threshold
        send(Collections.singletonList(server), Collections.singletonList(client));
        assertArrayEquals(words(server), words(client));
    }
}
