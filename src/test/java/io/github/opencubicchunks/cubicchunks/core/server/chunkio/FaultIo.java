package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import dev.orthlib.storage.io.FileChannelIo;
import dev.orthlib.storage.io.IoFile;
import dev.orthlib.storage.io.StorageIo;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/** The default I/O seam, with failures planted on the writes or forces of chosen files, and forces counted. */
class FaultIo implements StorageIo {
    private final StorageIo io = FileChannelIo.instance();
    /** Files whose next forces fail, and how many more times. */
    final Map<Path, AtomicInteger> failForces = new ConcurrentHashMap<>();
    /** Writes to files that match fail, with the message a full disk gives, until this is null. */
    volatile Predicate<Path> failWrites;
    /** Writes to files that match fail as an interrupted channel does, until this is null. */
    volatile Predicate<Path> interruptWrites;
    final Map<Path, AtomicInteger> forces = new ConcurrentHashMap<>();
    /** What {@link #usableSpace} reports for every folder: -1, the seam's default, says it cannot tell. */
    volatile long usable = -1;
    /** Runs before every write, with the file, the bytes and their position, until this is null. */
    volatile WriteHook beforeWrite;

    interface WriteHook {
        void write(Path file, ByteBuffer src, long position) throws IOException;
    }

    void failForce(Path file, int times) {
        failForces.put(file.toAbsolutePath().normalize(), new AtomicInteger(times));
    }

    int forcesOf(Path file) {
        AtomicInteger n = forces.get(file.toAbsolutePath().normalize());
        return n == null ? 0 : n.get();
    }

    @Override
    public IoFile open(Path path, OpenMode mode) throws IOException {
        IoFile file = io.open(path, mode);
        Path key = path.toAbsolutePath().normalize();
        return new IoFile() {
            @Override public int read(ByteBuffer dst, long position) throws IOException { return file.read(dst, position); }

            @Override public int write(ByteBuffer src, long position) throws IOException {
                WriteHook hook = beforeWrite;
                if (hook != null) hook.write(key, src.duplicate(), position);
                Predicate<Path> fail = failWrites;
                if (fail != null && fail.test(key)) throw new IOException("No space left on device (planted)");
                Predicate<Path> interrupt = interruptWrites;
                if (interrupt != null && interrupt.test(key)) throw new java.nio.channels.ClosedByInterruptException();
                return file.write(src, position);
            }

            @Override public void force() throws IOException {
                AtomicInteger left = failForces.get(key);
                if (left != null && left.getAndDecrement() > 0) throw new IOException("Input/output error (planted force)");
                forces.computeIfAbsent(key, k -> new AtomicInteger()).incrementAndGet();
                file.force();
            }

            @Override public void truncate(long size) throws IOException { file.truncate(size); }
            @Override public long size() throws IOException { return file.size(); }
            @Override public boolean tryLock(boolean shared) throws IOException { return file.tryLock(shared); }
            @Override public boolean isOpen() { return file.isOpen(); }
            @Override public void close() throws IOException { file.close(); }
        };
    }

    @Override public long usableSpace(Path path) { return usable; }
    @Override public boolean exists(Path path) throws IOException { return io.exists(path); }
    @Override public boolean isDirectory(Path path) throws IOException { return io.isDirectory(path); }
    @Override public boolean createDirectory(Path directory) throws IOException { return io.createDirectory(directory); }
    @Override public void syncDirectory(Path directory) throws IOException { io.syncDirectory(directory); }
    @Override public java.util.List<String> list(Path directory) throws IOException { return io.list(directory); }
}
