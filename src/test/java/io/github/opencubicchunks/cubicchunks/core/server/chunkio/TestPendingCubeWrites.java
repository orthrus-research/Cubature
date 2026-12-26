package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.storage.ICubicStorage;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.ChunkPos;
import org.junit.After;
import org.junit.Test;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.Assert.*;

public class TestPendingCubeWrites {
    private final List<PendingCubeWrites> queues = new ArrayList<>();
    @After public void stop() { queues.forEach(PendingCubeWrites::stop); Thread.interrupted(); }
    private PendingCubeWrites queue(Store storage, int columns, int cubes) {
        PendingCubeWrites queue = new PendingCubeWrites(storage, columns, cubes, error -> storage.reports++);
        queues.add(queue);
        return queue;
    }
    private PendingCubeWrites gathering(Store storage, long gatherMillis, ManualScheduler clock) {
        PendingCubeWrites queue = new PendingCubeWrites(storage, 16, 64, gatherMillis, clock, error -> storage.reports++);
        queues.add(queue);
        return queue;
    }
    static NBTTagCompound tag(int value) { NBTTagCompound nbt = new NBTTagCompound(); nbt.setInteger("value", value); return nbt; }
    private static CubePos cube(int x) { return new CubePos(x, -8, 0); }

    @Test public void batchesAreBoundedAndDoNotStarveEitherKind() throws Exception {
        Store storage = new Store(); PendingCubeWrites queue = queue(storage, 2, 3);
        for (int i = 0; i < 7; i++) { queue.putCube(cube(i), tag(i)); queue.putColumn(new ChunkPos(i, 0), tag(i)); }
        assertTrue(queue.writeNext());
        assertEquals(2, storage.lastColumns); assertEquals(3, storage.lastCubes);
        queue.flush();
        assertEquals(7, storage.cubes.size()); assertEquals(7, storage.columns.size());
        assertFalse(queue.hasPending()); assertEquals(1, storage.flushes);
    }

    @Test public void interleavedRegionsShareBoundedBatches() throws Exception {
        Store storage = new Store(); PendingCubeWrites queue = queue(storage, 4, 4);
        int[] regionVisits = {0};
        storage.duringWrite = batch -> {
            assertTrue(batch.columns.size() <= 4); assertTrue(batch.cubes.size() <= 4);
            HashSet<Integer> columns = new HashSet<>(), cubes = new HashSet<>();
            batch.columns.keySet().forEach(pos -> columns.add(pos.x >> 5));
            batch.cubes.keySet().forEach(pos -> cubes.add(pos.getX() >> 4));
            assertEquals(1, columns.size()); assertEquals(1, cubes.size());
            regionVisits[0] += columns.size() + cubes.size();
        };
        for (int cell = 0; cell < 4; cell++) for (int region = 0; region < 4; region++) {
            queue.putColumn(new ChunkPos(region * 32 + cell, -3), tag(cell));
            queue.putCube(new CubePos(region * 16 + cell, -8, -1), tag(cell));
        }
        queue.flush();
        assertEquals(16, storage.columns.size()); assertEquals(16, storage.cubes.size());
        assertEquals(4, storage.attempts); assertEquals(8, regionVisits[0]);
    }

    @Test public void hotRegionYieldsToOlderRegions() throws Exception {
        Store storage = new Store(); PendingCubeWrites queue = queue(storage, 1, 1);
        CubePos hot = cube(0), older = cube(16);
        queue.putCube(hot, tag(0)); queue.putCube(older, tag(1));
        storage.duringWrite = batch -> queue.putCube(hot, tag(2));
        queue.writeNext(); queue.writeNext();
        assertEquals(1, storage.cubes.get(older).getInteger("value"));
        storage.duringWrite = null; queue.flush();
        assertEquals(2, storage.cubes.get(hot).getInteger("value")); assertFalse(queue.hasPending());
    }

    @Test public void aFailedRoundIsRetriedWithABackoffAndReportedOnceAMinute() throws Exception {
        Store storage = new Store(); ManualScheduler clock = new ManualScheduler(); List<IOException> reports = new ArrayList<>();
        PendingCubeWrites queue = new PendingCubeWrites(storage, 16, 64, 100, clock, reports::add);
        queues.add(queue);
        queue.putCube(cube(0), tag(10)); queue.signal(); storage.fail = true;
        clock.advance(100);
        assertEquals(1, storage.attempts); assertTrue(queue.hasFailure()); assertEquals(1, queue.failedRounds());
        assertEquals(1, reports.size());
        assertTrue(reports.get(0).getMessage(), reports.get(0).getMessage().contains("0 columns and 1 cubes, about 0 MiB in memory "
                + "(1 failed round); they stay in memory, and the writer tries again in 1000 ms"));
        assertEquals("injected write failure", reports.get(0).getCause().getMessage());
        assertEquals("The next round waits out the backoff", 1, clock.queued());
        clock.advance(999); assertEquals(1, storage.attempts);
        clock.advance(1); assertEquals(2, storage.attempts);
        // 2 s, 4 s, 8 s, 16 s, then 30 s at most.
        for (long wait : new long[] {2000, 4000, 8000, 16000, 30000, 30000}) {
            int before = storage.attempts;
            clock.advance(wait - 1); assertEquals(before, storage.attempts);
            clock.advance(1); assertEquals(before + 1, storage.attempts);
        }
        assertEquals(8, queue.failedRounds());
        assertEquals("A lasting failure is not reported again within the minute", 1, reports.size());
        assertEquals(10, queue.readCube(cube(0)).getInteger("value"));
        queue.putCube(cube(0), tag(11)); queue.signal();
        assertEquals("A publication does not cut the backoff short", 1, clock.queued());
        storage.fail = false; clock.advance(30000);
        assertEquals(11, storage.cubes.get(cube(0)).getInteger("value"));
        assertFalse(queue.hasPending()); assertFalse(queue.hasFailure()); assertEquals(0, queue.failedRounds());
        assertEquals(0, clock.queued());
        queue.putCube(cube(1), tag(1)); queue.signal(); clock.advance(100);
        assertFalse("After a round writes, the gather window applies again", queue.hasPending());
    }

    @Test public void theWriterCountsTheBytesItHoldsAndReportsThem() throws Exception {
        Store storage = new Store(); ManualScheduler clock = new ManualScheduler(); List<IOException> reports = new ArrayList<>();
        PendingCubeWrites queue = new PendingCubeWrites(storage, 16, 64, 100, clock, reports::add);
        queues.add(queue);
        assertEquals(0, queue.heldBytes());
        for (int i = 0; i < 64; i++) {
            NBTTagCompound nbt = tag(i);
            nbt.setByteArray("Blocks", new byte[16384]);
            queue.putCube(cube(i), nbt);
        }
        long held = queue.heldBytes();
        assertTrue("a cube's arrays count at their size: " + held, held >= 64 * 16384 && held < 64 * 17000);
        assertTrue(queue.unsaved(), queue.unsaved().contains("about 1 MiB in memory"));
        queue.signal(); storage.fail = true;
        clock.advance(100);
        assertTrue(reports.get(0).getMessage(), reports.get(0).getMessage().contains("64 cubes, about 1 MiB in memory"));
        storage.fail = false; clock.advance(1000);
        assertEquals(0, queue.heldBytes());
    }

    @Test public void newerEqualSnapshotSurvivesAnOlderWrite() throws Exception {
        Store storage = new Store(); PendingCubeWrites queue = queue(storage, 1, 1);
        NBTTagCompound first = tag(1); queue.putCube(cube(0), first);
        storage.duringWrite = batch -> { storage.duringWrite = null; queue.putCube(cube(0), first.copy()); };
        assertTrue(queue.writeNext()); assertTrue(queue.hasPending());
        queue.flush(); assertEquals(2, storage.attempts); assertFalse(queue.hasPending());
    }

    @Test public void continuallyReplacedSnapshotYieldsToOlderCoordinates() throws Exception {
        Store storage = new Store(); PendingCubeWrites queue = queue(storage, 1, 1);
        queue.putCube(cube(0), tag(0)); queue.putCube(cube(1), tag(1));
        storage.duringWrite = batch -> queue.putCube(cube(0), tag(2));
        queue.writeNext(); queue.writeNext();
        assertEquals(1, storage.cubes.get(cube(1)).getInteger("value"));
        storage.duringWrite = null; queue.flush();
    }

    @Test public void pendingReadersCannotMutateQueuedSnapshots() {
        Store storage = new Store(); PendingCubeWrites queue = queue(storage, 1, 1);
        NBTTagCompound source = tag(7); source.setByteArray("bytes", new byte[] {1, 2});
        queue.putCube(cube(0), source); queue.putColumn(new ChunkPos(0, 0), source);
        NBTTagCompound copy = queue.readCube(cube(0)); copy.setInteger("value", 8); copy.getByteArray("bytes")[0] = 9;
        queue.readColumn(new ChunkPos(0, 0)).setInteger("value", 9);
        assertEquals(7, queue.readCube(cube(0)).getInteger("value"));
        assertArrayEquals(new byte[] {1, 2}, queue.readCube(cube(0)).getByteArray("bytes"));
        assertEquals(7, queue.readColumn(new ChunkPos(0, 0)).getInteger("value"));
    }

    @Test public void interruptedFlushRetainsWorkAndRestoresInterruptStatus() throws Exception {
        Store storage = new Store(); PendingCubeWrites queue = queue(storage, 1, 1); queue.putCube(cube(0), tag(1));
        Thread.currentThread().interrupt();
        try { queue.flush(); fail("Must report interruption"); } catch (InterruptedIOException expected) { }
        assertTrue(Thread.currentThread().isInterrupted()); assertEquals(0, storage.attempts); assertTrue(queue.hasPending());
        Thread.interrupted(); queue.flush(); assertFalse(queue.hasPending());
    }

    @Test public void backendFlushFailureIsReportedAndRetryable() throws Exception {
        Store storage = new Store(); PendingCubeWrites queue = queue(storage, 1, 1);
        queue.putCube(cube(0), tag(1)); storage.failFlush = true;
        try { queue.flush(); fail("Must report force failure"); } catch (IOException expected) { }
        assertTrue(queue.hasFailure()); assertEquals(1, storage.cubes.size());
        storage.failFlush = false; queue.flush(); assertFalse(queue.hasFailure()); assertEquals(0, queue.failedRounds());
    }

    @Test public void uncheckedBackendFailureAlsoRetainsTheBatch() throws Exception {
        Store storage = new Store(); PendingCubeWrites queue = queue(storage, 1, 1); queue.putCube(cube(0), tag(1));
        storage.duringWrite = batch -> { throw new IllegalStateException("injected"); };
        assertFalse(queue.writeNext()); assertTrue(queue.hasFailure()); assertTrue(queue.hasPending());
        storage.duringWrite = null; queue.flush(); assertFalse(queue.hasPending());
    }

    @Test public void aGatherWindowJoinsPublicationsIntoOneBatch() throws Exception {
        Store storage = new Store(); ManualScheduler clock = new ManualScheduler(); PendingCubeWrites queue = gathering(storage, 200, clock);
        // x 0-15: one 16-cube region
        for (int i = 0; i < 16; i++) { queue.putCube(cube(i), tag(i)); queue.signal(); }
        assertEquals("One round for the whole window", 1, clock.queued());
        clock.advance(199);
        assertEquals("Nothing is written before the window ends", 0, storage.attempts);
        clock.advance(1);
        assertFalse(queue.hasPending());
        assertEquals("One region's publications share one batch", 1, storage.attempts);
        assertEquals(16, storage.lastCubes); assertEquals(0, clock.queued());
    }

    @Test public void aDrainRoundLeavesPublicationsMadeDuringItForTheNextWindow() throws Exception {
        Store storage = new Store(); PendingCubeWrites queue = queue(storage, 16, 64);
        for (int i = 0; i < 4; i++) queue.putCube(cube(i), tag(i));
        // A steady stream: more of the same region arrives while the round's batch is being written.
        storage.duringWrite = batch -> { storage.duringWrite = null; for (int i = 4; i < 8; i++) queue.putCube(cube(i), tag(i)); };
        queue.drainRound();
        assertEquals("The round wrote only what was pending when it began", 1, storage.attempts);
        assertEquals(4, storage.lastCubes); assertTrue("Work remains for the next window", queue.hasPending());
        queue.drainRound();
        assertFalse(queue.hasPending());
        assertEquals(2, storage.attempts); assertEquals(4, storage.lastCubes); assertEquals(8, storage.cubes.size());
    }

    @Test public void aSteadyStreamIsWrittenOnceAWindowNotOnceABatch() throws Exception {
        Store storage = new Store(); ManualScheduler clock = new ManualScheduler(); PendingCubeWrites queue = gathering(storage, 100, clock);
        int[] next = {0};
        // Every write is answered by another publication, as a flight's unloads answer the writer in play.
        storage.duringWrite = batch -> { int i = ++next[0]; queue.putCube(cube(i), tag(i)); queue.signal(); };
        queue.putCube(cube(0), tag(0)); queue.signal();
        clock.advance(650);
        assertEquals("One round per 100 ms window, never a batch per publication", 6, storage.attempts);
        clock.advance(49);
        assertEquals(6, storage.attempts);
        clock.advance(1);
        assertEquals(7, storage.attempts); assertEquals(1, clock.queued());
    }

    @Test public void flushDoesNotWaitForTheGatherWindow() throws Exception {
        Store storage = new Store(); ManualScheduler clock = new ManualScheduler(); PendingCubeWrites queue = gathering(storage, 5000, clock);
        queue.putCube(cube(0), tag(0)); queue.signal();
        queue.flush();
        assertEquals("Flush writes at once", 1, storage.cubes.size()); assertEquals(1, storage.flushes);
        clock.advance(5000);
        assertEquals("The window's round finds nothing left", 1, storage.attempts);
    }

    @Test public void anUnexpectedRoundFailureIsRetriedAfterTheBackoff() throws Exception {
        Store storage = new Store(); ManualScheduler clock = new ManualScheduler(); PendingCubeWrites queue = gathering(storage, 100, clock);
        queue.putCube(cube(0), tag(0)); queue.signal();
        // An Error is not wrapped by writeBatch, so it reaches the round itself.
        storage.duringWrite = batch -> { storage.duringWrite = null; throw new AssertionError("injected"); };
        clock.advance(100);
        assertTrue(queue.hasFailure()); assertTrue(queue.hasPending()); assertEquals(1, queue.failedRounds());
        assertTrue(queue.failure().getCause() instanceof AssertionError);
        assertEquals("The writer tries again", 1, clock.queued());
        clock.advance(999); assertTrue(queue.hasPending());
        clock.advance(1);
        assertFalse(queue.hasFailure()); assertFalse(queue.hasPending()); assertEquals(1, storage.cubes.size());
        queue.putCube(cube(1), tag(1)); queue.signal();
        assertEquals("The writer is not wedged", 1, clock.queued());
        clock.advance(100); assertFalse(queue.hasPending());
    }

    @Test public void aThrowingFailureReportDoesNotWedgeTheWriter() throws Exception {
        Store storage = new Store(); ManualScheduler clock = new ManualScheduler();
        PendingCubeWrites queue = new PendingCubeWrites(storage, 16, 64, 100, clock, error -> { throw new IllegalStateException("report"); });
        queues.add(queue);
        queue.putCube(cube(0), tag(0)); queue.signal(); storage.fail = true;
        clock.advance(100);
        assertTrue(queue.hasFailure()); assertEquals("The retry is still scheduled", 1, clock.queued());
        assertEquals("The throwing report does not count as a second failure", 1, queue.failedRounds());
        storage.fail = false; clock.advance(1000);
        assertFalse(queue.hasPending()); assertFalse(queue.hasFailure()); assertEquals(0, clock.queued());
        queue.putCube(cube(1), tag(1)); queue.signal();
        assertEquals(1, clock.queued());
    }

    @Test public void aThrowingFailureReportKeepsTheIoFailureWithTheReportSuppressed() throws Exception {
        Store storage = new Store(); ManualScheduler clock = new ManualScheduler();
        IllegalStateException report = new IllegalStateException("report");
        PendingCubeWrites queue = new PendingCubeWrites(storage, 16, 64, 100, clock, error -> { throw report; });
        queues.add(queue);
        queue.putCube(cube(0), tag(0)); queue.signal(); storage.fail = true;
        clock.advance(100);
        // The round logs the held failure, so the original I/O error is what reaches the log.
        assertEquals("injected write failure", queue.failure().getMessage());
        assertArrayEquals(new Throwable[] {report}, queue.failure().getSuppressed());
    }

    @Test public void aRoundScheduledBeforeAFailedFlushWritesOnceTheStorageTakesWritesAgain() throws Exception {
        Store storage = new Store(); ManualScheduler clock = new ManualScheduler(); PendingCubeWrites queue = gathering(storage, 100, clock);
        queue.putCube(cube(0), tag(0)); queue.signal(); storage.fail = true;
        try { queue.flush(); fail("Must report the write failure"); } catch (IOException expected) { }
        assertEquals(1, storage.attempts); assertTrue(queue.hasFailure()); assertEquals(1, clock.queued());
        storage.fail = false; clock.advance(100);
        assertEquals(2, storage.attempts);
        assertFalse(queue.hasPending()); assertFalse(queue.hasFailure()); assertEquals(0, clock.queued());
    }

    @Test public void aFailedFlushLeavesItsRetryToTheWriter() throws Exception {
        Store storage = new Store(); ManualScheduler clock = new ManualScheduler(); PendingCubeWrites queue = gathering(storage, 100, clock);
        queue.putCube(cube(0), tag(0)); storage.fail = true;
        try { queue.flush(); fail("Must report the write failure"); } catch (IOException expected) { }
        assertEquals("A flush reports to its caller, not to the log", 0, storage.reports);
        assertEquals(1, queue.failedRounds()); assertEquals(1, clock.queued());
        storage.fail = false;
        clock.advance(999); assertEquals(1, storage.attempts);
        clock.advance(1); assertEquals(2, storage.attempts); assertFalse(queue.hasPending()); assertFalse(queue.hasFailure());
    }

    @Test public void anInterruptedFlushIsNotAFailedRound() throws Exception {
        Store storage = new Store(); ManualScheduler clock = new ManualScheduler(); PendingCubeWrites queue = gathering(storage, 100, clock);
        queue.putCube(cube(0), tag(0));
        Thread.currentThread().interrupt();
        try { queue.flush(); fail("Must report interruption"); } catch (InterruptedIOException expected) { }
        Thread.interrupted();
        assertEquals(0, queue.failedRounds()); assertEquals(0, clock.queued());
    }

    @Test public void closingTheStorageStopsTheScheduler() throws Exception {
        Store storage = new Store(); ManualScheduler clock = new ManualScheduler(); PendingCubeWrites queue = gathering(storage, 100, clock);
        // Wired as AsyncBatchingCubeIO wires it; the facade itself needs a live world to construct.
        StorageCloseState close = new StorageCloseState(storage::close, queue::stop, false);
        queue.putCube(cube(0), tag(0)); queue.flush(); close.close();
        assertTrue(clock.stopped());
        queue.putCube(cube(1), tag(1)); queue.signal();
        assertEquals("No round after close", 0, clock.queued());
    }

    @Test public void aFailedBackendReleaseStillStopsTheScheduler() throws Exception {
        Store storage = new Store() { @Override public void close() { throw new IllegalStateException("release failed"); } };
        ManualScheduler clock = new ManualScheduler(); PendingCubeWrites queue = gathering(storage, 100, clock);
        StorageCloseState close = new StorageCloseState(storage::close, queue::stop, false);
        queue.flush();
        try { close.close(); fail("Must report the release failure"); } catch (IOException expected) { }
        assertTrue(clock.stopped());
    }

    @Test public void aRoundEndingAfterStopLeavesItsRemainderForClose() throws Exception {
        Store storage = new Store(); ManualScheduler clock = new ManualScheduler(); PendingCubeWrites queue = gathering(storage, 100, clock);
        queue.putCube(cube(0), tag(0)); queue.signal();
        storage.duringWrite = batch -> { storage.duringWrite = null; queue.putCube(cube(1), tag(1)); };
        // Out of contract on purpose: the facade stops only after a successful flush, which would leave no round
        // with work to do. Stopping first is the only way to make a round's end-of-round hand-off meet a refusing
        // scheduler, and to show the remainder it leaves is still there for the close's flush.
        queue.stop();
        clock.advance(100);
        assertEquals("A scheduled round still runs after stop", 1, storage.attempts);
        assertEquals("Its hand-off is refused without escaping", 0, clock.queued());
        queue.flush(); assertEquals(2, storage.cubes.size());
    }

    @Test public void publicationsDuringWorkerCompletionAreNotStranded() throws Exception {
        Store storage = new Store(); PendingCubeWrites queue = queue(storage, 2, 4);
        CountDownLatch firstWrite = new CountDownLatch(1); CountDownLatch release = new CountDownLatch(1);
        storage.duringWrite = batch -> {
            storage.duringWrite = null; firstWrite.countDown();
            try { assertTrue(release.await(5, TimeUnit.SECONDS)); } catch (InterruptedException e) { throw new AssertionError(e); }
        };
        queue.putCube(cube(0), tag(0)); queue.signal(); assertTrue(firstWrite.await(5, TimeUnit.SECONDS));
        for (int i = 1; i < 200; i++) { queue.putCube(cube(i), tag(i)); queue.signal(); }
        release.countDown();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (queue.hasPending() && System.nanoTime() < deadline) Thread.yield();
        assertFalse("Worker must consume every publication without a flush rescue", queue.hasPending());
        queue.flush(); assertEquals(200, storage.cubes.size());
    }

    @Test public void missingBatchReadsRetainAllRequestedKeysAndNulls() throws Exception {
        Store storage = new Store(); storage.cubes.put(cube(1), tag(1));
        ICubicStorage.NBTBatch batch = storage.readBatch(new ICubicStorage.PosBatch(
                Collections.singleton(new ChunkPos(0, 0)), new HashSet<>(java.util.Arrays.asList(cube(0), cube(1)))));
        assertTrue(batch.columns.containsKey(new ChunkPos(0, 0))); assertNull(batch.columns.get(new ChunkPos(0, 0)));
        assertEquals(2, batch.cubes.size()); assertNull(batch.cubes.get(cube(0)));
        assertEquals(1, batch.cubes.get(cube(1)).getInteger("value"));
    }

    @Test public void batchReadPropagatesTheActualIoFailure() throws Exception {
        Store storage = new Store() { @Override public NBTTagCompound readCube(CubePos pos) throws IOException { throw new IOException("read failed"); } };
        try { storage.readBatch(new ICubicStorage.PosBatch(Collections.emptySet(), Collections.singleton(cube(0)))); fail(); }
        catch (IOException expected) { assertEquals("read failed", expected.getMessage()); }
    }

    /** Runs rounds on the test thread when time is advanced; like the executor, keeps running queued rounds after shutdown. */
    static final class ManualScheduler implements PendingCubeWrites.Scheduler {
        private static final class Task {
            final long due, order; final Runnable run;
            Task(long due, long order, Runnable run) { this.due = due; this.order = order; this.run = run; }
        }
        private final PriorityQueue<Task> tasks = new PriorityQueue<>(
                Comparator.<Task>comparingLong(task -> task.due).thenComparingLong(task -> task.order));
        private long now, order;
        private boolean shutdown;
        @Override public void schedule(Runnable task, long delayMillis) {
            if (shutdown) throw new RejectedExecutionException("stopped");
            tasks.add(new Task(now + delayMillis, order++, task));
        }
        @Override public void shutdown() { shutdown = true; }
        int queued() { return tasks.size(); }
        long now() { return now; }
        /** The time, in nanoseconds of the scheduler's clock, for a storage's clock to follow. */
        long nanoTime() { return TimeUnit.MILLISECONDS.toNanos(now); }
        boolean stopped() { return shutdown; }
        void advance(long millis) {
            long until = now + millis;
            while (!tasks.isEmpty() && tasks.peek().due <= until) { Task task = tasks.poll(); now = task.due; task.run.run(); }
            now = until;
        }
    }

    @Test public void aFlushWritesEachRegionWholeWhileRoundsStayBounded() throws Exception {
        Store storage = new Store(); PendingCubeWrites queue = queue(storage, 4, 4);
        for (int cell = 0; cell < 10; cell++) for (int region = 0; region < 2; region++) {
            queue.putColumn(new ChunkPos(region * 32 + cell, -3), tag(cell));
            queue.putCube(new CubePos(region * 16 + cell, -8, -1), tag(cell));
        }
        assertTrue(queue.writeNext());
        assertEquals(4, storage.lastColumns); assertEquals(4, storage.lastCubes);
        storage.duringWrite = batch -> {
            HashSet<Integer> columns = new HashSet<>(), cubes = new HashSet<>();
            batch.columns.keySet().forEach(pos -> columns.add(pos.x >> 5));
            batch.cubes.keySet().forEach(pos -> cubes.add(pos.getX() >> 4));
            assertTrue(columns.size() <= 1); assertTrue(cubes.size() <= 1);
        };
        int before = storage.attempts;
        queue.flush();
        // Two regions of each kind remain (the round wrote 4 of one): one batch per region pair.
        assertEquals(2, storage.attempts - before);
        assertEquals(20, storage.columns.size()); assertEquals(20, storage.cubes.size());
        assertFalse(queue.hasPending()); assertEquals(1, storage.flushes);
    }

    // Save units (brief 1.4 and 6.3): a column and the cubes linked to it are written in one round, or not at all.

    private PendingCubeWrites rounds(RoundStore storage, int roundLimit, long roundBytes) {
        PendingCubeWrites queue = new PendingCubeWrites(storage, 16, 64, roundLimit, roundBytes, 0, new ManualScheduler(),
                error -> storage.reports++);
        queues.add(queue);
        return queue;
    }

    private static final ChunkPos UNIT = new ChunkPos(3, 5);
    /** Cubes of the column UNIT in three cube region files. */
    private static final CubePos LOW = new CubePos(3, -20, 5), MID = new CubePos(3, 1, 5), HIGH = new CubePos(3, 40, 5);

    private static Map<CubePos, NBTTagCompound> cubes(Object... posAndValue) {
        Map<CubePos, NBTTagCompound> out = new java.util.LinkedHashMap<>();
        for (int i = 0; i < posAndValue.length; i += 2) out.put((CubePos) posAndValue[i], tag((Integer) posAndValue[i + 1]));
        return out;
    }

    /** Whether each round holds all of the column UNIT and the given cubes, or none of them. */
    private static void assertNeverSplit(RoundStore storage, CubePos... members) {
        for (java.util.Set<Object> round : storage.rounds) {
            boolean any = round.contains(UNIT);
            for (CubePos member : members) any |= round.contains(member);
            if (!any) continue;
            assertTrue("round " + round + " lacks the column", round.contains(UNIT));
            for (CubePos member : members) assertTrue("round " + round + " lacks " + member, round.contains(member));
        }
    }

    @Test public void aColumnsPendingSetIsNeverSplitAcrossRoundsAndItsLimitsAreSoft() throws Exception {
        RoundStore storage = new RoundStore();
        // One region and ten bytes (one entry) a round: without units, each round would take a single entry.
        PendingCubeWrites queue = rounds(storage, 1, 10);
        for (int i = 0; i < 4; i++) queue.putCube(new CubePos(100 + 16 * i, 0, 0), tag(i)); // older, other regions
        queue.putUnit(UNIT, tag(7), cubes(LOW, 8, MID, 9, HIGH, 10));
        assertTrue(queue.linked(LOW) && queue.linked(MID) && queue.linked(HIGH));
        while (queue.writeNext()) { /* rounds */ }
        assertFalse(queue.hasPending());
        assertNeverSplit(storage, LOW, MID, HIGH);
        java.util.Set<Object> unitRound = storage.rounds.stream().filter(r -> r.contains(UNIT)).findFirst().get();
        assertEquals("the unit's round passed the one-entry limit to stay whole", 4, unitRound.size());
        assertEquals(7, storage.columns.get(UNIT).getInteger("value"));
        assertEquals(10, storage.cubes.get(HIGH).getInteger("value"));
        assertFalse(queue.linked(LOW));
    }

    @Test public void aUnitIsPublishedUnderOneMonitorEntry() throws Exception {
        RoundStore storage = new RoundStore();
        PendingCubeWrites queue = rounds(storage, 64, 1 << 20);
        Thread publisher = new Thread(() -> queue.putUnit(UNIT, tag(1), cubes(LOW, 2, MID, 3)));
        synchronized (queue) {
            publisher.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (publisher.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.sleep(1);
            assertEquals(Thread.State.BLOCKED, publisher.getState());
            // Waiting to enter: nothing of the unit is visible yet, not even its first member.
            assertFalse(queue.hasPending());
            assertNull(queue.readColumn(UNIT));
        }
        publisher.join(10_000);
        assertNotNull(queue.readColumn(UNIT));
        assertNotNull(queue.readCube(LOW)); assertNotNull(queue.readCube(MID));
        // A round taken by the writer reads the regions and the unit in one monitor entry too: it sees the unit whole.
        assertFalse(queue.writeNext());
        assertNeverSplit(storage, LOW, MID);
        assertEquals(1, storage.rounds.size());
    }

    @Test public void aNewerUnitReplacesTheOlderWholeAndKeepsItsCubesLinked() throws Exception {
        RoundStore storage = new RoundStore();
        PendingCubeWrites queue = rounds(storage, 1, 10);
        queue.putUnit(UNIT, tag(1), cubes(LOW, 1, MID, 1));
        queue.putUnit(UNIT, tag(2), cubes(LOW, 2));
        // A later column snapshot alone (a column with no cube to bring) replaces the column, not the links: MID's
        // first snapshot still agrees only with the columns after it.
        queue.putColumn(UNIT, tag(3));
        assertTrue(queue.linked(LOW)); assertTrue(queue.linked(MID));
        assertEquals(3, queue.readColumn(UNIT).getInteger("value"));
        assertEquals(2, queue.readCube(LOW).getInteger("value"));
        assertEquals(1, queue.readCube(MID).getInteger("value"));
        while (queue.writeNext()) { /* rounds */ }
        assertEquals(1, storage.rounds.size());
        assertNeverSplit(storage, LOW, MID);
        assertEquals(3, storage.columns.get(UNIT).getInteger("value"));
        assertEquals(2, storage.cubes.get(LOW).getInteger("value"));
        assertEquals(1, storage.cubes.get(MID).getInteger("value"));
        // A cube saved alone later (no height-map change) is not linked, and goes in any round.
        queue.putCube(HIGH, tag(4));
        assertFalse(queue.linked(HIGH));
        queue.putCube(new CubePos(200, 0, 0), tag(5));
        while (queue.writeNext()) { /* rounds */ }
        assertEquals(3, storage.rounds.size());
        assertFalse(storage.rounds.get(1).contains(UNIT) || storage.rounds.get(2).contains(UNIT));
    }

    @Test public void aUnitWithAMemberTheStorageCannotWriteStaysPendingWhole() throws Exception {
        RoundStore storage = new RoundStore();
        PendingCubeWrites queue = rounds(storage, 64, 1 << 20);
        storage.unwritable.add(MID);
        ChunkPos other = new ChunkPos(-70, 9);
        queue.putUnit(UNIT, tag(1), cubes(LOW, 1, MID, 1));
        queue.putColumn(other, tag(2));
        assertTrue("the unit is still pending", queue.writeNext());
        assertEquals(1, storage.rounds.size());
        assertEquals(Collections.singleton(other), storage.rounds.get(0));
        assertNotNull(queue.readColumn(UNIT)); assertNotNull(queue.readCube(LOW)); assertNotNull(queue.readCube(MID));
        assertTrue(queue.linked(LOW));
        assertFalse("only the unit is left, and it cannot be written", queue.writeNext());
        assertEquals(1, storage.rounds.size());
        assertEquals("the whole unit is stuck, and does not count against autosave", 0, queue.writablePending());
        assertTrue(queue.takesAutosave(1));
    }

    @Test public void aRoundBehindPinnedUnitsStillReachesWhatItCanWrite() throws Exception {
        RoundStore storage = new RoundStore();
        // A round of one entry; the unit's dead member pins its column and its other cube, which come first.
        PendingCubeWrites queue = rounds(storage, 1, 1 << 20);
        storage.unwritable.add(MID);
        queue.putUnit(UNIT, tag(1), cubes(LOW, 1, MID, 1));
        CubePos free = new CubePos(LOW.getX(), LOW.getY(), LOW.getZ() + 1); // LOW's cube region, behind it
        ChunkPos other = new ChunkPos(UNIT.x + 1, UNIT.z); // UNIT's column region, behind it
        queue.putCube(free, tag(3)); queue.putColumn(other, tag(4));
        try { queue.flush(); fail("a flush names what it cannot write"); } catch (IOException expected) { }
        assertEquals(3, storage.cubes.get(free).getInteger("value"));
        assertEquals(4, storage.columns.get(other).getInteger("value"));
        assertNull(storage.columns.get(UNIT)); assertNull(storage.cubes.get(LOW));
        assertEquals(0, queue.writablePending());
    }

    /**
     * A column whose region file takes no more writes does not hold its unit's cubes: they are saved alone, and heal
     * the column's height map as they load, while the column alone stays pending.
     */
    @Test public void aColumnTheStorageCannotWriteReleasesItsCubesToBeSavedAlone() throws Exception {
        RoundStore storage = new RoundStore();
        PendingCubeWrites queue = rounds(storage, 64, 1 << 20);
        storage.unwritable.add(UNIT);
        queue.putUnit(UNIT, tag(1), cubes(LOW, 2, MID, 3));
        try { queue.flush(); fail("a flush names the column it cannot write"); } catch (IOException expected) { }
        assertNotNull("the cubes are saved without their column: " + storage.rounds, storage.cubes.get(LOW));
        assertEquals(2, storage.cubes.get(LOW).getInteger("value"));
        assertEquals(3, storage.cubes.get(MID).getInteger("value"));
        assertNull(storage.columns.get(UNIT));
        assertEquals("the column stays pending", 1, queue.readColumn(UNIT).getInteger("value"));
        assertFalse(queue.linked(LOW) || queue.linked(MID));
        assertEquals(2, queue.releasedCubeSaves());
        assertEquals("only the column is stuck", 0, queue.writablePending());

        // A newer unit of the column, published while its file still takes no writes, is released too.
        queue.putUnit(UNIT, tag(4), cubes(LOW, 5));
        assertTrue(queue.linked(LOW));
        assertTrue("the column is still pending", queue.writeNext());
        assertEquals(5, storage.cubes.get(LOW).getInteger("value"));
        assertFalse(queue.linked(LOW));
        assertEquals(3, queue.releasedCubeSaves());
        assertEquals(4, queue.readColumn(UNIT).getInteger("value"));
        assertNull(storage.columns.get(UNIT));
        assertEquals(0, queue.writablePending());
    }

    /**
     * A column whose rounds only fail is not released, even while another file is dead so that the writer looks for
     * columns to release: its cubes stay linked, and are written with it once the rounds take again.
     */
    @Test public void aColumnThatOnlyFailsKeepsItsCubesLinked() throws Exception {
        RoundStore storage = new RoundStore();
        PendingCubeWrites queue = rounds(storage, 64, 1 << 20);
        storage.unwritable.add(new CubePos(200, 0, 0)); // an unrelated dead file: not every file takes writes
        queue.putUnit(UNIT, tag(1), cubes(LOW, 2, MID, 3));
        storage.fail = true;
        for (int i = 0; i < 3; i++) {
            assertFalse(queue.writeNext());
            assertTrue(queue.hasFailure());
            assertTrue("after failed round " + i, queue.linked(LOW) && queue.linked(MID));
        }
        assertEquals(0, queue.releasedCubeSaves());
        storage.fail = false;
        assertFalse(queue.writeNext());
        assertNeverSplit(storage, LOW, MID);
        assertEquals(1, storage.columns.get(UNIT).getInteger("value"));
        assertFalse(queue.hasPending());
    }

    /**
     * The stop's flush is the last: when its round's failure ends the column's file, it goes on once, so that the next
     * round releases the column's cubes and writes them, and then throws, naming the column it cannot write.
     */
    @Test public void aFlushWhoseRoundEndsAColumnsFileStillWritesItsCubes() throws Exception {
        RoundStore storage = new RoundStore();
        PendingCubeWrites queue = rounds(storage, 64, 1 << 20);
        queue.putUnit(UNIT, tag(1), cubes(LOW, 2, MID, 3));
        storage.fail = true;
        int[] calls = {0};
        // The first round fails and ends the column's file; the next round's write takes.
        storage.duringRound = () -> {
            if (calls[0]++ == 0) { storage.unwritable.add(UNIT); storage.ended++; }
            else storage.fail = false;
        };
        try {
            queue.flush();
            fail("a flush names the column it cannot write");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("take no more writes"));
            assertEquals("the failure that ended the file goes with it", 1, expected.getSuppressed().length);
        }
        assertNotNull("the cubes are written: " + storage.rounds, storage.cubes.get(LOW));
        assertEquals(3, storage.cubes.get(MID).getInteger("value"));
        assertNull(storage.columns.get(UNIT));
        assertEquals(2, queue.releasedCubeSaves());
        assertEquals(1, queue.readColumn(UNIT).getInteger("value"));
        assertEquals(0, queue.writablePending());
        assertEquals("the round the extra round made up for still counts as failed (cub19 N7)", 1, queue.roundFailures());
    }

    /**
     * A unit whose column file and one cube's file are both dead: the healthy cube is released and written alone, and
     * the dead cube stays pending and stuck, as does the column (cub19 N5, first case).
     */
    @Test public void aUnitWhoseColumnAndOneCubeAreDeadReleasesOnlyTheHealthyCube() throws Exception {
        RoundStore storage = new RoundStore();
        PendingCubeWrites queue = rounds(storage, 64, 1 << 20);
        storage.unwritable.add(UNIT);
        storage.unwritable.add(MID);
        queue.putUnit(UNIT, tag(1), cubes(LOW, 2, MID, 3));
        assertTrue("the column and the dead cube stay pending", queue.writeNext());
        assertEquals(2, storage.cubes.get(LOW).getInteger("value"));
        assertNull(storage.cubes.get(MID));
        assertNull(storage.columns.get(UNIT));
        assertFalse(queue.linked(LOW) || queue.linked(MID));
        assertTrue(queue.holdsCube(MID));
        assertFalse(queue.holdsCube(LOW));
        assertEquals("the column and the dead cube are stuck", 0, queue.writablePending());
        assertFalse("nothing else to write", queue.writeNext());
        assertNull(storage.cubes.get(MID));
    }

    /**
     * A unit of a dead column published while a release round is in flight stays linked and counts as stuck, and the
     * next round releases it (cub19 N5, second case).
     */
    @Test public void aUnitOfADeadColumnPublishedDuringAReleaseRoundIsReleasedByTheNext() throws Exception {
        RoundStore storage = new RoundStore();
        PendingCubeWrites queue = rounds(storage, 64, 1 << 20);
        storage.unwritable.add(UNIT);
        queue.putUnit(UNIT, tag(1), cubes(LOW, 1));
        storage.duringRound = () -> { storage.duringRound = null; queue.putUnit(UNIT, tag(2), cubes(LOW, 2, MID, 2)); };
        assertTrue(queue.writeNext());
        assertEquals("the release round wrote the older cube", 1, storage.cubes.get(LOW).getInteger("value"));
        assertTrue("the newer unit, published during it, stays linked", queue.linked(LOW) && queue.linked(MID));
        assertEquals("and counts as stuck", 0, queue.writablePending());
        assertEquals(1, queue.releasedCubeSaves());
        assertTrue(queue.writeNext());
        assertEquals(2, storage.cubes.get(LOW).getInteger("value"));
        assertEquals(2, storage.cubes.get(MID).getInteger("value"));
        assertFalse(queue.linked(LOW) || queue.linked(MID));
        assertEquals(3, queue.releasedCubeSaves());
        assertNull(storage.columns.get(UNIT));
    }

    /**
     * A round that releases many columns logs one summary line and one debug line naming them, never a line a column,
     * and logs nothing while it holds the publication monitor that server-thread publishers wait on (cub19 N5, N6:
     * Forge writes debug lines to debug.log).
     */
    @Test public void aReleaseLogsOneLineARoundAndNoneUnderTheMonitor() throws Exception {
        RoundStore storage = new RoundStore();
        PendingCubeWrites queue = rounds(storage, 4096, 1 << 20);
        for (int i = 0; i < 100; i++) {
            ChunkPos column = new ChunkPos(i, 0);
            storage.unwritable.add(column);
            queue.putUnit(column, tag(i), Collections.singletonMap(new CubePos(i, 0, 0), tag(i)));
        }
        List<String> lines = new ArrayList<>();
        List<Boolean> underMonitor = new ArrayList<>();
        try (LogCapture capture = LogCapture.debug(event -> {
            String text = event.getMessage().getFormattedMessage();
            if (!text.contains("releas")) return;
            lines.add(event.getLevel() + " " + text);
            underMonitor.add(Thread.holdsLock(queue));
        })) {
            assertTrue(queue.writeNext());
        }
        assertEquals(100, queue.releasedCubeSaves());
        assertEquals("one summary and one debug line: " + lines, 2, lines.size());
        assertTrue(lines.get(0), lines.get(0).startsWith("WARN ") && lines.get(0).contains("100 columns"));
        assertTrue(lines.get(1), lines.get(1).startsWith("DEBUG ") && lines.get(1).contains("and 36 more"));
        assertFalse("logged while holding the monitor", underMonitor.contains(true));
    }

    /** The debug line spells out a column when it joins the warning, not again in every round that releases its cubes. */
    @Test public void aLaterReleaseListsOnlyTheColumnsNewToTheWarning() throws Exception {
        RoundStore storage = new RoundStore();
        PendingCubeWrites queue = rounds(storage, 4096, 1 << 20);
        ChunkPos first = new ChunkPos(1, 1), second = new ChunkPos(2, 2);
        storage.unwritable.add(first);
        queue.putUnit(first, tag(1), Collections.singletonMap(new CubePos(1, 0, 1), tag(1)));
        assertTrue(queue.writeNext());
        storage.unwritable.add(second);
        queue.putUnit(first, tag(2), Collections.singletonMap(new CubePos(1, 0, 1), tag(2)));
        queue.putUnit(second, tag(3), Collections.singletonMap(new CubePos(2, 0, 2), tag(3)));
        List<String> lines = new ArrayList<>();
        try (LogCapture capture = LogCapture.debug(event -> {
            String text = event.getMessage().getFormattedMessage();
            if (text.contains("releas")) lines.add(event.getLevel() + " " + text);
        })) {
            assertTrue(queue.writeNext());
        }
        String debug = lines.stream().filter(line -> line.startsWith("DEBUG ")).findFirst().get();
        assertTrue(debug, debug.contains(second.toString()));
        assertFalse(debug, debug.contains(first.toString()));
    }

    /** Captures what {@code CubicChunks.LOGGER} logs, with its level at debug, until closed. */
    static final class LogCapture implements AutoCloseable {
        private final org.apache.logging.log4j.core.Logger logger =
                (org.apache.logging.log4j.core.Logger) io.github.opencubicchunks.cubicchunks.core.CubicChunks.LOGGER;
        private final org.apache.logging.log4j.Level level = logger.getLevel();
        private final org.apache.logging.log4j.core.appender.AbstractAppender appender;

        private LogCapture(Consumer<org.apache.logging.log4j.core.LogEvent> sink) {
            appender = new org.apache.logging.log4j.core.appender.AbstractAppender("capture", null, null) {
                @Override public void append(org.apache.logging.log4j.core.LogEvent event) { sink.accept(event); }
            };
            appender.start();
            logger.addAppender(appender);
            logger.setLevel(org.apache.logging.log4j.Level.DEBUG);
        }

        static LogCapture debug(Consumer<org.apache.logging.log4j.core.LogEvent> sink) { return new LogCapture(sink); }

        @Override public void close() {
            logger.removeAppender(appender);
            logger.setLevel(level);
            appender.stop();
        }
    }

    @Test public void aLinkedCubeInATakenCubeRegionBringsItsUnitWhenItsColumnRegionIsNotTaken() throws Exception {
        RoundStore storage = new RoundStore();
        // One entry a round: an older column in another column region fills the round's column regions, so the
        // unit's column region is not taken; LOW's cube region is, and LOW must bring its whole unit.
        PendingCubeWrites queue = rounds(storage, 1, 1 << 20);
        queue.putColumn(new ChunkPos(UNIT.x + 64, UNIT.z), tag(0));
        queue.putUnit(UNIT, tag(7), cubes(LOW, 8, MID, 9));
        queue.writeNext();
        assertTrue("the first round wrote the unit with the older column: " + storage.rounds, storage.rounds.get(0).contains(UNIT));
        while (queue.writeNext()) { /* rounds */ }
        assertFalse(queue.hasPending());
        assertNeverSplit(storage, LOW, MID);
    }

    @Test public void aUnitPublishedWhileItsRoundIsInFlightStaysLinked() throws Exception {
        RoundStore storage = new RoundStore();
        PendingCubeWrites queue = rounds(storage, 64, 1 << 20);
        queue.putUnit(UNIT, tag(1), cubes(LOW, 1));
        storage.duringRound = () -> queue.putUnit(UNIT, tag(2), cubes(LOW, 2, MID, 2));
        assertTrue(queue.writeNext());
        storage.duringRound = null;
        assertEquals(1, storage.columns.get(UNIT).getInteger("value"));
        assertTrue("the newer unit's link outlives the round that wrote the older", queue.linked(LOW));
        assertTrue(queue.linked(MID));
        assertFalse(queue.writeNext());
        assertEquals(2, storage.rounds.size());
        assertEquals(new HashSet<>(java.util.Arrays.asList(UNIT, LOW, MID)), storage.rounds.get(1));
        assertEquals(2, storage.cubes.get(LOW).getInteger("value"));
        assertFalse(queue.linked(LOW) || queue.linked(MID));
    }

    @Test public void aCubeRefusedAsTooLargeLeavesItsUnitAndTheRestIsWritten() throws Exception {
        RoundStore storage = new RoundStore();
        PendingCubeWrites queue = rounds(storage, 64, 1 << 20);
        storage.refuse.add(MID);
        queue.putUnit(UNIT, tag(1), cubes(LOW, 1, MID, 1));
        assertFalse(queue.writeNext());
        assertEquals(1, storage.columns.get(UNIT).getInteger("value"));
        assertEquals(1, storage.cubes.get(LOW).getInteger("value"));
        assertNull(storage.cubes.get(MID));
        assertEquals(1, queue.refusedCount());
        assertFalse(queue.linked(MID));
        assertFalse(queue.hasPending());
    }

    @Test public void aFailedRoundKeepsTheUnitWholeAndLinked() throws Exception {
        RoundStore storage = new RoundStore();
        PendingCubeWrites queue = rounds(storage, 64, 1 << 20);
        queue.putUnit(UNIT, tag(1), cubes(LOW, 1, HIGH, 1));
        storage.fail = true;
        assertFalse(queue.writeNext());
        assertTrue(queue.hasFailure());
        assertTrue(queue.linked(LOW) && queue.linked(HIGH));
        storage.fail = false;
        assertFalse(queue.writeNext());
        assertNeverSplit(storage, LOW, HIGH);
        assertEquals(2, storage.rounds.size());
        assertFalse(queue.hasPending());
    }

    /**
     * A {@link CubeRoundStorage} in memory: a value is its tag's int in 10 bytes; each round's keys are recorded.
     * {@code refuse} names values it refuses as too large, writing the rest of the round as the regions storage does.
     */
    static final class RoundStore extends Store implements CubeRoundStorage {
        final List<java.util.Set<Object>> rounds = new ArrayList<>();
        final java.util.Set<Object> unwritable = new HashSet<>(), refuse = new HashSet<>();
        volatile Runnable duringRound;
        /** How often a round ended a file, as {@link CubeRoundStorage#filesEnded}; a test counts it up with the ending. */
        long ended;
        @Override public long filesEnded() { return ended; }
        @Override public byte[] serializeValue(NBTTagCompound nbt) {
            return java.nio.ByteBuffer.allocate(10).putInt(nbt.getInteger("value")).array();
        }
        @Override public boolean writable(ChunkPos pos) { return !unwritable.contains(pos); }
        @Override public boolean writable(CubePos pos) { return !unwritable.contains(pos); }
        @Override public boolean allWritable() { return unwritable.isEmpty(); }
        @Override public void writeRound(Map<ChunkPos, byte[]> columnValues, Map<CubePos, byte[]> cubeValues, long serializeNanos)
                throws IOException {
            attempts++;
            java.util.Set<Object> round = new java.util.LinkedHashSet<>();
            round.addAll(columnValues.keySet()); round.addAll(cubeValues.keySet());
            rounds.add(round);
            if (duringRound != null) duringRound.run();
            if (fail) {
                throw new RoundWriteException("injected round failure", null, columnValues.keySet(), cubeValues.keySet(),
                        Collections.emptySet(), Collections.emptySet());
            }
            HashSet<ChunkPos> refusedColumns = new HashSet<>(); HashSet<CubePos> refusedCubes = new HashSet<>();
            columnValues.forEach((pos, value) -> {
                if (refuse.contains(pos)) refusedColumns.add(pos);
                else columns.put(pos, tag(java.nio.ByteBuffer.wrap(value).getInt()));
            });
            cubeValues.forEach((pos, value) -> {
                if (refuse.contains(pos)) refusedCubes.add(pos);
                else cubes.put(pos, tag(java.nio.ByteBuffer.wrap(value).getInt()));
            });
            if (!refusedColumns.isEmpty() || !refusedCubes.isEmpty()) {
                throw new RoundWriteException("refused", null, Collections.emptySet(), Collections.emptySet(),
                        refusedColumns, refusedCubes);
            }
        }
    }

    static class Store implements ICubicStorage {
        final Map<ChunkPos, NBTTagCompound> columns = new HashMap<>();
        final Map<CubePos, NBTTagCompound> cubes = new HashMap<>();
        int attempts, reports, lastColumns, lastCubes, flushes;
        boolean fail, failFlush;
        volatile Consumer<NBTBatch> duringWrite;
        public boolean columnExists(ChunkPos pos) { return columns.containsKey(pos); }
        public boolean cubeExists(CubePos pos) { return cubes.containsKey(pos); }
        public NBTTagCompound readColumn(ChunkPos pos) throws IOException { return columns.get(pos); }
        public NBTTagCompound readCube(CubePos pos) throws IOException { return cubes.get(pos); }
        public void writeColumn(ChunkPos pos, NBTTagCompound nbt) { columns.put(pos, nbt.copy()); }
        public void writeCube(CubePos pos, NBTTagCompound nbt) { cubes.put(pos, nbt.copy()); }
        public void writeBatch(NBTBatch batch) throws IOException {
            attempts++; lastColumns = batch.columns.size(); lastCubes = batch.cubes.size();
            if (duringWrite != null) duringWrite.accept(batch);
            if (fail) throw new IOException("injected write failure");
            batch.columns.forEach(this::writeColumn); batch.cubes.forEach(this::writeCube);
        }
        public void forEachColumn(Consumer<ChunkPos> callback) { columns.keySet().forEach(callback); }
        public void forEachCube(Consumer<CubePos> callback) { cubes.keySet().forEach(callback); }
        public void flush() throws IOException { flushes++; if (failFlush) throw new IOException("injected force failure"); }
        public void close() { }
    }
}
