package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import dev.orthlib.storage.CodecException;
import dev.orthlib.storage.Key;
import dev.orthlib.storage.OutOfSpaceException;
import dev.orthlib.storage.RoundAbortedException;
import dev.orthlib.storage.RoundRefusedException;
import dev.orthlib.storage.ReadResult;
import dev.orthlib.storage.StorageConfig;
import dev.orthlib.storage.StorageGroup;
import dev.orthlib.storage.ZstdFrameDecoder;
import dev.orthlib.storage.io.IoEvent;
import dev.orthlib.storage.io.IoListener;
import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.storage.ICubicStorage;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.ChunkPos;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static io.github.opencubicchunks.cubicchunks.core.server.chunkio.TestPendingCubeWrites.tag;
import static org.junit.Assert.*;

/** The cubature:regions storage at Cubature's boundary: what it creates, refuses, keeps and reports. */
public class TestRegionsCubeStorage {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();
    private final List<RegionsCubeStorage.RoundReport> rounds = new CopyOnWriteArrayList<>();
    private final List<IoEvent> events = new CopyOnWriteArrayList<>();

    @After public void removeProbe() {
        RegionsCubeStorage.setProbe(null);
        Thread.interrupted();
    }

    private RegionsCubeStorage open(Path folder, FaultIo io) throws IOException {
        return new RegionsCubeStorage(folder, io, Runnable::run);
    }

    private void watchRounds() {
        RegionsCubeStorage.setProbe(new RegionsCubeStorage.Probe() {
            @Override public IoListener listener(Path folder) { return events::add; }
            @Override public void round(Path folder, RegionsCubeStorage.RoundReport report) { rounds.add(report); }
        });
    }

    private static PendingCubeWrites writer(ICubicStorage storage, int roundLimit, TestPendingCubeWrites.ManualScheduler scheduler,
            List<IOException> failures) {
        return new PendingCubeWrites(storage, 64, 64, roundLimit, 250, scheduler, failures::add);
    }

    /** A cube whose NBT holds incompressible bytes, so its stored record is about that large. */
    private static NBTTagCompound incompressible(int bytes) {
        byte[] data = new byte[bytes];
        new Random(8675309).nextBytes(data);
        NBTTagCompound nbt = tag(-1);
        nbt.setByteArray("noise", data);
        return nbt;
    }

    private static Set<Long> roundsOf(List<IoEvent> events, IoEvent.Op op) {
        Set<Long> ids = new HashSet<>();
        for (IoEvent e : events) if (e.op() == op && e.round() > 0) ids.add(e.round());
        return ids;
    }

    // ---------------------------------------------------------------- codecs

    /** A cube of a few KB that compresses well but not to a small frame: 4 KB of a 16-symbol alphabet, and its index. */
    private static NBTTagCompound blocks(int index) {
        byte[] data = new byte[4096];
        Random random = new Random(index * 31L + 7);
        for (int i = 0; i < data.length; i++) data[i] = (byte) random.nextInt(16);
        NBTTagCompound nbt = tag(index);
        nbt.setByteArray("blocks", data);
        nbt.setString("biome", "minecraft:plains");
        return nbt;
    }

    private static Map<CubePos, NBTTagCompound> cubes(int count, int salt) {
        Map<CubePos, NBTTagCompound> out = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) out.put(new CubePos(i % 5, i / 5, -i % 3), blocks(i + salt));
        return out;
    }

    private static Map<ChunkPos, NBTTagCompound> columns(int count, int salt) {
        Map<ChunkPos, NBTTagCompound> out = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) out.put(new ChunkPos(i, -i), blocks(1000 + i + salt));
        return out;
    }

    /** The codec bytes of the record headers ("OSRC", then the codec) at unit boundaries of a store's region files. */
    private static Set<Integer> recordCodecs(Path store) throws IOException {
        Set<Integer> codecs = new HashSet<>();
        try (java.util.stream.Stream<Path> files = Files.list(store)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                byte[] b = Files.readAllBytes(file);
                for (int at = 0; at + 32 <= b.length; at += 64) {
                    if (b[at] == 'O' && b[at + 1] == 'S' && b[at + 2] == 'R' && b[at + 3] == 'C') codecs.add(b[at + 4] & 0xff);
                }
            }
        }
        return codecs;
    }

    private RegionsCubeStorage open(Path folder, StorageConfig.WriteCodec codec) throws IOException {
        return new RegionsCubeStorage(folder, new FaultIo(), Runnable::run, codec, null);
    }

    @Test public void theDefaultWritesCodec2AndItRoundTripsThroughAReopen() throws Exception {
        assertEquals(CubicChunksConfig.StorageCodec.ZSTD, CubicChunksConfig.storageCodec());
        watchRounds();
        Path folder = temporary.newFolder("zstd").toPath();
        Map<CubePos, NBTTagCompound> cubes = cubes(40, 0);
        Map<ChunkPos, NBTTagCompound> columns = columns(6, 0);
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) {
            assertEquals(StorageConfig.WriteCodec.ZSTD, storage.writeCodec());
            storage.writeBatch(new ICubicStorage.NBTBatch(columns, cubes));
            StorageGroup.Counters c = storage.counters();
            assertEquals(46, c.zstdFrames());
            assertEquals(0, c.zstdFallbacks());
            assertNull(c.firstZstdFallback());
            for (Map.Entry<CubePos, NBTTagCompound> e : cubes.entrySet()) assertEquals(e.getValue(), storage.readCube(e.getKey()));
        }
        assertEquals(1, rounds.size());
        RegionsCubeStorage.RoundReport round = rounds.get(0);
        assertTrue(round.codec2());
        assertEquals(46, round.codec2Frames());
        assertEquals(0, round.codec2Fallbacks());
        assertNull(round.firstCodec2Fallback());
        assertEquals(Collections.singleton(2), recordCodecs(folder.resolve("cubes")));
        assertEquals(Collections.singleton(2), recordCodecs(folder.resolve("columns")));
        try (RegionsCubeStorage reopened = open(folder, new FaultIo())) {
            for (Map.Entry<CubePos, NBTTagCompound> e : cubes.entrySet()) {
                assertEquals(e.getValue(), reopened.readCube(e.getKey()));
                assertArrayEquals(RegionsCubeStorage.serialize(e.getValue()), ((ReadResult.Present) reopened.group().store("cubes")
                        .read(Key.of(e.getKey().getX(), e.getKey().getY(), e.getKey().getZ()))).value());
            }
            for (Map.Entry<ChunkPos, NBTTagCompound> e : columns.entrySet()) assertEquals(e.getValue(), reopened.readColumn(e.getKey()));
        }
    }

    @Test public void aWorldOfCodec1RecordsStaysReadableAndEachTurnsCodec2OnlyWhenSavedAgain() throws Exception {
        Path folder = temporary.newFolder("mixed").toPath();
        Map<CubePos, NBTTagCompound> old = cubes(30, 0);
        Map<ChunkPos, NBTTagCompound> oldColumns = columns(4, 0);
        try (RegionsCubeStorage deflate = open(folder, StorageConfig.WriteCodec.DEFLATE)) {
            deflate.writeBatch(new ICubicStorage.NBTBatch(oldColumns, old));
            assertEquals(0, deflate.counters().zstdFrames());
        }
        assertEquals(Collections.singleton(1), recordCodecs(folder.resolve("cubes")));

        // The same world opened writing codec 2: every codec 1 record reads, and only the cubes saved again change.
        Map<CubePos, NBTTagCompound> saved = new LinkedHashMap<>();
        int i = 0;
        for (CubePos pos : old.keySet()) if (i++ % 2 == 0) saved.put(pos, blocks(500 + i));
        try (RegionsCubeStorage zstd = open(folder, StorageConfig.WriteCodec.ZSTD)) {
            for (Map.Entry<CubePos, NBTTagCompound> e : old.entrySet()) assertEquals(e.getValue(), zstd.readCube(e.getKey()));
            for (Map.Entry<ChunkPos, NBTTagCompound> e : oldColumns.entrySet()) assertEquals(e.getValue(), zstd.readColumn(e.getKey()));
            assertEquals("reads rewrite nothing", 0, zstd.counters().zstdFrames());
            zstd.writeBatch(new ICubicStorage.NBTBatch(Collections.emptyMap(), saved));
            assertEquals(saved.size(), zstd.counters().zstdFrames());
            assertEquals(0, zstd.counters().zstdFallbacks());
        }
        // recordCodecs also sees superseded records in free space, so this says both codecs were written; the reads
        // below show that each record reads as its newest value.
        assertEquals(new HashSet<>(java.util.Arrays.asList(1, 2)), recordCodecs(folder.resolve("cubes")));
        assertEquals(Collections.singleton(1), recordCodecs(folder.resolve("columns")));

        Map<CubePos, NBTTagCompound> expected = new LinkedHashMap<>(old);
        expected.putAll(saved);
        // Both codecs read in both settings.
        for (StorageConfig.WriteCodec codec : new StorageConfig.WriteCodec[] {StorageConfig.WriteCodec.ZSTD, StorageConfig.WriteCodec.DEFLATE}) {
            try (RegionsCubeStorage reopened = open(folder, codec)) {
                for (Map.Entry<CubePos, NBTTagCompound> e : expected.entrySet()) assertEquals(codec + " " + e.getKey(), e.getValue(), reopened.readCube(e.getKey()));
                for (Map.Entry<ChunkPos, NBTTagCompound> e : oldColumns.entrySet()) assertEquals(e.getValue(), reopened.readColumn(e.getKey()));
                Set<CubePos> seen = new HashSet<>();
                reopened.forEachCube(seen::add);
                assertEquals(expected.keySet(), seen);
            }
        }
    }

    @Test public void aFrameThatFailsItsCheckFallsBackToCodec1AndIsCountedReportedAndReadable() throws Exception {
        watchRounds();
        Path folder = temporary.newFolder("fallback").toPath();
        ZstdFrameDecoder refusing = (src, offset, length, dictionary, limits) -> {
            throw new CodecException("test decoder refuses every frame");
        };
        Map<CubePos, NBTTagCompound> cubes = cubes(12, 0);
        try (RegionsCubeStorage storage = new RegionsCubeStorage(folder, new FaultIo(), Runnable::run, StorageConfig.WriteCodec.ZSTD, refusing)) {
            storage.writeBatch(new ICubicStorage.NBTBatch(Collections.emptyMap(), cubes));
            StorageGroup.Counters c = storage.counters();
            assertEquals(0, c.zstdFrames());
            assertEquals(12, c.zstdFallbacks());
            assertNotNull(c.firstZstdFallback());
            assertTrue(c.firstZstdFallback(), c.firstZstdFallback().contains("test decoder refuses every frame"));
            for (Map.Entry<CubePos, NBTTagCompound> e : cubes.entrySet()) assertEquals(e.getValue(), storage.readCube(e.getKey()));
        }
        RegionsCubeStorage.RoundReport round = rounds.get(0);
        assertEquals(0, round.codec2Frames());
        assertEquals(12, round.codec2Fallbacks());
        assertTrue(round.firstCodec2Fallback().contains("test decoder refuses every frame"));
        assertEquals(Collections.singleton(1), recordCodecs(folder.resolve("cubes")));
        try (RegionsCubeStorage reopened = open(folder, new FaultIo())) {
            for (Map.Entry<CubePos, NBTTagCompound> e : cubes.entrySet()) assertEquals(e.getValue(), reopened.readCube(e.getKey()));
        }
    }

    @Test public void theDeflateSettingWritesCodec1() throws Exception {
        String was = CubicChunksConfig.storageCodec;
        Path folder;
        try {
            CubicChunksConfig.storageCodec = "DEFLATE";
            watchRounds();
            folder = temporary.newFolder("deflate").toPath();
            Map<CubePos, NBTTagCompound> cubes = cubes(10, 0);
            try (RegionsCubeStorage storage = open(folder, new FaultIo())) {
                assertEquals(StorageConfig.WriteCodec.DEFLATE, storage.writeCodec());
                storage.writeBatch(new ICubicStorage.NBTBatch(Collections.emptyMap(), cubes));
                StorageGroup.Counters c = storage.counters();
                assertEquals(0, c.zstdFrames() + c.zstdFallbacks() + c.zstdNotSmaller() + c.zstdSmallFramesToCodec1());
            }
        } finally {
            CubicChunksConfig.storageCodec = was;
        }
        assertFalse(rounds.get(0).codec2());
        assertEquals(0, rounds.get(0).codec2Frames());
        assertEquals(Collections.singleton(1), recordCodecs(folder.resolve("cubes")));
        assertEquals(StorageConfig.WriteCodec.DEFLATE, RegionsCubeStorage.writeCodec(CubicChunksConfig.StorageCodec.DEFLATE));
        assertEquals(StorageConfig.WriteCodec.ZSTD, RegionsCubeStorage.writeCodec(CubicChunksConfig.StorageCodec.ZSTD));
    }

    /** A storageCodec value in any case names its codec; any other value is read as ZSTD, so the game still starts. */
    @Test public void theCodecSettingIsReadInAnyCaseAndAnUnknownValueIsZstd() {
        String was = CubicChunksConfig.storageCodec;
        try {
            for (String value : new String[] {"DEFLATE", "deflate", " Deflate "}) {
                CubicChunksConfig.storageCodec = value;
                assertEquals(value, CubicChunksConfig.StorageCodec.DEFLATE, CubicChunksConfig.storageCodec());
            }
            for (String value : new String[] {"ZSTD", "zstd", "LZ4", "", "codec2"}) {
                CubicChunksConfig.storageCodec = value;
                assertEquals(value, CubicChunksConfig.StorageCodec.ZSTD, CubicChunksConfig.storageCodec());
            }
            assertNull(CubicChunksConfig.StorageCodec.parse("LZ4"));
            assertNull(CubicChunksConfig.StorageCodec.parse(null));
        } finally {
            CubicChunksConfig.storageCodec = was;
        }
    }

    // ---------------------------------------------------------------- creation and reopen

    @Test public void aNewWorldGetsTheRegionsLayoutAndReopensByteExact() throws Exception {
        Path folder = temporary.newFolder("DIM-1").toPath();
        Map<ChunkPos, NBTTagCompound> columns = new LinkedHashMap<>();
        Map<CubePos, NBTTagCompound> cubes = new LinkedHashMap<>();
        columns.put(new ChunkPos(0, 0), tag(1)); columns.put(new ChunkPos(-1, 40), tag(2));
        cubes.put(new CubePos(0, 0, 0), tag(3)); cubes.put(new CubePos(-1, -17, 15), tag(4)); cubes.put(new CubePos(16, 3, -16), tag(5));
        NBTTagCompound detailed = tag(6); detailed.setByteArray("blocks", new byte[4096]); detailed.setString("biome", "minecraft:plains");
        cubes.put(new CubePos(2, 2, 2), detailed);
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) {
            storage.writeBatch(new ICubicStorage.NBTBatch(columns, cubes));
            assertEquals(detailed, storage.readCube(new CubePos(2, 2, 2)));
        }
        assertTrue(Files.isRegularFile(folder.resolve("regions.manifest")));
        assertTrue(Files.isRegularFile(folder.resolve("cubes/0.0.0.region")));
        assertTrue(Files.isRegularFile(folder.resolve("cubes/-1.-2.0.region")));
        assertTrue(Files.isRegularFile(folder.resolve("cubes/1.0.-1.region")));
        assertTrue(Files.isRegularFile(folder.resolve("columns/0.0.region")));
        assertTrue(Files.isRegularFile(folder.resolve("columns/-1.1.region")));
        assertTrue(Files.isRegularFile(folder.resolve("region-dicts/" + RegionsCubeStorage.CUBE_DICTIONARY_SHA256 + ".dict")));
        assertTrue(Files.isRegularFile(folder.resolve("region-dicts/" + RegionsCubeStorage.COLUMN_DICTIONARY_SHA256 + ".dict")));
        assertFalse("nothing of the RegionLib layout", Files.exists(folder.resolve("region3d")) || Files.exists(folder.resolve("region2d")));
        String manifest = new String(Files.readAllBytes(folder.resolve("regions.manifest")), StandardCharsets.ISO_8859_1);
        assertTrue("the manifest names its owner", manifest.contains("cubature:regions"));

        try (RegionsCubeStorage reopened = open(folder, new FaultIo())) {
            assertEquals(RegionsCubeStorage.FORMAT.toString(), reopened.group().ownerFormat());
            for (Map.Entry<ChunkPos, NBTTagCompound> e : columns.entrySet()) assertEquals(e.getValue(), reopened.readColumn(e.getKey()));
            for (Map.Entry<CubePos, NBTTagCompound> e : cubes.entrySet()) assertEquals(e.getValue(), reopened.readCube(e.getKey()));
            assertArrayEquals(RegionsCubeStorage.serialize(detailed),
                    ((ReadResult.Present) reopened.group().store("cubes").read(Key.of(2, 2, 2))).value());
            assertTrue(reopened.cubeExists(new CubePos(-1, -17, 15)));
            assertFalse(reopened.cubeExists(new CubePos(-1, -17, 14)));
            assertFalse(reopened.columnExists(new ChunkPos(5, 5)));
            assertNull(reopened.readCube(new CubePos(100, 100, 100)));
            Set<ChunkPos> seenColumns = new HashSet<>(); Set<CubePos> seenCubes = new HashSet<>();
            reopened.forEachColumn(seenColumns::add); reopened.forEachCube(seenCubes::add);
            assertEquals(columns.keySet(), seenColumns); assertEquals(cubes.keySet(), seenCubes);
            // A newer value replaces the old one, and survives another reopen.
            reopened.writeCube(new CubePos(0, 0, 0), tag(30));
        }
        try (RegionsCubeStorage again = open(folder, new FaultIo())) {
            assertEquals(tag(30), again.readCube(new CubePos(0, 0, 0)));
        }
    }

    @Test public void aSecondOpenOfTheSameFolderIsRefusedWhileTheFirstHoldsIt() throws Exception {
        Path folder = temporary.newFolder().toPath();
        try (RegionsCubeStorage first = open(folder, new FaultIo())) {
            first.writeCube(new CubePos(0, 0, 0), tag(1));
            try { open(folder, new FaultIo()).close(); fail("the group lock admits one process and one opener"); }
            catch (IOException expected) { }
            assertEquals(tag(1), first.readCube(new CubePos(0, 0, 0)));
        }
        try (RegionsCubeStorage later = open(folder, new FaultIo())) { assertEquals(tag(1), later.readCube(new CubePos(0, 0, 0))); }
    }

    // ---------------------------------------------------------------- the old layout

    @Test public void theRegionLibLayoutIsRefusedBeforeAnythingIsWritten() throws Exception {
        for (String layout : new String[] {"region3d", "region2d"}) {
            Path folder = temporary.newFolder().toPath();
            Files.createDirectories(folder.resolve(layout));
            Files.write(folder.resolve(layout).resolve("0.0.0.3dr"), new byte[] {1, 2, 3});
            try { open(folder, new FaultIo()).close(); fail(layout); }
            catch (IOException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("RegionLib layout (" + layout + "/)"));
                assertTrue(expected.getMessage(), expected.getMessage().contains("does not read or convert"));
            }
            assertFalse(Files.exists(folder.resolve("regions.manifest")));
            assertFalse(Files.exists(folder.resolve("regions.lock")));
            assertFalse(Files.exists(folder.resolve("cubes")));
            assertFalse(Files.exists(folder.resolve("region-dicts")));
            assertArrayEquals("the old files are untouched", new byte[] {1, 2, 3},
                    Files.readAllBytes(folder.resolve(layout).resolve("0.0.0.3dr")));
        }
    }

    @Test public void emptyRegionLibFoldersAreNotTheOldLayout() throws Exception {
        Path folder = temporary.newFolder().toPath();
        Files.createDirectories(folder.resolve("region3d")); Files.createDirectories(folder.resolve("region2d"));
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) { storage.writeCube(new CubePos(0, 0, 0), tag(1)); }
        assertTrue(Files.isRegularFile(folder.resolve("regions.manifest")));
    }

    // ---------------------------------------------------------------- oversize values

    @Test public void aCubeOverTheRecordLimitIsRefusedAndTheRestOfItsRoundCommits() throws Exception {
        Path folder = temporary.newFolder().toPath();
        CubePos big = new CubePos(1, 1, 1), beside = new CubePos(1, 1, 2), elsewhere = new CubePos(40, 0, 0);
        Map<CubePos, NBTTagCompound> cubes = new LinkedHashMap<>();
        cubes.put(big, incompressible(17 << 20)); cubes.put(beside, tag(2)); cubes.put(elsewhere, tag(3));
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) {
            try { storage.writeBatch(new ICubicStorage.NBTBatch(Collections.singletonMap(new ChunkPos(0, 0), tag(1)), cubes)); fail(); }
            catch (RoundWriteException partial) {
                assertFalse("no file failed", partial.anyFailed());
                assertEquals(Collections.singleton(big), partial.refusedCubes);
                assertTrue(partial.failedCubes.isEmpty()); assertTrue(partial.refusedColumns.isEmpty());
            }
            assertNull(storage.readCube(big));
            assertEquals(tag(2), storage.readCube(beside)); assertEquals(tag(3), storage.readCube(elsewhere));
            assertEquals(tag(1), storage.readColumn(new ChunkPos(0, 0)));
        }
        try (RegionsCubeStorage reopened = open(folder, new FaultIo())) {
            assertFalse(reopened.cubeExists(big)); assertEquals(tag(2), reopened.readCube(beside));
        }
    }

    @Test public void aValueOverTheRawLimitIsRefusedAtPut() throws Exception {
        try (RegionsCubeStorage storage = open(temporary.newFolder().toPath(), new FaultIo())) {
            NBTTagCompound huge = tag(0); huge.setByteArray("zeros", new byte[33 << 20]);
            try { storage.writeBatch(new ICubicStorage.NBTBatch(Collections.singletonMap(new ChunkPos(3, 3), huge),
                    Collections.singletonMap(new CubePos(0, 0, 0), tag(1)))); fail(); }
            catch (RoundWriteException partial) {
                assertFalse(partial.anyFailed()); assertEquals(Collections.singleton(new ChunkPos(3, 3)), partial.refusedColumns);
            }
            assertNull(storage.readColumn(new ChunkPos(3, 3))); assertEquals(tag(1), storage.readCube(new CubePos(0, 0, 0)));
        }
    }

    @Test public void theWriterKeepsARefusedCubeLoadedAndWritesItOnceItShrinks() throws Exception {
        try (RegionsCubeStorage storage = open(temporary.newFolder().toPath(), new FaultIo())) {
            List<IOException> failures = new ArrayList<>();
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), failures);
            CubePos big = new CubePos(0, 0, 0), small = new CubePos(0, 0, 1);
            NBTTagCompound oversize = incompressible(17 << 20);
            writes.putCube(big, oversize); writes.putCube(small, tag(2));
            writes.flush();
            assertTrue(failures.isEmpty()); assertFalse(writes.hasPending()); assertFalse(writes.hasFailure());
            assertEquals(1, writes.refusedCount()); assertTrue(writes.holdsCube(big));
            assertEquals(oversize, writes.readCube(big));
            assertNull(storage.readCube(big)); assertEquals(tag(2), storage.readCube(small));
            writes.flush();
            assertEquals("a refused snapshot is not retried as it is", 1, writes.refusedCount());
            writes.putCube(big, tag(7));
            assertEquals(0, writes.refusedCount()); assertEquals(tag(7), writes.readCube(big));
            writes.flush();
            assertEquals(tag(7), storage.readCube(big)); assertFalse(writes.holdsCube(big));
        }
    }

    // ---------------------------------------------------------------- rounds

    @Test public void aShutdownFlushIsOneRoundAcrossRegions() throws Exception {
        watchRounds();
        Path folder = temporary.newFolder().toPath();
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) {
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), new ArrayList<>());
            for (int region = 0; region < 3; region++) for (int i = 0; i < 10; i++) writes.putCube(new CubePos(region * 16 + i, -3, 5), tag(i));
            for (int region = 0; region < 2; region++) for (int i = 0; i < 10; i++) writes.putColumn(new ChunkPos(region * 32 + i, 5), tag(i));
            writes.flush();
            assertEquals(1, rounds.size());
            RegionsCubeStorage.RoundReport round = rounds.get(0);
            assertEquals(30, round.cubes()); assertEquals(20, round.columns()); assertEquals(5, round.files());
            assertEquals(0, round.failedFiles()); assertEquals(0, round.refused());
            assertEquals(Collections.singleton(round.round()), roundsOf(events, IoEvent.Op.FORCE));
        }
        try (RegionsCubeStorage reopened = open(folder, new FaultIo())) {
            assertEquals(tag(9), reopened.readCube(new CubePos(2 * 16 + 9, -3, 5))); assertEquals(tag(9), reopened.readColumn(new ChunkPos(32 + 9, 5)));
        }
    }

    @Test public void aGatherWindowIsOneRoundAndLaterSavesWaitForTheNext() throws Exception {
        watchRounds();
        try (RegionsCubeStorage storage = open(temporary.newFolder().toPath(), new FaultIo())) {
            TestPendingCubeWrites.ManualScheduler scheduler = new TestPendingCubeWrites.ManualScheduler();
            PendingCubeWrites writes = writer(storage, 4096, scheduler, new ArrayList<>());
            for (int region = 0; region < 4; region++) { writes.putCube(new CubePos(region * 16, 0, 0), tag(region)); writes.signal(); }
            scheduler.advance(249);
            assertTrue("the window has not closed", rounds.isEmpty());
            scheduler.advance(1);
            assertEquals(1, rounds.size()); assertEquals(4, rounds.get(0).cubes()); assertEquals(4, rounds.get(0).files());
            writes.putCube(new CubePos(0, 0, 1), tag(9)); writes.signal();
            scheduler.advance(250);
            assertEquals(2, rounds.size()); assertEquals(tag(9), storage.readCube(new CubePos(0, 0, 1)));
        }
    }

    @Test public void aRoundTakesWholeRegionsUpToItsLimit() throws Exception {
        watchRounds();
        try (RegionsCubeStorage storage = open(temporary.newFolder().toPath(), new FaultIo())) {
            PendingCubeWrites writes = writer(storage, 5, new TestPendingCubeWrites.ManualScheduler(), new ArrayList<>());
            for (int region = 0; region < 4; region++) for (int i = 0; i < 3; i++) writes.putCube(new CubePos(region * 16 + i, 0, 0), tag(i));
            writes.flush();
            // 3 + 3 reaches the limit of 5, so each round holds two whole regions.
            assertEquals(2, rounds.size());
            for (RegionsCubeStorage.RoundReport round : rounds) { assertEquals(6, round.cubes()); assertEquals(2, round.files()); }
        }
    }

    @Test public void aRoundForcesItsFilesOnVirtualThreadsAndEncodesOnThePool() throws Exception {
        Set<Boolean> forcedOnVirtual = java.util.concurrent.ConcurrentHashMap.newKeySet();
        Set<String> forceThreads = java.util.concurrent.ConcurrentHashMap.newKeySet();
        RegionsCubeStorage.setProbe(new RegionsCubeStorage.Probe() {
            @Override public dev.orthlib.storage.io.StorageIo io(Path folder, dev.orthlib.storage.io.StorageIo io) {
                return new FaultIo() {
                    @Override public dev.orthlib.storage.io.IoFile open(Path path, OpenMode mode) throws IOException {
                        dev.orthlib.storage.io.IoFile file = super.open(path, mode);
                        if (!path.getFileName().toString().endsWith(".region")) return file;
                        return new dev.orthlib.storage.io.IoFile() {
                            @Override public int read(java.nio.ByteBuffer dst, long position) throws IOException { return file.read(dst, position); }
                            @Override public int write(java.nio.ByteBuffer src, long position) throws IOException { return file.write(src, position); }
                            @Override public void force() throws IOException {
                                forcedOnVirtual.add(Thread.currentThread().isVirtual());
                                forceThreads.add(Thread.currentThread().getName());
                                file.force();
                            }
                            @Override public void truncate(long size) throws IOException { file.truncate(size); }
                            @Override public long size() throws IOException { return file.size(); }
                            @Override public boolean tryLock(boolean shared) throws IOException { return file.tryLock(shared); }
                            @Override public boolean isOpen() { return file.isOpen(); }
                            @Override public void close() throws IOException { file.close(); }
                        };
                    }
                };
            }
        });
        Path folder = temporary.newFolder().toPath();
        try (RegionsCubeStorage storage = new RegionsCubeStorage(folder)) {
            Map<CubePos, NBTTagCompound> cubes = new LinkedHashMap<>();
            for (int region = 0; region < 3; region++) cubes.put(new CubePos(region * 16, 0, 0), tag(region));
            storage.writeBatch(new ICubicStorage.NBTBatch(Collections.singletonMap(new ChunkPos(0, 0), tag(9)), cubes));
            assertEquals(tag(2), storage.readCube(new CubePos(32, 0, 0)));
        }
        assertEquals("every region force ran on a virtual thread", Collections.singleton(true), forcedOnVirtual);
        for (String name : forceThreads) assertTrue(name, name.startsWith("Cubature region force "));
    }

    // ---------------------------------------------------------------- I/O failures

    @Test public void aFailedForceAbortsTheWholeRoundAndTheNextFlushWritesIt() throws Exception {
        watchRounds();
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = open(folder, io)) {
            List<IOException> failures = new ArrayList<>();
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), failures);
            CubePos doomed = new CubePos(0, 0, 0), alsoDoomed = new CubePos(1, 0, 0), fine = new CubePos(16, 0, 0);
            writes.putCube(doomed, tag(1)); writes.putCube(alsoDoomed, tag(2)); writes.putCube(fine, tag(3));
            writes.putColumn(new ChunkPos(0, 0), tag(4));
            io.failForce(storage.group().store("cubes").fileOf(Key.of(0, 0, 0)), 1);
            try { writes.flush(); fail(); }
            catch (RoundWriteException expected) {
                assertTrue(expected.anyFailed());
                assertEquals("a round commits in every file or in none", new HashSet<>(java.util.Arrays.asList(doomed,
                        alsoDoomed, fine)), expected.failedCubes);
                assertEquals(Collections.singleton(new ChunkPos(0, 0)), expected.failedColumns);
                assertTrue(expected.getCause().getMessage(), expected.getCause().getMessage().contains("planted force")
                        || String.valueOf(expected.getCause().getCause()).contains("planted force"));
            }
            assertTrue(writes.hasFailure());
            assertTrue(writes.holdsCube(doomed)); assertTrue(writes.holdsCube(alsoDoomed));
            assertTrue("the other files were not published", writes.holdsCube(fine));
            assertTrue(writes.holdsColumn(new ChunkPos(0, 0)));
            assertEquals(tag(1), writes.readCube(doomed));
            assertNull(storage.readCube(fine)); assertNull(storage.readColumn(new ChunkPos(0, 0)));
            assertEquals(3, rounds.get(0).failedFiles()); assertEquals(3, rounds.get(0).files());
            assertFalse("the writer's next round writes the whole round, and nothing is left", writes.writeNext());
            assertFalse("a round that writes ends the failure", writes.hasFailure());
            writes.flush();
            assertFalse(writes.hasPending()); assertFalse(writes.hasFailure());
            assertEquals(tag(1), storage.readCube(doomed)); assertEquals(tag(2), storage.readCube(alsoDoomed));
            assertEquals(tag(3), storage.readCube(fine)); assertEquals(tag(4), storage.readColumn(new ChunkPos(0, 0)));
        }
        try (RegionsCubeStorage reopened = open(folder, new FaultIo())) {
            assertEquals(tag(1), reopened.readCube(new CubePos(0, 0, 0))); assertEquals(tag(3), reopened.readCube(new CubePos(16, 0, 0)));
        }
    }

    @Test public void aFullDiskLeavesTheOldValueAndTheBackgroundWriterReportsIt() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        CubePos pos = new CubePos(-5, 7, 3);
        try (RegionsCubeStorage storage = open(folder, io)) {
            storage.writeCube(pos, tag(1));
            List<IOException> failures = new ArrayList<>();
            TestPendingCubeWrites.ManualScheduler scheduler = new TestPendingCubeWrites.ManualScheduler();
            PendingCubeWrites writes = writer(storage, 4096, scheduler, failures);
            Path file = storage.group().store("cubes").fileOf(Key.of(-5, 7, 3)).toAbsolutePath().normalize();
            // A full disk, as its free space shows it.
            long[] usable = {0};
            storage.usableSpace = path -> usable[0];
            io.failWrites = file::equals;
            writes.putCube(pos, tag(2)); writes.signal();
            scheduler.advance(250);
            assertEquals(1, failures.size()); assertTrue(failures.get(0).getCause() instanceof RoundWriteException);
            assertTrue(failures.get(0).getMessage(), failures.get(0).getMessage().contains("they stay in memory"));
            assertEquals("the old value stays", tag(1), storage.readCube(pos));
            assertEquals(tag(2), writes.readCube(pos));
            io.failWrites = null; usable[0] = 1L << 30;
            writes.flush();
            assertEquals(tag(2), storage.readCube(pos));
        }
        try (RegionsCubeStorage reopened = open(folder, new FaultIo())) { assertEquals(tag(2), reopened.readCube(pos)); }
    }

    @Test public void afterADiskFullRoundTheWriterWaitsForSpaceWithoutTouchingTheFiles() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        CubePos pos = new CubePos(3, 3, 3);
        try (RegionsCubeStorage storage = open(folder, io)) {
            storage.writeCube(pos, tag(1));
            long[] usable = {0};
            storage.usableSpace = path -> usable[0];
            List<IOException> failures = new ArrayList<>();
            TestPendingCubeWrites.ManualScheduler scheduler = new TestPendingCubeWrites.ManualScheduler();
            PendingCubeWrites writes = writer(storage, 4096, scheduler, failures);
            Path file = storage.group().store("cubes").fileOf(Key.of(3, 3, 3)).toAbsolutePath().normalize();
            int[] writesToFile = {0};
            boolean[] full = {true};
            io.beforeWrite = (target, src, position) -> {
                if (!target.equals(file)) return;
                writesToFile[0]++;
                if (full[0]) throw new IOException("No space left on device");
            };
            writes.putCube(pos, tag(2)); writes.signal();
            scheduler.advance(250);
            assertEquals(1, writes.failedRounds());
            int tried = writesToFile[0];
            assertTrue(tried > 0);
            usable[0] = 1 << 20;
            assertNotNull("a round waits until its bytes and the margin are free", storage.waitForSpace(1000));
            for (long wait : new long[] {1000, 2000, 4000, 8000}) scheduler.advance(wait);
            assertEquals("waiting rounds do not touch the file", tried, writesToFile[0]);
            assertEquals(5, writes.failedRounds());
            assertTrue(storage.deadFiles().isEmpty());
            assertTrue(writes.failure().getMessage(), writes.failure().getMessage().contains("waits for free space"));
            full[0] = false; usable[0] = 1L << 30;
            scheduler.advance(16000);
            assertFalse(writes.hasPending()); assertFalse(writes.hasFailure());
            assertEquals(tag(2), storage.readCube(pos));
        }
    }

    @Test public void aNoSpaceFailureThatFreeSpaceDoesNotShowHoldsRoundsForATime() throws Exception {
        // A quota, or btrfs out of metadata room: ENOSPC or EDQUOT while the file system reports room.
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        CubePos pos = new CubePos(3, 3, 3);
        try (RegionsCubeStorage storage = open(folder, io)) {
            storage.writeCube(pos, tag(1));
            storage.usableSpace = path -> 1L << 40;
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            Path file = storage.group().store("cubes").fileOf(Key.of(3, 3, 3)).toAbsolutePath().normalize();
            int[] writesToFile = {0};
            io.beforeWrite = (target, src, position) -> {
                if (!target.equals(file)) return;
                writesToFile[0]++;
                throw new IOException("Disk quota exceeded");
            };
            try { storage.writeCube(pos, tag(2)); fail("the round fails"); } catch (RoundWriteException expected) { }
            assertTrue(storage.deadFiles().isEmpty());
            String wait = storage.waitForSpace(1000);
            assertNotNull("free space shows room, so the round waits half a minute instead", wait);
            assertTrue(wait, wait.contains("a round waits 30 s"));
            now[0] = java.util.concurrent.TimeUnit.SECONDS.toNanos(29);
            assertNotNull(storage.waitForSpace(1000));
            now[0] = java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
            assertNull("then it is tried again", storage.waitForSpace(1000));
            try { storage.writeCube(pos, tag(2)); fail("the round fails again"); } catch (RoundWriteException expected) { }
            now[0] += java.util.concurrent.TimeUnit.SECONDS.toNanos(59);
            assertNotNull("the second failure in a row waits a minute", storage.waitForSpace(1000));
            io.beforeWrite = null;
            now[0] += java.util.concurrent.TimeUnit.SECONDS.toNanos(1);
            assertNull(storage.waitForSpace(1000));
            storage.writeCube(pos, tag(3));
            assertNull("a round that writes ends the wait", storage.waitForSpace(1000));
            assertEquals(tag(3), storage.readCube(pos));
            assertTrue(storage.deadFiles().isEmpty());
        }
        assertEquals(30_000, RegionsCubeStorage.blindHoldMillis(1));
        assertEquals(240_000, RegionsCubeStorage.blindHoldMillis(4));
        assertEquals(600_000, RegionsCubeStorage.blindHoldMillis(9));
    }

    @Test public void aFailureInAnotherLanguageIsNoSpaceWhenFreeSpaceShowsIt() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        CubePos pos = new CubePos(3, 3, 3);
        try (RegionsCubeStorage storage = open(folder, io)) {
            storage.writeCube(pos, tag(1));
            long[] usable = {1L << 40};
            storage.usableSpace = path -> usable[0];
            io.usable = usable[0];
            Path file = storage.group().store("cubes").fileOf(Key.of(3, 3, 3)).toAbsolutePath().normalize();
            io.beforeWrite = (target, src, position) -> {
                if (target.equals(file)) throw new IOException("Espace insuffisant sur le disque");
            };
            try { storage.writeCube(pos, tag(2)); fail(); } catch (RoundWriteException expected) { }
            assertNull("an unknown failure with room to spare is not a full disk", storage.waitForSpace(1000));
            assertEquals(0, storage.counters().outOfSpaceFailures());
        }
        // The library reads the free space at most once a second per folder; a new open reads it afresh.
        try (RegionsCubeStorage storage = open(folder, io)) {
            long[] usable = {1 << 20};
            storage.usableSpace = path -> usable[0];
            io.usable = usable[0];
            try { storage.writeCube(pos, tag(2)); fail(); } catch (RoundWriteException expected) { }
            String wait = storage.waitForSpace(1000);
            assertNotNull("free space shows the disk full, whatever the message's language", wait);
            assertTrue(wait, wait.contains("is out of space"));
            assertEquals("the library recognised it by the free space", 1, storage.counters().outOfSpaceFailures());
        }
    }

    /** A lack of space is the library's verdict, by type: a message alone decides nothing (OrthLib's format 9.2). */
    @Test public void lackOfSpaceIsKnownByTheLibrarysTypeNotByAMessage() {
        assertNull("a message alone decides nothing", RegionsCubeStorage.outOfSpace(new IOException("x",
                new IOException("No space left on device"))));
        assertNull(RegionsCubeStorage.outOfSpace(new java.nio.file.FileSystemException("a", null, "There is not enough space on the disk")));
        assertNull(RegionsCubeStorage.outOfSpace(new IOException("Disk quota exceeded")));
        assertNull(RegionsCubeStorage.outOfSpace(null));
        OutOfSpaceException own = new OutOfSpaceException(java.nio.file.Paths.get("cubes", "0.0.0.region"), "the system "
                + "reports it", -1, new IOException("Auf dem Gerät ist kein Speicherplatz mehr verfügbar"));
        assertSame("a file's own failure", own, RegionsCubeStorage.outOfSpace(own));
        assertSame("the others of its round carry it as their cause", own,
                RegionsCubeStorage.outOfSpace(new RoundAbortedException("round 3 aborted", own)));
        assertSame("so does a round refused while the abort note waits", own,
                RegionsCubeStorage.outOfSpace(new RoundRefusedException("the note is not yet durable", own)));
        assertSame(own, RegionsCubeStorage.outOfSpace(new IOException("x", new RoundAbortedException("y", own))));
    }

    /**
     * cub19 L3, the storage's half: a region file whose writes fail only for lack of space never ends, however many
     * rounds fail, even where the free space shows room (a quota), and even when no wait holds the rounds back.
     */
    @Test public void aFileThatFailsOnlyForLackOfSpaceNeverEnds() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        CubePos pos = new CubePos(3, 3, 3);
        try (RegionsCubeStorage storage = open(folder, io)) {
            storage.writeCube(pos, tag(1));
            storage.usableSpace = path -> 1L << 40;
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            Path file = storage.group().store("cubes").fileOf(Key.of(3, 3, 3)).toAbsolutePath().normalize();
            boolean[] full = {true};
            io.beforeWrite = (target, src, position) -> {
                if (target.equals(file) && full[0]) throw new IOException("Disk quota exceeded");
            };
            for (int i = 0; i < 6; i++) {
                now[0] += TimeUnit.MINUTES.toNanos(11); // past any wait: the wait does not protect the file
                assertNull(storage.waitForSpace(1000));
                try { storage.writeCube(pos, tag(2)); fail("the round fails"); } catch (RoundWriteException expected) { }
                assertTrue("after failed round " + (i + 1), storage.deadFiles().isEmpty());
                assertTrue(storage.group().deadFiles().isEmpty());
                assertTrue(storage.writable(pos));
            }
            full[0] = false;
            now[0] += TimeUnit.MINUTES.toNanos(11);
            storage.writeCube(pos, tag(3));
            assertEquals(tag(3), storage.readCube(pos));
        }
    }

    /**
     * cub19 L3, the writer's half: a column file that fails only for lack of space is not dead, so its cubes are not
     * released. They stay linked and unwritten through every failed round, and once there is room the unit is written
     * whole.
     */
    @Test public void aColumnFileOutOfSpaceNeitherEndsNorReleasesItsCubes() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        ChunkPos column = new ChunkPos(0, 0);
        CubePos low = new CubePos(0, -20, 0), high = new CubePos(0, 40, 0);
        try (RegionsCubeStorage storage = open(folder, io)) {
            List<IOException> failures = new ArrayList<>();
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), failures);
            Map<CubePos, NBTTagCompound> old = new LinkedHashMap<>();
            old.put(low, tag(2)); old.put(high, tag(3));
            writes.putUnit(column, tag(1), old);
            writes.flush();
            storage.usableSpace = path -> 1L << 40;
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            Path columnFile = storage.group().store("columns").fileOf(Key.of(0, 0)).toAbsolutePath().normalize();
            boolean[] full = {true};
            io.beforeWrite = (target, src, position) -> {
                if (target.equals(columnFile) && full[0]) throw new IOException("Disk quota exceeded");
            };
            Map<CubePos, NBTTagCompound> newer = new LinkedHashMap<>();
            newer.put(low, tag(12)); newer.put(high, tag(13));
            writes.putUnit(column, tag(11), newer);
            for (int i = 0; i < 6; i++) {
                now[0] += TimeUnit.MINUTES.toNanos(11);
                writes.writeNext();
                assertTrue("round " + (i + 1) + " fails", writes.hasFailure());
                assertTrue("the column's file is not dead", storage.writable(column) && storage.allWritable());
                assertTrue("its cubes stay linked", writes.linked(low) && writes.linked(high));
                assertEquals("and are not released", 0, writes.releasedCubeSaves());
                assertEquals(tag(2), storage.readCube(low)); assertEquals(tag(3), storage.readCube(high));
            }
            full[0] = false;
            now[0] += TimeUnit.MINUTES.toNanos(11);
            assertFalse(writes.writeNext());
            assertFalse(writes.hasPending()); assertFalse(writes.hasFailure());
            assertEquals(tag(11), storage.readColumn(column));
            assertEquals(tag(12), storage.readCube(low)); assertEquals(tag(13), storage.readCube(high));
        }
    }

    /**
     * A failure the library cannot recognise as lack of space (a quota in another language, with room shown) still ends
     * the file after three rounds. The storage takes it back 30 s later; a revived file that fails again is dead again
     * at once (probation), and the next revive waits twice as long. Once the cause is gone, the next revive writes it.
     */
    @Test public void aFileEndedByAnUnrecognisedFailureIsRevivedOnItsBackoffAndWrittenAgain() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        CubePos pos = new CubePos(3, 3, 3);
        try (RegionsCubeStorage storage = open(folder, io)) {
            storage.writeCube(pos, tag(1));
            storage.usableSpace = path -> 1L << 40;
            io.usable = 1L << 40;
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            List<IOException> failures = new ArrayList<>();
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), failures);
            Path file = storage.group().store("cubes").fileOf(Key.of(3, 3, 3)).toAbsolutePath().normalize();
            boolean[] broken = {true};
            io.beforeWrite = (target, src, position) -> {
                if (target.equals(file) && broken[0]) throw new IOException("Kontingent überschritten (planted)");
            };
            writes.putCube(pos, tag(2));
            assertEquals("no file is dead", -1, storage.reviveDelayMillis());
            for (int i = 0; i < 3; i++) writes.writeNext();
            assertFalse("three counted failures end it", storage.writable(pos));
            assertEquals(0, storage.counters().outOfSpaceFailures());
            assertEquals(30_000, storage.reviveDelayMillis());
            now[0] = TimeUnit.SECONDS.toNanos(29);
            assertFalse("not yet", writes.writeNext());
            assertEquals(0, storage.counters().revivedFiles());
            now[0] = TimeUnit.SECONDS.toNanos(30);
            writes.writeNext();
            assertEquals("revived", 1, storage.counters().revivedFiles());
            assertTrue("its round failed", writes.hasFailure());
            assertFalse("so it is dead again at once", storage.writable(pos));
            assertEquals("and the next revive waits a minute", 60_000, storage.reviveDelayMillis());
            broken[0] = false;
            now[0] += TimeUnit.SECONDS.toNanos(59);
            writes.writeNext();
            assertFalse(storage.writable(pos));
            now[0] += TimeUnit.SECONDS.toNanos(1);
            assertFalse("revived and written", writes.writeNext());
            assertEquals(2, storage.counters().revivedFiles());
            assertTrue(storage.allWritable()); assertTrue(storage.group().deadFiles().isEmpty());
            assertFalse(writes.hasPending()); assertFalse(writes.hasFailure());
            assertEquals(tag(2), storage.readCube(pos));
            assertEquals(-1, storage.reviveDelayMillis());
        }
        try (RegionsCubeStorage reopened = open(folder, new FaultIo())) { assertEquals(tag(2), reopened.readCube(pos)); }
        assertEquals(30_000, RegionsCubeStorage.reviveHoldMillis(0));
        assertEquals(240_000, RegionsCubeStorage.reviveHoldMillis(3));
        assertEquals(600_000, RegionsCubeStorage.reviveHoldMillis(9));
    }

    /**
     * cub19 L4: after a revive the storage reads its dead files again, before the round's release step, so a revived
     * column file is written again with its cubes, and its cubes are no longer released.
     */
    @Test public void aRevivedColumnFileIsWrittenWithItsCubesAndNoLongerReleasesThem() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        ChunkPos column = new ChunkPos(0, 0);
        CubePos low = new CubePos(0, -20, 0), high = new CubePos(0, 40, 0);
        try (RegionsCubeStorage storage = open(folder, io)) {
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            List<IOException> failures = new ArrayList<>();
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), failures);
            io.failForce(storage.group().store("columns").fileOf(Key.of(0, 0)), 3);
            Map<CubePos, NBTTagCompound> first = new LinkedHashMap<>();
            first.put(low, tag(12)); first.put(high, tag(13));
            writes.putUnit(column, tag(11), first);
            for (int i = 0; i < 3; i++) writes.writeNext();
            assertFalse("the column's file is dead", storage.writable(column));
            writes.writeNext();
            assertEquals("its cubes were released and written alone", 2, writes.releasedCubeSaves());
            assertEquals(tag(12), storage.readCube(low));
            assertNull(storage.readColumn(column));
            // Its revive is due; a newer unit of the column arrives.
            now[0] = TimeUnit.SECONDS.toNanos(30);
            Map<CubePos, NBTTagCompound> second = new LinkedHashMap<>();
            second.put(low, tag(22)); second.put(high, tag(23));
            writes.putUnit(column, tag(21), second);
            assertFalse(writes.writeNext());
            assertEquals("the revived column was written with its cubes, none released", 2, writes.releasedCubeSaves());
            assertEquals(tag(21), storage.readColumn(column));
            assertEquals(tag(22), storage.readCube(low)); assertEquals(tag(23), storage.readCube(high));
            assertFalse(writes.linked(low) || writes.linked(high));
            assertFalse(writes.hasPending());
            assertTrue(storage.allWritable());
            assertEquals(1, storage.counters().revivedFiles());
        }
    }

    /** The cube in the n-th cube region file along x. */
    private static CubePos inRegion(int n) { return new CubePos(n * 16, 0, 0); }

    private static Path cubeFile(RegionsCubeStorage storage, CubePos pos) {
        return storage.group().store("cubes").fileOf(Key.of(pos.getX(), pos.getY(), pos.getZ())).toAbsolutePath().normalize();
    }

    /**
     * Fails every write to the files in {@code bad}, not as lack of space: a round stops at the first of them, so one
     * dies per aborted round.
     */
    private static void failWrites(RegionsCubeStorage storage, FaultIo io, Set<Path> bad) {
        storage.usableSpace = path -> 1L << 40;
        io.beforeWrite = (target, src, position) -> {
            if (bad.contains(target)) throw new IOException("Input/output error (planted write)");
        };
    }

    /** Ends the files of the first {@code count} regions through the writer, each cube staying pending. */
    private static void endFiles(RegionsCubeStorage storage, FaultIo io, PendingCubeWrites writes, int count) {
        Set<Path> bad = new HashSet<>();
        failWrites(storage, io, bad);
        for (int i = 0; i < count; i++) {
            bad.add(cubeFile(storage, inRegion(i)));
            writes.putCube(inRegion(i), tag(i));
        }
        for (int round = 0; round < 3 * count; round++) writes.writeNext();
        writes.writeNext(); // one that finds nothing it can write, so the writer is back on its backoff
        for (int i = 0; i < count; i++) assertFalse("file " + i, storage.writable(inRegion(i)));
    }

    /**
     * Files a revive left on probation die one per round. The stop's flush goes on past each of them, so that the
     * healthy cube is saved.
     */
    @Test public void aFlushWithThreeFilesOnProbationStillSavesTheHealthyCube() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = open(folder, io)) {
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), new ArrayList<>());
            endFiles(storage, io, writes, 3);
            now[0] = TimeUnit.MINUTES.toNanos(11);
            storage.reviveFiles();
            assertTrue("all three are back, on probation", storage.allWritable());
            writes.putCube(inRegion(3), tag(3));
            long failed = writes.roundFailures();
            try { writes.flush(); fail("a flush names what it cannot write"); }
            catch (IOException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("take no more writes"));
                assertEquals(1, expected.getSuppressed().length);
            }
            assertEquals(tag(3), storage.readCube(inRegion(3)));
            assertEquals("one round for each bad file", 3, writes.roundFailures() - failed);
        }
    }

    /** Each failed round that ended a file is followed at once, not after a backoff that would reach 30 s a round. */
    @Test public void eightBadFilesDoNotHoldUpTheHealthyCubeForTheBackoff() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = open(folder, io)) {
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            TestPendingCubeWrites.ManualScheduler scheduler = new TestPendingCubeWrites.ManualScheduler();
            PendingCubeWrites writes = writer(storage, 4096, scheduler, new ArrayList<>());
            endFiles(storage, io, writes, 8);
            now[0] = TimeUnit.MINUTES.toNanos(11);
            writes.putCube(inRegion(8), tag(8));
            writes.signal();
            long failed = writes.roundFailures(), wait = writes.nextDelayMillis();
            assertEquals("the backoff is at its longest", 30_000, wait);
            scheduler.advance(wait);
            assertEquals("the wake revived all eight", 8, storage.counters().revivedFiles());
            assertEquals(8, writes.roundFailures() - failed);
            assertEquals("saved in the same moment", tag(8), storage.readCube(inRegion(8)));
        }
    }

    /** A round that failed for lack of space ended no file: it waits out the backoff, and it ends a flush. */
    @Test public void aRoundThatFailedForLackOfSpaceIsNotRetriedAtOnce() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = open(folder, io)) {
            storage.usableSpace = path -> 1L << 40;
            TestPendingCubeWrites.ManualScheduler scheduler = new TestPendingCubeWrites.ManualScheduler();
            PendingCubeWrites writes = writer(storage, 4096, scheduler, new ArrayList<>());
            io.beforeWrite = (target, src, position) -> { throw new IOException("Disk quota exceeded"); };
            writes.putCube(inRegion(0), tag(1));
            writes.writeNext();
            assertEquals(1, writes.roundFailures());
            assertEquals(1000, writes.nextDelayMillis());
            writes.signal();
            scheduler.advance(999);
            assertEquals("no round before the backoff ends", 1, writes.roundFailures());
            try { writes.flush(); fail("a failed round ends the flush"); }
            catch (IOException expected) { assertEquals(0, expected.getSuppressed().length); }
            assertEquals(2, writes.roundFailures());
        }
    }

    /**
     * The backoff starts over only once every revived file has been written: a round that committed without one says
     * nothing about it.
     */
    @Test public void theReviveBackoffStartsOverOnlyOnceTheRevivedFilesAreWritten() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = open(folder, io)) {
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            end(storage, io, inRegion(0));
            assertEquals(30_000, storage.reviveDelayMillis());
            now[0] = TimeUnit.MINUTES.toNanos(1);
            storage.reviveFiles();
            storage.writeCube(inRegion(1), tag(1));
            endAgain(storage, inRegion(0));
            assertEquals("the revived file was not written in between", 60_000, storage.reviveDelayMillis());
            io.beforeWrite = null;
            now[0] += TimeUnit.MINUTES.toNanos(2);
            storage.reviveFiles();
            storage.writeCube(inRegion(0), tag(2));
            end(storage, io, inRegion(1));
            assertEquals("every revived file is written: the shortest wait again", 30_000, storage.reviveDelayMillis());
        }
    }

    /**
     * A revived file with nothing left to write (its only pending snapshot was replaced by one refused as too large)
     * leaves probation, so that it does not keep the backoff of another file from starting over.
     */
    @Test public void aRevivedFileWithNothingLeftToWriteDoesNotKeepTheBackoffFromStartingOver() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = open(folder, io)) {
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), new ArrayList<>());
            endFiles(storage, io, writes, 1);
            writes.putCube(inRegion(0), incompressible(17 << 20));
            io.beforeWrite = null;
            now[0] += TimeUnit.HOURS.toNanos(1);
            writes.writeNext();
            assertEquals(1, storage.counters().revivedFiles());
            assertEquals(1, writes.refusedCount());
            assertFalse(writes.hasPending());

            for (int i = 0; i < 5; i++) {
                writes.putCube(inRegion(2), tag(i));
                writes.writeNext(); // other saves commit in between
                failWrites(storage, io, Collections.singleton(cubeFile(storage, inRegion(1))));
                writes.putCube(inRegion(1), tag(i));
                for (int round = 0; round < 3 && storage.writable(inRegion(1)); round++) writes.writeNext();
                assertFalse(storage.writable(inRegion(1)));
                assertEquals("death " + i, 30_000, storage.reviveDelayMillis());
                io.beforeWrite = null;
                now[0] += TimeUnit.HOURS.toNanos(1);
                writes.writeNext();
                assertTrue(storage.writable(inRegion(1)));
                assertFalse(writes.hasPending());
            }
        }
    }

    /**
     * A revived file whose entry waits behind the round limit stays on probation: a round that commits without it says
     * nothing about it, so its waits still double.
     */
    @Test public void aRevivedFileBehindTheRoundLimitStaysOnProbation() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = open(folder, io)) {
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            PendingCubeWrites writes = writer(storage, 1, new TestPendingCubeWrites.ManualScheduler(), new ArrayList<>());
            endFiles(storage, io, writes, 1);
            int region = 1;
            for (long wait = 30_000; wait <= 240_000; wait *= 2) {
                assertEquals(wait, storage.reviveDelayMillis());
                // Two other regions: one is written now, and the other goes ahead of the dead file's entry.
                writes.putCube(inRegion(region++), tag(1));
                writes.putCube(inRegion(region++), tag(2));
                writes.writeNext();
                now[0] += TimeUnit.MILLISECONDS.toNanos(wait);
                writes.writeNext();
                assertEquals("the round after the revive wrote the other region", tag(2),
                        storage.readCube(inRegion(region - 1)));
                assertTrue(storage.writable(inRegion(0)));
                writes.writeNext();
                assertFalse("the revived file fails at its first write", storage.writable(inRegion(0)));
            }
        }
    }

    /** The column counterpart: a revived column file behind the round limit stays on probation too. */
    @Test public void aRevivedColumnFileBehindTheRoundLimitStaysOnProbation() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = open(folder, io)) {
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            PendingCubeWrites writes = writer(storage, 1, new TestPendingCubeWrites.ManualScheduler(), new ArrayList<>());
            ChunkPos dead = new ChunkPos(0, 0);
            failWrites(storage, io, Collections.singleton(
                    storage.group().store("columns").fileOf(Key.of(0, 0)).toAbsolutePath().normalize()));
            writes.putColumn(dead, tag(0));
            for (int round = 0; round < 4; round++) writes.writeNext(); // the last finds nothing it can write
            assertFalse(storage.writable(dead));
            int region = 1;
            for (long wait = 30_000; wait <= 240_000; wait *= 2) {
                assertEquals(wait, storage.reviveDelayMillis());
                // Two other regions: one is written now, and the other goes ahead of the dead file's entry.
                writes.putColumn(new ChunkPos(32 * region++, 0), tag(1));
                writes.putColumn(new ChunkPos(32 * region++, 0), tag(2));
                writes.writeNext();
                now[0] += TimeUnit.MILLISECONDS.toNanos(wait);
                writes.writeNext();
                assertEquals("the round after the revive wrote the other region", tag(2),
                        storage.readColumn(new ChunkPos(32 * (region - 1), 0)));
                assertTrue(storage.writable(dead));
                writes.writeNext();
                assertFalse("the revived file fails at its first write", storage.writable(dead));
            }
        }
    }

    /**
     * Leaving probation does not itself start the backoff over: with no round committed since the revive, another file's
     * first death still waits the doubled time.
     */
    @Test public void leavingProbationWithoutACommittedRoundDoesNotStartTheBackoffOver() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = open(folder, io)) {
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), new ArrayList<>());
            endFiles(storage, io, writes, 1);
            writes.putCube(inRegion(0), incompressible(17 << 20));
            io.beforeWrite = null;
            now[0] += TimeUnit.HOURS.toNanos(1);
            writes.writeNext();
            assertEquals(1, storage.counters().revivedFiles());
            assertFalse(writes.hasPending());

            failWrites(storage, io, Collections.singleton(cubeFile(storage, inRegion(1))));
            writes.putCube(inRegion(1), tag(1));
            for (int round = 0; round < 3 && storage.writable(inRegion(1)); round++) writes.writeNext();
            assertFalse(storage.writable(inRegion(1)));
            assertEquals(60_000, storage.reviveDelayMillis());
        }
    }

    /** A revived file that fails again each time waits twice as long for each revive, other saves committing between. */
    @Test public void aRevivedFileThatKeepsDyingDoublesItsWaits() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = open(folder, io)) {
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), new ArrayList<>());
            endFiles(storage, io, writes, 1);
            for (long wait = 30_000; wait <= 480_000; wait *= 2) {
                assertEquals(wait, storage.reviveDelayMillis());
                now[0] += TimeUnit.MILLISECONDS.toNanos(wait);
                writes.writeNext();
                assertFalse(storage.writable(inRegion(0)));
                writes.putCube(inRegion(1), tag(1));
                writes.writeNext();
                assertEquals(tag(1), storage.readCube(inRegion(1)));
            }
        }
    }

    /**
     * Writes a cube, closes, spoils its file and opens the folder again with the first region's file refused by
     * recovery: this process never knew a durable root of it, so no revive takes it back.
     */
    private RegionsCubeStorage withARefusedFile(Path folder, FaultIo io) throws IOException {
        Path file;
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) {
            storage.writeCube(inRegion(0), tag(0));
            file = cubeFile(storage, inRegion(0));
        }
        corrupt(file);
        RegionsCubeStorage storage = open(folder, io);
        try { storage.writeCube(inRegion(0), tag(9)); fail("recovery refuses it"); } catch (RoundWriteException expected) { }
        assertFalse(storage.writable(inRegion(0)));
        return storage;
    }

    /** A file recovery refuses stays dead: it does not keep the backoff from starting over. */
    @Test public void aRefusedFileDoesNotBlockTheBackoffStartingOver() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = withARefusedFile(folder, io)) {
            long[] now = {System.nanoTime()};
            storage.nanoTime = () -> now[0];
            end(storage, io, inRegion(1));
            now[0] += TimeUnit.MINUTES.toNanos(11);
            io.beforeWrite = null;
            storage.reviveFiles();
            assertFalse(storage.writable(inRegion(0)));
            storage.writeCube(inRegion(1), tag(1));
            end(storage, io, inRegion(1));
            assertEquals(30_000, storage.reviveDelayMillis());
        }
    }

    @Test public void aReviveThatTakesNothingBackDoesNotLengthenTheBackoff() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = withARefusedFile(folder, io)) {
            long now = System.nanoTime() + TimeUnit.MINUTES.toNanos(11); // past the refused file's wait
            storage.nanoTime = () -> now;
            storage.reviveFiles();
            assertEquals(0, storage.counters().revivedFiles());
            assertEquals("nothing left to try", -1, storage.reviveDelayMillis());
            end(storage, io, inRegion(1));
            assertEquals(30_000, storage.reviveDelayMillis());
        }
    }

    /** A revived file that recovery then refuses is off probation: it must not keep the backoff from starting over. */
    @Test public void aRevivedFileThatRecoveryRefusesDoesNotBlockTheBackoffStartingOver() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) { storage.writeCube(inRegion(0), tag(0)); }
        try (RegionsCubeStorage storage = open(folder, io)) {
            long[] now = {System.nanoTime()};
            storage.nanoTime = () -> now[0];
            // Its first recovery cannot write, so this process never knows a durable root of it.
            end(storage, io, inRegion(0));
            io.beforeWrite = null;
            corrupt(cubeFile(storage, inRegion(0)));
            now[0] += TimeUnit.MINUTES.toNanos(11);
            storage.reviveFiles();
            assertTrue(storage.writable(inRegion(0)));
            try { storage.writeCube(inRegion(0), tag(9)); fail("recovery refuses it"); } catch (RoundWriteException expected) { }
            now[0] += TimeUnit.MINUTES.toNanos(11);
            storage.reviveFiles();
            assertEquals("nothing left to try", -1, storage.reviveDelayMillis());
            storage.writeCube(inRegion(1), tag(1));
            end(storage, io, inRegion(1));
            assertEquals(30_000, storage.reviveDelayMillis());
        }
    }

    /** Files are taken back together, so a file that dies later must not put the earlier ones off. */
    @Test public void aNewDeadFileDoesNotPostponeTheReviveOfTheEarlierOnes() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        List<String> lines = new ArrayList<>();
        try (RegionsCubeStorage storage = open(folder, io);
                TestPendingCubeWrites.LogCapture capture = TestPendingCubeWrites.LogCapture.debug(event -> {
                    String text = event.getMessage().getFormattedMessage();
                    if (text.contains("take no more writes for now")) lines.add(text);
                })) {
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            end(storage, io, inRegion(0));
            now[0] = TimeUnit.SECONDS.toNanos(20);
            end(storage, io, inRegion(1));
            assertEquals(10_000, storage.reviveDelayMillis());
        }
        assertEquals(2, lines.size());
        assertTrue(lines.get(1), lines.get(1).contains("a revive is tried in 10 s (a file that recovery refuses"));
    }

    private static void end(RegionsCubeStorage storage, FaultIo io, CubePos pos) throws IOException {
        failWrites(storage, io, Collections.singleton(cubeFile(storage, pos)));
        endAgain(storage, pos);
    }

    /** Writes the cube until its file is dead: once for a file on probation, else three times. */
    private static void endAgain(RegionsCubeStorage storage, CubePos pos) throws IOException {
        for (int i = 0; i < 3 && storage.writable(pos); i++) {
            try { storage.writeCube(pos, tag(9)); fail("the round fails"); } catch (RoundWriteException expected) { }
        }
        assertFalse(storage.writable(pos));
    }

    private static void corrupt(Path file) throws IOException {
        try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(file, java.nio.file.StandardOpenOption.WRITE)) {
            byte[] garbage = new byte[(int) channel.size()];
            java.util.Arrays.fill(garbage, (byte) 0x5a);
            channel.write(ByteBuffer.wrap(garbage), 0);
        }
    }

    /** A flush never revives: it ends at its first failed round, so a revived file failing again would cost the rest. */
    @Test public void aFlushDoesNotReviveAFile() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        CubePos doomed = new CubePos(0, 0, 0), fine = new CubePos(16, 0, 0);
        try (RegionsCubeStorage storage = open(folder, io)) {
            long[] now = {0};
            storage.nanoTime = () -> now[0];
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), new ArrayList<>());
            io.failForce(storage.group().store("cubes").fileOf(Key.of(0, 0, 0)), 3);
            writes.putCube(doomed, tag(1));
            for (int i = 0; i < 3; i++) writes.writeNext();
            assertFalse(storage.writable(doomed));
            now[0] = TimeUnit.MINUTES.toNanos(11);
            writes.putCube(fine, tag(2));
            try { writes.flush(); fail("a flush names what it cannot write"); }
            catch (IOException expected) { assertTrue(expected.getMessage(), expected.getMessage().contains("cubes/0.0.0.region (1)")); }
            assertEquals(0, storage.counters().revivedFiles());
            assertEquals(tag(2), storage.readCube(fine));
            assertFalse(storage.writable(doomed));
            assertFalse("the next background round revives and writes it", writes.writeNext());
            assertEquals(tag(1), storage.readCube(doomed));
        }
    }

    /**
     * The writer's failure report and its list of what stays unsaved carry the storage's counters: failures for lack
     * of space, files revived, close and compaction failures. So does each round's report to the probe.
     */
    @Test public void theFailureReportAndTheUnsavedListCarryTheStorageCounters() throws Exception {
        watchRounds();
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        CubePos pos = new CubePos(3, 3, 3);
        try (RegionsCubeStorage storage = open(folder, io)) {
            storage.writeCube(pos, tag(1));
            storage.usableSpace = path -> 1L << 40;
            List<IOException> failures = new ArrayList<>();
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), failures);
            io.failWrites = storage.group().store("cubes").fileOf(Key.of(3, 3, 3)).toAbsolutePath().normalize()::equals;
            writes.putCube(pos, tag(2));
            writes.writeNext();
            assertEquals(1, failures.size());
            String counters = "storage counters: 1 failures for lack of space (they end no file), 0 dead files revived, "
                    + "0 close failures, 0 compaction failures, 0 files taking no writes";
            assertTrue(failures.get(0).getMessage(), failures.get(0).getMessage().contains(counters));
            assertTrue(writes.unsaved(), writes.unsaved().contains(counters));
            RegionsCubeStorage.RoundReport last = rounds.get(rounds.size() - 1);
            assertEquals(1, last.outOfSpaceFailures());
            assertEquals(0, last.revivedFiles());
        }
    }

    // ---------------------------------------------------------------- format 1.1: the failure policy

    private static Path manifest(Path folder) { return folder.resolve("regions.manifest").toAbsolutePath().normalize(); }

    @Test public void aPendingAbortKeepsEveryRoundUntilItsNoteIsDurableAndTheWriterThenSavesEverything() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        CubePos a = new CubePos(0, 0, 0), b = new CubePos(16, 0, 0);
        try (RegionsCubeStorage storage = open(folder, io)) {
            storage.writeCube(a, tag(0)); storage.writeCube(b, tag(0));
            List<IOException> failures = new ArrayList<>();
            TestPendingCubeWrites.ManualScheduler scheduler = new TestPendingCubeWrites.ManualScheduler();
            PendingCubeWrites writes = writer(storage, 4096, scheduler, failures);
            // The force of a's file fails, so the round aborts; the manifest cannot be written, so its note waits.
            io.failForce(storage.group().store("cubes").fileOf(Key.of(0, 0, 0)), 1);
            Path manifest = manifest(folder);
            io.failWrites = manifest::equals;
            long[] usable = {0};
            storage.usableSpace = path -> usable[0];
            writes.putCube(a, tag(1)); writes.putCube(b, tag(2)); writes.putColumn(new ChunkPos(0, 0), tag(3));
            writes.signal();
            scheduler.advance(250);
            assertTrue("the abort's note is not durable", storage.group().abortPending());
            assertEquals(1, storage.counters().abortedRounds()); assertEquals(1, storage.counters().pendingAborts());
            assertEquals(1, failures.size()); assertTrue(writes.hasFailure()); assertEquals(1, writes.failedRounds());
            assertEquals("nothing of the round was published", tag(0), storage.readCube(b));
            assertEquals(tag(2), writes.readCube(b));
            // The next round waits a second, then is refused before it writes anything: the disk is still full, and the
            // note still pending.
            scheduler.advance(999);
            assertEquals(1, writes.failedRounds());
            scheduler.advance(1);
            assertEquals(2, writes.failedRounds()); assertTrue(storage.group().abortPending());
            assertEquals("a lasting failure is reported once a minute, not every round", 1, failures.size());
            assertTrue(writes.holdsCube(a)); assertTrue(writes.holdsCube(b)); assertTrue(writes.holdsColumn(new ChunkPos(0, 0)));
            // Space is freed: the next round writes the note first, then commits.
            io.failWrites = null; usable[0] = 1L << 30;
            scheduler.advance(2000);
            assertFalse(storage.group().abortPending());
            assertFalse(writes.hasPending()); assertFalse(writes.hasFailure()); assertEquals(0, writes.failedRounds());
            assertEquals(tag(1), storage.readCube(a)); assertEquals(tag(2), storage.readCube(b));
            assertTrue("no file failed for good", storage.group().deadFiles().isEmpty());
        }
        try (RegionsCubeStorage reopened = open(folder, new FaultIo())) {
            assertEquals(tag(1), reopened.readCube(a)); assertEquals(tag(2), reopened.readCube(b));
            assertEquals(tag(3), reopened.readColumn(new ChunkPos(0, 0)));
        }
    }

    @Test public void aFileThatFailsForGoodIsLeftOutAndTheRestOfTheDimensionIsSaved() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        CubePos doomed = new CubePos(0, 0, 0), fine = new CubePos(16, 0, 0);
        try (RegionsCubeStorage storage = open(folder, io)) {
            storage.writeCube(doomed, tag(0)); storage.writeCube(fine, tag(0));
            List<IOException> failures = new ArrayList<>();
            TestPendingCubeWrites.ManualScheduler scheduler = new TestPendingCubeWrites.ManualScheduler();
            PendingCubeWrites writes = writer(storage, 4096, scheduler, failures);
            storage.nanoTime = scheduler::nanoTime;
            Path file = storage.group().store("cubes").fileOf(Key.of(0, 0, 0));
            io.failForce(file, 1000);
            writes.putCube(doomed, tag(1)); writes.putCube(fine, tag(2)); writes.signal();
            // Three failed rounds make the file dead for this process (OrthLib's section 9.2).
            scheduler.advance(250); scheduler.advance(1000); scheduler.advance(2000);
            assertEquals(Collections.singleton(file.toAbsolutePath().normalize()),
                    storage.group().deadFiles().stream().map(p -> p.toAbsolutePath().normalize()).collect(java.util.stream.Collectors.toSet()));
            assertFalse(storage.writable(doomed)); assertTrue(storage.writable(fine));
            // The next round leaves the dead file's cube out, and saves the other.
            scheduler.advance(4000);
            assertEquals(tag(2), storage.readCube(fine)); assertFalse(writes.holdsCube(fine));
            assertTrue("kept in memory, readable", writes.holdsCube(doomed)); assertEquals(tag(1), writes.readCube(doomed));
            assertEquals(tag(0), storage.readCube(doomed));
            assertEquals("a round with nothing it can write does not turn over; it wakes for the revive", 1,
                    scheduler.queued());
            writes.putCube(new CubePos(32, 0, 0), tag(5)); writes.signal();
            scheduler.advance(30_000);
            assertEquals("a publication is not held back by the revive's wake", tag(5), storage.readCube(new CubePos(32, 0, 0)));
            assertEquals("the wake revived the file 30 s after it died", 1, storage.counters().revivedFiles());
            assertFalse("its forces still fail, so it is dead again", storage.writable(doomed));
            try { writes.flush(); fail("a flush names what it cannot write"); }
            catch (IOException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("cubes/0.0.0.region (1) [CubePos(0, 0, 0)]"));
            }
            assertTrue(writes.unsaved(), writes.unsaved().startsWith("0 columns and 1 cubes pending"));
        }
    }

    @Test public void entriesOfADeadFileDoNotHoldBackAutosaveOrTheRestOfAFlush() throws Exception {
        Path folder = temporary.newFolder().toPath();
        FaultIo io = new FaultIo();
        CubePos[] doomed = {new CubePos(0, 0, 0), new CubePos(1, 0, 0), new CubePos(2, 0, 0)};
        CubePos fine = new CubePos(16, 0, 0);
        try (RegionsCubeStorage storage = open(folder, io)) {
            List<IOException> failures = new ArrayList<>();
            TestPendingCubeWrites.ManualScheduler scheduler = new TestPendingCubeWrites.ManualScheduler();
            // A round of one entry: the dead file's three are ahead of the fine one in every round.
            PendingCubeWrites writes = writer(storage, 1, scheduler, failures);
            Path file = storage.group().store("cubes").fileOf(Key.of(0, 0, 0));
            io.failForce(file, 1000);
            for (CubePos pos : doomed) writes.putCube(pos, tag(1));
            writes.signal();
            scheduler.advance(250); scheduler.advance(1000); scheduler.advance(2000);
            assertFalse(storage.allWritable());
            assertTrue(writes.hasPending());
            assertEquals("the dead file's entries can never be written", 0, writes.writablePending());
            assertTrue("so they do not count against autosave's threshold", writes.takesAutosave(2));
            writes.putCube(fine, tag(2));
            try { writes.flush(); fail("a flush names what it cannot write"); }
            catch (IOException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("cubes/0.0.0.region (3)"));
            }
            assertEquals("the flush went past the dead file's entries", tag(2), storage.readCube(fine));
            assertFalse(writes.holdsCube(fine));
            assertEquals(0, writes.writablePending());
        }
    }

    /** Bytes of a region file's two root slots. */
    private static boolean isRoot(ByteBuffer src, long position) {
        return position < 8192 && src.remaining() >= 4 && src.get(src.position()) == 'O' && src.get(src.position() + 1) == 'S'
                && src.get(src.position() + 2) == 'R' && src.get(src.position() + 3) == 'T';
    }

    private static void copyFolder(Path from, Path to) throws IOException {
        try (java.util.stream.Stream<Path> files = Files.walk(from)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(target);
                else Files.copy(p, target);
            }
        }
    }

    @Test public void anUnsafeRollbackIsRefusedUntilTheAdminAcceptsItsEpoch() throws Exception {
        Path folder = temporary.newFolder("live").toPath();
        Path copy = temporary.getRoot().toPath().resolve("killed");
        FaultIo io = new FaultIo();
        CubePos a = new CubePos(0, 0, 0), b = new CubePos(16, 0, 0);
        long[] newRootAt = {-1};
        try (RegionsCubeStorage storage = open(folder, io)) {
            Map<CubePos, NBTTagCompound> both = new LinkedHashMap<>();
            both.put(a, tag(1)); both.put(b, tag(1));
            storage.writeBatch(new ICubicStorage.NBTBatch(Collections.emptyMap(), both));
            Path fileA = storage.group().store("cubes").fileOf(Key.of(0, 0, 0)).toAbsolutePath().normalize();
            Path fileB = storage.group().store("cubes").fileOf(Key.of(16, 0, 0)).toAbsolutePath().normalize();
            // The next round writes a's root, then b's: a kill just before b's root leaves a new and b old, as the
            // page cache holds them. The copy is what that kill leaves.
            io.beforeWrite = (file, src, position) -> {
                if (file.equals(fileA) && isRoot(src, position)) newRootAt[0] = position;
                if (file.equals(fileB) && isRoot(src, position) && !Files.exists(copy)) copyFolder(folder, copy);
            };
            both.put(a, tag(2)); both.put(b, tag(2));
            storage.writeBatch(new ICubicStorage.NBTBatch(Collections.emptyMap(), both));
            io.beforeWrite = null;
        }
        assertTrue(Files.isDirectory(copy)); assertTrue(newRootAt[0] >= 0);
        // Damage a's other root, the one a rollback would go back to: the rollback is no longer provably safe.
        Path fileA = copy.resolve("cubes/0.0.0.region");
        byte[] bytes = Files.readAllBytes(fileA);
        int other = newRootAt[0] == 0 ? 4096 : 0;
        assertEquals('O', bytes[other]); bytes[other + 30] ^= 0x5a;
        Files.write(fileA, bytes);
        Map<String, String> before = snapshot(copy);
        long epoch = -1;
        try { open(copy, new FaultIo()).close(); fail("an unsafe rollback is refused"); }
        catch (IOException expected) {
            assertTrue(String.valueOf(expected.getCause()), expected.getCause() instanceof dev.orthlib.storage.UnsafeRecoveryException);
            epoch = ((dev.orthlib.storage.UnsafeRecoveryException) expected.getCause()).epoch();
            assertTrue(expected.getMessage(), expected.getMessage().contains(RegionsCubeStorage.RECOVER_PER_FILE));
            assertTrue(expected.getMessage(), expected.getMessage().contains("write " + Long.toUnsignedString(epoch) + " into"));
        }
        assertEquals("nothing was written", before, snapshot(copy));
        // Another epoch is not the one refused: still refused, and the admin's file stays.
        Files.write(copy.resolve(RegionsCubeStorage.RECOVER_PER_FILE), Long.toString(epoch + 1).getBytes(StandardCharsets.UTF_8));
        try { open(copy, new FaultIo()).close(); fail(); } catch (IOException expected) { }
        // The refused epoch: each file keeps what its own recovery finds (a new, b old), and the file is used up.
        Files.write(copy.resolve(RegionsCubeStorage.RECOVER_PER_FILE), (Long.toUnsignedString(epoch) + "\n").getBytes(StandardCharsets.UTF_8));
        try (RegionsCubeStorage storage = open(copy, new FaultIo())) {
            assertEquals(1, storage.counters().refusedRollbacks());
            assertEquals(tag(2), storage.readCube(a)); assertEquals(tag(1), storage.readCube(b));
            storage.writeCube(b, tag(3));
        }
        assertFalse(Files.exists(copy.resolve(RegionsCubeStorage.RECOVER_PER_FILE)));
        try (RegionsCubeStorage storage = open(copy, new FaultIo())) {
            assertEquals(0, storage.counters().refusedRollbacks());
            assertEquals(tag(2), storage.readCube(a)); assertEquals(tag(3), storage.readCube(b));
        }
    }

    @Test public void aRecoverFileThatIsNotAnEpochIsRefused() throws Exception {
        Path folder = temporary.newFolder().toPath();
        Files.write(folder.resolve(RegionsCubeStorage.RECOVER_PER_FILE), "yes".getBytes(StandardCharsets.UTF_8));
        try { open(folder, new FaultIo()).close(); fail(); }
        catch (IOException expected) { assertTrue(expected.getMessage(), expected.getMessage().contains("must hold only the epoch")); }
        assertFalse(Files.exists(folder.resolve("regions.manifest")));
    }

    /** The current manifest slot: the valid one ("OSMF") with the higher sequence. */
    private static java.nio.ByteBuffer manifestSlot(Path folder) throws IOException {
        java.nio.ByteBuffer m = java.nio.ByteBuffer.wrap(Files.readAllBytes(folder.resolve("regions.manifest")))
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        java.nio.ByteBuffer best = null;
        for (int at = 0; at + 4096 <= m.capacity(); at += 4096) {
            java.nio.ByteBuffer slot = m.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
            slot.position(at); slot = slot.slice().order(java.nio.ByteOrder.LITTLE_ENDIAN);
            if (slot.get(0) != 'O' || slot.get(1) != 'S' || slot.get(2) != 'M' || slot.get(3) != 'F') continue;
            if (best == null || Long.compareUnsigned(slot.getLong(16), best.getLong(16)) > 0) best = slot;
        }
        assertNotNull(best);
        return best;
    }

    /** A cubature:regions dimension a format 1.0 build wrote (Cubature dcb2e709, OrthLib b432f3f7); see its README. */
    private Path goldenV1() throws IOException {
        Path folder = temporary.newFolder("v1").toPath();
        String base = "/regions-v1/";
        try (java.io.InputStream list = getClass().getResourceAsStream(base + "files.txt")) {
            assertNotNull("the golden v1 world is a test resource", list);
            for (String name : new String(readAll(list), StandardCharsets.UTF_8).split("\n")) {
                if (name.isEmpty()) continue;
                Path target = folder.resolve(name);
                Files.createDirectories(target.getParent());
                try (java.io.InputStream in = getClass().getResourceAsStream(base + name)) {
                    assertNotNull(name, in);
                    Files.write(target, readAll(in));
                }
            }
        }
        return folder;
    }

    private static byte[] readAll(java.io.InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        return out.toByteArray();
    }

    @Test public void aV1WorldIsUpgradedInPlaceByOneManifestWriteAndKeepsItsValues() throws Exception {
        Path folder = goldenV1();
        java.nio.ByteBuffer v1 = manifestSlot(folder);
        assertEquals("a 1.0 manifest", 0, v1.getShort(6)); assertEquals(0, v1.getLong(40) & 1);
        assertEquals("the minor its open reads to log the upgrade", 0,
                RegionsCubeStorage.manifestMinor(folder.resolve("regions.manifest")));
        Map<String, String> before = snapshot(folder);
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) {
            for (int i = 0; i < 4; i++) assertEquals(tag(i), storage.readCube(new CubePos(i * 7, -i, 16 * i)));
            assertEquals(tag(9), storage.readColumn(new ChunkPos(-40, 3)));
            assertNull(storage.readCube(new CubePos(1, 1, 1)));
            Map<String, String> after = snapshot(folder);
            for (Map.Entry<String, String> e : before.entrySet()) {
                if (e.getKey().endsWith(".region")) assertEquals("region files are not touched: " + e.getKey(), e.getValue(), after.get(e.getKey()));
            }
            assertNotEquals(before.get("regions.manifest"), after.get("regions.manifest"));
            java.nio.ByteBuffer upgraded = manifestSlot(folder);
            assertEquals("format minor 1.1", 1, upgraded.getShort(6));
            assertEquals(1, RegionsCubeStorage.manifestMinor(folder.resolve("regions.manifest")));
            assertEquals("GROUP_ATOMIC", 1, upgraded.getLong(40) & 1);
            storage.writeCube(new CubePos(0, 0, 0), tag(20));
            storage.writeColumn(new ChunkPos(-40, 3), tag(21));
        }
        java.nio.ByteBuffer closed = manifestSlot(folder);
        assertEquals("a clean close decides every epoch (W = R)", closed.getLong(64), closed.getLong(72));
        try (RegionsCubeStorage reopened = open(folder, new FaultIo())) {
            assertEquals(tag(20), reopened.readCube(new CubePos(0, 0, 0)));
            assertEquals(tag(21), reopened.readColumn(new ChunkPos(-40, 3)));
            for (int i = 1; i < 4; i++) assertEquals(tag(i), reopened.readCube(new CubePos(i * 7, -i, 16 * i)));
        }
    }

    // ---------------------------------------------------------------- interrupts

    @Test public void anInterruptedFlushWritesNothingKeepsTheWorkAndTheNextFlushWritesIt() throws Exception {
        try (RegionsCubeStorage storage = open(temporary.newFolder().toPath(), new FaultIo())) {
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), new ArrayList<>());
            writes.putCube(new CubePos(0, 0, 0), tag(1)); writes.putColumn(new ChunkPos(0, 0), tag(2));
            Thread.currentThread().interrupt();
            try { writes.flush(); fail(); } catch (InterruptedIOException expected) { }
            assertTrue("the interrupt status stays set", Thread.interrupted());
            assertTrue(writes.hasPending());
            assertNull(storage.readCube(new CubePos(0, 0, 0)));
            writes.flush();
            assertEquals(tag(1), storage.readCube(new CubePos(0, 0, 0))); assertEquals(tag(2), storage.readColumn(new ChunkPos(0, 0)));
        }
    }

    @Test public void anInterruptedRoundWritesNothingAndTheStorageStaysUsable() throws Exception {
        try (RegionsCubeStorage storage = open(temporary.newFolder().toPath(), new FaultIo())) {
            storage.writeCube(new CubePos(0, 0, 0), tag(1));
            Thread.currentThread().interrupt();
            try { storage.writeCube(new CubePos(0, 0, 0), tag(2)); fail(); } catch (InterruptedIOException expected) { }
            assertTrue(Thread.interrupted());
            assertEquals(tag(1), storage.readCube(new CubePos(0, 0, 0)));
            storage.writeCube(new CubePos(0, 0, 0), tag(3));
            assertEquals(tag(3), storage.readCube(new CubePos(0, 0, 0)));
        }
    }

    @Test public void anInterruptedReaderGetsAnInterruptAndLaterReadsWork() throws Exception {
        Path folder = temporary.newFolder().toPath();
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) { storage.writeCube(new CubePos(0, 0, 0), tag(1)); }
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) {
            Thread.currentThread().interrupt();
            try {
                NBTTagCompound read = storage.readCube(new CubePos(0, 0, 0));
                // Nothing on the read's path touched an interruptible channel: then it simply succeeded.
                assertEquals(tag(1), read);
            } catch (InterruptedIOException expected) {
                assertTrue(Thread.currentThread().isInterrupted());
            }
            Thread.interrupted();
            assertEquals(tag(1), storage.readCube(new CubePos(0, 0, 0)));
            storage.writeCube(new CubePos(0, 0, 0), tag(2));
            assertEquals(tag(2), storage.readCube(new CubePos(0, 0, 0)));
        }
    }

    // ---------------------------------------------------------------- damage

    /** Offsets of the records in a region file, in file order. */
    private static List<Integer> records(byte[] bytes) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i + 4 <= bytes.length; i += 64) {
            if (bytes[i] == 'O' && bytes[i + 1] == 'S' && bytes[i + 2] == 'R' && bytes[i + 3] == 'C') out.add(i);
        }
        return out;
    }

    /** Writes an older and a newer cube to one region file in two rounds, and damages the record of one of them. */
    private Path damaged(boolean newer) throws Exception {
        Path folder = temporary.newFolder().toPath();
        NBTTagCompound older = tag(5); older.setByteArray("blocks", new byte[2048]);
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) {
            storage.writeCube(new CubePos(3, 3, 3), older);
            storage.writeCube(new CubePos(4, 4, 4), tag(6));
        }
        Path file = folder.resolve("cubes/0.0.0.region");
        byte[] bytes = Files.readAllBytes(file);
        List<Integer> records = records(bytes);
        assertEquals("one record per commit", 2, records.size());
        bytes[records.get(newer ? 1 : 0) + 40] ^= 0x5a;
        Files.write(file, bytes);
        return folder;
    }

    @Test public void aDamagedRecordOfAnEarlierCommitReadsAsCorruptNotAsAnOlderValue() throws Exception {
        Path folder = damaged(false);
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) {
            assertEquals(tag(6), storage.readCube(new CubePos(4, 4, 4)));
            assertTrue("a corrupt record is an entry", storage.cubeExists(new CubePos(3, 3, 3)));
            try { storage.readCube(new CubePos(3, 3, 3)); fail(); }
            catch (RegionsCubeStorage.CorruptEntryException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("cube"));
            }
            storage.writeCube(new CubePos(3, 3, 3), tag(7));
            assertEquals("a new value replaces the damaged one", tag(7), storage.readCube(new CubePos(3, 3, 3)));
        }
    }

    @Test public void aDamagedLastCommitOpensAsTheCommitBeforeIt() throws Exception {
        Path folder = damaged(true);
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) {
            assertNull("each entry is old or new: the newer cube did not exist before", storage.readCube(new CubePos(4, 4, 4)));
            assertEquals(5, storage.readCube(new CubePos(3, 3, 3)).getInteger("value"));
        }
    }

    // ---------------------------------------------------------------- owners, byte caps, interrupts, the probe

    /** Every file under a folder with its bytes, to show a refused open changed nothing. */
    private static Map<String, String> snapshot(Path folder) throws IOException {
        Map<String, String> out = new java.util.TreeMap<>();
        try (java.util.stream.Stream<Path> files = Files.walk(folder)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                String name = folder.relativize(p).toString();
                out.put(name, Files.isDirectory(p) ? "dir" : java.util.Arrays.toString(
                        java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p))));
            }
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    @Test public void aGroupOfAnotherOwnerIsRefusedAndLeftAsItWas() throws Exception {
        Path folder = temporary.newFolder().toPath();
        dev.orthlib.storage.StoreSpec things = dev.orthlib.storage.StoreSpec.threeAxis("things", "thng");
        try (dev.orthlib.storage.StorageGroup other = dev.orthlib.storage.StorageGroup.open(folder,
                dev.orthlib.storage.StorageConfig.builder("othermod:things").store(things, null).executor(Runnable::run).build());
             dev.orthlib.storage.Round round = other.round()) {
            round.put(other.store("things"), Key.of(0, 0, 0), new byte[] {1, 2, 3});
            assertTrue(round.commit().files().get(0).committed());
        }
        Map<String, String> before = snapshot(folder);
        try { open(folder, new FaultIo()).close(); fail("another owner's group"); }
        catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("belongs to \"othermod:things\""));
            assertTrue(expected.getMessage(), expected.getMessage().contains("nothing was written"));
        }
        assertEquals("no store, dictionary, epoch block or folder was added", before, snapshot(folder));
        assertFalse(Files.exists(folder.resolve("cubes")));
        assertFalse(Files.exists(folder.resolve("region-dicts")));
    }

    @Test public void aManifestACrashLeftEmptyIsSetUpAgain() throws Exception {
        Path folder = temporary.newFolder().toPath();
        Files.write(folder.resolve("regions.manifest"), new byte[0]);
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) { storage.writeCube(new CubePos(0, 0, 0), tag(1)); }
        try (RegionsCubeStorage storage = open(folder, new FaultIo())) { assertEquals(tag(1), storage.readCube(new CubePos(0, 0, 0))); }
    }

    @Test public void aRoundStopsAtItsByteCapAndTheRestWaitsForTheNext() throws Exception {
        watchRounds();
        try (RegionsCubeStorage storage = open(temporary.newFolder().toPath(), new FaultIo())) {
            NBTTagCompound value = tag(0); value.setByteArray("data", new byte[1000]);
            int size = RegionsCubeStorage.serialize(value).length;
            PendingCubeWrites writes = new PendingCubeWrites(storage, 64, 64, 4096, 2L * size + size / 2, 250,
                    new TestPendingCubeWrites.ManualScheduler(), e -> { });
            for (int i = 0; i < 5; i++) writes.putCube(new CubePos(i, 0, 0), value);
            writes.putColumn(new ChunkPos(0, 0), value);
            writes.flush();
            // Two values fit a round of 2.5 values' bytes: the column and a cube, then cubes two by two.
            assertEquals(3, rounds.size());
            assertEquals(2, rounds.get(0).columns() + rounds.get(0).cubes()); assertEquals(1, rounds.get(0).columns());
            assertEquals(2, rounds.get(1).cubes()); assertEquals(2, rounds.get(2).cubes());
            for (RegionsCubeStorage.RoundReport round : rounds) assertTrue(round.rawBytes() <= 2L * size + size / 2);
            assertFalse(writes.hasPending());
            for (int i = 0; i < 5; i++) assertEquals(value, storage.readCube(new CubePos(i, 0, 0)));
        }
    }

    @Test public void aValueOverTheByteCapIsStillWrittenAloneInItsRound() throws Exception {
        watchRounds();
        try (RegionsCubeStorage storage = open(temporary.newFolder().toPath(), new FaultIo())) {
            NBTTagCompound big = tag(0); big.setByteArray("data", new byte[5000]);
            PendingCubeWrites writes = new PendingCubeWrites(storage, 64, 64, 4096, 100, 250,
                    new TestPendingCubeWrites.ManualScheduler(), e -> { });
            writes.putCube(new CubePos(0, 0, 0), big); writes.putCube(new CubePos(0, 0, 1), big);
            writes.flush();
            assertEquals(2, rounds.size());
            assertEquals(big, storage.readCube(new CubePos(0, 0, 1)));
            assertEquals(RegionsCubeStorage.serialize(big).length, writes.lastRoundBytes());
        }
    }

    @Test public void aBackgroundRoundOverItsByteCapDrainsItsWholeShare() throws Exception {
        watchRounds();
        try (RegionsCubeStorage storage = open(temporary.newFolder().toPath(), new FaultIo())) {
            TestPendingCubeWrites.ManualScheduler scheduler = new TestPendingCubeWrites.ManualScheduler();
            NBTTagCompound value = tag(0); value.setByteArray("data", new byte[1000]);
            PendingCubeWrites writes = new PendingCubeWrites(storage, 64, 64, 4096,
                    RegionsCubeStorage.serialize(value).length, 250, scheduler, e -> { });
            for (int i = 0; i < 3; i++) { writes.putCube(new CubePos(i * 16, 0, 0), value); writes.signal(); }
            scheduler.advance(250);
            assertEquals("one value a round, all in one drain", 3, rounds.size());
            assertFalse(writes.hasPending());
        }
    }

    @Test public void anInterruptThatAbortsARoundIsAnInterruptAndKeepsTheWholeRound() throws Exception {
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = open(temporary.newFolder().toPath(), io)) {
            storage.writeCube(new CubePos(0, 0, 0), tag(0)); // both files exist before the fault
            storage.writeCube(new CubePos(16, 0, 0), tag(0));
            Path interrupted = storage.group().store("cubes").fileOf(Key.of(0, 0, 0)).toAbsolutePath().normalize();
            io.interruptWrites = interrupted::equals;
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), new ArrayList<>());
            writes.putCube(new CubePos(0, 0, 0), tag(1)); writes.putCube(new CubePos(16, 0, 0), tag(2));
            try { writes.flush(); fail(); }
            catch (InterruptedIOException expected) {
                assertTrue(expected.toString(), expected instanceof RoundInterruptedException);
                assertEquals(new HashSet<>(java.util.Arrays.asList(new CubePos(0, 0, 0), new CubePos(16, 0, 0))),
                        ((RoundInterruptedException) expected).partial.failedCubes);
            }
            Thread.interrupted();
            assertTrue(writes.holdsCube(new CubePos(0, 0, 0)));
            assertTrue("nothing of the round was published", writes.holdsCube(new CubePos(16, 0, 0)));
            assertEquals(tag(0), storage.readCube(new CubePos(16, 0, 0)));
            io.interruptWrites = null;
            writes.flush();
            assertEquals(tag(1), storage.readCube(new CubePos(0, 0, 0))); assertEquals(tag(2), storage.readCube(new CubePos(16, 0, 0)));
        }
    }

    @Test public void aRoundWithAnIoFailureBesideAnInterruptIsAnIoFailure() throws Exception {
        FaultIo io = new FaultIo();
        try (RegionsCubeStorage storage = open(temporary.newFolder().toPath(), io)) {
            storage.writeCube(new CubePos(0, 0, 0), tag(0));
            storage.writeCube(new CubePos(16, 0, 0), tag(0));
            Path a = storage.group().store("cubes").fileOf(Key.of(0, 0, 0)).toAbsolutePath().normalize();
            Path b = storage.group().store("cubes").fileOf(Key.of(16, 0, 0)).toAbsolutePath().normalize();
            io.interruptWrites = a::equals;
            io.failWrites = b::equals;
            // The I/O failure comes first (the round prepares its files in order on this thread), so it aborts the round.
            Map<CubePos, NBTTagCompound> cubes = new LinkedHashMap<>();
            cubes.put(new CubePos(16, 0, 0), tag(2)); cubes.put(new CubePos(0, 0, 0), tag(1));
            try { storage.writeBatch(new ICubicStorage.NBTBatch(Collections.emptyMap(), cubes)); fail(); }
            catch (RoundWriteException expected) {
                assertEquals(cubes.keySet(), expected.failedCubes);
            }
            Thread.interrupted();
        }
    }

    @Test public void aFailingProbeDoesNotMakeTheWriterKeepACommittedRound() throws Exception {
        RegionsCubeStorage.setProbe(new RegionsCubeStorage.Probe() {
            @Override public void round(Path folder, RegionsCubeStorage.RoundReport report) { throw new IllegalStateException("probe"); }
        });
        try (RegionsCubeStorage storage = open(temporary.newFolder().toPath(), new FaultIo())) {
            PendingCubeWrites writes = writer(storage, 4096, new TestPendingCubeWrites.ManualScheduler(), new ArrayList<>());
            writes.putCube(new CubePos(0, 0, 0), tag(1));
            writes.flush();
            assertFalse(writes.hasPending());
            assertEquals(tag(1), storage.readCube(new CubePos(0, 0, 0)));
        }
    }
}
