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
package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.world.IColumn;
import io.github.opencubicchunks.cubicchunks.api.world.IHeightMap;
import io.github.opencubicchunks.cubicchunks.api.world.storage.ICubicStorage;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import dev.orthlib.storage.Key;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * Which saves {@link AsyncBatchingCubeIO} publishes as one save unit: a cube whose height-map change is not saved yet
 * goes with its column and the column's other such cubes, a column takes those cubes with it, and any other cube goes
 * alone. The writer's side of a unit is in {@link TestPendingCubeWrites}; this is its callers' side.
 *
 * <p>Rounds take one entry of a kind each here, so a column and cubes that were not published as one unit land in
 * different rounds, and the storage's rounds show which were.
 */
public class TestAsyncBatchingCubeIO {

    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @BeforeClass public static void bootstrap() { Bootstrap.register(); }

    private static final ChunkPos COLUMN = new ChunkPos(3, 5);
    /** Cubes of the column in three cube region files. */
    private static final int LOW = -20, MID = 1, HIGH = 40;

    private int roundEntries;
    private TestPendingCubeWrites.RoundStore storage;
    private Io io;
    private FakeColumn column;

    @Before public void open() throws Exception {
        roundEntries = CubicChunksConfig.storageRoundEntries;
        CubicChunksConfig.storageRoundEntries = 1;
        storage = new TestPendingCubeWrites.RoundStore();
        io = new Io(storage);
        column = new FakeColumn(COLUMN.x, COLUMN.z);
    }

    @After public void close() throws IOException {
        CubicChunksConfig.storageRoundEntries = roundEntries;
        io.close();
    }

    @Test public void aCubeWithAnUnsavedHeightMapChangeIsSavedInOneRoundWithItsColumnAndItsColumnsOtherSuchCubes()
            throws IOException {
        FakeCube low = column.cube(LOW, true), mid = column.cube(MID, true), high = column.cube(HIGH, false);
        FakeCube air = column.cube(2, true);
        air.regenerates = true;

        io.saveCube(low);
        io.flush();

        Set<Object> unit = round(COLUMN);
        assertTrue("the unit holds the saved cube: " + unit, unit.contains(low.getCoords()));
        assertTrue("the unit holds the column's other changed cube: " + unit, unit.contains(mid.getCoords()));
        assertEquals("the unit holds the column and those two cubes only: " + unit, 3, unit.size());
        assertFalse("a cube with no height-map change is not saved with it", written(high.getCoords()));
        assertFalse("a cube that regenerates as it is is not saved with it", written(air.getCoords()));
        assertEquals("the saved cubes are marked saved", 1, low.saves);
        assertEquals(1, mid.saves);
        assertEquals(0, high.saves);
        assertEquals(0, air.saves);
        assertFalse(low.hasUnsavedOpacityChange() || mid.hasUnsavedOpacityChange());
        assertTrue(air.hasUnsavedOpacityChange());
        assertFalse("the column is marked saved", column.modified);
        assertEquals("the light updates ran before the snapshots", 1, io.lightUpdates);
    }

    @Test public void aColumnIsSavedInOneRoundWithItsCubesThatHaveAnUnsavedHeightMapChange() throws IOException {
        FakeCube low = column.cube(LOW, true), mid = column.cube(MID, false), high = column.cube(HIGH, true);

        io.saveColumn(column);
        io.flush();

        Set<Object> unit = round(COLUMN);
        assertTrue(unit + " holds " + low.getCoords(), unit.contains(low.getCoords()));
        assertTrue(unit + " holds " + high.getCoords(), unit.contains(high.getCoords()));
        assertEquals(unit.toString(), 3, unit.size());
        assertFalse(written(mid.getCoords()));
        assertEquals(1, low.saves);
        assertEquals(1, high.saves);
        assertEquals(0, mid.saves);
    }

    @Test public void aColumnWithNoSuchCubesIsSavedAlone() throws IOException {
        column.cube(LOW, false);

        io.saveColumn(column);
        io.flush();

        assertEquals(1, storage.rounds.size());
        assertEquals(java.util.Collections.singleton(COLUMN), storage.rounds.get(0));
    }

    @Test public void aCubeWithNoUnsavedHeightMapChangeIsSavedAloneWithoutItsColumn() throws IOException {
        FakeCube low = column.cube(LOW, false);
        column.cube(MID, true);

        io.saveCube(low);
        io.flush();

        assertEquals(1, storage.rounds.size());
        assertEquals(java.util.Collections.singleton(low.getCoords()), storage.rounds.get(0));
        assertFalse("the column is not saved", written(COLUMN));
        assertEquals(1, low.saves);
    }

    /** The stop's own path, over real region files: files left on probation must not keep a healthy cube from disk. */
    @Test public void closeSavesAHealthyCubeWhileThreeFilesAreOnProbation() throws Exception {
        CubicChunksConfig.storageRoundEntries = 4096;
        FaultIo faults = new FaultIo();
        RegionsCubeStorage regions = new RegionsCubeStorage(temporary.newFolder().toPath(), faults, Runnable::run);
        long[] now = {0};
        regions.nanoTime = () -> now[0];
        for (int region = 0; region < 3; region++) {
            CubePos pos = new CubePos(region * 16, 0, 0);
            Path file = regions.group().store("cubes").fileOf(Key.of(pos.getX(), 0, 0)).toAbsolutePath().normalize();
            regions.usableSpace = path -> 1L << 40;
            faults.beforeWrite = (target, src, position) -> {
                if (target.equals(file)) throw new IOException("Input/output error (planted write)");
            };
            for (int i = 0; i < 3; i++) {
                try { regions.writeCube(pos, tag(1)); fail("the round fails"); } catch (IOException expected) { }
            }
        }
        Set<Path> bad = new java.util.HashSet<>();
        for (int region = 0; region < 3; region++) {
            bad.add(regions.group().store("cubes").fileOf(Key.of(region * 16, 0, 0)).toAbsolutePath().normalize());
        }
        faults.beforeWrite = (target, src, position) -> {
            if (bad.contains(target)) throw new IOException("Input/output error (planted write)");
        };
        Io real = new Io(regions);
        for (int region = 0; region < 3; region++) {
            real.saveCube(new FakeColumn(region * 16, 0).cube(0, false));
        }
        // They are dead, so the writer holds their cubes; the revive takes them back just before the stop.
        now[0] = TimeUnit.MINUTES.toNanos(11);
        regions.reviveFiles();
        assertTrue(regions.allWritable());
        FakeCube healthy = new FakeColumn(48, 0).cube(7, false);
        real.saveCube(healthy);
        try { real.close(); fail("close names what it cannot write"); }
        catch (IOException expected) { assertTrue(expected.getMessage(), expected.getMessage().contains("take no more writes")); }
        assertEquals(tag(7), regions.readCube(healthy.getCoords()));
        regions.close();
    }

    private Set<Object> round(Object entry) {
        Set<Object> found = null;
        for (Set<Object> round : storage.rounds) {
            if (round.contains(entry)) {
                assertTrue(entry + " is written in one round only: " + storage.rounds, found == null);
                found = round;
            }
        }
        assertTrue(entry + " is written: " + storage.rounds, found != null);
        return found;
    }

    private boolean written(Object entry) {
        for (Set<Object> round : storage.rounds) if (round.contains(entry)) return true;
        return false;
    }

    private static NBTTagCompound tag(int value) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setInteger("value", value);
        return tag;
    }

    /** The writer of the real saves, with snapshots a {@link TestPendingCubeWrites.RoundStore} can take. */
    private static final class Io extends AsyncBatchingCubeIO {
        int lightUpdates;

        Io(ICubicStorage storage) throws Exception {
            super(world(), storage);
        }

        @Override void processLightUpdates() { lightUpdates++; }
        @Override NBTTagCompound snapshot(Cube cube) { return tag(cube.getY()); }
        @Override NBTTagCompound snapshot(Chunk column) { return tag(1000); }
    }

    /** A loaded cube with only what the save routing reads of it. */
    private static final class FakeCube extends Cube {
        boolean opacityChanged, regenerates;
        int saves;

        FakeCube(Chunk column, int y) {
            super(null, null, column, new CubePos(column.x, y, column.z), null, null, new HashMap<>(), null);
        }

        @Override public boolean hasUnsavedOpacityChange() { return opacityChanged; }
        @Override public void markOpacityChanged() { opacityChanged = true; }
        @Override public boolean regeneratesAsItIs() { return regenerates; }
        @Override public void markSaved() { saves++; opacityChanged = false; }
    }

    private static final class FakeColumn extends Chunk implements IColumn {
        final Map<Integer, FakeCube> cubes = new TreeMap<>();
        boolean modified = true;

        FakeColumn(int x, int z) {
            super(null, x, z);
        }

        @Override public void setModified(boolean value) { super.setModified(value); modified = value; }

        FakeCube cube(int y, boolean opacityChanged) {
            FakeCube cube = new FakeCube(this, y);
            if (opacityChanged) cube.markOpacityChanged();
            cubes.put(y, cube);
            return cube;
        }

        @Override public int getX() { return x; }
        @Override public int getZ() { return z; }
        @Override public int getHeight(BlockPos pos) { throw new AssertionError("height read"); }
        @Override public int getHeightValue(int x, int y, int z) { throw new AssertionError("height read"); }
        @Override public boolean shouldTick() { return false; }
        @Override public IHeightMap getOpacityIndex() { throw new AssertionError("height map read"); }
        @Override public Collection<? extends ICube> getLoadedCubes() { return cubes.values(); }
        @Override public Iterable<? extends ICube> getLoadedCubes(int first, int last) {
            List<ICube> result = new ArrayList<>();
            for (Map.Entry<Integer, FakeCube> entry : cubes.entrySet())
                if (entry.getKey() >= Math.min(first, last) && entry.getKey() <= Math.max(first, last)) result.add(entry.getValue());
            return result;
        }
        @Override public ICube getLoadedCube(int y) { return cubes.get(y); }
        @Override public ICube getCube(int y) { throw new AssertionError("cube load"); }
        @Override public void addCube(ICube cube) { throw new AssertionError("cube added"); }
        @Override public ICube removeCube(int y) { throw new AssertionError("cube removed"); }
        @Override public boolean hasLoadedCubes() { return !cubes.isEmpty(); }
        @Override public void preCacheCube(ICube cube) { }
    }

    /** A world with only what a failing close reads of it: its dimension. */
    private static WorldServer world() throws Exception {
        WorldServer world = withoutConstructor(WorldServer.class);
        Field provider = net.minecraft.world.World.class.getDeclaredField("provider");
        provider.setAccessible(true);
        provider.set(world, new net.minecraft.world.WorldProviderSurface());
        return world;
    }

    private static <T> T withoutConstructor(Class<T> type) throws Exception {
        Class<?> allocatorType = Class.forName("sun.misc.Unsafe");
        Field singleton = allocatorType.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        return type.cast(allocatorType.getMethod("allocateInstance", Class.class).invoke(singleton.get(null), type));
    }
}
