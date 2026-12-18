package io.github.opencubicchunks.cubicchunks.core.server.delivery;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.worldgen.CubePrimer;
import io.github.opencubicchunks.cubicchunks.api.worldgen.ICubeGenerator;
import io.github.opencubicchunks.cubicchunks.api.worldgen.ICubeGenerator.GeneratorReadyState;
import io.github.opencubicchunks.cubicchunks.api.worldgen.IRetainedColumnPreparation;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import net.minecraft.util.math.ChunkPos;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.UUID;

import javax.annotation.Nullable;

/**
 * Off-thread cube generation and column preparation for a generator that declares
 * {@link ICubeGenerator#supportsConcurrentCubeGeneration()} (pure and thread-safe). Only polls that
 * ask to schedule (delivery requests and arrivals) hand work to the workers; every other request
 * generates synchronously as before.
 */
public final class ConcurrentGeneration {
    public enum ArrivalState { PENDING, READY, FAILED }

    public record ArrivalStatus(ArrivalState state, String detail) { }

    private final ICubeGenerator generator;
    @Nullable private static ThreadPoolExecutor shared;

    private final ThreadPoolExecutor workers;
    private final GenerationQueue<CubePos, CubePrimer> cubes;
    private final GenerationQueue<ChunkPos, Boolean> columns;
    @Nullable private final ArrivalColumnPreparation arrivals;
    private final AtomicBoolean reported = new AtomicBoolean();

    private ConcurrentGeneration(ICubeGenerator generator, ThreadPoolExecutor workers, int capacity) {
        this.generator = generator;
        this.workers = workers;
        this.cubes = new GenerationQueue<>(workers,
                pos -> generator.tryGenerateCube(pos.getX(), pos.getY(), pos.getZ(), new CubePrimer(), true).orElse(null),
                this::report, capacity);
        this.columns = new GenerationQueue<>(workers, pos -> {
            generator.prepareColumn(pos.x, pos.z);
            return Boolean.TRUE;
        }, this::report, capacity);
        this.arrivals = generator instanceof IRetainedColumnPreparation retained
                ? new ArrivalColumnPreparation(workers, retained, capacity) : null;
    }

    /**
     * Null unless the generator declares concurrent generation and the worker count is not zero. Every world's
     * generation runs on the server's one set of workers, their count the generation share of the worker budget.
     */
    @Nullable
    public static ConcurrentGeneration create(ICubeGenerator generator, String world) {
        if (!generator.supportsConcurrentCubeGeneration()) return null;
        ThreadPoolExecutor workers = workers();
        if (workers == null) return null;
        CubicChunks.LOGGER.info("Cubature concurrent generation for {}: on the server's {} workers, {} queued per kind",
                world, workers.getCorePoolSize(), CubicChunksConfig.concurrentGenerationQueue);
        return new ConcurrentGeneration(generator, workers, CubicChunksConfig.concurrentGenerationQueue);
    }

    /** The server's generation workers, made on first use; null when the generation share is zero. */
    @Nullable
    static synchronized ThreadPoolExecutor workers() {
        int threads = ServerWorkBudget.current().generation();
        if (threads <= 0) return null;
        if (shared == null || shared.isShutdown()) {
            AtomicInteger counter = new AtomicInteger();
            ThreadPoolExecutor workers = new ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS,
                    new LinkedBlockingQueue<>(), task -> {
                        Thread thread = new Thread(task, "Cubature Generation #" + counter.incrementAndGet());
                        thread.setDaemon(true);
                        thread.setPriority(Thread.NORM_PRIORITY - 1);
                        return thread;
                    });
            workers.allowCoreThreadTimeOut(true);
            shared = workers;
        }
        return shared;
    }

    /** Server stopped: every world has closed its generation; the workers stop, and the next server makes its own. */
    public static synchronized void serverStopped() {
        if (shared != null) {
            shared.shutdownNow();
            shared = null;
        }
    }

    public boolean saturated() { return cubes.saturated() || columns.saturated(); }

    /** Whether held arrivals can retain their immutable column data independently of memo eviction. */
    public boolean retainsArrivalColumns() { return arrivals != null; }

    public void retainArrivalColumn(UUID owner, int columnX, int columnZ) {
        if (arrivals != null) arrivals.retain(owner, columnX, columnZ);
    }

    public void releaseArrivalColumn(UUID owner) {
        if (arrivals != null) arrivals.release(owner);
    }

    /** Arrival-only outcomes do not spend retained successes or retry retained failures. */
    public ArrivalStatus arrivalStatus(int columnX, int columnZ) {
        if (arrivals != null) {
            ArrivalColumnPreparation.Status status = arrivals.status(columnX, columnZ);
            ArrivalState state = switch (status.state()) {
                case READY -> ArrivalState.READY;
                case PENDING -> ArrivalState.PENDING;
                case FAILED -> ArrivalState.FAILED;
            };
            return new ArrivalStatus(state, status.detail());
        }
        GeneratorReadyState state = pollColumn(columnX, columnZ, true);
        return new ArrivalStatus(switch (state) {
            case READY -> ArrivalState.READY;
            case WAITING -> ArrivalState.PENDING;
            case FAIL -> ArrivalState.FAILED;
        }, "generator or generation worker column preparation");
    }

    /**
     * With {@code schedule}, hands the column to the workers if they do not hold it yet and reports
     * WAITING until they have prepared it; without, READY unless they are preparing it now. On READY
     * a prepared column is warm in the generator's own cache, and its marker is spent.
     */
    public GeneratorReadyState pollColumn(int columnX, int columnZ, boolean schedule) {
        GeneratorReadyState own = generator.pollAsyncColumnGenerator(columnX, columnZ);
        if (own != GeneratorReadyState.READY) return own;
        ChunkPos pos = new ChunkPos(columnX, columnZ);
        if (columns.poll(pos, schedule) != GenerationQueue.State.READY) return GeneratorReadyState.WAITING;
        columns.take(pos);
        return GeneratorReadyState.READY;
    }

    /** As {@link #pollColumn}; on READY the caller takes the result with {@link #takeCube}, or generates now. */
    public GeneratorReadyState pollCube(int cubeX, int cubeY, int cubeZ, boolean schedule) {
        GeneratorReadyState own = generator.pollAsyncCubeGenerator(cubeX, cubeY, cubeZ);
        if (own != GeneratorReadyState.READY) return own;
        return cubes.poll(new CubePos(cubeX, cubeY, cubeZ), schedule) == GenerationQueue.State.READY
                ? GeneratorReadyState.READY : GeneratorReadyState.WAITING;
    }

    /** The cube generated off-thread, or null when the caller must generate it now. */
    @Nullable
    public CubePrimer takeCube(int cubeX, int cubeY, int cubeZ) {
        return cubes.take(new CubePos(cubeX, cubeY, cubeZ));
    }

    /** Retires obsolete cube output without waiting for or interrupting generation workers. */
    public void retireCube(int cubeX, int cubeY, int cubeZ) {
        cubes.retire(new CubePos(cubeX, cubeY, cubeZ));
    }

    /**
     * Drops this world's queued and finished work; the shared workers stay for other worlds. Work a worker has
     * started finishes and is discarded.
     */
    public void close() {
        if (arrivals != null) arrivals.close();
        cubes.close();
        columns.close();
    }

    private void report(Throwable failure) {
        if (reported.compareAndSet(false, true))
            CubicChunks.LOGGER.warn("Cubature concurrent generation failed", failure);
    }
}
