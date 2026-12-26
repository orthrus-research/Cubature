package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.storage.ICubicStorage;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.ChunkPos;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Per-storage writer. Snapshots it could not write stay pending and readable, and it writes them again.
 *
 * <p>When a round fails (a region file failed, an aborted round's note is not yet durable, the storage refuses
 * writing), every snapshot it held stays pending, and the background writer tries again: the next round waits
 * {@link #RETRY_MIN_MILLIS}, doubling while rounds keep failing, up to {@link #RETRY_MAX_MILLIS}. A failed round that
 * ended a region file ({@link CubeRoundStorage#filesEnded}) is followed at once instead, by a round without it, so
 * that several bad files taken back together do not hold up the rest of the dimension. The first failure is
 * reported at once, and then at most once every {@link #REPORT_EVERY_MILLIS} while it lasts; the dimension goes on
 * saving whatever the storage still takes. An entry the storage cannot write now (its region file failed for good,
 * {@link CubeRoundStorage#writable}) stays pending and readable without being tried, and an explicit flush names it.
 * Between its background rounds, never in a flush, the writer lets the storage take such files back on its own
 * backoff ({@link CubeRoundStorage#reviveFiles}); their entries then go into the next round, and a writer left with only
 * such entries wakes for that. A file taken back is on probation until a round writes it; one with no pending entry
 * is taken off before the next round ({@link CubeRoundStorage#endIdleProbation}).
 *
 * <p>For a {@link CubeRoundStorage} one batch is a whole round: the pending entries of many regions, taken a region at
 * a time until the round holds {@code roundLimit} entries of a kind, and written as one storage round, so a gather
 * window's saves commit each region file once and force the files together. A round commits in every region file or
 * in none, so a round that fails keeps all its entries. An entry the storage refuses as too large is kept in memory, readable, and is not written
 * again until a newer snapshot of it replaces it.
 *
 * <p>Save units ({@link #putUnit}): a column published with cubes of its own is linked to them, and the writer of a
 * {@link CubeRoundStorage} writes a column and every cube linked to it in the same round, or none of them. The
 * round's limits are soft for that: a round that takes any member of a unit takes all of them, past
 * {@code roundLimit} and {@code roundBytes} if need be. A unit with a cube the storage cannot write stays pending
 * whole. A cube stays linked to its column until a round writes the two together; a newer snapshot of either, unit
 * or not, keeps the link, so a column snapshot can never reach the disk without the cubes it agrees with. Two
 * exceptions write part of a unit, where holding it would lose more: a cube the storage refuses as too large leaves
 * its unit, as it can never be written, and the rest of the unit is written without it; and the cubes of a column
 * the storage takes no more writes for are released from it and written alone ({@link #releaseFromDeadColumns}).
 * Released cubes are not linked again when the column's file is taken back. Those still pending then (their round
 * failed, or had no room for them) may follow the column in a later round, so that the disk holds a newer column over
 * an older cube until they do. Design F heals all of these pairings as the cubes load.
 */
final class PendingCubeWrites {
    final Map<ChunkPos, NBTTagCompound> columns = new ConcurrentHashMap<>();
    final Map<CubePos, NBTTagCompound> cubes = new ConcurrentHashMap<>();
    /** Snapshots the storage refused as over its size limit: readable, never retried as they are. */
    final Map<ChunkPos, NBTTagCompound> refusedColumns = new ConcurrentHashMap<>();
    final Map<CubePos, NBTTagCompound> refusedCubes = new ConcurrentHashMap<>();
    // Entries are grouped by the region file of cubature:regions that holds them: 32 x 32 columns, 16 x 16 x 16 cubes.
    private final RegionOrder<ChunkPos> columnOrder = new RegionOrder<>(
            pos -> new Region(pos.x >> 5, 0, pos.z >> 5));
    private final RegionOrder<CubePos> cubeOrder = new RegionOrder<>(
            pos -> new Region(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4));
    /**
     * For a {@link CubeRoundStorage}: the cubes each pending column must be written with, each by the stamp of the
     * unit that linked it last. Under the publication monitor.
     */
    private final Map<ChunkPos, Map<CubePos, Long>> links = new java.util.HashMap<>();
    /** The stamp of the last unit published; under the publication monitor. */
    private long unitStamp;
    // Fair: a flush or close waiting for the writer gets it after the current batch, instead of the
    // background writer re-taking it until the whole backlog is drained.
    private final ReentrantLock writer = new ReentrantLock(true);
    private final AtomicBoolean scheduled = new AtomicBoolean();
    /** Whether a wake for the storage's next revive is scheduled ({@link #signalRevive}). */
    private final AtomicBoolean reviveScheduled = new AtomicBoolean();
    private final ICubicStorage storage;
    private final Scheduler scheduler;
    private final Consumer<IOException> reportFailure;
    private final int columnLimit;
    private final int cubeLimit;
    private final long gatherMillis;
    /** Whether the storage writes a batch as one round across regions ({@link CubeRoundStorage}). */
    private final boolean rounds;
    private final int roundLimit;
    /** For a {@link CubeRoundStorage}: the serialized bytes a round may hold, past which it takes no more entries. */
    private final long roundBytes;
    /** How long the background writer waits after a failed round before the next, at first and at most. */
    static final long RETRY_MIN_MILLIS = 1000, RETRY_MAX_MILLIS = 30_000;
    /** A failure that lasts is reported at most this often. */
    static final long REPORT_EVERY_MILLIS = 60_000;
    /** The failure of the last round, or of a flush, while snapshots stay unsaved; null once a round writes again. */
    private volatile IOException failure;
    /** Rounds that failed in a row: the backoff of the next. Written under the writer lock. */
    private volatile int failedRounds;
    /** Rounds that failed so far, never reset; written under the writer lock. */
    private volatile long roundFailures;
    /** When the failure was last reported, in nanoseconds; written under the writer lock. */
    private long lastReport;
    /** Publications so far, written under the publication monitor: a round that found nothing it could write leaves
     *  the writer idle until the next one. */
    private volatile long publications;
    /** {@link #publications} when the last round found only entries it could not write, or -1. */
    private volatile long stalledAt = -1;
    /** The last background round failed and ended a file, so the next does not wait. Written under the writer lock. */
    private volatile boolean retryAtOnce;
    // Entries written so far, read without the lock by a drain round to know when its share is done. The
    // non-atomic += is safe: only writeBatch updates it, and always under the writer lock.
    private volatile long written;
    // Set by flush for its duration, under the writer lock, so its batches take whole regions.
    private boolean wholeRegions;
    // Written and read under the writer lock.
    private long lastRoundBytes;
    /**
     * Pending entries no round can write in this process, as of the last round: their region file takes no more
     * writes ({@link CubeRoundStorage#writable}). Written under the publication monitor, read by any thread.
     */
    private volatile int stuck;
    /**
     * Cube saves released from a column whose region file takes no more writes, to be written without it
     * ({@link #releaseFromDeadColumns}): a cube released again by a newer unit counts again. And the columns warned of
     * while their file stays dead. Both under the publication monitor.
     */
    private long releasedSaves;
    private final Set<ChunkPos> releaseWarned = new java.util.HashSet<>();
    /** Snapshots held in memory past which the writer warns, and again at each doubling. */
    static final long HELD_WARN_BYTES = 256L << 20;
    /** How often, at most, a writer that cannot write everything adds up the bytes it holds. */
    static final long HELD_CHECK_MILLIS = 10_000;
    /** The held bytes last warned of (0 while none was), and when they were last added up; under the writer lock. */
    private long heldWarned, lastHeldCheck = System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(HELD_CHECK_MILLIS);

    /** Runs drain rounds after the gather window. Tests drive it by hand. */
    interface Scheduler {
        /** @throws RejectedExecutionException once shut down */
        void schedule(Runnable task, long delayMillis);

        /** Accepts no new rounds; rounds already scheduled still run. */
        void shutdown();
    }

    PendingCubeWrites(ICubicStorage storage, int columnLimit, int cubeLimit, Consumer<IOException> reportFailure) {
        this(storage, columnLimit, cubeLimit, 0, reportFailure);
    }

    /**
     * @param gatherMillis how long the background writer waits after the first publication before a drain round, so
     *     a region's snapshots share batches and each batch's durability forces cover more entries. A round writes
     *     what was pending when it began; later publications wait for the next window, so a steady stream of saves
     *     cannot keep the writer in small batches. An explicit flush, a close and {@link #writeNext} never wait.
     */
    PendingCubeWrites(ICubicStorage storage, int columnLimit, int cubeLimit, long gatherMillis,
            Consumer<IOException> reportFailure) {
        this(storage, columnLimit, cubeLimit, gatherMillis, writerThread(), reportFailure);
    }

    PendingCubeWrites(ICubicStorage storage, int columnLimit, int cubeLimit, long gatherMillis, Scheduler scheduler,
            Consumer<IOException> reportFailure) {
        this(storage, columnLimit, cubeLimit, CubicChunksConfig.storageRoundEntries, gatherMillis, scheduler,
                reportFailure);
    }

    PendingCubeWrites(ICubicStorage storage, int columnLimit, int cubeLimit, int roundLimit, long gatherMillis,
            Scheduler scheduler, Consumer<IOException> reportFailure) {
        this(storage, columnLimit, cubeLimit, roundLimit, (long) CubicChunksConfig.storageRoundMegabytes << 20,
                gatherMillis, scheduler, reportFailure);
    }

    /**
     * @param roundLimit for a {@link CubeRoundStorage}: a round takes whole regions until it holds this many entries
     *     of a kind; the bounded batch limits then do not apply
     * @param roundBytes for a {@link CubeRoundStorage}: a round stops taking entries once their serialized bytes would
     *     pass this, after its first entry; the rest stay pending for the next round
     */
    PendingCubeWrites(ICubicStorage storage, int columnLimit, int cubeLimit, int roundLimit, long roundBytes,
            long gatherMillis, Scheduler scheduler, Consumer<IOException> reportFailure) {
        if (columnLimit < 1 || cubeLimit < 1 || roundLimit < 1 || roundBytes < 1) throw new IllegalArgumentException("Batch limits must be positive");
        if (gatherMillis < 0) throw new IllegalArgumentException("Gather window must not be negative");
        this.storage = storage;
        this.columnLimit = columnLimit;
        this.cubeLimit = cubeLimit;
        this.gatherMillis = gatherMillis;
        this.rounds = storage instanceof CubeRoundStorage;
        this.roundLimit = roundLimit;
        this.roundBytes = roundBytes;
        this.scheduler = scheduler;
        this.reportFailure = reportFailure;
    }

    private static Scheduler writerThread() {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "CubicChunks storage writer");
            thread.setDaemon(true);
            return thread;
        });
        return new Scheduler() {
            @Override public void schedule(Runnable task, long delayMillis) {
                executor.schedule(task, delayMillis, TimeUnit.MILLISECONDS);
            }

            @Override public void shutdown() { executor.shutdown(); }
        };
    }

    /** A column with no cubes of its own: its links to cubes published before stay. */
    void putColumn(ChunkPos pos, NBTTagCompound nbt) {
        putUnit(pos, nbt, Collections.emptyMap());
    }

    /**
     * Publishes a column and cubes of that column, snapshotted in the same tick, as one unit under one monitor entry:
     * the writer never writes the column without these cubes, nor these cubes without the column, except as the
     * class describes (a cube refused as too large, or a column the storage takes no more writes for). A newer unit
     * replaces the older one's snapshots, and the cubes of both stay linked until a round writes them.
     *
     * @throws IllegalArgumentException if a cube is not in the column
     */
    synchronized void putUnit(ChunkPos pos, NBTTagCompound column, Map<CubePos, NBTTagCompound> unitCubes) {
        Map<CubePos, Long> linked = null;
        if (rounds && !unitCubes.isEmpty()) {
            for (CubePos cube : unitCubes.keySet()) {
                if (cube.getX() != pos.x || cube.getZ() != pos.z) {
                    throw new IllegalArgumentException("Cube " + cube + " is not in column " + pos);
                }
            }
            linked = links.computeIfAbsent(pos, ignored -> new java.util.HashMap<>());
        }
        long stamp = ++unitStamp;
        // Published before the refused copy leaves, so a reader always finds one of them.
        if (columns.put(pos, column) == null) columnOrder.addLast(pos);
        refusedColumns.remove(pos);
        for (Map.Entry<CubePos, NBTTagCompound> e : unitCubes.entrySet()) {
            if (cubes.put(e.getKey(), e.getValue()) == null) cubeOrder.addLast(e.getKey());
            refusedCubes.remove(e.getKey());
            if (linked != null) linked.put(e.getKey(), stamp);
        }
        publications++;
    }

    synchronized void putCube(CubePos pos, NBTTagCompound nbt) {
        if (cubes.put(pos, nbt) == null) cubeOrder.addLast(pos);
        refusedCubes.remove(pos);
        publications++;
    }

    NBTTagCompound readColumn(ChunkPos pos) {
        NBTTagCompound nbt = columns.get(pos);
        if (nbt == null) nbt = refusedColumns.get(pos);
        return nbt == null ? null : nbt.copy();
    }

    NBTTagCompound readCube(CubePos pos) {
        NBTTagCompound nbt = cubes.get(pos);
        if (nbt == null) nbt = refusedCubes.get(pos);
        return nbt == null ? null : nbt.copy();
    }

    /** Whether the writer holds a snapshot of the column: pending, or refused and kept in memory. */
    boolean holdsColumn(ChunkPos pos) { return columns.containsKey(pos) || refusedColumns.containsKey(pos); }

    boolean holdsCube(CubePos pos) { return cubes.containsKey(pos) || refusedCubes.containsKey(pos); }

    /** Whether the pending cube must be written with its column. */
    synchronized boolean linked(CubePos pos) {
        Map<CubePos, Long> linked = links.get(new ChunkPos(pos.getX(), pos.getZ()));
        return linked != null && linked.containsKey(pos);
    }

    /** Snapshots kept only in memory because the storage refused them as too large. */
    int refusedCount() { return refusedColumns.size() + refusedCubes.size(); }

    boolean hasPending() { return !columns.isEmpty() || !cubes.isEmpty(); }
    /** Whether the last round, or flush, failed and snapshots stay unsaved because of it. */
    boolean hasFailure() { return failure != null; }
    IOException failure() { return failure; }
    /** Rounds that failed in a row. */
    int failedRounds() { return failedRounds; }
    /** Rounds that failed so far, a flush's included, even one whose failure the flush's extra round recovered. */
    long roundFailures() { return roundFailures; }

    /**
     * Pending entries a round can still write: those of region files that take no more writes in this process (as of
     * the last round) left out, since they wait for nothing and can never be written.
     */
    int writablePending() { return Math.max(0, columns.size() + cubes.size() - stuck); }

    /**
     * Whether periodic autosave may add snapshots: fewer than {@code threshold} pending entries a round can still
     * write. Entries stuck in a dead region file do not count, so one such file never stops autosave for the rest of
     * the dimension.
     */
    boolean takesAutosave(int threshold) { return writablePending() < threshold; }

    /**
     * About how many heap bytes the snapshots the writer holds take: pending, and refused as too large. It walks every
     * snapshot, so it is meant for reports, not for every tick.
     */
    long heldBytes() {
        long bytes = 0;
        for (NBTTagCompound nbt : columns.values()) bytes += NbtBytes.estimate(nbt);
        for (NBTTagCompound nbt : cubes.values()) bytes += NbtBytes.estimate(nbt);
        for (NBTTagCompound nbt : refusedColumns.values()) bytes += NbtBytes.estimate(nbt);
        for (NBTTagCompound nbt : refusedCubes.values()) bytes += NbtBytes.estimate(nbt);
        return bytes;
    }

    void signal() {
        if (!hasPending() || !scheduled.compareAndSet(false, true)) return;
        // One round per gather window: publications before it ends join the round; those during it start the next.
        // After a failed round, the next waits out the backoff instead.
        try {
            scheduler.schedule(this::runRound, nextDelayMillis());
        } catch (RejectedExecutionException stopped) {
            // Stopped by close, which drained the queue first; a round ending afterwards has nothing to hand on.
            scheduled.set(false);
        }
    }

    /**
     * The gather window; after {@code n} failed rounds in a row, 1 s doubled n - 1 times, at most 30 s; none after a
     * failed round that ended a file ({@link #retryAtOnce}).
     */
    long nextDelayMillis() {
        if (retryAtOnce) return 0;
        int n = failedRounds;
        if (n == 0) return gatherMillis;
        return Math.max(gatherMillis, Math.min(RETRY_MAX_MILLIS, RETRY_MIN_MILLIS << Math.min(n - 1, 5)));
    }

    private void runRound() {
        long failedBefore = roundFailures;
        try {
            drainRound();
        } catch (Throwable unexpected) {
            // writeNext reports batch I/O failures. Anything else (an Error from the backend, a throwing report)
            // would otherwise vanish into the executor's future. Keep the work and try again after the backoff, as
            // for I/O. A round this one already counted as failed means the report of that I/O failure threw: log
            // the I/O failure, with the report's own error suppressed (a few at most, as the failure may last).
            IOException held;
            writer.lock();
            try {
                boolean counted = roundFailures != failedBefore && failure != null;
                if (!counted) {
                    failure = new IOException("Cube storage writer round failed", unexpected);
                    failedRounds++;
                    roundFailures++;
                } else if (failure != unexpected && failure.getSuppressed().length < 4) {
                    failure.addSuppressed(unexpected);
                }
                held = failure;
                retryAtOnce = false;
            } finally {
                writer.unlock();
            }
            CubicChunks.LOGGER.error("Cube storage writer round failed; snapshots retained, and the writer tries again.",
                    held);
        } finally {
            scheduled.set(false);
            // A publication during worker exit must not be stranded; a round that found only entries it cannot write
            // waits for the next publication instead of turning over, or until the storage takes a dead file back.
            if (stalledAt != publications) signal();
            else signalRevive();
        }
    }

    /**
     * A writer left with only entries no round can write wakes when the storage would take a dead file back
     * ({@link CubeRoundStorage#reviveDelayMillis}), so that an idle dimension still writes them once it can.
     */
    private void signalRevive() {
        if (!rounds || !hasPending()) return;
        long delay = ((CubeRoundStorage) storage).reviveDelayMillis();
        // A wake of its own, so that a publication meanwhile still starts its round after the gather window.
        if (delay < 0 || !reviveScheduled.compareAndSet(false, true)) return;
        try {
            scheduler.schedule(() -> {
                reviveScheduled.set(false);
                signal();
            }, delay);
        } catch (RejectedExecutionException stopped) {
            reviveScheduled.set(false);
        }
    }

    /**
     * One round of the background drain: the entries pending as it begins, in bounded batches, and no more. Writes
     * from other owners meanwhile ({@link #writeNext} from a tick) count toward the round's share.
     */
    void drainRound() {
        long share = columns.size() + cubes.size(), start = written;
        while (written - start < share && writeNext()) { /* bounded batches, one owner */ }
    }

    boolean writeNext() {
        writer.lock();
        try {
            if (!hasPending()) return false;
            long seen = publications;
            boolean took;
            long ended = filesEnded();
            retryAtOnce = false;
            try {
                took = writeBatch();
            } catch (IOException e) {
                // The next round goes without the files this one ended, so it does not wait. Each such round leaves one
                // file fewer to write, so they do not repeat without end.
                retryAtOnce = filesEnded() > ended;
                roundFailed(e);
                stalledAt = -1; // a failed round is retried after the backoff, not left for the next publication
                return false;
            }
            if (!took) {
                stalledAt = seen;
                return false;
            }
            stalledAt = -1;
            roundWrote();
            if (stuck > 0) checkHeld(System.nanoTime());
            return hasPending();
        } finally {
            writer.unlock();
        }
    }

    /** Under the writer lock: the round kept its snapshots; report it now, or once a minute while it lasts. */
    private void roundFailed(IOException e) {
        failure = e;
        roundFailures++;
        int n = ++failedRounds;
        long now = System.nanoTime();
        if (n > 1 && now - lastReport < TimeUnit.MILLISECONDS.toNanos(REPORT_EVERY_MILLIS)) {
            checkHeld(now);
            return;
        }
        lastReport = now;
        long held = heldBytes();
        String counters = storageCounters();
        reportFailure.accept(new IOException("Cubature could not save " + columns.size() + " columns and " + cubes.size()
                + " cubes, about " + mib(held) + " MiB in memory (" + n + (n == 1 ? " failed round" : " failed rounds in a row")
                + "); they stay in memory, and the writer tries again in " + nextDelayMillis() + " ms"
                + (counters == null ? "" : "; " + counters), e));
        warnHeld(held, now);
    }

    /**
     * Under the writer lock, while the writer cannot write everything it holds: at most every
     * {@link #HELD_CHECK_MILLIS}, adds up the held bytes and warns past {@link #HELD_WARN_BYTES}.
     */
    private void checkHeld(long now) {
        if (now - lastHeldCheck < TimeUnit.MILLISECONDS.toNanos(HELD_CHECK_MILLIS)) return;
        warnHeld(heldBytes(), now);
    }

    /** Under the writer lock: warns once the held bytes pass the threshold, and again each time they double. */
    private void warnHeld(long held, long now) {
        lastHeldCheck = now;
        if (held < HELD_WARN_BYTES) {
            if (held < HELD_WARN_BYTES / 2) heldWarned = 0;
            return;
        }
        if (heldWarned != 0 && held < heldWarned * 2) return;
        heldWarned = held;
        CubicChunks.LOGGER.warn("Cubature holds about {} MiB of unsaved snapshots in memory ({} columns and {} cubes "
                + "pending, {} refused), past the {} MiB it warns at; they grow with every chunk that unloads until the "
                + "storage writes again, and a server that runs out of heap loses them all. Free the disk, or stop the "
                + "server: {}", mib(held), columns.size(), cubes.size(), refusedCount(), mib(HELD_WARN_BYTES),
                failure == null ? "some region files take no more writes" : failure.getMessage());
    }

    private static long mib(long bytes) { return (bytes + (1 << 19)) >> 20; }

    /** Under the writer lock: a round wrote; a failure before it is over. */
    private void roundWrote() {
        int n = failedRounds;
        if (n > 0) {
            CubicChunks.LOGGER.warn("Cube storage writes again after {} failed rounds", n);
        }
        failedRounds = 0;
        failure = null;
    }

    /**
     * Caller must exclude publishers. A failed round ends the flush with its error, never a retry loop; the snapshots
     * stay pending, and the background writer tries again. The one exception is a failed round that ended a region file:
     * the flush goes on, as its next round writes without that file, and releases the cubes linked to an ended column
     * file ({@link #releaseFromDeadColumns}). The stop's flush is the last, and files a revive left on probation die one
     * per round; each such round leaves one file fewer, so the flush still ends. A flush that can write only some
     * entries (the rest are in region files that take no more writes) writes those and then throws, naming what stays
     * unsaved. A flush writes each region's whole backlog as one batch, so a region file takes one data force and one
     * header force per flush instead of two per bounded batch; the backend's data-before-header order is unchanged.
     */
    void flush() throws IOException {
        lockInterruptibly();
        // Whether a round or the backend's flush failed: the background writer then tries again after the backoff.
        boolean retry = false;
        try {
            wholeRegions = true;
            retryAtOnce = false;
            // The first failure of a round that ended a file, which the rounds after it recovered from.
            IOException endedFile = null;
            try {
                while (hasPending()) {
                    checkInterrupted();
                    boolean took;
                    long ended = filesEnded();
                    try {
                        took = writeBatch();
                    } catch (InterruptedIOException e) {
                        throw e;
                    } catch (IOException e) {
                        if (filesEnded() > ended) {
                            // The round failed, even if the next one writes what it can (review N7).
                            if (endedFile == null) endedFile = e;
                            roundFailures++;
                            continue;
                        }
                        if (endedFile != null) e.addSuppressed(endedFile);
                        retry = true;
                        throw e;
                    }
                    if (!took) break; // only entries the storage cannot write are left
                    roundWrote();
                }
            } finally {
                wholeRegions = false;
            }
            checkInterrupted();
            try {
                storage.flush();
            } catch (InterruptedIOException e) {
                throw e;
            } catch (IOException e) {
                retry = true;
                throw e;
            }
            if (hasPending()) {
                IOException stuckError = new IOException("Cubature cannot write these snapshots: their region files failed "
                        + "and take no more writes in this process. They stay in memory until the server stops. " + unsaved());
                if (endedFile != null) stuckError.addSuppressed(endedFile);
                throw stuckError;
            }
            roundWrote(); // everything taken is durable: a failed backend flush before is over
            if (refusedCount() > 0) {
                CubicChunks.LOGGER.error("Cubature cannot save {} columns and {} cubes over the storage's size limit; they "
                        + "stay in memory, and are lost when the server stops unless they become smaller: columns {}, "
                        + "cubes {}", refusedColumns.size(), refusedCubes.size(), refusedColumns.keySet(),
                        refusedCubes.keySet());
            }
        } catch (IOException e) {
            failure = e;
            if (retry) { failedRounds++; roundFailures++; }
            throw e;
        } finally {
            writer.unlock();
            if (retry) signal();
        }
    }

    /**
     * Rounds already scheduled still run, but cannot reach a released backend. The facade passes this to its
     * {@link StorageCloseState}, which runs it until it succeeds once, after the backend release and even if that
     * fails. The facade enters that close only under its write lock and after a successful {@link #flush} emptied the
     * queue, and admits no publisher afterwards, so a late round's {@link #writeNext} finds nothing pending under the
     * writer lock and returns before writing. A flush that throws never reaches the release, so the backend stays open:
     * a round scheduled before it still writes, and so do later retries, until the server stops.
     */
    void stop() { scheduler.shutdown(); }

    private void lockInterruptibly() throws InterruptedIOException {
        try {
            writer.lockInterruptibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            InterruptedIOException error = new InterruptedIOException("Interrupted waiting for cube storage writer");
            error.initCause(e);
            throw error;
        }
    }

    static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Interrupted draining cube storage writes");
    }

    /**
     * One region's pending entries of each kind: all of them during a flush, else at most the batch limits. For a
     * {@link CubeRoundStorage}, whole regions up to the round limit instead, flush or not.
     *
     * @return whether the batch held anything: false only when every pending entry is one the storage cannot write
     */
    private boolean writeBatch() throws IOException {
        if (rounds) {
            return writeRound();
        }
        Map<ChunkPos, NBTTagCompound> columnBatch;
        Map<CubePos, NBTTagCompound> cubeBatch;
        synchronized (this) {
            columnBatch = columnOrder.take(columns, wholeRegions ? Integer.MAX_VALUE : columnLimit);
            cubeBatch = cubeOrder.take(cubes, wholeRegions ? Integer.MAX_VALUE : cubeLimit);
        }
        boolean success = false;
        try {
            storage.writeBatch(new ICubicStorage.NBTBatch(Collections.unmodifiableMap(columnBatch), Collections.unmodifiableMap(cubeBatch)));
            success = true;
            written += columnBatch.size() + cubeBatch.size();
        } catch (RuntimeException e) {
            throw new IOException("Cube storage batch failed", e);
        } finally {
            synchronized (this) {
                finish(columns, columnOrder, columnBatch, success, null, null, refusedColumns);
                finish(cubes, cubeOrder, cubeBatch, success, null, null, refusedCubes);
            }
        }
        return true;
    }

    /**
     * One round of a {@link CubeRoundStorage}: whole regions up to the round limit, taken under the publication monitor,
     * then serialized outside it, a column region and a cube region in turn, until the round's bytes would pass
     * {@code roundBytes}. Entries past that point were only looked at: they stay pending, behind the other regions; so do
     * entries the storage cannot write ({@link CubeRoundStorage#writable}). A save unit met on the way is taken whole,
     * wherever its members' regions are, or left whole.
     *
     * @return whether the round held anything
     */
    private boolean writeRound() throws IOException {
        CubeRoundStorage roundStorage = (CubeRoundStorage) storage;
        java.util.List<Map<ChunkPos, NBTTagCompound>> columnRegions;
        java.util.List<Map<CubePos, NBTTagCompound>> cubeRegions;
        Map<ChunkPos, Unit> units = new java.util.HashMap<>();
        // Between rounds, before the monitor: a dead file the storage takes back now is written in this round, and a
        // column of it is not released first (cub19 L4). Never in a flush: the stop's flush is the last, and a file that
        // already failed for good would only cost it a round if it failed again.
        if (!wholeRegions && !roundStorage.allWritable()) roundStorage.reviveFiles();
        Released released = null;
        synchronized (this) {
            // Read from all that is pending, before the round takes any of it: entries behind the round limit keep
            // their file on probation.
            if (roundStorage.onProbation()) {
                roundStorage.endIdleProbation(columnOrder.onePerRegion(columns), cubeOrder.onePerRegion(cubes));
            }
            if (!roundStorage.allWritable()) {
                if (!links.isEmpty()) released = releaseFromDeadColumns(roundStorage);
            } else if (!releaseWarned.isEmpty()) {
                releaseWarned.clear(); // every file takes writes again: a column whose file dies again is warned of again
            }
            // Entries a round cannot write (their region file is dead, or a member of their unit's is) do not count
            // toward the limit, so that a round behind many of them still reaches the writable ones.
            columnRegions = columnOrder.takeRegionList(columns, roundLimit, pos -> roundCanWrite(roundStorage, pos));
            cubeRegions = cubeOrder.takeRegionList(cubes, roundLimit, pos -> roundCanWrite(roundStorage, pos));
            // The units the round meets, read in the same monitor entry as the regions, so that each is whole.
            if (!links.isEmpty()) {
                for (Map<ChunkPos, NBTTagCompound> region : columnRegions) {
                    for (ChunkPos pos : region.keySet()) unitOf(pos, units);
                }
                for (Map<CubePos, NBTTagCompound> region : cubeRegions) {
                    for (CubePos pos : region.keySet()) {
                        ChunkPos column = new ChunkPos(pos.getX(), pos.getZ());
                        Map<CubePos, Long> linked = links.get(column);
                        if (linked != null && linked.containsKey(pos)) unitOf(column, units);
                    }
                }
            }
        }
        if (released != null) released.log();
        Round round = new Round(roundStorage, units);
        boolean success = false;
        RoundWriteException partial = null;
        try {
            long start = System.nanoTime();
            for (int i = 0; i < Math.max(columnRegions.size(), cubeRegions.size()); i++) {
                if (i < columnRegions.size()) {
                    for (Map.Entry<ChunkPos, NBTTagCompound> e : columnRegions.get(i).entrySet()) round.column(e.getKey(), e.getValue());
                }
                if (i < cubeRegions.size()) {
                    for (Map.Entry<CubePos, NBTTagCompound> e : cubeRegions.get(i).entrySet()) round.cube(e.getKey(), e.getValue());
                }
            }
            if (round.columnBatch.isEmpty() && round.cubeBatch.isEmpty()) return false; // the finally keeps them all pending
            lastRoundBytes = round.bytes;
            String wait = roundStorage.waitForSpace(round.bytes);
            if (wait != null) {
                // Not written: the finally keeps every entry pending, and the failure is reported and retried.
                throw new IOException("The round waits for free space: " + wait);
            }
            long serializeNanos = System.nanoTime() - start;
            try {
                roundStorage.writeRound(Collections.unmodifiableMap(round.columnBytes), Collections.unmodifiableMap(round.cubeBytes),
                        serializeNanos);
                success = true;
                written += round.columnBatch.size() + round.cubeBatch.size();
            } catch (RoundInterruptedException e) {
                partial = e.partial;
                throw e;
            } catch (RoundWriteException e) {
                partial = e;
                if (e.anyFailed()) throw e;
                // Only refusals: the round's share is done, and the refused entries are kept apart below.
                written += round.columnBatch.size() + round.cubeBatch.size();
            }
        } catch (RuntimeException e) {
            throw new IOException("Cube storage batch failed", e);
        } finally {
            synchronized (this) {
                Set<ChunkPos> failedColumns = partial == null ? null : partial.failedColumns;
                Set<CubePos> failedCubes = partial == null ? null : partial.failedCubes;
                Set<ChunkPos> refusedColumnKeys = partial == null ? null : partial.refusedColumns;
                Set<CubePos> refusedCubeKeys = partial == null ? null : partial.refusedCubes;
                if (success || partial != null) unlink(round, success, failedColumns, failedCubes, refusedColumnKeys, refusedCubeKeys);
                // A unit member from a region the round did not take is still in that region's order: not queued again.
                Set<ChunkPos> takenColumns = new java.util.HashSet<>();
                for (Map<ChunkPos, NBTTagCompound> region : columnRegions) takenColumns.addAll(region.keySet());
                Set<CubePos> takenCubes = new java.util.HashSet<>();
                for (Map<CubePos, NBTTagCompound> region : cubeRegions) takenCubes.addAll(region.keySet());
                finish(columns, columnOrder, round.columnBatch, success, failedColumns, refusedColumnKeys, refusedColumns,
                        pos -> !takenColumns.contains(pos));
                finish(cubes, cubeOrder, round.cubeBatch, success, failedCubes, refusedCubeKeys, refusedCubes,
                        pos -> !takenCubes.contains(pos));
                // Not in this round: neither written nor failed, so pending as they were, behind the other regions.
                for (Map<ChunkPos, NBTTagCompound> region : columnRegions) {
                    region.keySet().removeAll(round.columnBatch.keySet());
                    finish(columns, columnOrder, region, false, null, null, refusedColumns);
                }
                for (Map<CubePos, NBTTagCompound> region : cubeRegions) {
                    region.keySet().removeAll(round.cubeBatch.keySet());
                    finish(cubes, cubeOrder, region, false, null, null, refusedCubes);
                }
                countStuck(roundStorage);
            }
        }
        return true;
    }

    /**
     * Under the publication monitor: the cubes linked to a column whose region file takes no more writes in this
     * process are released from it, and saved alone. Held with the column, they would stay unsaved for as long as the
     * file is dead. Saved without it, they carry surface records the column on disk does not have, and each heals its
     * column's height map from its blocks as it loads ({@code Cube.healSurfaceIfApart}). The column stays pending.
     * They stay unlinked if the file is taken back before they are written (see the class).
     *
     * @return what to log once the monitor is released, or null when nothing was released: a dead column region can
     *     hold hundreds of linked columns, and server-thread publishers wait on the monitor (cub19 N5, N6)
     */
    private Released releaseFromDeadColumns(CubeRoundStorage roundStorage) {
        releaseWarned.removeIf(roundStorage::writable); // revived: warned of again if its file dies again
        boolean detail = CubicChunks.LOGGER.isDebugEnabled();
        int columnsReleased = 0, newColumns = 0, saves = 0;
        StringBuilder listed = detail ? new StringBuilder() : null;
        for (Iterator<Map.Entry<ChunkPos, Map<CubePos, Long>>> it = links.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<ChunkPos, Map<CubePos, Long>> e = it.next();
            ChunkPos column = e.getKey();
            if (roundStorage.writable(column)) continue;
            int n = e.getValue().size();
            // Only columns new to the warning are named, so a file's death is spelled out once, not every round.
            if (releaseWarned.add(column)) {
                if (listed != null && newColumns < RELEASES_LISTED) {
                    listed.append(newColumns == 0 ? "" : ", ").append(column).append(" (").append(n).append(')');
                }
                newColumns++;
            }
            columnsReleased++;
            saves += n;
            it.remove();
        }
        if (columnsReleased == 0) return null;
        releasedSaves += saves;
        if (listed != null && newColumns > RELEASES_LISTED) {
            listed.append(" and ").append(newColumns - RELEASES_LISTED).append(" more");
        }
        return new Released(columnsReleased, newColumns, saves, releasedSaves,
                listed == null || newColumns == 0 ? null : listed.toString());
    }

    /** How many released columns the debug line spells out. */
    static final int RELEASES_LISTED = 64;

    /** One round's release, logged after the monitor: one line, a warning only for columns not warned of before. */
    private record Released(int columns, int newColumns, int saves, long total, String detail) {
        void log() {
            String line = "Cubature cannot save {} columns (their region files take no more writes, {} of them new), so "
                    + "{} of their cubes are saved without them, and heal the height map as they load; {} cube saves "
                    + "released so far";
            if (newColumns > 0) CubicChunks.LOGGER.warn(line, columns, newColumns, saves, total);
            else CubicChunks.LOGGER.debug(line, columns, newColumns, saves, total);
            if (detail != null) CubicChunks.LOGGER.debug("Cubature released the cubes of columns {}", detail);
        }
    }

    /**
     * Cube saves released from a column that cannot be written, in this process ({@link #releaseFromDeadColumns}); a
     * cube released again by a newer unit counts again.
     */
    synchronized long releasedCubeSaves() { return releasedSaves; }

    /** How often a round has ended a file so far ({@link CubeRoundStorage#filesEnded}). */
    private long filesEnded() {
        return rounds ? ((CubeRoundStorage) storage).filesEnded() : 0;
    }

    /** Under the publication monitor: the unit of a linked column, as pending now, into {@code units}. */
    private void unitOf(ChunkPos column, Map<ChunkPos, Unit> units) {
        if (units.containsKey(column)) return;
        Map<CubePos, Long> linked = links.get(column);
        NBTTagCompound nbt = columns.get(column);
        if (linked == null || nbt == null) return;
        Map<CubePos, NBTTagCompound> members = new LinkedHashMap<>();
        for (CubePos pos : linked.keySet()) {
            NBTTagCompound cube = cubes.get(pos);
            if (cube != null) members.put(pos, cube);
        }
        units.put(column, new Unit(column, nbt, members, new java.util.HashMap<>(linked)));
    }

    /**
     * Under the publication monitor, after a round: counts the pending entries no round can write in this process.
     * It walks the pending keys only while some region file is dead, which is rare.
     */
    private void countStuck(CubeRoundStorage roundStorage) {
        if (roundStorage.allWritable()) {
            stuck = 0;
            return;
        }
        int n = 0;
        for (ChunkPos pos : columns.keySet()) if (!roundCanWrite(roundStorage, pos)) n++;
        for (CubePos pos : cubes.keySet()) if (!roundCanWrite(roundStorage, pos)) n++;
        stuck = n;
    }

    /**
     * Under the publication monitor: whether a round can write the pending column in this process. One the storage
     * takes no more writes for cannot, and neither can a column whose unit has a cube the storage takes no more writes
     * for: the unit stays pending whole. A column that cannot be written releases its cubes instead
     * ({@link #releaseFromDeadColumns}).
     */
    private boolean roundCanWrite(CubeRoundStorage roundStorage, ChunkPos pos) {
        return roundStorage.allWritable() || roundStorage.writable(pos) && !pinned(roundStorage, pos);
    }

    /** Under the publication monitor: whether a round can write the pending cube; see {@link #roundCanWrite(CubeRoundStorage, ChunkPos)}. */
    private boolean roundCanWrite(CubeRoundStorage roundStorage, CubePos pos) {
        if (roundStorage.allWritable()) return true;
        if (!roundStorage.writable(pos)) return false;
        ChunkPos column = new ChunkPos(pos.getX(), pos.getZ());
        Map<CubePos, Long> linked = links.get(column);
        return linked == null || !linked.containsKey(pos) || !pinned(roundStorage, column);
    }

    /**
     * Under the publication monitor: whether the pending column's unit has a member the storage takes no more writes
     * for, so that the whole unit stays pending ({@link Round}, which decides it the same way).
     */
    private boolean pinned(CubeRoundStorage roundStorage, ChunkPos column) {
        Map<CubePos, Long> linked = links.get(column);
        if (linked == null || !columns.containsKey(column)) return false;
        if (!roundStorage.writable(column)) return true;
        for (CubePos pos : linked.keySet()) {
            if (cubes.containsKey(pos) && !roundStorage.writable(pos)) return true;
        }
        return false;
    }

    /**
     * Under the publication monitor, after a round that wrote: a cube written with its column, or refused, leaves the
     * column's links, unless a newer unit linked it again meanwhile.
     */
    private void unlink(Round round, boolean success, Set<ChunkPos> failedColumns, Set<CubePos> failedCubes,
            Set<ChunkPos> refusedColumnKeys, Set<CubePos> refusedCubeKeys) {
        for (Unit unit : round.units.values()) {
            if (!unit.taken) continue;
            Map<CubePos, Long> linked = links.get(unit.column);
            if (linked == null) continue;
            boolean columnRefused = refusedColumnKeys != null && refusedColumnKeys.contains(unit.column);
            boolean columnWritten = success || (failedColumns != null && !failedColumns.contains(unit.column) && !columnRefused);
            for (Map.Entry<CubePos, Long> e : unit.stamps.entrySet()) {
                CubePos pos = e.getKey();
                if (!unit.cubes.containsKey(pos)) continue;
                boolean refused = refusedCubeKeys != null && refusedCubeKeys.contains(pos);
                boolean cubeWritten = success || (failedCubes != null && !failedCubes.contains(pos) && !refused);
                if (refused || columnRefused || (cubeWritten && columnWritten)) linked.remove(pos, e.getValue());
            }
            if (linked.isEmpty()) links.remove(unit.column);
        }
    }

    /** A column and the cubes linked to it, as pending when the round began, with the stamps that linked them. */
    private static final class Unit {
        final ChunkPos column;
        final NBTTagCompound columnNbt;
        final Map<CubePos, NBTTagCompound> cubes;
        final Map<CubePos, Long> stamps;
        boolean taken, decided, excluded;

        Unit(ChunkPos column, NBTTagCompound columnNbt, Map<CubePos, NBTTagCompound> cubes, Map<CubePos, Long> stamps) {
            this.column = column;
            this.columnNbt = columnNbt;
            this.cubes = cubes;
            this.stamps = stamps;
        }
    }

    /**
     * The entries of one round as it is built: serialized while its bytes allow, the rest left pending. Entries the
     * storage cannot write are skipped, and stay pending; a unit is taken or left whole.
     */
    private final class Round {
        final CubeRoundStorage storage;
        final Map<ChunkPos, Unit> units;
        final Map<ChunkPos, NBTTagCompound> columnBatch = new LinkedHashMap<>();
        final Map<CubePos, NBTTagCompound> cubeBatch = new LinkedHashMap<>();
        final Map<ChunkPos, byte[]> columnBytes = new LinkedHashMap<>();
        final Map<CubePos, byte[]> cubeBytes = new LinkedHashMap<>();
        long bytes;
        /** Whether an entry was left for lack of room: every later one waits too, so the order is kept. */
        boolean full;

        Round(CubeRoundStorage storage, Map<ChunkPos, Unit> units) {
            this.storage = storage;
            this.units = units;
        }

        void column(ChunkPos pos, NBTTagCompound nbt) throws IOException {
            Unit unit = units.get(pos);
            if (unit != null) {
                unit(unit);
                return;
            }
            if (!storage.writable(pos) || full) return;
            byte[] value = storage.serializeValue(nbt);
            if (!fits(value)) return;
            columnBatch.put(pos, nbt);
            columnBytes.put(pos, value);
        }

        void cube(CubePos pos, NBTTagCompound nbt) throws IOException {
            Unit unit = units.get(new ChunkPos(pos.getX(), pos.getZ()));
            if (unit != null && unit.cubes.containsKey(pos)) {
                unit(unit);
                return;
            }
            if (!storage.writable(pos) || full) return;
            byte[] value = storage.serializeValue(nbt);
            if (!fits(value)) return;
            cubeBatch.put(pos, nbt);
            cubeBytes.put(pos, value);
        }

        /** Takes the unit whole, past the round's bytes if need be, unless one of its members cannot be written. */
        private void unit(Unit unit) throws IOException {
            if (!unit.decided) {
                unit.decided = true;
                unit.excluded = !storage.writable(unit.column);
                for (CubePos pos : unit.cubes.keySet()) unit.excluded |= !storage.writable(pos);
            }
            if (unit.taken || unit.excluded || full) return;
            byte[] columnValue = storage.serializeValue(unit.columnNbt);
            Map<CubePos, byte[]> values = new LinkedHashMap<>();
            long size = columnValue.length;
            for (Map.Entry<CubePos, NBTTagCompound> e : unit.cubes.entrySet()) {
                byte[] value = storage.serializeValue(e.getValue());
                values.put(e.getKey(), value);
                size += value.length;
            }
            // Soft limit: a round with room left takes the whole unit; one already holding entries and with no room
            // for the unit leaves it whole for the next.
            if (bytes > 0 && bytes + size > roundBytes) {
                full = true;
                return;
            }
            unit.taken = true;
            bytes += size;
            columnBatch.put(unit.column, unit.columnNbt);
            columnBytes.put(unit.column, columnValue);
            cubeBatch.putAll(unit.cubes);
            cubeBytes.putAll(values);
        }

        private boolean fits(byte[] value) {
            if (bytes > 0 && bytes + value.length > roundBytes) {
                full = true; // the next entry of either kind waits too
                return false;
            }
            bytes += value.length;
            return true;
        }
    }

    /**
     * What stays unsaved, for the log: the counts, and the positions of the pending and refused snapshots by region
     * file (at most {@code UNSAVED_LISTED} positions of each kind are spelled out).
     */
    String unsaved() {
        StringBuilder out = new StringBuilder();
        out.append(columns.size()).append(" columns and ").append(cubes.size()).append(" cubes pending, ")
                .append(refusedColumns.size()).append(" columns and ").append(refusedCubes.size())
                .append(" cubes refused as too large, about ").append(mib(heldBytes())).append(" MiB in memory");
        String counters = storageCounters();
        if (counters != null) out.append("; ").append(counters);
        list(out, "pending columns", columns.keySet(), pos -> "columns/" + (pos.x >> 5) + "." + (pos.z >> 5) + ".region");
        list(out, "pending cubes", cubes.keySet(), pos -> "cubes/" + (pos.getX() >> 4) + "." + (pos.getY() >> 4) + "."
                + (pos.getZ() >> 4) + ".region");
        list(out, "refused columns", refusedColumns.keySet(), pos -> "columns/" + (pos.x >> 5) + "." + (pos.z >> 5) + ".region");
        list(out, "refused cubes", refusedCubes.keySet(), pos -> "cubes/" + (pos.getX() >> 4) + "." + (pos.getY() >> 4)
                + "." + (pos.getZ() >> 4) + ".region");
        return out.toString();
    }

    static final int UNSAVED_LISTED = 256;

    /** The storage's failure counters ({@link CubeRoundStorage#failureCounters}), or null. */
    private String storageCounters() {
        if (!rounds) return null;
        try {
            return ((CubeRoundStorage) storage).failureCounters();
        } catch (RuntimeException e) {
            return "storage counters unreadable: " + e;
        }
    }

    private static <K> void list(StringBuilder out, String what, Set<K> keys, Function<K, String> file) {
        if (keys.isEmpty()) return;
        Map<String, java.util.List<K>> byFile = new java.util.TreeMap<>();
        for (K key : keys) byFile.computeIfAbsent(file.apply(key), f -> new java.util.ArrayList<>()).add(key);
        out.append("; ").append(what).append(" by file:");
        int listed = 0;
        for (Map.Entry<String, java.util.List<K>> e : byFile.entrySet()) {
            out.append(' ').append(e.getKey()).append(" (").append(e.getValue().size()).append(')');
            if (listed < UNSAVED_LISTED) {
                java.util.List<K> shown = e.getValue().subList(0, Math.min(e.getValue().size(), UNSAVED_LISTED - listed));
                out.append(' ').append(shown);
                listed += shown.size();
            }
        }
        if (listed < keys.size()) out.append(" (").append(keys.size() - listed).append(" more not spelled out)");
    }

    /** Serialized bytes of the last round, for tests. */
    long lastRoundBytes() { return lastRoundBytes; }

    /** A region file's coordinates; a column region's y is 0. */
    private record Region(int x, int y, int z) {
    }

    /** Amortize region durability forces within each bounded batch; rotate regions between batches. */
    private static final class RegionOrder<K> {
        private final Function<K, Object> region;
        private final LinkedHashMap<Object, ArrayDeque<K>> groups = new LinkedHashMap<>();

        RegionOrder(Function<K, Object> region) { this.region = region; }

        void addLast(K key) {
            groups.computeIfAbsent(region.apply(key), ignored -> new ArrayDeque<>()).addLast(key);
        }

        /** One pending key of each region that has any. For between rounds, when every pending key is queued. */
        java.util.List<K> onePerRegion(Map<K, NBTTagCompound> pending) {
            java.util.List<K> out = new java.util.ArrayList<>(groups.size());
            for (ArrayDeque<K> order : groups.values()) {
                for (K key : order) {
                    if (pending.containsKey(key)) {
                        out.add(key);
                        break;
                    }
                }
            }
            return out;
        }

        Map<K, NBTTagCompound> take(Map<K, NBTTagCompound> pending, int limit) {
            Map<K, NBTTagCompound> batch = new LinkedHashMap<>();
            Iterator<Map.Entry<Object, ArrayDeque<K>>> iterator = groups.entrySet().iterator();
            if (!iterator.hasNext()) return batch;
            Map.Entry<Object, ArrayDeque<K>> group = iterator.next();
            Object groupKey = group.getKey();
            ArrayDeque<K> order = group.getValue();
            iterator.remove();
            while (batch.size() < limit && !order.isEmpty()) {
                K key = order.removeFirst();
                NBTTagCompound nbt = pending.get(key);
                if (nbt != null) batch.put(key, nbt);
            }
            if (!order.isEmpty()) groups.put(groupKey, order);
            return batch;
        }

        /**
         * Whole regions, oldest first, one map each, until they hold at least {@code limit} entries that
         * {@code counts}; the others are taken but do not count.
         */
        java.util.List<Map<K, NBTTagCompound>> takeRegionList(Map<K, NBTTagCompound> pending, int limit,
                java.util.function.Predicate<K> counts) {
            java.util.List<Map<K, NBTTagCompound>> out = new java.util.ArrayList<>();
            Iterator<Map.Entry<Object, ArrayDeque<K>>> iterator = groups.entrySet().iterator();
            int taken = 0;
            while (taken < limit && iterator.hasNext()) {
                Map<K, NBTTagCompound> region = new LinkedHashMap<>();
                for (K key : iterator.next().getValue()) {
                    NBTTagCompound nbt = pending.get(key);
                    if (nbt != null && region.put(key, nbt) == null && counts.test(key)) taken++;
                }
                iterator.remove();
                out.add(region);
            }
            return out;
        }
    }

    /**
     * @param failed with a partial round, the entries whose region file failed (kept pending); null otherwise
     * @param refused with a partial round, the entries refused as too large (moved to {@code kept}); null otherwise
     */
    private static <K> void finish(Map<K, NBTTagCompound> pending, RegionOrder<K> order,
            Map<K, NBTTagCompound> batch, boolean success, Set<K> failed, Set<K> refused, Map<K, NBTTagCompound> kept) {
        finish(pending, order, batch, success, failed, refused, kept, key -> false);
    }

    /** @param queued whether a key is still in its region's order, so that it must not be queued again */
    private static <K> void finish(Map<K, NBTTagCompound> pending, RegionOrder<K> order,
            Map<K, NBTTagCompound> batch, boolean success, Set<K> failed, Set<K> refused, Map<K, NBTTagCompound> kept,
            java.util.function.Predicate<K> queued) {
        batch.forEach((key, written) -> {
            boolean wasRefused = refused != null && refused.contains(key);
            boolean done = success || (failed != null && !failed.contains(key) && !wasRefused);
            // NBT value equality is not a save revision. Equal replacement snapshots still belong to the next write.
            if (done) pending.computeIfPresent(key, (ignored, current) -> current == written ? null : current);
            if (wasRefused && pending.get(key) == written) {
                kept.put(key, written);
                pending.remove(key);
            }
            if (pending.containsKey(key) && !queued.test(key)) order.addLast(key);
        });
    }
}
