package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import io.github.opencubicchunks.cubicchunks.lab.LabRegionsProbe;
import io.github.opencubicchunks.cubicchunks.lab.LabStorageTrace;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.Gson;

import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** The lab's probe of the cubature:regions storage: its faults reach the real files, and its spans and counters fill. */
public class TestLabRegionsFixtures {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();
    private String diagnostics;

    @Before public void installProbe() {
        diagnostics = System.getProperty("cubiclab.storageDiagnostics");
        System.setProperty("cubiclab.storageDiagnostics", "true");
        LabRegionsProbe.install();
    }

    @After public void removeProbe() {
        RegionsCubeStorage.setProbe(null);
        LabStorageTrace.finish();
        if (diagnostics == null) System.clearProperty("cubiclab.storageDiagnostics");
        else System.setProperty("cubiclab.storageDiagnostics", diagnostics);
    }

    @Test public void everyMatrixKindFiresFailsTheRoundAndRetries() throws Exception {
        for (String kind : LabRegionsFixtures.MATRIX) {
            Map<String, Object> out = LabRegionsFixtures.matrixCase(temporary.getRoot().toPath().resolve(kind), kind);
            assertEquals(kind, true, out.get("injectionObserved"));
            assertEquals(kind, true, out.get("exceptionObserved"));
            assertEquals(kind, true, out.get("retryRecovered"));
            if (!kind.equals("commitForce")) assertEquals(kind, true, out.get("oldValueAfterReopen"));
            assertNull(kind, out.get("readFailure"));
        }
        assertTrue(Files.isRegularFile(temporary.getRoot().toPath().resolve("commitForce/cubes/-2.-1.1.region")));
    }

    @Test public void theRoundCasesHoldTheirContract() throws Exception {
        for (String kind : LabRegionsFixtures.ROUND_MATRIX) {
            Map<String, Object> out = LabRegionsFixtures.roundCase(temporary.getRoot().toPath().resolve(kind), kind);
            assertEquals(kind + ": " + out, true, out.get("expectedObserved"));
        }
    }

    /**
     * What a kill at a round boundary leaves, short of the kill: the folder copied while the fixture is paused there
     * (the files as the page cache shows them, with the round neither committed nor aborted). Recovery of the copy
     * finds the unit whole.
     */
    @Test public void aRoundPausedAtItsBoundaryRecoversWhole() throws Exception {
        for (String boundary : new String[] {"regions-round-commitForce", "regions-round-rootWrite"}) {
            Path root = temporary.newFolder(boundary).toPath(), receipt = root.resolve("boundary-ready.json");
            AtomicReference<Throwable> ended = new AtomicReference<>();
            Thread fixture = new Thread(() -> {
                try {
                    LabRegionsFixtures.crash(root, boundary);
                } catch (Throwable t) {
                    ended.set(t);
                }
            }, "crash-fixture-" + boundary);
            fixture.start();
            for (long deadline = System.nanoTime() + 30_000_000_000L; !Files.exists(receipt) && System.nanoTime() < deadline; Thread.sleep(20)) {
                assertTrue(boundary + " ended before its pause: " + ended.get(), fixture.isAlive());
            }
            Thread.sleep(200); // the receipt is written before the pause begins
            Path copy = temporary.newFolder(boundary + "-copy").toPath();
            try (java.util.stream.Stream<Path> files = Files.walk(root)) {
                for (Path from : (Iterable<Path>) files::iterator) {
                    Path to = copy.resolve(root.relativize(from).toString());
                    if (Files.isDirectory(from)) Files.createDirectories(to);
                    else Files.copy(from, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
            fixture.interrupt();
            fixture.join(30_000);
            assertFalse(boundary + " did not stop", fixture.isAlive());
            Map<String, Object> recovery = LabRegionsFixtures.recover(copy, boundary);
            assertEquals(boundary + ": " + recovery, true, recovery.get("passed"));
        }
    }

    /** The crash boundaries cover codec 2 records: both crash fixture values are written as zstd frames. */
    @Test public void theCrashFixtureValuesAreCodec2Frames() throws Exception {
        try (RegionsCubeStorage storage = LabRegionsFixtures.open(temporary.newFolder().toPath())) {
            storage.writeCube(LabRegionsFixtures.KEY, LabRegionsFixtures.compressible(600, 11));
            storage.writeCube(LabRegionsFixtures.KEY, LabRegionsFixtures.compressible(2300, 12));
            assertEquals(2, storage.counters().zstdFrames());
            assertEquals(0, storage.counters().zstdFallbacks());
            assertEquals(LabRegionsFixtures.compressible(2300, 12), storage.readCube(LabRegionsFixtures.KEY));
        }
    }

    @Test public void theTraceTimesEachStructureAndCountsRounds() throws Exception {
        LabStorageTrace.start();
        Path folder = temporary.newFolder().toPath();
        try (RegionsCubeStorage storage = LabRegionsFixtures.open(folder)) {
            storage.writeCube(LabRegionsFixtures.KEY, LabRegionsFixtures.value(100, 3));
            storage.writeCube(new io.github.opencubicchunks.cubicchunks.api.util.CubePos(0, 0, 0), LabRegionsFixtures.value(100, 4));
            assertNotNull(storage.readCube(LabRegionsFixtures.KEY));
        }
        Map<String, Object> summary = LabStorageTrace.finish();
        @SuppressWarnings("unchecked") Map<String, Object> timings = (Map<String, Object>) summary.get("timings");
        for (String span : new String[] {"regionsRecordWrite", "regionsRootWrite", "regionsCommitForce",
                "regionsManifestWrite", "regionsManifestForce", "regionsDictionaryWrite", "regionsDirectorySync", "regionsOpen",
                "regionsCommit", "regionsSerialize"}) {
            assertTrue(span + " in " + timings.keySet(), timings.containsKey(span));
        }
        @SuppressWarnings("unchecked") Map<String, Long> counters = (Map<String, Long>) summary.get("counters");
        assertEquals(Long.valueOf(2), counters.get("regionsRounds"));
        assertEquals(Long.valueOf(2), counters.get("regionsRoundFiles"));
        assertEquals(Long.valueOf(1), counters.get("regionsRoundFilesMaximum"));
        assertEquals(Long.valueOf(0), counters.get("regionsFailedFiles"));
        assertEquals(Long.valueOf(2), counters.get("regionsRecordsWritten"));
        long largest = Math.max(RegionsCubeStorage.serialize(LabRegionsFixtures.value(100, 3)).length,
                RegionsCubeStorage.serialize(LabRegionsFixtures.value(100, 4)).length);
        assertEquals(Long.valueOf(largest), counters.get("regionsRoundRawBytesMaximum"));
        assertTrue(counters.get("regionsPagesWritten") >= 2);
        // Both values were tried as codec 2 (the default), and none fell back.
        assertEquals(2L, counters.get("regionsCodec2Frames") + counters.get("regionsCodec2NotSmaller")
                + counters.get("regionsCodec2SmallFrames"));
        assertEquals(Long.valueOf(0), counters.get("regionsCodec2Fallbacks"));
        @SuppressWarnings("unchecked") Map<String, String> notes = (Map<String, String>) summary.get("notes");
        assertEquals("codec2", notes.get("regionsWriteCodec"));
        assertNull(notes.get("regionsCodec2FirstFallback"));
    }

    /**
     * Runs the real crash fixture to its pause and reads the receipt it writes. tools/lab_storage_crash.py refuses
     * to kill unless the receipt's boundary equals the boundary it asked for, so the two must agree exactly.
     */
    @Test public void theCrashReceiptNamesTheRequestedBoundary() throws Exception {
        for (String boundary : LabRegionsFixtures.CRASH) {
            Path root = temporary.newFolder(boundary).toPath(), receipt = root.resolve("boundary-ready.json");
            AtomicReference<Throwable> ended = new AtomicReference<>();
            Thread fixture = new Thread(() -> {
                try {
                    LabRegionsFixtures.crash(root, boundary);
                } catch (Throwable t) {
                    ended.set(t);
                }
            }, "crash-fixture-" + boundary);
            fixture.start();
            Map<?, ?> ready = null;
            for (long deadline = System.nanoTime() + 30_000_000_000L; ready == null && System.nanoTime() < deadline; Thread.sleep(20)) {
                assertTrue(boundary + " ended before its pause: " + ended.get(), fixture.isAlive() || Files.exists(receipt));
                if (Files.exists(receipt)) {
                    try {
                        ready = new Gson().fromJson(new String(Files.readAllBytes(receipt), StandardCharsets.UTF_8), Map.class);
                    } catch (RuntimeException partial) {
                        ready = null;
                    }
                }
            }
            assertNotNull(boundary + " wrote no receipt", ready);
            assertEquals(boundary, ready.get("boundary"));
            assertTrue(boundary, fixture.isAlive());
            fixture.interrupt();
            fixture.join(30_000);
            assertFalse(boundary + " did not stop", fixture.isAlive());
            assertTrue(boundary + ": " + ended.get(), ended.get() instanceof InterruptedIOException);
            Map<String, Object> recovery = LabRegionsFixtures.recover(root, boundary);
            assertEquals(boundary + ": " + recovery, true, recovery.get("retryRecovered"));
        }
    }
}
