package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.ChunkPos;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Faults are confined to a new lab-owned storage directory, separate from the world's region files. */
public final class LabStorageFailureProbe implements AutoCloseable {
    private final FaultStore storage;
    private final PendingCubeWrites writes;
    private final CubePos cube;
    private final ChunkPos column;
    private final NBTTagCompound expectedCube, expectedColumn;
    private boolean complete;
    private int phase, retriesWhileFailing;
    private NBTTagCompound latestCube, latestColumn;

    public LabStorageFailureProbe(Path path, Cube source) throws IOException {
        storage = new FaultStore(path);
        cube = source.getCoords(); column = source.getColumn().getPos();
        expectedCube = IONbtWriter.write(source); expectedColumn = IONbtWriter.write(source.getColumn());
        expectedCube.setInteger("LabStorageRevision", 1); expectedColumn.setInteger("LabStorageRevision", 1);
        writes = new PendingCubeWrites(storage, 16, 64, error -> { });
        writes.putCube(cube, expectedCube); writes.putColumn(column, expectedColumn); writes.signal();
    }

    /**
     * Polled each tick. The writer must keep both snapshots while its rounds fail, try again on its own (with its
     * backoff), let a newer snapshot replace a failed one, and save the newest once the storage takes writes again.
     */
    public boolean observe() throws IOException {
        if (complete) return true;
        switch (phase) {
            case 0:
                if (!writes.hasFailure()) return false;
                NBTTagCompound exposed = writes.readCube(cube);
                exposed.setInteger("LabStorageRevision", -1);
                if (writes.readCube(cube).getInteger("LabStorageRevision") != 1) throw new IllegalStateException("Pending read aliases snapshot");
                if (!writes.hasPending()) throw new IllegalStateException("Failed round discarded snapshots");
                latestCube = expectedCube.copy(); latestColumn = expectedColumn.copy();
                latestCube.setInteger("LabStorageRevision", 2); latestColumn.setInteger("LabStorageRevision", 2);
                writes.putCube(cube, latestCube); writes.putColumn(column, latestColumn); writes.signal();
                phase = 1;
                return false;
            case 1:
                if (storage.attempts.get() < 2) return false;
                if (!writes.hasPending() || writes.failedRounds() < 2) throw new IllegalStateException("A failed retry discarded snapshots");
                if (writes.readCube(cube).getInteger("LabStorageRevision") != 2) throw new IllegalStateException("The newer snapshot did not replace the failed one");
                retriesWhileFailing = storage.attempts.get();
                storage.fail = false;
                phase = 2;
                return false;
            default:
                if (writes.hasPending() || writes.hasFailure()) return false;
                if (!latestCube.equals(storage.readCube(cube)) || !latestColumn.equals(storage.readColumn(column)))
                    throw new IllegalStateException("Recovery did not persist latest snapshots");
                writes.flush();
                complete = true;
                return true;
        }
    }

    public Map<String, Object> summary() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("passed", complete); result.put("failedRoundsBeforeRecovery", retriesWhileFailing);
        result.put("writeAttempts", storage.attempts.get()); result.put("persistedRevision", complete ? 2 : null);
        result.put("boundary", "Actual writer and cubature:regions storage with synthetic pre-round IOExceptions; the writer retries on its own after its backoff; separate lab directory, no power-loss or physical disk-fault test.");
        return result;
    }

    @Override public void close() throws IOException { writes.stop(); storage.close(); }

    /** The real cubature:regions storage, with every round failing before it reaches the storage while {@link #fail}. */
    private static final class FaultStore implements CubeRoundStorage {
        final AtomicInteger attempts = new AtomicInteger(); volatile boolean fail = true;
        private final RegionsCubeStorage storage;
        FaultStore(Path path) throws IOException { storage = new RegionsCubeStorage(path); }
        @Override public byte[] serializeValue(NBTTagCompound nbt) throws IOException { return storage.serializeValue(nbt); }
        @Override public void writeRound(Map<ChunkPos, byte[]> columns, Map<CubePos, byte[]> cubes, long serializeNanos) throws IOException {
            attempts.incrementAndGet();
            if (fail) throw new IOException("Lab-injected storage write failure");
            storage.writeRound(columns, cubes, serializeNanos);
        }
        @Override public boolean columnExists(ChunkPos pos) throws IOException { return storage.columnExists(pos); }
        @Override public boolean cubeExists(CubePos pos) throws IOException { return storage.cubeExists(pos); }
        @Override public NBTTagCompound readColumn(ChunkPos pos) throws IOException { return storage.readColumn(pos); }
        @Override public NBTTagCompound readCube(CubePos pos) throws IOException { return storage.readCube(pos); }
        @Override public void writeColumn(ChunkPos pos, NBTTagCompound nbt) throws IOException { throw new UnsupportedOperationException("rounds only"); }
        @Override public void writeCube(CubePos pos, NBTTagCompound nbt) throws IOException { throw new UnsupportedOperationException("rounds only"); }
        @Override public void forEachColumn(Consumer<ChunkPos> callback) throws IOException { storage.forEachColumn(callback); }
        @Override public void forEachCube(Consumer<CubePos> callback) throws IOException { storage.forEachCube(callback); }
        @Override public void flush() throws IOException { storage.flush(); }
        @Override public void close() throws IOException { storage.close(); }
    }
}
