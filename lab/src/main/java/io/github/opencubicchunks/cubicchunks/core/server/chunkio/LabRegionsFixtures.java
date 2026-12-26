package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.lab.LabStorageFaults;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.ChunkPos;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * The cubature:regions storage in isolated fixture folders, for the fault matrix and the crash driver. Each fixture is
 * a real storage whose compression and forces run on the calling thread, so the thread's fault scope reaches every
 * file operation through the lab probe. The fixture key is cube (-17, -9, 31), kept from the removed RegionLib matrix, in region
 * file {@code cubes/-2.-1.1.region}.
 */
public final class LabRegionsFixtures {
    static final CubePos KEY = new CubePos(-17, -9, 31);
    /** The matrix's kinds, in order; each names the boundary it faults (see LabRegionsProbe). */
    public static final List<String> MATRIX = Arrays.asList("record-before", "disk-full", "record-partial", "page-partial",
            "root-partial", "rootWrite", "commitForce");
    /**
     * Format 1.1's cases, on a round that holds a column and two of its cubes in three region files
     * ({@link #roundCase}): one file's force fails; that, with its abort note failing twice as well; and the column's
     * file failing until it takes no more writes, which releases the cubes to be saved alone
     * ({@link #deadColumnCase}); the column's file failing only for lack of space, which ends nothing and releases
     * nothing ({@link #fullColumnCase}); and a column's file ended by a lack of space the library cannot recognise,
     * then revived and written again with its cubes ({@link #revivedColumnCase}); and several files that stay bad,
     * with a stop while they are on probation ({@link #stopOnProbationCase}).
     */
    public static final List<String> ROUND_MATRIX = Arrays.asList("round-one-force-fails", "range-note-fails",
            "dead-column-releases-cubes", "full-column-keeps-cubes", "dead-column-revived", "bad-files-stop-on-probation");
    /** The case that needs a small btrfs file system of its own, named by {@link #BTRFS_PROPERTY} ({@link #diskFullCase}). */
    public static final String DISK_FULL_BTRFS = "disk-full-btrfs";
    /** A folder on a small, otherwise empty btrfs file system that the disk-full case may fill. */
    public static final String BTRFS_PROPERTY = "cubiclab.btrfsFaultDir";
    /**
     * The crash boundaries: paused before the root write, before the commit force, and after the round returned; and
     * for a round of a column and two of its cubes in three files, before its first commit force (every root is
     * written) and before its second root write (one root is written).
     */
    public static final List<String> CRASH = Arrays.asList("regions-rootWrite", "regions-commitForce", "regions-after-barrier",
            "regions-round-commitForce", "regions-round-rootWrite");
    /** The column of {@link #KEY}, in {@code columns/-1.0.region}. */
    static final ChunkPos COLUMN = new ChunkPos(KEY.getX(), KEY.getZ());
    /** Another cube of that column, in {@code cubes/-2.0.1.region}. */
    static final CubePos OTHER = new CubePos(KEY.getX(), 7, KEY.getZ());

    private LabRegionsFixtures() {}

    static RegionsCubeStorage open(Path folder) throws IOException {
        return new RegionsCubeStorage(folder, null, Runnable::run);
    }

    /** The cube the fixture stores: random bytes, so its record is about that large. */
    static NBTTagCompound value(int bytes, int seed) {
        byte[] data = new byte[bytes];
        new Random(seed).nextBytes(data);
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setByteArray("fixture", data);
        return nbt;
    }

    /**
     * A cube the crash fixture stores: bytes of a 16-symbol alphabet, which compress to about half, so its records are
     * zstd frames (codec 2) when the storage writes codec 2, and the independent inspector decodes them with libzstd.
     */
    static NBTTagCompound compressible(int bytes, int seed) {
        byte[] data = new byte[bytes];
        Random random = new Random(seed);
        for (int i = 0; i < bytes; i++) data[i] = (byte) random.nextInt(16);
        NBTTagCompound nbt = new NBTTagCompound();
        nbt.setByteArray("fixture", data);
        return nbt;
    }

    /** The value's bytes as the storage keeps them, which the independent inspector compares. */
    static byte[] stored(NBTTagCompound nbt) throws IOException {
        return RegionsCubeStorage.serialize(nbt);
    }

    /** One matrix case: an old value, then the new one written under the fault, then reopen and a retry. */
    static Map<String, Object> matrixCase(Path folder, String kind) throws IOException {
        Files.createDirectories(folder);
        NBTTagCompound previous = value(40, 1), replacement = value(2300, 2);
        boolean threw = false, fired, old = false, newer = false, retry;
        String readFailure = null, failure = null;
        try (RegionsCubeStorage storage = open(folder)) {
            storage.writeCube(KEY, previous);
            try (LabStorageFaults.Scope scope = LabStorageFaults.arm(folder, kind)) {
                try {
                    storage.writeCube(KEY, replacement);
                } catch (IOException expected) {
                    threw = true;
                    failure = expected.toString();
                }
                fired = scope.fired;
            }
        }
        try (RegionsCubeStorage storage = open(folder)) {
            try {
                NBTTagCompound read = storage.readCube(KEY);
                old = previous.equals(read);
                newer = replacement.equals(read);
            } catch (IOException | RuntimeException e) {
                readFailure = e.toString();
            }
            storage.writeCube(KEY, replacement);
            retry = replacement.equals(storage.readCube(KEY));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", "regions:" + kind);
        out.put("injectionObserved", fired);
        out.put("exceptionObserved", threw);
        out.put("failure", failure);
        out.put("oldValueAfterReopen", old);
        out.put("newValueAfterReopen", newer);
        out.put("readFailure", readFailure);
        out.put("retryRecovered", retry);
        out.put("directory", folder.toString());
        // Every kind fails the round before its root is durable. Before the root is written the old value must survive;
        // after a failed force the reopen may adopt the new root, whose records it rewrites and forces first (9.2).
        boolean expected = kind.equals("commitForce") ? old || newer : old;
        out.put("expectedObserved", expected);
        if (!fired || !threw || !expected || !retry) {
            throw new IllegalStateException("Region storage fault harness failed its injection/old-value/retry contract: " + out);
        }
        return out;
    }

    /** A unit's three values: the column, {@link #KEY} and {@link #OTHER}, each from its own seed. */
    static NBTTagCompound[] unit(int bytes, int seed) {
        return new NBTTagCompound[] {compressible(bytes, seed), compressible(bytes, seed + 1), compressible(bytes, seed + 2)};
    }

    /** Writes the unit as one round of three region files. */
    static void writeUnit(RegionsCubeStorage storage, NBTTagCompound[] unit) throws IOException {
        Map<CubePos, byte[]> cubes = new LinkedHashMap<>();
        cubes.put(KEY, stored(unit[1]));
        cubes.put(OTHER, stored(unit[2]));
        storage.writeRound(java.util.Collections.singletonMap(COLUMN, stored(unit[0])), cubes, 0);
    }

    /** Which unit the storage holds, entry by entry: "old", "new", "absent" or "other". */
    static List<String> readUnit(RegionsCubeStorage storage, NBTTagCompound[] old, NBTTagCompound[] newer) throws IOException {
        NBTTagCompound[] read = {storage.readColumn(COLUMN), storage.readCube(KEY), storage.readCube(OTHER)};
        List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            out.add(read[i] == null ? "absent" : read[i].equals(old[i]) ? "old" : read[i].equals(newer[i]) ? "new" : "other");
        }
        return out;
    }

    /**
     * One of {@link #ROUND_MATRIX}: the old unit, then the new one written under the fault, then reopen and a retry.
     *
     * <ul>
     *   <li>{@code round-one-force-fails}: the column's file fails its force. The round aborts whole: every file
     *   returns failed, the abort note is durable, and after reopen every entry reads old.</li>
     *   <li>{@code range-note-fails}: the same, and the note's manifest force fails too, so the abort is pending. The
     *   next round writes the note again first; it fails again, so that round writes nothing. Once the forces take
     *   again (space is freed), the next round makes the note durable and commits, and the reopen reads it new.</li>
     * </ul>
     */
    static Map<String, Object> roundCase(Path folder, String kind) throws IOException {
        if (kind.equals("dead-column-releases-cubes")) return deadColumnCase(folder);
        if (kind.equals("full-column-keeps-cubes")) return fullColumnCase(folder);
        if (kind.equals("dead-column-revived")) return revivedColumnCase(folder);
        if (kind.equals("bad-files-stop-on-probation")) return stopOnProbationCase(folder);
        Files.createDirectories(folder);
        NBTTagCompound[] old = unit(500, 21), newer = unit(1700, 31);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", "regions:" + kind);
        String spec = kind.equals("round-one-force-fails") ? "commitForce" : "commitForce+manifestForce*2";
        boolean threw = false, pendingAfterFirst = false, secondRefused = false, pendingAfterSecond = false;
        List<String> inMemory;
        StorageGroupCounters counters;
        try (RegionsCubeStorage storage = open(folder)) {
            writeUnit(storage, old);
            try (LabStorageFaults.Scope scope = LabStorageFaults.arm(folder, spec)) {
                try {
                    writeUnit(storage, newer);
                } catch (RoundWriteException expected) {
                    threw = expected.failedColumns.size() == 1 && expected.failedCubes.size() == 2;
                    out.put("failure", expected.toString());
                }
                pendingAfterFirst = storage.abortPending();
                if (kind.equals("range-note-fails")) {
                    try {
                        writeUnit(storage, newer);
                    } catch (RoundWriteException expected) {
                        secondRefused = expected.failedColumns.size() == 1 && expected.failedCubes.size() == 2;
                    }
                    pendingAfterSecond = storage.abortPending();
                    out.put("manifestForcesFailed", scope.fired("manifestForce"));
                }
                out.put("regionForcesFailed", scope.fired("commitForce"));
            }
            inMemory = readUnit(storage, old, newer);
            if (kind.equals("range-note-fails")) {
                // Space is freed: the next round makes the note durable, and then commits.
                writeUnit(storage, newer);
                out.put("pendingAfterRecovery", storage.abortPending());
                out.put("afterRecoveryInMemory", readUnit(storage, old, newer));
            }
            counters = StorageGroupCounters.of(storage);
        }
        List<String> reopened, retried;
        try (RegionsCubeStorage storage = open(folder)) {
            reopened = readUnit(storage, old, newer);
            writeUnit(storage, newer);
            retried = readUnit(storage, old, newer);
        }
        out.put("roundFailedWhole", threw);
        out.put("abortPendingAfterFailure", pendingAfterFirst);
        out.put("readsAfterFailure", inMemory);
        out.put("readsAfterReopen", reopened);
        out.put("readsAfterRetry", retried);
        out.put("abortedRounds", counters.abortedRounds);
        out.put("pendingAborts", counters.pendingAborts);
        List<String> allOld = Arrays.asList("old", "old", "old"), allNew = Arrays.asList("new", "new", "new");
        boolean expected;
        if (kind.equals("round-one-force-fails")) {
            expected = threw && !pendingAfterFirst && inMemory.equals(allOld) && reopened.equals(allOld)
                    && counters.abortedRounds == 1 && counters.pendingAborts == 0;
        } else {
            out.put("secondRoundRefused", secondRefused);
            out.put("abortPendingAfterSecond", pendingAfterSecond);
            expected = threw && pendingAfterFirst && secondRefused && pendingAfterSecond && inMemory.equals(allOld)
                    && Boolean.FALSE.equals(out.get("pendingAfterRecovery"))
                    && allNew.equals(out.get("afterRecoveryInMemory")) && reopened.equals(allNew)
                    && counters.abortedRounds == 1 && counters.pendingAborts >= 1;
        }
        expected &= retried.equals(allNew);
        out.put("expectedObserved", expected);
        out.put("directory", folder.toString());
        if (!expected) throw new IllegalStateException("Region storage round fault case failed its contract: " + out);
        return out;
    }

    /** At most how many failed rounds the dead-column case waits for its column's file to take no more writes. */
    static final int DEAD_COLUMN_ROUNDS = 8;

    /**
     * {@code dead-column-releases-cubes}: the real writer and storage, with a save unit of the column and two of its
     * cubes pending over the old unit. The column's file fails its force in every round until the storage takes no more
     * writes to it, and each of those rounds fails whole, with the cubes still linked and unwritten (a column that is
     * only failing is not released). The next round releases the cubes from the dead column and
     * writes them alone; the column stays pending in memory. After reopen the column reads old and the cubes new: in a
     * world, the cubes load apart from their column, and each heals the column's height map from its blocks.
     */
    static Map<String, Object> deadColumnCase(Path folder) throws IOException {
        Files.createDirectories(folder);
        NBTTagCompound[] old = unit(500, 61), newer = unit(1700, 71);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", "regions:dead-column-releases-cubes");
        java.util.List<IOException> reports = new java.util.ArrayList<>();
        // Rounds run only when the case asks for them, on this thread, so the fault scope reaches them.
        PendingCubeWrites.Scheduler byHand = new PendingCubeWrites.Scheduler() {
            @Override public void schedule(Runnable task, long delayMillis) { }
            @Override public void shutdown() { }
        };
        boolean columnDead, cubesWritable, linkedAfter, columnPending, cubesPending, heldWhileFailing = true;
        int failedRounds = 0, forcesFailed;
        long released;
        List<String> inMemory;
        try (RegionsCubeStorage storage = open(folder)) {
            writeUnit(storage, old);
            PendingCubeWrites writes = new PendingCubeWrites(storage, 16, 64, 0, byHand, reports::add);
            Map<CubePos, NBTTagCompound> cubes = new LinkedHashMap<>();
            cubes.put(KEY, newer[1]);
            cubes.put(OTHER, newer[2]);
            writes.putUnit(COLUMN, newer[0], cubes);
            try (LabStorageFaults.Scope scope = LabStorageFaults.arm(folder.resolve("columns"), "commitForce*" + DEAD_COLUMN_ROUNDS)) {
                while (storage.writable(COLUMN) && failedRounds < DEAD_COLUMN_ROUNDS) {
                    writes.writeNext();
                    if (writes.hasFailure()) failedRounds++;
                    // Only failing, not yet released: the cubes stay linked and unwritten, and read old from disk.
                    heldWhileFailing &= writes.linked(KEY) && writes.linked(OTHER) && writes.releasedCubeSaves() == 0
                            && old[1].equals(storage.readCube(KEY)) && old[2].equals(storage.readCube(OTHER));
                }
                forcesFailed = scope.fired("commitForce");
            }
            columnDead = !storage.writable(COLUMN);
            cubesWritable = storage.writable(KEY) && storage.writable(OTHER);
            out.put("deadFiles", storage.deadFiles().size());
            out.put("pendingWhenColumnDied", writes.columns.size() + writes.cubes.size());
            // The column's file is dead: the next round writes the cubes alone.
            writes.writeNext();
            released = writes.releasedCubeSaves();
            linkedAfter = writes.linked(KEY) || writes.linked(OTHER);
            columnPending = writes.holdsColumn(COLUMN);
            cubesPending = writes.holdsCube(KEY) || writes.holdsCube(OTHER);
            out.put("writablePending", writes.writablePending());
            inMemory = readUnit(storage, old, newer);
            writes.stop();
        }
        List<String> reopened;
        try (RegionsCubeStorage storage = open(folder)) {
            reopened = readUnit(storage, old, newer);
        }
        out.put("failedRoundsUntilDead", failedRounds);
        out.put("columnForcesFailed", forcesFailed);
        out.put("cubesHeldWhileFailing", heldWhileFailing);
        out.put("columnFileDead", columnDead);
        out.put("cubeFilesWritable", cubesWritable);
        out.put("cubeSavesReleased", released);
        out.put("cubesStillLinked", linkedAfter);
        out.put("columnStillPending", columnPending);
        out.put("cubesStillPending", cubesPending);
        out.put("readsAfterRelease", inMemory);
        out.put("readsAfterReopen", reopened);
        out.put("reports", reports.size());
        List<String> apart = Arrays.asList("old", "new", "new");
        boolean expected = columnDead && cubesWritable && failedRounds >= 1 && heldWhileFailing && released == 2 && !linkedAfter
                && columnPending && !cubesPending && Integer.valueOf(0).equals(out.get("writablePending"))
                && inMemory.equals(apart) && reopened.equals(apart);
        out.put("expectedObserved", expected);
        out.put("directory", folder.toString());
        if (!expected) throw new IllegalStateException("Dead-column case failed its contract: " + out);
        return out;
    }

    /** Rounds run only when a case asks for them, on its thread, so that the fault scope reaches them. */
    private static final PendingCubeWrites.Scheduler BY_HAND = new PendingCubeWrites.Scheduler() {
        @Override public void schedule(Runnable task, long delayMillis) { }
        @Override public void shutdown() { }
    };

    /** How many rounds the full-column case fails for lack of space: twice the three that end a file. */
    static final int FULL_COLUMN_ROUNDS = 6;

    /**
     * {@code full-column-keeps-cubes} (cub19 L3): the real writer and storage, a save unit pending over the old one, and
     * the column's file failing every record write with English ENOSPC ({@code disk-full}), which the library
     * recognises as lack of space. The free space shows room, as for a quota, so each round waits for a time; the case
     * moves the storage's clock past each wait. After {@link #FULL_COLUMN_ROUNDS} failed rounds no file is dead, the
     * cubes are still linked, unreleased and old on disk; once the writes take, the next round writes the unit whole.
     */
    static Map<String, Object> fullColumnCase(Path folder) throws IOException {
        Files.createDirectories(folder);
        NBTTagCompound[] old = unit(500, 81), newer = unit(1700, 91);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", "regions:full-column-keeps-cubes");
        java.util.List<IOException> reports = new java.util.ArrayList<>();
        boolean heldWhileFull = true, neverDead = true;
        int failedRounds = 0, writesFailed;
        long outOfSpace, released;
        List<String> written;
        try (RegionsCubeStorage storage = open(folder)) {
            writeUnit(storage, old);
            long[] now = {System.nanoTime()};
            storage.nanoTime = () -> now[0];
            PendingCubeWrites writes = new PendingCubeWrites(storage, 16, 64, 0, BY_HAND, reports::add);
            Map<CubePos, NBTTagCompound> cubes = new LinkedHashMap<>();
            cubes.put(KEY, newer[1]);
            cubes.put(OTHER, newer[2]);
            writes.putUnit(COLUMN, newer[0], cubes);
            try (LabStorageFaults.Scope scope = LabStorageFaults.arm(folder.resolve("columns"), "disk-full*" + 2 * FULL_COLUMN_ROUNDS)) {
                for (int i = 0; i < FULL_COLUMN_ROUNDS; i++) {
                    now[0] += java.util.concurrent.TimeUnit.MINUTES.toNanos(11); // past any wait for space
                    writes.writeNext();
                    if (writes.hasFailure()) failedRounds++;
                    neverDead &= storage.allWritable() && storage.writable(COLUMN);
                    heldWhileFull &= writes.linked(KEY) && writes.linked(OTHER) && writes.releasedCubeSaves() == 0
                            && old[1].equals(storage.readCube(KEY)) && old[2].equals(storage.readCube(OTHER));
                }
                writesFailed = scope.fired("disk-full");
            }
            outOfSpace = storage.counters().outOfSpaceFailures();
            out.put("deadFilesWhileFull", storage.deadFiles().size());
            // Room again: the next round writes the unit whole.
            now[0] += java.util.concurrent.TimeUnit.MINUTES.toNanos(11);
            writes.writeNext();
            released = writes.releasedCubeSaves();
            out.put("pendingAfter", writes.columns.size() + writes.cubes.size());
            out.put("failureAfter", writes.hasFailure());
            written = readUnit(storage, old, newer);
            writes.stop();
        }
        List<String> reopened;
        try (RegionsCubeStorage storage = open(folder)) {
            reopened = readUnit(storage, old, newer);
        }
        out.put("failedRoundsWhileFull", failedRounds);
        out.put("columnWritesFailed", writesFailed);
        out.put("outOfSpaceFailures", outOfSpace);
        out.put("neverDead", neverDead);
        out.put("cubesHeldWhileFull", heldWhileFull);
        out.put("cubeSavesReleased", released);
        out.put("readsAfterRoom", written);
        out.put("readsAfterReopen", reopened);
        out.put("reports", reports.size());
        List<String> allNew = Arrays.asList("new", "new", "new");
        boolean expected = failedRounds == FULL_COLUMN_ROUNDS && writesFailed >= FULL_COLUMN_ROUNDS
                && outOfSpace >= FULL_COLUMN_ROUNDS && neverDead && heldWhileFull && released == 0
                && Integer.valueOf(0).equals(out.get("deadFilesWhileFull")) && Integer.valueOf(0).equals(out.get("pendingAfter"))
                && Boolean.FALSE.equals(out.get("failureAfter")) && written.equals(allNew) && reopened.equals(allNew);
        out.put("expectedObserved", expected);
        out.put("directory", folder.toString());
        if (!expected) throw new IllegalStateException("Full-column case failed its contract: " + out);
        return out;
    }

    /**
     * {@code dead-column-revived} (cub19 L4): the real writer and storage, and the column's file failing its record
     * writes with a German quota text ({@code disk-full-unrecognised}), which the library cannot recognise while the
     * free space shows room, so each counts. After three failed rounds the file is dead, and the next round releases the
     * cubes and writes them alone. Then the cause goes, the revive comes due, and a newer unit of the column arrives:
     * the next round takes the file back and writes the column with its cubes, and releases nothing more. Reopened,
     * the storage reads the newer unit whole.
     */
    static Map<String, Object> revivedColumnCase(Path folder) throws IOException {
        Files.createDirectories(folder);
        NBTTagCompound[] old = unit(500, 101), first = unit(1700, 111), second = unit(1900, 121);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", "regions:dead-column-revived");
        java.util.List<IOException> reports = new java.util.ArrayList<>();
        int failedRounds = 0, writesFailed;
        boolean columnDied, cubesReleasedAlone, revivedWhole, notYet;
        long releasedBefore, releasedAfter, revived, outOfSpace, reviveDelay;
        List<String> afterRelease, afterRevive;
        try (RegionsCubeStorage storage = open(folder)) {
            writeUnit(storage, old);
            long[] now = {System.nanoTime()};
            storage.nanoTime = () -> now[0];
            PendingCubeWrites writes = new PendingCubeWrites(storage, 16, 64, 0, BY_HAND, reports::add);
            Map<CubePos, NBTTagCompound> cubes = new LinkedHashMap<>();
            cubes.put(KEY, first[1]);
            cubes.put(OTHER, first[2]);
            writes.putUnit(COLUMN, first[0], cubes);
            try (LabStorageFaults.Scope scope = LabStorageFaults.arm(folder.resolve("columns"), "disk-full-unrecognised*" + DEAD_COLUMN_ROUNDS)) {
                while (storage.writable(COLUMN) && failedRounds < DEAD_COLUMN_ROUNDS) {
                    writes.writeNext();
                    if (writes.hasFailure()) failedRounds++;
                }
                writesFailed = scope.fired("disk-full-unrecognised");
            }
            columnDied = !storage.writable(COLUMN);
            outOfSpace = storage.counters().outOfSpaceFailures();
            reviveDelay = storage.reviveDelayMillis();
            // The file is dead: the next round releases the cubes and writes them alone.
            writes.writeNext();
            releasedBefore = writes.releasedCubeSaves();
            afterRelease = readUnit(storage, old, first);
            cubesReleasedAlone = afterRelease.equals(Arrays.asList("old", "new", "new"));
            // Not yet due: a round leaves the file dead.
            now[0] += java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(reviveDelay - 1000);
            writes.writeNext();
            notYet = !storage.writable(COLUMN) && storage.counters().revivedFiles() == 0;
            // The quota is raised (the fault scope is closed), the revive is due, and a newer unit arrives.
            now[0] += java.util.concurrent.TimeUnit.SECONDS.toNanos(1);
            Map<CubePos, NBTTagCompound> newer = new LinkedHashMap<>();
            newer.put(KEY, second[1]);
            newer.put(OTHER, second[2]);
            writes.putUnit(COLUMN, second[0], newer);
            writes.writeNext();
            releasedAfter = writes.releasedCubeSaves();
            revived = storage.counters().revivedFiles();
            afterRevive = readUnit(storage, old, second);
            revivedWhole = storage.allWritable() && !writes.hasPending() && !writes.hasFailure()
                    && !writes.linked(KEY) && !writes.linked(OTHER);
            out.put("deadFilesAfter", storage.deadFiles().size());
            writes.stop();
        }
        List<String> reopened;
        try (RegionsCubeStorage storage = open(folder)) {
            reopened = readUnit(storage, old, second);
        }
        out.put("failedRoundsUntilDead", failedRounds);
        out.put("columnWritesFailed", writesFailed);
        out.put("outOfSpaceFailures", outOfSpace);
        out.put("columnFileDead", columnDied);
        out.put("reviveDelayMillis", reviveDelay);
        out.put("cubeSavesReleasedWhileDead", releasedBefore);
        out.put("readsAfterRelease", afterRelease);
        out.put("deadUntilDue", notYet);
        out.put("revivedFiles", revived);
        out.put("cubeSavesReleasedAfterRevive", releasedAfter);
        out.put("readsAfterRevive", afterRevive);
        out.put("readsAfterReopen", reopened);
        out.put("reports", reports.size());
        List<String> allNew = Arrays.asList("new", "new", "new");
        boolean expected = columnDied && failedRounds == 3 && writesFailed >= 3 && outOfSpace == 0
                && reviveDelay == RegionsCubeStorage.REVIVE_MIN_MILLIS && releasedBefore == 2 && cubesReleasedAlone && notYet
                && revived == 1 && releasedAfter == 2 && revivedWhole && afterRevive.equals(allNew)
                && Integer.valueOf(0).equals(out.get("deadFilesAfter")) && reopened.equals(allNew);
        out.put("expectedObserved", expected);
        out.put("directory", folder.toString());
        if (!expected) throw new IllegalStateException("Revived-column case failed its contract: " + out);
        return out;
    }

    /** How many column region files the stop-on-probation case keeps bad. */
    static final int BAD_FILES = 6;

    /**
     * {@code bad-files-stop-on-probation}: the real writer and storage, {@link #BAD_FILES} column region files that fail
     * every record write for good ({@code disk-full-unrecognised}), and a healthy cube file; a round takes one region
     * of each kind. Every file dies, the revive comes due, and the round that takes the files back writes one of them
     * and fails, so the rest are on probation. The writer
     * is then flushed, as at a stop: each failed round ends a file and the next follows at once, until the healthy cube
     * is written. The flush throws for the columns, which stay in memory; reopened, they read old and the cube new.
     */
    static Map<String, Object> stopOnProbationCase(Path folder) throws IOException {
        Files.createDirectories(folder);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", "regions:bad-files-stop-on-probation");
        java.util.List<IOException> reports = new java.util.ArrayList<>();
        ChunkPos[] columns = new ChunkPos[BAD_FILES];
        NBTTagCompound[] oldColumns = new NBTTagCompound[BAD_FILES];
        NBTTagCompound oldCube = compressible(500, 200), newCube = compressible(1700, 201), lastCube = compressible(1900, 202);
        int roundsUntilDead = 0, onProbation, writesFailed;
        long revived, revivedByStop;
        boolean threw = false, cubeWaited;
        int deadAfterStop, columnsPending, cubesPending, columnsReadOld = 0;
        try (RegionsCubeStorage storage = open(folder)) {
            Map<ChunkPos, byte[]> seeded = new LinkedHashMap<>();
            for (int i = 0; i < BAD_FILES; i++) {
                columns[i] = new ChunkPos(i * 64, 0);
                oldColumns[i] = compressible(500, 210 + i);
                seeded.put(columns[i], stored(oldColumns[i]));
            }
            storage.writeRound(seeded, java.util.Collections.singletonMap(KEY, stored(oldCube)), 0);
            long[] now = {System.nanoTime()};
            storage.nanoTime = () -> now[0];
            PendingCubeWrites writes = new PendingCubeWrites(storage, 16, 64, 1, 0, BY_HAND, reports::add);
            for (int i = 0; i < BAD_FILES; i++) writes.putColumn(columns[i], compressible(1700, 220 + i));
            writes.putCube(KEY, newCube);
            try (LabStorageFaults.Scope scope = LabStorageFaults.arm(folder.resolve("columns"), "disk-full-unrecognised*1000")) {
                while (storage.deadFiles().size() < BAD_FILES && roundsUntilDead < 8 * BAD_FILES) {
                    writes.writeNext();
                    roundsUntilDead++;
                }
                out.put("deadFilesBeforeRevive", storage.deadFiles().size());
                writes.writeNext(); // no dead file in the way: the cube is written
                // The revive is due; its round fails on one file, which ends it again.
                now[0] += java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(storage.reviveDelayMillis());
                writes.putCube(KEY, lastCube);
                writes.writeNext();
                revived = storage.counters().revivedFiles();
                onProbation = BAD_FILES - storage.deadFiles().size();
                cubeWaited = writes.holdsCube(KEY) && newCube.equals(storage.readCube(KEY));
                try {
                    writes.flush();
                } catch (IOException expected) {
                    threw = true;
                    out.put("stopError", expected.getMessage());
                }
                writesFailed = scope.fired("disk-full-unrecognised");
            }
            revivedByStop = storage.counters().revivedFiles() - revived;
            deadAfterStop = storage.deadFiles().size();
            columnsPending = writes.columns.size();
            cubesPending = writes.cubes.size();
            writes.stop();
        }
        boolean cubeNew;
        try (RegionsCubeStorage storage = open(folder)) {
            cubeNew = lastCube.equals(storage.readCube(KEY));
            for (int i = 0; i < BAD_FILES; i++) {
                if (oldColumns[i].equals(storage.readColumn(columns[i]))) columnsReadOld++;
            }
        }
        out.put("roundsUntilDead", roundsUntilDead);
        out.put("recordWritesFailed", writesFailed);
        out.put("revivedFiles", revived);
        out.put("onProbationAtStop", onProbation);
        out.put("cubeWaitingAtStop", cubeWaited);
        out.put("stopThrew", threw);
        out.put("revivedByStop", revivedByStop);
        out.put("deadFilesAfterStop", deadAfterStop);
        out.put("columnsPending", columnsPending);
        out.put("cubesPending", cubesPending);
        out.put("cubeReadsNewAfterReopen", cubeNew);
        out.put("columnsReadOldAfterReopen", columnsReadOld);
        out.put("reports", reports.size());
        boolean expected = Integer.valueOf(BAD_FILES).equals(out.get("deadFilesBeforeRevive")) && revived == BAD_FILES
                && onProbation == BAD_FILES - 1 && cubeWaited && threw && revivedByStop == 0 && deadAfterStop == BAD_FILES
                && columnsPending == BAD_FILES && cubesPending == 0 && cubeNew && columnsReadOld == BAD_FILES;
        out.put("expectedObserved", expected);
        out.put("directory", folder.toString());
        if (!expected) throw new IllegalStateException("Stop-on-probation case failed its contract: " + out);
        return out;
    }

    /** The counters a case reports, read before its storage closes. */
    static final class StorageGroupCounters {
        long abortedRounds, pendingAborts;

        static StorageGroupCounters of(RegionsCubeStorage storage) {
            StorageGroupCounters c = new StorageGroupCounters();
            c.abortedRounds = storage.counters().abortedRounds();
            c.pendingAborts = storage.counters().pendingAborts();
            return c;
        }
    }

    /**
     * How many rounds the disk-full case lets fail before it frees the space. Four is one more than the failures that
     * would end a file if a recognised lack of space counted, and the writer's backoff keeps the case under the
     * client's 30-second read timeout, which it has to stay under because the matrix runs on the server thread.
     */
    static final int FULL_ROUNDS = Integer.getInteger("cubiclab.diskFullRounds", 4);

    /**
     * {@code disk-full-btrfs}: the real writer and storage in a folder of a small btrfs file system, which the case
     * fills to the last byte. The writer's rounds fail for lack of space and keep every snapshot, and no file dies;
     * once the case frees the space, the writer saves them by itself, with no flush, and the reopened storage reads
     * them all.
     *
     * @param folder a new folder on that file system; the case writes {@code filler.bin} beside it
     */
    static Map<String, Object> diskFullCase(Path folder) throws IOException, InterruptedException {
        Files.createDirectories(folder);
        Path filler = folder.resolveSibling(folder.getFileName() + "-filler.bin");
        NBTTagCompound[] old = unit(500, 41);
        int cubes = 48;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", "regions:" + DISK_FULL_BTRFS);
        out.put("fileSystem", Files.getFileStore(folder).type());
        java.util.List<IOException> reports = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        boolean recovered = false, failedWhileFull = false;
        long fillerBytes = 0, recoveredMillis = -1;
        int failedRounds = 0;
        Map<CubePos, NBTTagCompound> expected = new LinkedHashMap<>();
        try (RegionsCubeStorage storage = open(folder)) {
            writeUnit(storage, old);
            PendingCubeWrites writes = new PendingCubeWrites(storage, 16, 64, 50, reports::add);
            try {
                // Fill the file system, in 1 MiB writes and then smaller ones, until it takes no more.
                try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(filler,
                        java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)) {
                    java.nio.ByteBuffer chunk = java.nio.ByteBuffer.wrap(new byte[1 << 20]);
                    new Random(1).nextBytes(chunk.array());
                    for (int size = 1 << 20; size >= 4096; size >>= 2) {
                        while (true) {
                            chunk.clear().limit(size);
                            try {
                                while (chunk.hasRemaining()) fillerBytes += channel.write(chunk);
                                channel.force(false);
                            } catch (IOException full) {
                                break;
                            }
                        }
                    }
                }
                out.put("fillerBytes", fillerBytes);
                NBTTagCompound column = value(8000, 50);
                writes.putColumn(COLUMN, column);
                for (int i = 0; i < cubes; i++) {
                    CubePos pos = new CubePos(KEY.getX(), i - 24, KEY.getZ());
                    NBTTagCompound nbt = value(60_000, 100 + i);
                    expected.put(pos, nbt);
                    writes.putCube(pos, nbt);
                }
                writes.signal();
                // Full for FULL_ROUNDS failed rounds, past the three failures that end a file.
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
                while (writes.failedRounds() < FULL_ROUNDS && System.nanoTime() < deadline) Thread.sleep(20);
                failedRounds = writes.failedRounds();
                failedWhileFull = failedRounds >= FULL_ROUNDS && writes.hasPending();
                out.put("abortPendingWhileFull", storage.abortPending());
                out.put("deadFilesWhileFull", storage.deadFiles().size());
                out.put("pendingWhileFull", writes.columns.size() + writes.cubes.size());
                out.put("heldBytesWhileFull", writes.heldBytes());
                // Free the space, and let the writer find it by itself.
                Files.delete(filler);
                long freed = System.nanoTime();
                deadline = freed + java.util.concurrent.TimeUnit.SECONDS.toNanos(120);
                while ((writes.hasPending() || writes.hasFailure()) && System.nanoTime() < deadline) Thread.sleep(20);
                recovered = !writes.hasPending() && !writes.hasFailure();
                if (recovered) recoveredMillis = (System.nanoTime() - freed) / 1_000_000;
                out.put("failedRoundsBeforeRecovery", Math.max(failedRounds, writes.failedRounds()));
                out.put("deadFilesAfter", storage.deadFiles().size());
                out.put("abortedRounds", storage.counters().abortedRounds());
                out.put("pendingAborts", storage.counters().pendingAborts());
                out.put("outOfSpaceFailures", storage.counters().outOfSpaceFailures());
                out.put("revivedFiles", storage.counters().revivedFiles());
                if (!recovered) out.put("unsaved", writes.unsaved());
            } finally {
                writes.stop();
                Files.deleteIfExists(filler);
            }
            out.put("reports", reports.size());
            if (!reports.isEmpty()) out.put("firstReport", reports.get(0).getMessage() + " / " + reports.get(0).getCause());
        }
        boolean readsBack = recovered;
        if (recovered) {
            try (RegionsCubeStorage storage = open(folder)) {
                for (Map.Entry<CubePos, NBTTagCompound> e : expected.entrySet()) {
                    readsBack &= e.getValue().equals(storage.readCube(e.getKey()));
                }
                readsBack &= value(8000, 50).equals(storage.readColumn(COLUMN));
            }
        }
        out.put("failedWhileFull", failedWhileFull);
        out.put("recoveredByItself", recovered);
        out.put("recoveredMillisAfterFree", recoveredMillis);
        out.put("readsBackAfterReopen", readsBack);
        // A full disk the library recognises ends no file, while full or after (OrthLib PR 20).
        boolean passed = failedWhileFull && recovered && readsBack && Integer.valueOf(0).equals(out.get("deadFilesWhileFull"))
                && Integer.valueOf(0).equals(out.get("deadFilesAfter"));
        out.put("expectedObserved", passed);
        out.put("directory", folder.toString());
        if (!passed) throw new IllegalStateException("Disk-full recovery failed its contract: " + out);
        return out;
    }

    /** Writes the old value, then pauses the fixture thread at the boundary; the controller ends the process there. */
    static void crash(Path root, String boundary) throws IOException {
        if (boundary.startsWith("regions-round-")) {
            crashRound(root, boundary);
            return;
        }
        NBTTagCompound previous = compressible(600, 11), replacement = compressible(2300, 12);
        Files.write(root.resolve("previous.bin"), stored(previous), java.nio.file.StandardOpenOption.CREATE_NEW);
        Files.write(root.resolve("replacement.bin"), stored(replacement), java.nio.file.StandardOpenOption.CREATE_NEW);
        String kind = boundary.substring("regions-".length());
        try (RegionsCubeStorage storage = open(root)) {
            storage.writeCube(KEY, previous);
            // The receipt names the boundary as the controller asked for it (regions-...), which it checks.
            try (LabStorageFaults.Scope scope = LabStorageFaults.arm(root, "pause-" + kind, boundary)) {
                storage.writeCube(KEY, replacement);
                if (kind.equals("after-barrier")) LabStorageFaults.beforePath(root.resolve("completed"), "after-barrier");
                throw new IOException("Requested crash boundary was not reached");
            }
        }
    }

    /** The unit names, in {@link #unit} order, of the files the round crash fixture writes its values to. */
    static final List<String> UNIT_NAMES = Arrays.asList("column", "key", "other");

    /**
     * A round of a column and two of its cubes in three files: the old unit, then the new one paused before the
     * round's first commit force (every file's root is written, none forced) or before its second root write (one
     * file's root is written). Either way the round never reached its commit point, and recovery must find every entry
     * old, or every entry new where the page cache kept every file's root.
     */
    private static void crashRound(Path root, String boundary) throws IOException {
        NBTTagCompound[] old = unit(600, 61), newer = unit(2300, 71);
        for (int i = 0; i < 3; i++) {
            Files.write(root.resolve("previous-" + UNIT_NAMES.get(i) + ".bin"), stored(old[i]), java.nio.file.StandardOpenOption.CREATE_NEW);
            Files.write(root.resolve("replacement-" + UNIT_NAMES.get(i) + ".bin"), stored(newer[i]), java.nio.file.StandardOpenOption.CREATE_NEW);
        }
        String spec = boundary.equals("regions-round-commitForce") ? "pause-commitForce" : "pause-rootWrite@2";
        try (RegionsCubeStorage storage = open(root)) {
            writeUnit(storage, old);
            try (LabStorageFaults.Scope scope = LabStorageFaults.arm(root, spec, boundary)) {
                writeUnit(storage, newer);
                throw new IOException("Requested crash boundary was not reached");
            }
        }
    }

    private static Map<String, Object> recoverRound(Path root, String boundary) throws IOException {
        NBTTagCompound[] old = unit(600, 61), newer = unit(2300, 71);
        List<String> reads = null, retried;
        String error = null;
        try (RegionsCubeStorage storage = open(root)) {
            try {
                reads = readUnit(storage, old, newer);
            } catch (IOException | RuntimeException e) {
                error = e.toString();
            }
            writeUnit(storage, newer);
            retried = readUnit(storage, old, newer);
        }
        List<String> allOld = Arrays.asList("old", "old", "old"), allNew = Arrays.asList("new", "new", "new");
        // Before the second root write only one file holds the round's root: the round is undecided with k < N, so
        // recovery aborts it. Before the first force every root is in the page cache, which the kill keeps, so
        // recovery may find the round whole and commit it; but never one file new and another old.
        boolean whole = boundary.equals("regions-round-rootWrite") ? allOld.equals(reads)
                : allOld.equals(reads) || allNew.equals(reads);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("boundary", boundary);
        out.put("reads", reads);
        out.put("readFailure", error);
        out.put("retryRecovered", allNew.equals(retried));
        out.put("passed", whole && allNew.equals(retried));
        return out;
    }

    /** After the crash: what the reopened storage holds, then a retry. Returns the recovery record. */
    static Map<String, Object> recover(Path root, String boundary) throws IOException {
        if (boundary.startsWith("regions-round-")) return recoverRound(root, boundary);
        NBTTagCompound previous = compressible(600, 11), replacement = compressible(2300, 12);
        boolean old = false, newer = false, retry;
        String error = null;
        try (RegionsCubeStorage storage = open(root)) {
            try {
                NBTTagCompound read = storage.readCube(KEY);
                old = previous.equals(read);
                newer = replacement.equals(read);
            } catch (IOException | RuntimeException e) {
                error = e.toString();
            }
            storage.writeCube(KEY, replacement);
            retry = replacement.equals(storage.readCube(KEY));
        }
        boolean expected = boundary.equals("regions-after-barrier") ? newer
                : boundary.equals("regions-commitForce") ? old || newer : old;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("boundary", boundary);
        out.put("oldValue", old);
        out.put("newValue", newer);
        out.put("readFailure", error);
        out.put("retryRecovered", retry);
        out.put("passed", expected && retry);
        return out;
    }
}
