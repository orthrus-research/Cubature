package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import dev.orthlib.storage.CorruptFileException;
import dev.orthlib.storage.Dictionary;
import dev.orthlib.storage.ForeignEpochException;
import dev.orthlib.storage.Key;
import dev.orthlib.storage.OutOfSpaceException;
import dev.orthlib.storage.ReadResult;
import dev.orthlib.storage.RecordTooLargeException;
import dev.orthlib.storage.Round;
import dev.orthlib.storage.RoundAbortedException;
import dev.orthlib.storage.RoundResult;
import dev.orthlib.storage.StorageConfig;
import dev.orthlib.storage.StorageGroup;
import dev.orthlib.storage.StorageInterruptedException;
import dev.orthlib.storage.Store;
import dev.orthlib.storage.UnsafeRecoveryException;
import dev.orthlib.storage.StoreSpec;
import dev.orthlib.storage.ZstdFrameDecoder;
import dev.orthlib.storage.io.FileChannelIo;
import dev.orthlib.storage.io.IoListener;
import dev.orthlib.storage.io.StorageIo;
import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.storage.IRetryableCloseStorage;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import io.github.opencubicchunks.cubicchunks.core.server.delivery.ServerWorkBudget;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTSizeTracker;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.ChunkPos;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nullable;

/**
 * The {@code cubature:regions} storage: a dimension's cubes and columns in one OrthLib storage group
 * (orthlib-storage, docs/region-storage-format.md of OrthLib). Its folder is the dimension's own save folder, which
 * then holds {@code regions.manifest}, {@code regions.lock}, {@code region-dicts/}, {@code cubes/} and
 * {@code columns/}.
 *
 * <p>Each {@link #writeBatch} is one storage round of format 1.1 (OrthLib's format section 6.4): every region file it
 * touches commits once, the forces run in parallel, and the call returns once the round is durable. A round commits in
 * every file or in none, so after a crash every entry of the last round is old, or every one is new. When a file
 * fails, nothing of the round is written, and a {@link RoundWriteException} names every entry for the writer to keep.
 * A value over the record size limit (16 MiB stored) can never be written: the library refuses the whole round before
 * it writes anything, and this storage writes the round again at once without the refused values, which the exception
 * names apart. A writer open upgrades a format 1.0 group in place, by one manifest write; older builds then refuse it.
 *
 * <p>New records are codec 2 (zstd against the store's dictionary, OrthLib's pure-Java encoder) unless
 * {@link CubicChunksConfig#storageCodec} names deflate, which writes codec 1. A small record stays codec 1 when that
 * takes fewer units, and a record whose frame would not be smaller is written as codec 1 or 0; the group counts both
 * ({@link #counters}) and the close logs them. Every codec 2 frame is decoded and compared with its value before it is
 * committed; one that fails, or an encoder error, is a fallback: the record is written as codec 1 or 0, and the first
 * fallback is logged as a warning. Records of every codec stay readable in either setting, and a record changes codec
 * only when it is saved again.
 *
 * <p>Reads take no lock and never wait for a commit. {@link #flush} has nothing to do: a round is durable when it
 * returns.
 *
 * <p>The group holds {@code regions.lock} from open to {@link #close}, against every other opener, this process
 * included. When a world's storage closes after a failed flush, {@link AsyncBatchingCubeIO#close} throws before it
 * reaches this close, so the lock stays held while that storage is reachable (its writer still holds the snapshots
 * the flush could not write). Opening the same folder again in this process, for a dimension entered again or a world
 * reopened in the same game session, then fails with a {@link dev.orthlib.storage.GroupLockedException} instead of
 * reading values older than those snapshots. RegionLib had no lock, and reopened.
 */
public final class RegionsCubeStorage implements IRetryableCloseStorage, CubeRoundStorage {
    /** The storage format name of worlds saved this way, in Cubature's own namespace. */
    public static final ResourceLocation FORMAT = new ResourceLocation("cubature", "regions");
    static final String CUBES = "cubes";
    static final String COLUMNS = "columns";
    /** The group's manifest, which names its owner; OrthLib's fixed file name (format section 2). */
    static final String MANIFEST = "regions.manifest";
    static final StoreSpec CUBE_SPEC = StoreSpec.threeAxis(CUBES, "cube");
    static final StoreSpec COLUMN_SPEC = StoreSpec.twoAxis(COLUMNS, "colm");
    /**
     * The shipped dictionaries, by the SHA-256 that names them. A world keeps its own copy in {@code region-dicts/};
     * these repair a missing or damaged copy. A new dictionary is a new file with a new hash, never a change to these.
     */
    static final String CUBE_DICTIONARY_SHA256 = "039d1e3033d75fb1fdc82ba39cf205cecd3c781cace10670997ad42815da2b24";
    static final String COLUMN_DICTIONARY_SHA256 = "2da5d2b6eb14264e879319db860953ad2d433c8dc11a43648a9f22d2f2db8682";
    private static final Pattern CUBE_FILE = Pattern.compile("(-?\\d+)\\.(-?\\d+)\\.(-?\\d+)\\.region");
    private static final Pattern COLUMN_FILE = Pattern.compile("(-?\\d+)\\.(-?\\d+)\\.region");

    /**
     * What the lab installs to watch and fault the storage: the I/O seam every file operation goes through, and the
     * rounds. Production installs none. Set it before a storage opens; it applies to storages opened afterwards.
     */
    public interface Probe {
        /** The I/O seam for the group in {@code folder}: {@code io} itself, or a wrapper of it. */
        default StorageIo io(Path folder, StorageIo io) {
            return io;
        }

        /** A listener for the group's file operations, or null. */
        @Nullable
        default IoListener listener(Path folder) {
            return null;
        }

        /** One finished round, after its commit returned. */
        default void round(Path folder, RoundReport report) {
        }
    }

    /**
     * One round as the probe sees it.
     *
     * @param round the storage round id, which the round's I/O events carry
     * @param columns columns in the batch
     * @param cubes cubes in the batch
     * @param files region files the round wrote
     * @param failedFiles files whose commit failed
     * @param refused values over the size limits
     * @param rawBytes serialized NBT bytes handed to the round
     * @param serializeNanos time spent serializing NBT, before the round began
     * @param commitNanos time of the commit: encoding, writes and the parallel forces
     * @param codec2 whether the storage writes codec 2 ({@link CubicChunksConfig.StorageCodec#ZSTD})
     * @param codec2Frames values the round wrote as codec 2
     * @param codec2Fallbacks values whose codec 2 frame failed (the encoder threw, or the decode check failed) and that
     *     the round wrote as codec 1 or 0 instead; it should stay 0
     * @param codec2NotSmaller values whose codec 2 frame was not smaller than the value, written as codec 1 or 0
     * @param codec2SmallFrames values whose small codec 2 frame (33 to 48 bytes) gave way to codec 1, one unit smaller
     * @param firstCodec2Fallback why the group's first fallback happened, since it opened, or null while there has been
     *     none
     * @param abortedRounds rounds the group aborted with this one: 1 when a file failed, else 0
     * @param pendingAborts abort notes that failed to become durable with this round
     * @param abortPending whether the group still holds an abort whose note is not durable, and so writes nothing
     * @param deadFiles region files the group takes no more writes to, after this round
     * @param outOfSpaceFailures failures of this round the library recognised as lack of space, the manifest's
     *     included; they do not count toward the three that end a file
     * @param revivedFiles dead files taken back since the group opened ({@link #reviveFiles})
     */
    public record RoundReport(long round, int columns, int cubes, int files, int failedFiles, int refused, long rawBytes,
            long serializeNanos, long commitNanos, boolean codec2, long codec2Frames, long codec2Fallbacks,
            long codec2NotSmaller, long codec2SmallFrames, @Nullable String firstCodec2Fallback, long abortedRounds,
            long pendingAborts, boolean abortPending, int deadFiles, long outOfSpaceFailures, long revivedFiles) {
    }

    private static volatile Probe probe;

    /** Installs the probe for storages opened from now on, or removes it with null. */
    public static void setProbe(@Nullable Probe newProbe) {
        probe = newProbe;
    }

    /**
     * The JVM property that puts a round's forces back on the compression pool ({@code pool}), as before the force
     * executor. It is for A/B measurements only; any other value, or none, forces on virtual threads.
     */
    static final String FORCES_PROPERTY = "cubature.storage.forces";

    /** The executors every region storage shares. */
    private static final class Workers {
        /** Compression: the server's compression share, at least two threads. */
        static final ExecutorService POOL = Executors.newFixedThreadPool(
                Math.max(2, ServerWorkBudget.current().compression()), task -> {
                    Thread thread = new Thread(task, "Cubature region storage");
                    thread.setDaemon(true);
                    return thread;
                });
        /**
         * A round's file I/O, readying and forcing each region file: one virtual thread per task, so every file of a
         * round forces at once instead of queuing behind the compression pool (OrthLib's force executor, format
         * section 6.3). A force blocks in the kernel and takes its carrier for that time; the JDK compensates with
         * another carrier (up to 256). It is never shut down, as the library's executor contract asks, and its threads
         * end with their task.
         */
        static final Executor FORCES = "pool".equals(System.getProperty(FORCES_PROPERTY)) ? POOL
                : Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("Cubature region force ", 0).factory());
    }

    private final Path folder;
    private final StorageGroup group;
    private final Store cubes;
    private final Store columns;
    @Nullable private final Probe roundProbe;
    private final StorageConfig.WriteCodec writeCodec;
    /** Whether the first codec 2 fallback has been logged; read and set under the group's commit permit. */
    private boolean fallbackLogged;
    private final java.util.concurrent.atomic.AtomicBoolean closeLogged = new java.util.concurrent.atomic.AtomicBoolean();

    /** Opens or creates the storage of the dimension whose save folder this is, writing {@link CubicChunksConfig#storageCodec}. */
    public RegionsCubeStorage(Path folder) throws IOException {
        this(folder, null, null);
    }

    /**
     * @param io the I/O seam, or null for the default one (tests pass a failing one)
     * @param executor where compression and forces run, or null for the shared workers: compression on the server's
     *     compression share, forces on virtual threads
     */
    RegionsCubeStorage(Path folder, @Nullable StorageIo io, @Nullable Executor executor) throws IOException {
        this(folder, io, executor, writeCodec(CubicChunksConfig.storageCodec()), null);
    }

    /**
     * @param codec the codec new records are written with
     * @param zstdDecoder a codec 2 decoder of the caller's beside the library's, or null for the library's alone: it
     *     reads codec 2 records, and checks every new frame as well as the library's own (tests pass one that refuses,
     *     which makes every frame fall back)
     */
    RegionsCubeStorage(Path folder, @Nullable StorageIo io, @Nullable Executor executor, StorageConfig.WriteCodec codec,
            @Nullable ZstdFrameDecoder zstdDecoder) throws IOException {
        int minorBefore = -1;
        long recoverEpoch;
        this.folder = Objects.requireNonNull(folder, "folder");
        this.writeCodec = Objects.requireNonNull(codec, "codec");
        String refusal = oldLayoutRefusal(folder);
        if (refusal != null) {
            throw new IOException(refusal);
        }
        Probe installed = probe;
        this.roundProbe = installed;
        StorageIo seam = io != null ? io : FileChannelIo.instance();
        if (installed != null) {
            seam = installed.io(folder, seam);
        }
        StorageConfig.Builder config = StorageConfig.builder(FORMAT.toString())
                .store(CUBE_SPEC, dictionary("cubes.dict", CUBE_DICTIONARY_SHA256))
                .store(COLUMN_SPEC, dictionary("columns.dict", COLUMN_DICTIONARY_SHA256))
                .io(seam)
                .executor(executor != null ? executor : Workers.POOL)
                .forceExecutor(executor != null ? executor : Workers.FORCES)
                .writeCodec(codec);
        if (zstdDecoder != null) {
            config.zstdDecoder(zstdDecoder);
        }
        IoListener listener = installed == null ? null : installed.listener(folder);
        if (listener != null) {
            config.listener(listener);
        }
        try {
            // A writable open repairs dictionaries, adds this storage's stores and reserves epochs in an existing
            // group before its owner can be read. So an existing group is opened read-only first, which writes
            // nothing, and a group of another owner is refused as it was found.
            if (seam.exists(folder.resolve(MANIFEST))) {
                minorBefore = manifestMinor(folder.resolve(MANIFEST));
                String owner = null;
                try (StorageGroup existing = StorageGroup.open(folder, config.readOnly(true).build())) {
                    owner = existing.ownerFormat();
                } catch (CorruptFileException noValidSlot) {
                    // A manifest with no valid slot: a creation a crash cut short, which the writable open sets up
                    // again, or a damaged group, which it refuses because the group's folders exist (format 9.1).
                } finally {
                    config.readOnly(false);
                }
                if (owner != null && !FORMAT.toString().equals(owner)) {
                    throw new IOException("The region storage in " + folder + " belongs to \"" + owner + "\", not "
                            + FORMAT + "; nothing was written");
                }
            }
            recoverEpoch = recoverPerFileEpoch(folder);
            if (recoverEpoch >= 0) {
                config.recoverPerFile(recoverEpoch);
            }
            this.group = openWriter(folder, config.build(), recoverEpoch);
        } catch (StorageInterruptedException e) {
            throw interrupted("Interrupted opening the region storage in " + folder, e);
        }
        if (!FORMAT.toString().equals(group.ownerFormat())) {
            // Only a group that another opener created between the two opens; this one is new or already ours.
            String owner = group.ownerFormat();
            group.close();
            throw new IOException("The region storage in " + folder + " belongs to \"" + owner + "\", not " + FORMAT);
        }
        if (recoverEpoch >= 0) {
            recoverPerFileUsed(folder, recoverEpoch, group.counters());
        }
        if (minorBefore == 0) {
            CubicChunks.LOGGER.warn("Region storage in {} was upgraded from format 1.0 to 1.1 as it opened for writing "
                    + "(OrthLib's format section 6.4.9); builds of Cubature that write format 1.0 can no longer open it",
                    folder);
        }
        this.cubes = group.store(CUBES);
        this.columns = group.store(COLUMNS);
        CubicChunks.LOGGER.debug("Region storage in {} writes {}", folder, codec == StorageConfig.WriteCodec.ZSTD
                ? "codec 2 (zstd, OrthLib's pure-Java encoder, every frame decode-checked)" : "codec 1 (deflate)");
    }

    /**
     * The file an admin writes in a dimension's folder to accept per-file recovery of one refused round: it holds the
     * round's epoch, as the refusal names it. The library applies it to that epoch only (OrthLib's format section
     * 6.4.7), and the storage removes the file once an open has used it.
     */
    public static final String RECOVER_PER_FILE = "cubature-recover-per-file.txt";

    /** The epoch the admin's {@link #RECOVER_PER_FILE} names, or -1 when there is none. */
    static long recoverPerFileEpoch(Path folder) throws IOException {
        Path file = folder.resolve(RECOVER_PER_FILE);
        if (!Files.isRegularFile(file)) {
            return -1;
        }
        String text = new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.UTF_8).trim();
        try {
            return Long.parseUnsignedLong(text);
        } catch (NumberFormatException e) {
            throw new IOException(file + " must hold only the epoch of the refused round, as the refusal names it, not \""
                    + text + "\"; nothing was written");
        }
    }

    /**
     * The writer open, with the format 1.1 refusals turned into what an admin can act on. A refused rollback (rule 5)
     * names the epoch and the file that accepts it; a root from the future or from another copy (rule 6) has no
     * override. Neither writes anything.
     */
    private static StorageGroup openWriter(Path folder, StorageConfig config, long recoverEpoch) throws IOException {
        StorageGroup opened;
        try {
            opened = StorageGroup.open(folder, config);
        } catch (UnsafeRecoveryException e) {
            String epoch = Long.toUnsignedString(e.epoch());
            throw new IOException("The region storage in " + folder + " stopped uncleanly in the middle of a save "
                    + "(epoch " + epoch + "), and rolling that save back is not provably safe: " + e.files() + ". Nothing "
                    + "was written. To accept per-file recovery of that save (each region file keeps what its own "
                    + "recovery finds, so a cube and its column may disagree), write " + epoch + " into "
                    + folder.resolve(RECOVER_PER_FILE) + " and start again; or restore the folder from a backup.", e);
        } catch (ForeignEpochException e) {
            throw new IOException("The region storage in " + folder + " holds a region file this manifest never wrote ("
                    + e.file() + "): the manifest is older than the files, or from another copy of the world. Nothing "
                    + "was written, and the storage refuses writing. Restore the dimension folder whole, from one "
                    + "moment.", e);
        }
        return opened;
    }

    /**
     * After a writer open that used the admin's {@link #RECOVER_PER_FILE} and was not refused: says what it did, and
     * removes the file, whose epoch is used up either way.
     */
    private static void recoverPerFileUsed(Path folder, long recoverEpoch, StorageGroup.Counters c) {
        CubicChunks.LOGGER.warn("Region storage in {}: {} named epoch {}; {}", folder, RECOVER_PER_FILE,
                Long.toUnsignedString(recoverEpoch), c.refusedRollbacks() > 0 ? "the refused save was recovered "
                        + "file by file, as the admin accepted" : "no save of that epoch needed it");
        try {
            Files.deleteIfExists(folder.resolve(RECOVER_PER_FILE));
        } catch (IOException e) {
            CubicChunks.LOGGER.warn("Cannot remove {}; it applies to epoch {} only", folder.resolve(RECOVER_PER_FILE),
                    Long.toUnsignedString(recoverEpoch), e);
        }
    }

    /**
     * The format minor version of a manifest's current slot (the valid one with the higher sequence), or -1 when
     * neither slot is valid or the file cannot be read: 0 for a group a format 1.0 writer left, which a writer open
     * upgrades (OrthLib's format sections 6.1 and 6.4.9). Read only to log that upgrade.
     */
    static int manifestMinor(Path manifest) {
        byte[] b;
        try {
            b = Files.readAllBytes(manifest);
        } catch (IOException e) {
            return -1;
        }
        int minor = -1;
        long best = Long.MIN_VALUE;
        for (int slot = 0; slot < 2; slot++) {
            int from = slot * 4096;
            if (b.length < from + 160) break;
            java.nio.ByteBuffer le = java.nio.ByteBuffer.wrap(b, from, Math.min(4096, b.length - from)).slice()
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int length = le.getInt(8);
            if (le.getInt(0) != 0x464d534f /* "OSMF" */ || le.getShort(4) != 1 || length < 160 || length > le.limit()) {
                continue;
            }
            java.util.zip.CRC32C crc = new java.util.zip.CRC32C();
            crc.update(b, from, 12);
            crc.update(new byte[4]);
            crc.update(b, from + 16, length - 16);
            long sequence = le.getLong(16);
            if ((int) crc.getValue() != le.getInt(12) || (sequence & 1) != slot || sequence <= best) {
                continue;
            }
            best = sequence;
            minor = le.getShort(6) & 0xffff;
        }
        return minor;
    }

    /** The library's codec for a {@link CubicChunksConfig#storageCodec} setting. */
    static StorageConfig.WriteCodec writeCodec(CubicChunksConfig.StorageCodec setting) {
        return setting == CubicChunksConfig.StorageCodec.DEFLATE ? StorageConfig.WriteCodec.DEFLATE
                : StorageConfig.WriteCodec.ZSTD;
    }

    /** The codec this storage writes new records with. */
    public StorageConfig.WriteCodec writeCodec() {
        return writeCodec;
    }

    /**
     * What the group has counted since it opened: codec 2 frames written, fallbacks to codec 1 or 0 with the first
     * one's cause, frames not smaller than their value, and small frames given to codec 1; and corrupt reads.
     */
    public StorageGroup.Counters counters() {
        return group.counters();
    }

    /**
     * Why a dimension folder cannot hold this storage, or null: it holds cubes or columns in the RegionLib layout of
     * the {@code cubicchunks:cubature} format, which this storage neither reads nor converts. Checked before anything
     * is written.
     */
    @Nullable
    static String oldLayoutRefusal(Path folder) {
        String name = oldLayoutFolder(folder);
        return name == null ? null : "The folder " + folder + " holds cubes or columns in the RegionLib layout (" + name
                + "/) of the cubicchunks:cubature format. The " + FORMAT + " storage does not read or convert that layout, "
                + "and nothing was written.";
    }

    /**
     * The RegionLib folder a dimension folder holds files in, {@code region2d} or {@code region3d}, or null when it
     * holds neither (an empty one is not the old layout; an unreadable one is taken as holding files).
     */
    @Nullable
    public static String oldLayoutFolder(Path folder) {
        for (String name : new String[] {"region2d", "region3d"}) {
            if (holdsFiles(folder.resolve(name))) {
                return name;
            }
        }
        return null;
    }

    private static boolean holdsFiles(Path directory) {
        if (!Files.isDirectory(directory)) {
            return false;
        }
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            return entries.iterator().hasNext();
        } catch (IOException e) {
            return true; // unreadable: refuse rather than guess it is empty
        }
    }

    private static Dictionary dictionary(String name, String sha256) {
        String resource = "/assets/cubicchunks/storage/" + name;
        try (InputStream in = RegionsCubeStorage.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("The Cubature jar has no " + resource);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
            }
            Dictionary dictionary = Dictionary.of(out.toByteArray());
            if (!dictionary.sha256Hex().equals(sha256)) {
                throw new IllegalStateException("The Cubature jar's " + resource + " is damaged: its SHA-256 is "
                        + dictionary.sha256Hex() + ", not " + sha256);
            }
            return dictionary;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read the Cubature jar's " + resource, e);
        }
    }

    Path folder() {
        return folder;
    }

    StorageGroup group() {
        return group;
    }

    // ------------------------------------------------------------------ reads

    @Override
    public boolean columnExists(ChunkPos pos) throws IOException {
        return exists(columns, Key.of(pos.x, pos.z));
    }

    @Override
    public boolean cubeExists(CubePos pos) throws IOException {
        return exists(cubes, Key.of(pos.getX(), pos.getY(), pos.getZ()));
    }

    /** A corrupt record is an entry too: the load that follows reports it. */
    private static boolean exists(Store store, Key key) throws IOException {
        return !(read(store, key) instanceof ReadResult.Absent);
    }

    @Override
    @Nullable
    public NBTTagCompound readColumn(ChunkPos pos) throws IOException {
        return decode(read(columns, Key.of(pos.x, pos.z)), "column " + pos);
    }

    @Override
    @Nullable
    public NBTTagCompound readCube(CubePos pos) throws IOException {
        return decode(read(cubes, Key.of(pos.getX(), pos.getY(), pos.getZ())), "cube " + pos);
    }

    private static ReadResult read(Store store, Key key) throws IOException {
        try {
            return store.read(key);
        } catch (StorageInterruptedException e) {
            throw interrupted("Interrupted reading " + store.name() + " " + key, e);
        }
    }

    @Nullable
    private static NBTTagCompound decode(ReadResult result, String what) throws IOException {
        if (result instanceof ReadResult.Present present) {
            return CompressedStreamTools.read(new DataInputStream(new ByteArrayInputStream(present.value())),
                    NBTSizeTracker.INFINITE);
        }
        if (result instanceof ReadResult.Corrupt corrupt) {
            throw new CorruptEntryException("The saved " + what + " is corrupt (" + corrupt.reason() + ", slot "
                    + corrupt.slot() + " of " + corrupt.file() + "): " + corrupt.detail(), corrupt.reason());
        }
        return null;
    }

    /** A saved entry whose record fails its checks. The read returns nothing rather than an older value. */
    public static final class CorruptEntryException extends IOException {
        private static final long serialVersionUID = 1L;
        private final ReadResult.Reason reason;

        CorruptEntryException(String message, ReadResult.Reason reason) {
            super(message);
            this.reason = reason;
        }

        public ReadResult.Reason reason() {
            return reason;
        }
    }

    // ------------------------------------------------------------------ writes

    /**
     * The region files the group takes no more commits for in this process (OrthLib's {@code deadFiles()}, format
     * section 9.2): failed three times in a row, or refused by recovery, and not taken back since
     * ({@link #reviveFiles}). Read again after each round that failed and after each revive, on the thread that commits;
     * usually empty. A failure the library recognises as lack of space never counts toward the three.
     */
    private volatile Set<Path> deadFiles = java.util.Collections.emptySet();

    @Override
    public boolean writable(ChunkPos pos) {
        Set<Path> dead = deadFiles;
        return dead.isEmpty() || !dead.contains(columns.fileOf(Key.of(pos.x, pos.z)));
    }

    @Override
    public boolean writable(CubePos pos) {
        Set<Path> dead = deadFiles;
        return dead.isEmpty() || !dead.contains(cubes.fileOf(Key.of(pos.getX(), pos.getY(), pos.getZ())));
    }

    @Override
    public boolean allWritable() {
        return deadFiles.isEmpty();
    }

    /** Free space a round waits for beyond its own serialized bytes, once a round has failed for lack of space. */
    static final long SPACE_MARGIN = 16L << 20;
    /** Whether the last round failed for lack of space; written by the committing thread. */
    private volatile boolean diskFull;
    /**
     * Whether the file system reported room for the round when it failed for lack of space: a user or project quota,
     * or a file system out of room for its metadata (btrfs), which free space does not show. A round then waits for a
     * time instead ({@link #BLIND_FULL_MIN_MILLIS}), so that a full disk does not spin rounds.
     */
    private volatile boolean blindFull;
    /** Rounds in a row that failed for lack of space, and when the last did; written by the committing thread. */
    private volatile int fullRounds;
    private volatile long fullAt;
    /** After the n-th such failure in a row, a round waits 30 s doubled n - 1 times, at most 10 min. */
    static final long BLIND_FULL_MIN_MILLIS = 30_000, BLIND_FULL_MAX_MILLIS = 600_000;
    /** The clock of those waits and of the revives, in nanoseconds; tests replace it. */
    java.util.function.LongSupplier nanoTime = System::nanoTime;
    /** The usable bytes of a folder's file system, or -1 when it cannot be read; tests replace it. */
    java.util.function.ToLongFunction<Path> usableSpace = path -> {
        try {
            return Files.getFileStore(path).getUsableSpace();
        } catch (IOException e) {
            return -1;
        }
    };

    /**
     * Pacing only: a failure for lack of space no longer counts toward the three that end a region file (OrthLib's
     * format section 9.2), so this only keeps a full disk from spinning rounds. After a round failed for lack of space,
     * the next waits until its bytes and {@link #SPACE_MARGIN} are free, or, when free space showed room (a quota, or
     * btrfs out of metadata room), for a time.
     */
    @Override
    public String waitForSpace(long rawBytes) {
        if (!diskFull) {
            return null;
        }
        long usable = usableSpace.applyAsLong(folder);
        if (usable < 0) {
            return null; // cannot tell: let the round try
        }
        long needed = rawBytes + SPACE_MARGIN;
        if (usable >= 0 && usable < needed) {
            return "region storage in " + folder + " is out of space: " + (usable >> 20) + " MiB free, a round of "
                    + (rawBytes >> 10) + " KiB waits for " + (needed >> 20) + " MiB";
        }
        if (!blindFull) {
            return null;
        }
        long hold = blindHoldMillis(fullRounds);
        long waited = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(nanoTime.getAsLong() - fullAt);
        return waited >= hold ? null : "region storage in " + folder + " failed for lack of space although its file "
                + "system reports " + (usable < 0 ? "an unknown amount" : (usable >> 20) + " MiB") + " free (a quota, "
                + "or a file system out of room for its metadata); a round waits " + hold / 1000 + " s after such a "
                + "failure, " + (hold - waited + 999) / 1000 + " s more";
    }

    /** How long a round waits after the n-th failure in a row for lack of space that free space did not show. */
    static long blindHoldMillis(int n) {
        return Math.min(BLIND_FULL_MAX_MILLIS, BLIND_FULL_MIN_MILLIS << Math.max(0, Math.min(n - 1, 5)));
    }

    /**
     * The library's verdict that a failure was lack of space: the {@link OutOfSpaceException} in its cause chain, or
     * null. The library knows it in every language it recognises (OrthLib's format section 9.2); the message text
     * decides nothing here. A file's own failure is the exception itself; the round's other files carry it as the cause
     * of their {@code RoundAbortedException}, and a refused round as the cause of its {@code RoundRefusedException}.
     */
    @Nullable
    static OutOfSpaceException outOfSpace(@Nullable Throwable failure) {
        Throwable t = failure;
        for (int depth = 0; t != null && depth < 16; depth++) {
            if (t instanceof OutOfSpaceException e) {
                return e;
            }
            if (t.getCause() == t) {
                break;
            }
            t = t.getCause();
        }
        return null;
    }

    /** The region files that take no more writes in this process, as of the last round that failed or revive. */
    Set<Path> deadFiles() {
        return deadFiles;
    }

    // ------------------------------------------------------------------ reviving dead files

    /**
     * After the n-th revive since the backoff last started over (a round committed with every file that can be taken
     * back taking writes, and none on probation), the next waits 30 s doubled n times, at most 10 min. A
     * newly dead file waits {@link #REVIVE_MIN_MILLIS} before its first.
     */
    static final long REVIVE_MIN_MILLIS = 30_000, REVIVE_MAX_MILLIS = 600_000;
    /** When the dead files are next taken back, in {@link #nanoTime}; written by the committing thread. */
    private volatile long reviveAt;
    /** Revives that took a file back since the backoff last started over. Written by the committing thread. */
    private volatile int revives;
    /**
     * Dead files a revive left dead: recovery refused them (they are corrupt), so they take no more writes until the
     * server restarts, and are not offered again. Written by the committing thread.
     */
    private volatile Set<Path> unrevivable = java.util.Collections.emptySet();

    /**
     * Files on probation: a revive took them back, no round has written them since, and the writer had an entry pending
     * for them when its last round began. While one is left, the backoff does not start over: a round that committed
     * without it says nothing about it. A file with nothing pending leaves without proof ({@link #endIdleProbation}),
     * as no round would write it. Used by the committing thread only.
     */
    private final Set<Path> probation = new java.util.HashSet<>();
    /** Times a round has ended a file; written by the committing thread. */
    private volatile long filesEnded;

    @Override
    public long filesEnded() {
        return filesEnded;
    }

    @Override
    public boolean onProbation() {
        return !probation.isEmpty();
    }

    /**
     * Ends the probation of the files that none of these pending entries belongs to. That does not start the backoff
     * over by itself; the next round that commits does, if no file is left on probation. A file that dies later is
     * treated like any other.
     */
    @Override
    public void endIdleProbation(Iterable<ChunkPos> pendingColumns, Iterable<CubePos> pendingCubes) {
        Set<Path> busy = new java.util.HashSet<>();
        for (ChunkPos pos : pendingColumns) busy.add(columns.fileOf(Key.of(pos.x, pos.z)));
        for (CubePos pos : pendingCubes) busy.add(cubes.fileOf(Key.of(pos.getX(), pos.getY(), pos.getZ())));
        probation.retainAll(busy);
    }

    /** How long the revive after the n-th in a row waits. */
    static long reviveHoldMillis(int n) {
        return Math.min(REVIVE_MAX_MILLIS, REVIVE_MIN_MILLIS << Math.max(0, Math.min(n, 5)));
    }

    /**
     * Takes back the dead files once their time has come ({@code StorageGroup.reviveFiles}). Two causes end a file now
     * that a recognised lack of space does not: a real I/O error, and a lack of space the library cannot recognise (a
     * quota in another language while the free space shows room). Only the second can go away, and nothing here can
     * see when it does: its free space never showed it. So a revive is tried on a timed backoff, 30 s after the file
     * died, then doubling to 10 min while the files keep dying again. A revived file is on probation: one more failure
     * ends it again. One with nothing left to write leaves probation untried ({@link #endIdleProbation}). A round stops
     * at the first file that fails, so each revived file that is still bad costs one aborted round, whose entries stay
     * pending; the writer follows such a round with the next one at once.
     * Afterwards the dead-file set is read again (so a revived column is written with its cubes, and its cubes are no
     * longer released), and its entries flow into the next round.
     *
     * <p>Call it between rounds, on the thread that commits, never while it holds a round.
     *
     * @return whether a file takes writes again
     * @throws InterruptedIOException when interrupted waiting for a round in flight; nothing changed
     */
    @Override
    public boolean reviveFiles() throws IOException {
        Set<Path> dead = deadFiles;
        if (dead.isEmpty()) {
            return false;
        }
        Set<Path> wanted = new LinkedHashSet<>(dead);
        wanted.removeAll(unrevivable);
        if (wanted.isEmpty() || nanoTime.getAsLong() - reviveAt < 0) {
            return false;
        }
        Set<Path> revived;
        try {
            revived = group.reviveFiles(wanted);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            InterruptedIOException error = new InterruptedIOException("Interrupted reviving the region files of " + folder);
            error.initCause(e);
            throw error;
        }
        // A revive that took nothing back does not lengthen the backoff of the next.
        int n = revived.isEmpty() ? revives : ++revives;
        reviveAt = nanoTime.getAsLong() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(reviveHoldMillis(n));
        probation.addAll(revived);
        // cub19 L4: read the set again at once, so that the round after this one writes the revived files.
        deadFiles = java.util.Collections.unmodifiableSet(new java.util.HashSet<>(group.deadFiles()));
        Set<Path> left = new LinkedHashSet<>(wanted);
        left.removeAll(revived);
        if (!left.isEmpty()) {
            Set<Path> refused = new java.util.HashSet<>(unrevivable);
            refused.addAll(left);
            unrevivable = java.util.Collections.unmodifiableSet(refused);
            CubicChunks.LOGGER.error("Region storage in {}: {} cannot be taken back: recovery refused them (they are "
                    + "damaged). They take no more writes until the server restarts, and their cubes and columns stay in "
                    + "memory until then.", folder, left);
        }
        if (!revived.isEmpty()) {
            CubicChunks.LOGGER.warn("Region storage in {}: {} take writes again, on probation: the next round writes "
                    + "their cubes and columns, and one more failure ends them again (revive {} in a row; the next is "
                    + "tried {} s after that)", folder, revived, n, reviveHoldMillis(n) / 1000);
        }
        return !revived.isEmpty();
    }

    @Override
    public long reviveDelayMillis() {
        Set<Path> dead = deadFiles;
        if (dead.isEmpty() || unrevivable.containsAll(dead)) {
            return -1;
        }
        return Math.max(0, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(reviveAt - nanoTime.getAsLong()));
    }

    /**
     * After a round: the group's dead files, as the round left them. All are taken back together: a file that dies
     * while none that can be is waiting is offered after {@link #reviveHoldMillis} of the revives so far, and one that
     * dies while others wait is offered with them, never putting their time off.
     */
    private void deadFilesAfterRound(Set<Path> dead) {
        Set<Path> before = deadFiles;
        if (dead.equals(before)) {
            return;
        }
        Set<Path> died = new LinkedHashSet<>(dead);
        died.removeAll(before);
        died.removeAll(unrevivable);
        boolean waiting = !unrevivable.containsAll(before);
        deadFiles = java.util.Collections.unmodifiableSet(new java.util.HashSet<>(dead));
        if (died.isEmpty()) {
            return;
        }
        probation.removeAll(died);
        filesEnded += died.size();
        long now = nanoTime.getAsLong();
        long at = now + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(reviveHoldMillis(revives));
        if (!waiting || at - reviveAt < 0) {
            reviveAt = at;
        }
        long wait = Math.max(0, java.util.concurrent.TimeUnit.NANOSECONDS.toSeconds(reviveAt - now));
        CubicChunks.LOGGER.error("Region storage in {}: {} take no more writes for now (they failed three times in a "
                + "row for a reason other than a recognised lack of space, or recovery refused them). Their cubes and "
                + "columns stay in memory, readable, and the rest of the dimension is saved; a revive is tried in {} s "
                + "(a file that recovery refuses as damaged stays dead until the server restarts), and the stop lists "
                + "what is still unsaved.", folder, died, wait);
    }

    /**
     * The group's failure counters, for the writer's failure report and its list of what stays unsaved: failures
     * recognised as lack of space, dead files taken back, and the close and compaction failures.
     */
    @Override
    public String failureCounters() {
        StorageGroup.Counters c = group.counters();
        return "storage counters: " + c.outOfSpaceFailures() + " failures for lack of space (they end no file), "
                + c.revivedFiles() + " dead files revived, " + c.closeFailures() + " close failures, "
                + c.compactionFailures() + " compaction failures, " + deadFiles.size() + " files taking no writes";
    }

    /** Whether an aborted round's note is not yet durable, so that every round writes nothing until it is. */
    boolean abortPending() {
        return group.abortPending();
    }

    @Override
    public void writeColumn(ChunkPos pos, NBTTagCompound nbt) throws IOException {
        writeBatch(new NBTBatch(java.util.Collections.singletonMap(pos, nbt), java.util.Collections.emptyMap()));
    }

    @Override
    public void writeCube(CubePos pos, NBTTagCompound nbt) throws IOException {
        writeBatch(new NBTBatch(java.util.Collections.emptyMap(), java.util.Collections.singletonMap(pos, nbt)));
    }

    @Override
    public byte[] serializeValue(NBTTagCompound nbt) throws IOException {
        return serialize(nbt);
    }

    /** The bytes the storage keeps for a value: the NBT compound, serialized and uncompressed. */
    static byte[] serialize(NBTTagCompound nbt) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(8192);
        DataOutputStream out = new DataOutputStream(bytes);
        CompressedStreamTools.write(nbt, out);
        out.flush();
        return bytes.toByteArray();
    }

    /**
     * Writes the batch as one storage round: {@link #writeRound} of its serialized values.
     *
     * @throws RoundWriteException when some entries were not written: their region file failed, or they are over the
     *     size limit. Every other entry is durable.
     * @throws InterruptedIOException when the round was interrupted; see {@link #writeRound}
     */
    @Override
    public void writeBatch(NBTBatch batch) throws IOException {
        long serializeStart = System.nanoTime();
        Map<ChunkPos, byte[]> columnBytes = new LinkedHashMap<>();
        Map<CubePos, byte[]> cubeBytes = new LinkedHashMap<>();
        for (Map.Entry<ChunkPos, NBTTagCompound> e : batch.columns.entrySet()) {
            columnBytes.put(e.getKey(), serialize(e.getValue()));
        }
        for (Map.Entry<CubePos, NBTTagCompound> e : batch.cubes.entrySet()) {
            cubeBytes.put(e.getKey(), serialize(e.getValue()));
        }
        writeRound(columnBytes, cubeBytes, System.nanoTime() - serializeStart);
    }

    /**
     * Writes serialized values ({@link #serialize}) as one storage round. Values the library refuses as over its size
     * limits refuse the whole round before anything is written; the round is then written again at once without them,
     * so that the rest is saved.
     *
     * @param serializeNanos how long serializing them took, for the probe
     * @throws RoundWriteException when entries were not written. When a region file failed, nothing of the round was
     *     written, and every entry is named as failed. Values over the size limit are named as refused; when nothing
     *     failed, every other entry is durable.
     * @throws InterruptedIOException when the thread was interrupted before the round began or committed, and nothing
     *     was written; or a {@link RoundInterruptedException} when an interrupt during the commit aborted the round:
     *     nothing was written, and every entry is named
     */
    @Override
    public void writeRound(Map<ChunkPos, byte[]> columnValues, Map<CubePos, byte[]> cubeValues, long serializeNanos)
            throws IOException {
        Set<ChunkPos> refusedColumns = new LinkedHashSet<>();
        Set<CubePos> refusedCubes = new LinkedHashSet<>();
        Map<ChunkPos, byte[]> columnsLeft = columnValues;
        Map<CubePos, byte[]> cubesLeft = cubeValues;
        Outcome outcome;
        while (true) {
            outcome = commitRound(columnsLeft, cubesLeft, serializeNanos, refusedColumns, refusedCubes);
            if (!outcome.refusedAtCommit) {
                break;
            }
            // The library refused values and wrote nothing. Each pass leaves at least one value out, so this ends.
            columnsLeft = without(columnsLeft, refusedColumns);
            cubesLeft = without(cubesLeft, refusedCubes);
            serializeNanos = 0;
        }
        // A failed round is for lack of space when the library says so, by type (OrthLib's format section 9.2). The
        // file system's free space then only chooses how the next round waits: for the space, or for a time.
        boolean full = outcome.failedFiles > 0 && outcome.outOfSpace != null;
        long usable = -1, needed = SPACE_MARGIN;
        if (full) {
            usable = usableSpace.applyAsLong(folder);
            for (byte[] v : columnValues.values()) needed += v.length;
            for (byte[] v : cubeValues.values()) needed += v.length;
        }
        boolean shortOfSpace = usable >= 0 && usable < needed;
        if (full) {
            fullRounds++;
            fullAt = nanoTime.getAsLong();
            blindFull = !shortOfSpace;
        } else {
            fullRounds = 0;
            blindFull = false;
        }
        if (full != diskFull) {
            diskFull = full;
            if (full && !blindFull) {
                CubicChunks.LOGGER.error("Region storage in {} ran out of space ({}); its rounds wait until {} MiB more "
                        + "than a round's bytes are free. No region file is ended by it.", folder,
                        outcome.outOfSpace.getMessage(), SPACE_MARGIN >> 20);
            }
        }
        if (full && blindFull) {
            CubicChunks.LOGGER.error("Region storage in {} failed for lack of space ({}) although its file system reports "
                    + "{} free: a quota, or a file system out of room for its metadata. Its rounds wait {} s before the "
                    + "next try; no region file is ended by it", folder, outcome.outOfSpace.getMessage(),
                    usable < 0 ? "an unknown amount" : (usable >> 20) + " MiB", blindHoldMillis(fullRounds) / 1000);
        }
        if (outcome.failedColumns.isEmpty() && outcome.failedCubes.isEmpty() && refusedColumns.isEmpty()
                && refusedCubes.isEmpty()) {
            return;
        }
        String message = "Region storage round " + outcome.round + " in " + folder + " did not write "
                + (outcome.failedColumns.size() + outcome.failedCubes.size()) + " entries"
                + (outcome.failedFiles > 0 ? " (it was aborted: " + outcome.failedFiles + " region files failed)" : "")
                + " and refused " + (refusedColumns.size() + refusedCubes.size()) + " over the size limit";
        RoundWriteException partial = new RoundWriteException(message, outcome.firstFailure, outcome.failedColumns,
                outcome.failedCubes, refusedColumns, refusedCubes);
        if (outcome.failedFiles > 0 && outcome.onlyInterrupts) {
            throw new RoundInterruptedException("Interrupted during " + message, partial);
        }
        throw partial;
    }

    private static <K> Map<K, byte[]> without(Map<K, byte[]> values, Set<K> refused) {
        Map<K, byte[]> out = new LinkedHashMap<>(values);
        out.keySet().removeAll(refused);
        return out;
    }

    /**
     * What one library round did. {@code refusedAtCommit}: the library refused values (now in the caller's refused
     * sets) and wrote nothing. Otherwise the failed sets name the entries not written: every entry of the round when a
     * file failed, none when it committed.
     */
    private record Outcome(long round, boolean refusedAtCommit, Set<ChunkPos> failedColumns, Set<CubePos> failedCubes,
            int failedFiles, boolean onlyInterrupts, @Nullable Throwable firstFailure,
            @Nullable OutOfSpaceException outOfSpace) {
    }

    /** One library round of the values; adds the values it refuses to {@code refusedColumns} and {@code refusedCubes}. */
    private Outcome commitRound(Map<ChunkPos, byte[]> columnValues, Map<CubePos, byte[]> cubeValues,
            long serializeNanos, Set<ChunkPos> refusedColumns, Set<CubePos> refusedCubes) throws IOException {
        Set<ChunkPos> failedColumns = new LinkedHashSet<>();
        Set<CubePos> failedCubes = new LinkedHashSet<>();
        if (columnValues.isEmpty() && cubeValues.isEmpty()) {
            return new Outcome(0, false, failedColumns, failedCubes, 0, false, null, null);
        }
        int refusedBefore = refusedColumns.size() + refusedCubes.size();
        List<Object> positions = new ArrayList<>(columnValues.size() + cubeValues.size());
        List<Key> keys = new ArrayList<>(positions.size());
        List<byte[]> values = new ArrayList<>(positions.size());
        long rawBytes = 0;
        for (Map.Entry<ChunkPos, byte[]> e : columnValues.entrySet()) {
            positions.add(e.getKey());
            keys.add(Key.of(e.getKey().x, e.getKey().z));
            values.add(e.getValue());
            rawBytes += e.getValue().length;
        }
        int columnCount = positions.size();
        for (Map.Entry<CubePos, byte[]> e : cubeValues.entrySet()) {
            CubePos p = e.getKey();
            positions.add(p);
            keys.add(Key.of(p.getX(), p.getY(), p.getZ()));
            values.add(e.getValue());
            rawBytes += e.getValue().length;
        }

        Round round;
        try {
            round = group.round();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            InterruptedIOException error = new InterruptedIOException("Interrupted waiting to write region storage");
            error.initCause(e);
            throw error;
        }
        RoundResult result;
        long commitNanos;
        // Rounds of one group run one at a time under its commit permit, which this round holds from here, so the
        // counters' change from here to after the commit is this round's own.
        StorageGroup.Counters before = group.counters();
        StorageGroup.Counters after;
        Map<Key, Object> positionOf = new HashMap<>();
        List<Object> put = new ArrayList<>(positions.size());
        try (Round r = round) {
            for (int i = 0; i < positions.size(); i++) {
                Store store = i < columnCount ? columns : cubes;
                Object pos = positions.get(i);
                try {
                    r.put(store, keys.get(i), values.get(i));
                } catch (RecordTooLargeException tooLarge) {
                    refuse(pos, refusedColumns, refusedCubes, tooLarge.getMessage());
                    continue;
                }
                put.add(pos);
                positionOf.put(keys.get(i), pos);
            }
            if (Thread.currentThread().isInterrupted()) {
                // The library would fail every file of the round at once (its section 9.3); say so as an interrupt.
                throw new InterruptedIOException("Interrupted before region storage round " + r.id() + " in " + folder
                        + " committed; nothing was written");
            }
            long commitStart = System.nanoTime();
            result = r.commit();
            commitNanos = System.nanoTime() - commitStart;
            after = group.counters();
            reportFirstFallback(after);
        }
        if (!result.allCommitted()) {
            deadFilesAfterRound(group.deadFiles());
        } else if (result.rejected().isEmpty()) { // a round with rejected values wrote nothing
            for (int i = 0; !probation.isEmpty() && i < keys.size(); i++) {
                if (positionOf.containsKey(keys.get(i))) probation.remove((i < columnCount ? columns : cubes).fileOf(keys.get(i)));
            }
            // Every file that can be written takes writes, and none is on probation: a file that dies from now on waits
            // the shortest time. Files recovery refused do not count, as they stay dead.
            if (probation.isEmpty() && unrevivable.containsAll(deadFiles)) revives = 0;
        }

        int failedFiles = 0;
        Throwable firstFailure = null;
        boolean onlyInterrupts = true;
        OutOfSpaceException outOfSpace = null;
        for (RoundResult.FileResult file : result.files()) {
            if (file.committed()) {
                continue;
            }
            failedFiles++;
            // Every file's result is looked at: in a round that mixes a lack of space with another failure, the first
            // failure may be the other one (OrthLib PR 20 review, N3).
            if (outOfSpace == null) {
                outOfSpace = outOfSpace(file.failure());
            }
            // The files that failed with the others of an aborted round carry the cause of the first; it decides.
            if (!(file.failure() instanceof RoundAbortedException)) {
                if (firstFailure == null) {
                    firstFailure = file.failure();
                }
                onlyInterrupts &= interruptCaused(file.failure());
            }
        }
        if (firstFailure == null && failedFiles > 0) {
            firstFailure = result.files().stream().filter(f -> !f.committed()).findFirst().get().failure();
            onlyInterrupts = interruptCaused(firstFailure);
        }
        boolean refusedAtCommit = !result.rejected().isEmpty();
        for (RoundResult.Rejected rejected : result.rejected()) {
            Object pos = positionOf.get(rejected.key());
            if (pos != null) {
                refuse(pos, refusedColumns, refusedCubes, rejected.cause().getMessage());
            } else {
                CubicChunks.LOGGER.error("Region storage refused an entry it was not given: {} {}", rejected.store(),
                        rejected.key());
            }
        }
        if (refusedAtCommit && refusedColumns.size() + refusedCubes.size() == refusedBefore) {
            // Nothing new was refused (the library named keys this round did not hold): treat it as a failure.
            refusedAtCommit = false;
        }
        if (failedFiles > 0 && !refusedAtCommit) {
            // Format 1.1: a round commits in every file or in none, so every entry put in it was not written.
            for (Object pos : put) {
                if (pos instanceof ChunkPos c) {
                    failedColumns.add(c);
                } else {
                    failedCubes.add((CubePos) pos);
                }
            }
        }
        Probe installed = roundProbe;
        if (installed != null) {
            try {
                installed.round(folder, new RoundReport(round.id(), columnCount, positions.size() - columnCount,
                        result.files().size(), failedFiles, refusedColumns.size() + refusedCubes.size() - refusedBefore,
                        rawBytes, serializeNanos, commitNanos, writeCodec == StorageConfig.WriteCodec.ZSTD,
                        after.zstdFrames() - before.zstdFrames(), after.zstdFallbacks() - before.zstdFallbacks(),
                        after.zstdNotSmaller() - before.zstdNotSmaller(),
                        after.zstdSmallFramesToCodec1() - before.zstdSmallFramesToCodec1(),
                        after.firstZstdFallback(), after.abortedRounds() - before.abortedRounds(),
                        after.pendingAborts() - before.pendingAborts(), group.abortPending(), deadFiles.size(),
                        after.outOfSpaceFailures() - before.outOfSpaceFailures(), after.revivedFiles()));
            } catch (RuntimeException probeFailure) {
                // The round is committed; a failing probe must not make the writer keep and rewrite it.
                CubicChunks.LOGGER.error("Region storage probe failed after round " + round.id(), probeFailure);
            }
        }
        return new Outcome(round.id(), refusedAtCommit, failedColumns, failedCubes, failedFiles, onlyInterrupts,
                firstFailure, outOfSpace);
    }

    /**
     * Logs the group's first codec 2 fallback once, with its cause: a frame that failed its decode check or an encoder
     * that threw. The value was written as codec 1 or 0, so nothing is lost, but it should never happen.
     */
    private void reportFirstFallback(StorageGroup.Counters after) {
        if (fallbackLogged || after.zstdFallbacks() == 0) {
            return;
        }
        fallbackLogged = true;
        CubicChunks.LOGGER.warn("Region storage in {}: {} value(s) fell back from codec 2 to codec 1 or 0 since the storage "
                + "opened, nothing was lost. First cause: {}", folder, after.zstdFallbacks(), after.firstZstdFallback());
    }

    /** Whether a file failed because its thread was interrupted, not because of the disk (format section 9.3). */
    static boolean interruptCaused(@Nullable Throwable failure) {
        for (Throwable c = failure; c != null; c = c.getCause() == c ? null : c.getCause()) {
            if (c instanceof java.nio.channels.ClosedByInterruptException || c instanceof InterruptedException
                    || c instanceof InterruptedIOException || c instanceof StorageInterruptedException) {
                return true;
            }
        }
        return false;
    }

    private static void refuse(Object pos, Set<ChunkPos> columns, Set<CubePos> cubes, String why) {
        if (pos instanceof ChunkPos c) {
            columns.add(c);
        } else {
            cubes.add((CubePos) pos);
        }
        CubicChunks.LOGGER.error("Cubature cannot save the {} at {}: {}. It stays in memory, and is lost when the "
                + "server stops unless it becomes smaller.", pos instanceof ChunkPos ? "column" : "cube", pos, why);
    }

    // ------------------------------------------------------------------ enumeration

    @Override
    public void forEachColumn(Consumer<ChunkPos> callback) throws IOException {
        for (int[] region : regions(folder.resolve(COLUMNS), COLUMN_FILE)) {
            for (int x = 0; x < 32; x++) {
                for (int z = 0; z < 32; z++) {
                    int cx = (region[0] << 5) | x, cz = (region[1] << 5) | z;
                    if (exists(columns, Key.of(cx, cz))) {
                        callback.accept(new ChunkPos(cx, cz));
                    }
                }
            }
        }
    }

    @Override
    public void forEachCube(Consumer<CubePos> callback) throws IOException {
        for (int[] region : regions(folder.resolve(CUBES), CUBE_FILE)) {
            for (int x = 0; x < 16; x++) {
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        int cx = (region[0] << 4) | x, cy = (region[1] << 4) | y, cz = (region[2] << 4) | z;
                        if (exists(cubes, Key.of(cx, cy, cz))) {
                            callback.accept(new CubePos(cx, cy, cz));
                        }
                    }
                }
            }
        }
    }

    /** The region coordinates of a store's files; other files in its folder are ignored, as the format says. */
    private static List<int[]> regions(Path directory, Pattern names) throws IOException {
        List<int[]> out = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (Path p : entries) {
                Matcher m = names.matcher(p.getFileName().toString());
                if (!m.matches()) {
                    continue;
                }
                int[] r = new int[m.groupCount()];
                try {
                    for (int i = 0; i < r.length; i++) {
                        r[i] = Integer.parseInt(m.group(i + 1));
                    }
                } catch (NumberFormatException e) {
                    continue;
                }
                out.add(r);
            }
        } catch (NoSuchFileException e) {
            return out;
        }
        return out;
    }

    // ------------------------------------------------------------------ lifecycle

    /** Nothing is buffered here: every round is durable when {@link #writeBatch} returns. */
    @Override
    public void flush() {
    }

    /**
     * Waits for a round in progress, then releases every file and the process lock, and logs what the group wrote as
     * codec 2. Repeating it does nothing.
     */
    @Override
    public void close() {
        group.close();
        if (!closeLogged.compareAndSet(false, true)) {
            return;
        }
        StorageGroup.Counters c = group.counters();
        if (c.outOfSpaceFailures() + c.revivedFiles() + c.closeFailures() + c.compactionFailures() > 0) {
            CubicChunks.LOGGER.warn("Region storage in {} closed with {}", folder, failureCounters());
        }
        if (c.zstdFrames() + c.zstdFallbacks() + c.zstdNotSmaller() + c.zstdSmallFramesToCodec1() > 0) {
            CubicChunks.LOGGER.info("Region storage in {} closed: {} codec 2 frames, {} fallbacks, {} not smaller, {} small "
                            + "frames to codec 1{}", folder, c.zstdFrames(), c.zstdFallbacks(), c.zstdNotSmaller(),
                    c.zstdSmallFramesToCodec1(), c.firstZstdFallback() == null ? "" : "; first fallback: "
                            + c.firstZstdFallback());
        }
    }

    private static InterruptedIOException interrupted(String message, StorageInterruptedException cause) {
        InterruptedIOException error = new InterruptedIOException(message);
        error.initCause(cause);
        return error;
    }
}
