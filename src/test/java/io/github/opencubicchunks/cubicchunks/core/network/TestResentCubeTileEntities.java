/*
 *  This file is part of Cubic Chunks Mod, licensed under the MIT License (MIT).
 *
 *  Copyright (c) 2015-2021 OpenCubicChunks
 *  Copyright (c) 2015-2021 contributors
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.world.IHeightMap;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.ICubicWorldInternal;
import io.github.opencubicchunks.cubicchunks.core.lighting.ILightingManager;
import io.github.opencubicchunks.cubicchunks.core.world.ClientHeightMap;
import io.github.opencubicchunks.cubicchunks.core.world.ICubeProviderInternal;
import io.github.opencubicchunks.cubicchunks.core.world.IColumnInternal;
import io.github.opencubicchunks.cubicchunks.core.world.column.ColumnTileEntityMap;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import io.github.opencubicchunks.cubicchunks.core.world.cube.CubeSection;
import net.minecraft.block.BlockFurnace;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.profiler.Profiler;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityDispenser;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ITickable;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldProviderSurface;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkPrimer;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.storage.WorldInfo;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.function.Predicate;

/**
 * A cube sent again whole into the cube a client already holds: its tile entities follow its blocks, as they do for
 * the game's own chunk packet and for changes sent one by one.
 */
public class TestResentCubeTileEntities {

    private static final BlockPos POS = new BlockPos(5, 6, 7);
    private static final BlockPos OTHER = new BlockPos(9, 6, 7);
    private final IBlockState furnace = Blocks.FURNACE.getDefaultState();

    @BeforeClass public static void bootstrap() { Bootstrap.register(); }

    private final ClientWorld world = new ClientWorld();
    private final Cube client = world.column.cube;

    /** Sends the client a whole cube with this state at {@link #POS}, and tags as the server's tile entities give. */
    private void send(IBlockState state, NBTTagCompound... tags) {
        send(state, Blocks.AIR.getDefaultState(), tags);
    }

    /** The same with a second state at {@link #OTHER}. */
    private void send(IBlockState state, IBlockState other, NBTTagCompound... tags) {
        Cube server = cube(world, world.column);
        server.getStorage().set(POS.getX(), POS.getY(), POS.getZ(), state);
        server.getStorage().set(OTHER.getX(), OTHER.getY(), OTHER.getZ(), other);
        List<Cube> from = Collections.singletonList(server);
        byte[] data = new byte[WorldEncoder.getEncodedSize(from)];
        WorldEncoder.writeInto(data, out -> WorldEncoder.encodeCubes(out, from));
        List<Cube> to = Collections.singletonList(client);
        PacketCubes.Handler.decode(world, to, data);
        PacketCubes.Handler.applyTags(world, to, Collections.singletonList(Arrays.asList(tags)));
        assertSame("the block arrived", state, client.getBlockState(POS));
    }

    private static NBTTagCompound tag(TileEntity tile, String name) {
        tile.setPos(POS);
        NBTTagCompound tag = tile.writeToNBT(new NBTTagCompound());
        tag.setString("CustomName", name);
        return tag;
    }

    private void assertOnly(TileEntity tile) {
        List<TileEntity> expected = tile == null ? Collections.emptyList() : Collections.singletonList(tile);
        assertEquals("loaded", expected, world.loadedTileEntityList);
        assertEquals("ticking", tile instanceof ITickable ? expected : Collections.emptyList(),
                world.tickableTileEntities);
        assertEquals("in the cube", tile == null ? Collections.emptyMap() : Collections.singletonMap(POS, tile),
                client.getTileEntityMap());
    }

    @Test public void aReplacedMachineIsGoneAndTheNewOneGetsTheTag() {
        send(furnace, tag(new TileEntityFurnace(), "first"));
        TileEntityFurnace first = (TileEntityFurnace) world.getTileEntity(POS);
        assertEquals("first", first.getName());
        assertOnly(first);

        send(Blocks.DISPENSER.getDefaultState(), tag(new TileEntityDispenser(), "second"));
        assertTrue("the replaced one is invalid", first.isInvalid());
        assertEquals("and never saw the other's tag", "first", first.getName());
        TileEntity second = world.getTileEntity(POS);
        assertEquals(TileEntityDispenser.class, second.getClass());
        assertEquals("second", ((TileEntityDispenser) second).getName());
        assertFalse(second.isInvalid());
        assertOnly(second);
    }

    @Test public void aMachineReplacedByAirLeavesNothing() {
        send(furnace);
        TileEntity first = world.getTileEntity(POS);
        assertNotNull(first);

        send(Blocks.AIR.getDefaultState());
        assertTrue(first.isInvalid());
        assertOnly(null);
        assertNull(world.getTileEntity(POS));
    }

    @Test public void anUnchangedMachineStaysTheSameObject() {
        send(furnace, tag(new TileEntityFurnace(), "before"));
        TileEntityFurnace first = (TileEntityFurnace) world.getTileEntity(POS);

        send(furnace, tag(new TileEntityFurnace(), "after"));
        assertSame(first, world.getTileEntity(POS));
        assertFalse(first.isInvalid());
        assertEquals("after", first.getName());
        assertOnly(first);
    }

    @Test public void aTurnedMachineStaysAndForgetsItsCachedState() {
        IBlockState north = furnace.withProperty(BlockFurnace.FACING, EnumFacing.NORTH);
        IBlockState east = furnace.withProperty(BlockFurnace.FACING, EnumFacing.EAST);
        send(north);
        TileEntity first = world.getTileEntity(POS);
        assertEquals(north.getBlock().getMetaFromState(north), first.getBlockMetadata());

        send(east);
        assertSame(first, world.getTileEntity(POS));
        assertEquals(east.getBlock().getMetaFromState(east), first.getBlockMetadata());
        assertOnly(first);
    }

    @Test public void theTileEntityDecidesFromTheRealStates() {
        IBlockState east = furnace.withProperty(BlockFurnace.FACING, EnumFacing.EAST);
        IBlockState[] asked = new IBlockState[2];
        TileEntity picky = new TileEntityFurnace() {
            @Override public boolean shouldRefresh(World in, BlockPos pos, IBlockState before, IBlockState after) {
                asked[0] = before;
                asked[1] = after;
                return true;
            }
        };
        send(furnace);
        world.removeTileEntity(POS);
        world.setTileEntity(POS, picky);
        assertOnly(picky);

        send(east);
        assertSame(furnace, asked[0]);
        assertSame(east, asked[1]);
        assertTrue(picky.isInvalid());
        assertOnly(null);
        TileEntity next = world.getTileEntity(POS);
        assertEquals(TileEntityFurnace.class, next.getClass());
        assertOnly(next);
    }

    @Test public void aTileEntityThatWouldStayGoesWhenTheNewBlockHasNone() {
        TileEntity stubborn = new TileEntityFurnace() {
            @Override public boolean shouldRefresh(World in, BlockPos pos, IBlockState before, IBlockState after) {
                return false;
            }
        };
        send(furnace);
        world.removeTileEntity(POS);
        world.setTileEntity(POS, stubborn);
        assertOnly(stubborn);

        send(Blocks.AIR.getDefaultState());
        assertTrue(stubborn.isInvalid());
        assertOnly(null);
    }

    @Test public void anInvalidOneLeavesTheListsToo() {
        for (IBlockState state : new IBlockState[] {furnace, Blocks.DISPENSER.getDefaultState()}) {
            send(state);
            TileEntity first = world.getTileEntity(POS);
            first.invalidate();
            assertOnly(first);

            send(Blocks.AIR.getDefaultState());
            assertOnly(null);
        }
    }

    /** Removing one may put a new one at another's position: that one stays, whatever became of the one it replaced. */
    @Test public void oneThatArrivesDuringTheRemovalStays() {
        for (boolean replacedIsInvalid : new boolean[] {true, false}) {
            TileEntity newcomer = new TileEntityDispenser();
            boolean[] arrived = new boolean[1];
            class Replacing extends TileEntityFurnace {
                @Override public void invalidate() {
                    super.invalidate();
                    // The cube's order decides which of the two goes first; the newcomer replaces the other.
                    if (!arrived[0]) {
                        arrived[0] = true;
                        BlockPos at = getPos().equals(POS) ? OTHER : POS;
                        if (!replacedIsInvalid) {
                            client.getTileEntityMap().remove(at);
                        }
                        world.setTileEntity(at, newcomer);
                    }
                }
            }
            send(furnace, furnace);
            for (BlockPos pos : new BlockPos[] {POS, OTHER}) {
                world.removeTileEntity(pos);
                world.setTileEntity(pos, new Replacing());
            }

            IBlockState dispenser = Blocks.DISPENSER.getDefaultState();
            send(dispenser, dispenser);
            assertTrue(arrived[0]);
            assertFalse("the newcomer stays valid", newcomer.isInvalid());
            assertSame(newcomer, client.getTileEntityMap().get(newcomer.getPos()));
            assertTrue(world.loadedTileEntityList.contains(newcomer));

            send(Blocks.AIR.getDefaultState());
            world.loadedTileEntityList.clear();
            world.tickableTileEntities.clear();
        }
    }

    private static Cube cube(World world, Column column) {
        return new Cube(null, world, column, new CubePos(0, 0, 0), new CubeSection(0, world.provider.hasSkyLight()), null,
                new HashMap<>(), null) { };
    }

    /** A client column of one cube. Classes are not woven here, so it names what the mod's own column would. */
    private static final class Column extends Chunk implements IColumnInternal {
        final ClientHeightMap heights = new ClientHeightMap(this, getHeightMap());
        final Cube cube;

        Column(World world) {
            super(world, 0, 0);
            cube = TestResentCubeTileEntities.cube(world, this);
            try {
                Field tiles = Chunk.class.getDeclaredField("tileEntities");
                tiles.setAccessible(true);
                tiles.set(this, new ColumnTileEntityMap(this));
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
            markLoaded(true);
        }

        @Override public IBlockState getBlockState(int x, int y, int z) { return cube.getBlockState(x, y, z); }
        @Override public int getX() { return x; }
        @Override public int getZ() { return z; }
        @Override public IHeightMap getOpacityIndex() { return heights; }
        @Override public int getTopYWithStaging(int x, int z) { return heights.getTopBlockY(x, z); }
        @Override public int getHeightValue(int x, int y, int z) { return heights.getTopBlockY(x, z) + 1; }
        @Override public long getSurfaceRecord(int cubeY) { return 0; }
        @Override public void setSurfaceRecord(int cubeY, long record) { throw new AssertionError(); }
        @Override public it.unimi.dsi.fastutil.ints.Int2LongMap getSurfaceRecords() { throw new AssertionError(); }
        @Override public boolean shouldTick() { return false; }
        @Override public Collection<? extends ICube> getLoadedCubes() { return Collections.singletonList(cube); }
        @Override public Iterable<? extends ICube> getLoadedCubes(int first, int last) { return getLoadedCubes(); }
        @Override public ICube getLoadedCube(int y) { return y == 0 ? cube : null; }
        @Override public ICube getCube(int y) {
            assertEquals("only one cube here", 0, y);
            return cube;
        }
        @Override public void addCube(ICube added) { throw new AssertionError(); }
        @Override public ICube removeCube(int y) { throw new AssertionError(); }
        @Override public boolean hasLoadedCubes() { return true; }
        @Override public void preCacheCube(ICube cached) { }
        @Override public ChunkPrimer getCompatGenerationPrimer() { throw new AssertionError(); }
        @Override public void addToStagingHeightmap(ICube added) { }
        @Override public void removeFromStagingHeightmap(ICube removed) { }
    }

    /** A client's world of that one column, with the game's own tile entity lists. */
    private static final class ClientWorld extends World implements ICubicWorldInternal {
        private final ILightingManager lighting = (ILightingManager) Proxy.newProxyInstance(
                ILightingManager.class.getClassLoader(), new Class<?>[] {ILightingManager.class}, (proxy, method, args) -> {
                    throw new AssertionError("no light work: " + method.getName());
                });
        final Column column;

        ClientWorld() {
            super(null, new WorldInfo(new NBTTagCompound()), new WorldProviderSurface(), new Profiler(), true);
            column = new Column(this);
        }

        @Override protected IChunkProvider createChunkProvider() { throw new AssertionError(); }
        @Override protected boolean isChunkLoaded(int x, int z, boolean allowEmpty) { return x == 0 && z == 0; }
        @Override public Chunk getChunk(int x, int z) {
            assertTrue("only one column here", x == 0 && z == 0);
            return column;
        }
        @Override public IBlockState getBlockState(BlockPos pos) { return column.getBlockState(pos); }
        @Override public ILightingManager getLightingManager() { return lighting; }
        @Override public ICubeProviderInternal getCubeCache() { throw new AssertionError(); }
        @Override public boolean isCubicWorld() { return true; }
        @Override public int getMinHeight() { return 0; }
        @Override public int getMaxHeight() { return 256; }
        @Override public int getMinGenerationHeight() { return 0; }
        @Override public int getMaxGenerationHeight() { return 256; }
        @Override public void tickCubicWorld() { throw new AssertionError(); }
        @Override public Cube getCubeFromCubeCoords(int x, int y, int z) { return (Cube) column.getCube(y); }
        @Override public Cube getCubeFromBlockCoords(BlockPos pos) { return (Cube) column.getCube(pos.getY() >> 4); }
        @Override public int getEffectiveHeight(int x, int z) { return column.getHeightValue(x & 15, 0, z & 15); }
        @Override public boolean isBlockColumnLoaded(BlockPos pos) { return true; }
        @Override public boolean isBlockColumnLoaded(BlockPos pos, boolean allowEmpty) { return true; }
        @Override public boolean testForCubes(CubePos first, CubePos last, Predicate<? super ICube> test) {
            throw new AssertionError();
        }
    }
}
