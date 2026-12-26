package io.github.opencubicchunks.cubicchunks.lab;

import dev.orthlib.storage.io.IoFile;
import dev.orthlib.storage.io.StorageIo;
import io.github.opencubicchunks.cubicchunks.core.server.chunkio.RegionsCubeStorage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;

/**
 * The lab's view of the cubature:regions storage through its Probe hook, with no mixin: every file operation as a
 * trace span, faults at the storage's write, force and sync boundaries, and each round's phases and counts.
 *
 * <p>Span names: {@code regionsRecordWrite} (a run of records, and the pages after them), {@code regionsPageWrite}
 * (pages alone), {@code regionsRootWrite}, {@code regionsRegionWrite} (other region writes, such as a new file's root
 * slots),
 * {@code regionsManifestWrite}, {@code regionsDictionaryWrite}, {@code regionsCommitForce} (a region file's force in
 * a round, run in parallel across files), {@code regionsManifestForce}, {@code regionsDictionaryForce},
 * {@code regionsRead}, {@code regionsOpen}, {@code regionsDirectorySync}, {@code regionsCreateDirectory},
 * {@code regionsTruncate}; per round {@code regionsSerialize} and {@code regionsCommit}. Counters: {@code regionsRounds},
 * {@code regionsRoundFiles}, {@code regionsRoundEntries}, {@code regionsFailedFiles}, {@code regionsRefused},
 * {@code regionsRawBytes}, {@code regionsRecordsWritten}, {@code regionsPagesWritten}; format 1.1's
 * {@code regionsAbortedRounds}, {@code regionsPendingAborts} (abort notes that failed to become durable),
 * {@code regionsRoundsWithAbortPending}, {@code regionsDeadFilesMaximum}, {@code regionsOutOfSpaceFailures} (failures
 * the library recognised as lack of space, which end no file) and {@code regionsRevivedFiles} (dead files taken back
 * since the storage opened, the largest seen); and the maxima
 * {@code regionsRoundFilesMaximum}, {@code regionsRoundEntriesMaximum}, {@code regionsRoundRawBytesMaximum} (the most
 * serialized NBT one round held, which {@code storageRoundMegabytes} bounds). Codec 2 ({@code storageCodec}):
 * {@code regionsCodec2Frames}, {@code regionsCodec2Fallbacks} (frames that failed and were written as codec 1 or 0; it
 * should stay 0), {@code regionsCodec2NotSmaller}, {@code regionsCodec2SmallFrames} (small frames given to codec 1), and
 * the notes {@code regionsWriteCodec} ({@code codec1} or {@code codec2}) and {@code regionsCodec2FirstFallback} (the
 * first fallback's cause, only when one happened).
 *
 * <p>Fault kinds, armed per thread by {@link LabStorageFaults#arm} and only in a registered fixture directory:
 * {@code record-before}, {@code disk-full} (English ENOSPC, which the library recognises as lack of space),
 * {@code disk-full-unrecognised} (a German quota text, which it does not while free space shows room),
 * {@code record-partial}, {@code page-partial}, {@code root-partial},
 * {@code rootWrite}, {@code commitForce}, {@code manifestForce}, {@code directorySync}; each also as {@code pause-*}. The
 * manifest is written only when the group reserves a block of epochs, not every round.
 *
 * <p>It also keeps, per storage folder, the region files the storage opened ({@link #regionFiles}), for the two-world
 * fixture's check that retiring one world closes its files and leaves the other world's open.
 */
public final class LabRegionsProbe implements RegionsCubeStorage.Probe {
    private static final int RECORD = magic("OSRC"), PAGE = magic("OSIX"), ROOT = magic("OSRT");

    private static int magic(String text) {
        byte[] b = text.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        return (b[0] & 0xff) | (b[1] & 0xff) << 8 | (b[2] & 0xff) << 16 | (b[3] & 0xff) << 24;
    }

    /** Installs the probe when storage diagnostics are on; before any world opens its storage. */
    public static void install() {
        if (Boolean.getBoolean("cubiclab.storageDiagnostics")) RegionsCubeStorage.setProbe(new LabRegionsProbe());
    }

    private static final java.util.Map<Path, java.util.List<IoFile>> REGION_FILES = new java.util.concurrent.ConcurrentHashMap<>();

    @Override public StorageIo io(Path folder, StorageIo io) { return new Io(io, folder.toAbsolutePath().normalize()); }

    /** The region files the storage in {@code folder} opened since the probe was installed, open or since closed. */
    public static java.util.List<IoFile> regionFiles(Path folder) {
        java.util.List<IoFile> files = REGION_FILES.get(folder.toAbsolutePath().normalize());
        if (files == null) return java.util.Collections.emptyList();
        synchronized (files) { return new java.util.ArrayList<>(files); }
    }

    @Override public void round(Path folder, RegionsCubeStorage.RoundReport r) {
        long commitEnd = System.nanoTime(), commitStart = commitEnd - r.commitNanos();
        LabStorageTrace.span("regionsCommit", folder, commitStart, commitEnd, r.failedFiles() == 0, r.rawBytes());
        LabStorageTrace.span("regionsSerialize", folder, commitStart - r.serializeNanos(), commitStart, true, r.rawBytes());
        LabStorageTrace.count("regionsRounds", 1);
        LabStorageTrace.count("regionsRoundFiles", r.files());
        LabStorageTrace.count("regionsRoundEntries", r.columns() + r.cubes());
        LabStorageTrace.count("regionsFailedFiles", r.failedFiles());
        LabStorageTrace.count("regionsRefused", r.refused());
        LabStorageTrace.count("regionsRawBytes", r.rawBytes());
        LabStorageTrace.maximum("regionsRoundFilesMaximum", r.files());
        LabStorageTrace.maximum("regionsRoundEntriesMaximum", r.columns() + r.cubes());
        LabStorageTrace.maximum("regionsRoundRawBytesMaximum", r.rawBytes());
        LabStorageTrace.note("regionsWriteCodec", r.codec2() ? "codec2" : "codec1");
        LabStorageTrace.count("regionsCodec2Frames", r.codec2Frames());
        LabStorageTrace.count("regionsCodec2Fallbacks", r.codec2Fallbacks());
        LabStorageTrace.count("regionsCodec2NotSmaller", r.codec2NotSmaller());
        LabStorageTrace.count("regionsCodec2SmallFrames", r.codec2SmallFrames());
        LabStorageTrace.count("regionsAbortedRounds", r.abortedRounds());
        LabStorageTrace.count("regionsPendingAborts", r.pendingAborts());
        LabStorageTrace.maximum("regionsDeadFilesMaximum", r.deadFiles());
        LabStorageTrace.count("regionsOutOfSpaceFailures", r.outOfSpaceFailures());
        LabStorageTrace.maximum("regionsRevivedFiles", r.revivedFiles());
        if (r.abortPending()) LabStorageTrace.count("regionsRoundsWithAbortPending", 1);
        if (r.codec2Fallbacks() > 0 && r.firstCodec2Fallback() != null) {
            LabStorageTrace.note("regionsCodec2FirstFallback", r.firstCodec2Fallback());
        }
    }

    /** What a file is to the storage, from its name. */
    enum Role { REGION, MANIFEST, DICTIONARY, OTHER }

    static Role role(Path path) {
        String name = path.getFileName().toString();
        if (name.endsWith(".region")) return Role.REGION;
        if (name.equals("regions.manifest")) return Role.MANIFEST;
        if (name.endsWith(".dict")) return Role.DICTIONARY;
        return Role.OTHER;
    }

    /**
     * The structures a region write holds, as {offset, magic} pairs in order. Records and pages placed next to each
     * other go out as one write, each at a unit (64-byte) boundary: a record is its 32-byte header and payload,
     * padded; a page is 800 bytes in 13 units.
     */
    static java.util.List<int[]> structures(ByteBuffer src) {
        ByteBuffer b = src.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int base = b.position(), end = b.limit();
        java.util.List<int[]> out = new java.util.ArrayList<>();
        for (int at = 0; base + at + 4 <= end; ) {
            int magic = b.getInt(base + at);
            int length;
            if (magic == RECORD && base + at + 12 <= end) length = 32 + b.getInt(base + at + 8);
            else if (magic == PAGE) length = 800;
            else if (magic == ROOT && at == 0) { out.add(new int[] {0, ROOT}); break; }
            else break;
            out.add(new int[] {at, magic});
            if (length <= 0) break;
            at += (length + 63) & ~63;
        }
        return out;
    }

    /** The span and fault kind of a write: a region write holding a record is a record write, else a page or root write. */
    static String writeKind(Role role, java.util.List<int[]> structures) {
        switch (role) {
            case MANIFEST: return "manifestWrite";
            case DICTIONARY: return "dictionaryWrite";
            case REGION:
                boolean page = false;
                for (int[] s : structures) {
                    if (s[1] == RECORD) return "recordWrite";
                    if (s[1] == ROOT) return "rootWrite";
                    page |= s[1] == PAGE;
                }
                return page ? "pageWrite" : "regionWrite";
            default: return "otherWrite";
        }
    }

    /** Where a partial write of this kind stops: 3 bytes into the first structure of the kind, or -1. */
    static int partialEnd(String fault, java.util.List<int[]> structures) {
        int wanted = fault.equals("record-partial") ? RECORD : fault.equals("page-partial") ? PAGE : ROOT;
        for (int[] s : structures) if (s[1] == wanted) return s[0] + 3;
        return -1;
    }

    private static String span(String kind) {
        return "regions" + Character.toUpperCase(kind.charAt(0)) + kind.substring(1);
    }

    private static final class Io implements StorageIo {
        private final StorageIo io;
        private final Path folder;
        Io(StorageIo io, Path folder) { this.io = io; this.folder = folder; }

        @Override public IoFile open(Path path, OpenMode mode) throws IOException {
            Path file = path.toAbsolutePath().normalize();
            LabStorageTrace.Token t = LabStorageTrace.begin("regionsOpen", file); boolean ok = false;
            try {
                File opened = new File(io.open(path, mode), file);
                if (opened.role == Role.REGION) {
                    java.util.List<IoFile> files = REGION_FILES.computeIfAbsent(folder, k -> new java.util.ArrayList<>());
                    synchronized (files) { files.removeIf(f -> !f.isOpen()); files.add(opened); }
                }
                ok = true; return opened;
            }
            finally { LabStorageTrace.end(t, ok, 0); }
        }

        @Override public boolean exists(Path path) throws IOException { return io.exists(path); }
        /** Passed through, so that the library's free-space rule for lack of space sees the real file system. */
        @Override public long usableSpace(Path path) throws IOException { return io.usableSpace(path); }
        @Override public boolean isDirectory(Path path) throws IOException { return io.isDirectory(path); }
        // The library lists the store folders after an unclean stop (its section 6.4.6); a seam that cannot list refuses that open.
        @Override public java.util.List<String> list(Path directory) throws IOException { return io.list(directory); }

        @Override public boolean createDirectory(Path directory) throws IOException {
            LabStorageTrace.Token t = LabStorageTrace.begin("regionsCreateDirectory", directory); boolean ok = false;
            try { boolean created = io.createDirectory(directory); ok = true; return created; }
            finally { LabStorageTrace.end(t, ok, 0); }
        }

        @Override public void syncDirectory(Path directory) throws IOException {
            LabStorageTrace.Token t = LabStorageTrace.begin("regionsDirectorySync", directory); boolean ok = false;
            try { LabStorageFaults.beforePath(directory, "directorySync"); io.syncDirectory(directory); ok = true; }
            finally { LabStorageTrace.end(t, ok, 0); }
        }
    }

    private static final class File implements IoFile {
        private final IoFile file;
        private final Path path;
        private final Role role;

        File(IoFile file, Path path) {
            this.file = file; this.path = path; this.role = role(path);
            LabStorageFaults.register(this, path);
        }

        @Override public int read(ByteBuffer dst, long position) throws IOException {
            LabStorageTrace.Token t = LabStorageTrace.begin("regionsRead", this); boolean ok = false; int n = 0;
            try { n = file.read(dst, position); ok = true; return n; }
            finally { LabStorageTrace.end(t, ok, Math.max(0, n)); }
        }

        @Override public int write(ByteBuffer src, long position) throws IOException {
            java.util.List<int[]> structures = role == Role.REGION ? structures(src) : java.util.Collections.emptyList();
            String kind = writeKind(role, structures);
            LabStorageTrace.Token t = LabStorageTrace.begin(span(kind), this); boolean ok = false; long bytes = src.remaining();
            try {
                count(structures);
                if (kind.equals("recordWrite")) {
                    LabStorageFaults.beforePath(path, "record-before");
                    if (LabStorageFaults.claim(path, "disk-full")) throw new IOException("No space left on device (lab injected disk-full at " + path + ")");
                    // A quota's EDQUOT in German, which the library cannot recognise while free space shows room: it
                    // counts toward ending the file, as an unrecognised lack of space does.
                    if (LabStorageFaults.claim(path, "disk-full-unrecognised")) throw new IOException("Der zugewiesene Plattenplatz (Quota) ist überschritten (lab injected disk-full-unrecognised at " + path + ")");
                }
                LabStorageFaults.beforePath(path, kind);
                for (String fault : new String[] {"record-partial", "page-partial", "root-partial"}) {
                    int stop = partialEnd(fault, structures);
                    if (stop < 0 || !LabStorageFaults.claim(path, fault)) continue;
                    ByteBuffer part = src.duplicate(); part.limit(part.position() + Math.min(stop, part.remaining()));
                    long at = position;
                    while (part.hasRemaining()) at += file.write(part, at);
                    throw new IOException("Lab partial " + fault.substring(0, fault.indexOf('-')) + " write at " + path);
                }
                int n = file.write(src, position); ok = true; return n;
            } finally { LabStorageTrace.end(t, ok, bytes); }
        }

        private void count(java.util.List<int[]> structures) {
            long records = 0, pages = 0;
            for (int[] s : structures) { if (s[1] == RECORD) records++; else if (s[1] == PAGE) pages++; }
            if (records > 0) LabStorageTrace.count("regionsRecordsWritten", records);
            if (pages > 0) LabStorageTrace.count("regionsPagesWritten", pages);
        }

        @Override public void force() throws IOException {
            String kind = role == Role.REGION ? "commitForce" : role == Role.MANIFEST ? "manifestForce"
                    : role == Role.DICTIONARY ? "dictionaryForce" : "otherForce";
            LabStorageTrace.Token t = LabStorageTrace.begin(span(kind), this); boolean ok = false;
            try { LabStorageFaults.beforePath(path, kind); file.force(); ok = true; }
            finally { LabStorageTrace.end(t, ok, 0); }
        }

        @Override public void truncate(long size) throws IOException {
            LabStorageTrace.Token t = LabStorageTrace.begin("regionsTruncate", this); boolean ok = false;
            try { file.truncate(size); ok = true; } finally { LabStorageTrace.end(t, ok, 0); }
        }

        @Override public long size() throws IOException { return file.size(); }
        @Override public boolean tryLock(boolean shared) throws IOException { return file.tryLock(shared); }
        @Override public boolean isOpen() { return file.isOpen(); }
        @Override public void close() throws IOException { file.close(); }
    }
}
