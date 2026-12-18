package io.github.opencubicchunks.cubicchunks.core.server.delivery;

import com.sun.management.HotSpotDiagnosticMXBean;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;

import java.lang.management.ManagementFactory;

import javax.annotation.Nullable;

/**
 * The one budget of worker threads every Cubature pool of a server is sized from: the processors, less the server
 * thread, the collector's concurrent threads and, on an integrated server, the client's thread and its work pools.
 * Each pool takes a fixed share of it, and every dimension shares the same pools, so a server with more dimensions
 * runs no more threads. The shares:
 * <ul>
 *     <li>generation workers, half the budget ({@code concurrentGenerationThreads} sets them instead);</li>
 *     <li>the build pool's target, a quarter ({@code generatorBuildThreads} sets it instead);</li>
 *     <li>storage compression, the whole budget, at most four: it works in bursts, while a batch write waits on it,
 *     and a smaller share slows an explicit save;</li>
 *     <li>cube reads, a quarter, of which only one runs per 50 players.</li>
 * </ul>
 * Each share is at least one thread, so on a host with very few processors the shares add up to more than the
 * budget, and so does compression's on a host of fewer than about 24. Saving has its own share and never waits on
 * generation's.
 */
public final class ServerWorkBudget {

    /** The budget and each pool's share of it. */
    public record Shares(int total, int processors, int collector, int client, int generation, int build,
                         int compression, int reads) {

        String describe() {
            return total + " threads (" + processors + " processors, less the server thread, " + collector
                    + " collector threads" + (client > 0 ? " and " + client + " for the client" : "") + "): generation "
                    + generation + ", build " + build + ", compression " + compression + ", cube reads up to " + reads;
        }
    }

    @Nullable private static volatile Shares current;

    private ServerWorkBudget() {
    }

    /** Sizes the budget for a starting server and reports it. {@code client}: the threads its client works on. */
    public static Shares serverStarting(int client) {
        Shares shares = shares(Runtime.getRuntime().availableProcessors(), collectorThreads(), client,
                CubicChunksConfig.serverWorkerThreads, CubicChunksConfig.concurrentGenerationThreads,
                CubicChunksConfig.generatorBuildThreads);
        current = shares;
        CubicChunks.LOGGER.info("Cubature worker budget: {}", shares.describe());
        return shares;
    }

    /** The budget of the running server, or the one a dedicated server would have before any starts. */
    public static Shares current() {
        Shares shares = current;
        if (shares != null) return shares;
        return shares(Runtime.getRuntime().availableProcessors(), collectorThreads(), 0,
                CubicChunksConfig.serverWorkerThreads, CubicChunksConfig.concurrentGenerationThreads,
                CubicChunksConfig.generatorBuildThreads);
    }

    /**
     * The shares for these processors. {@code configured}, {@code generation} and {@code build} are the settings:
     * -1 for the budget's own choice.
     */
    static Shares shares(int processors, int collector, int client, int configured, int generation, int build) {
        int total = configured > 0 ? configured : Math.max(1, processors - 1 - collector - client);
        int quarter = Math.max(1, total / 4);
        return new Shares(total, processors, collector, client,
                generation < 0 ? Math.max(1, total / 2) : generation,
                build < 0 ? quarter : build,
                Math.min(4, total),
                quarter);
    }

    /**
     * The threads the client of an integrated server works on: its own, and its preview and build pools, which share
     * one budget of the larger pool's size.
     */
    public static int clientThreads(int previewConfigured, int buildConfigured) {
        int processors = Runtime.getRuntime().availableProcessors();
        return 1 + Math.max(clientPool(previewConfigured, processors), clientPool(buildConfigured, processors));
    }

    /** A client work pool's size: its setting, or a quarter of the processors, 1 to 4. */
    public static int clientPool(int configured, int processors) {
        return configured < 0 ? Math.max(1, Math.min(4, processors / 4)) : Math.max(1, Math.min(16, configured));
    }

    /** The collector's concurrent threads, as the running JVM set them; a quarter of the processors if unknown. */
    static int collectorThreads() {
        try {
            HotSpotDiagnosticMXBean bean = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
            if (bean != null) return Math.max(0, Integer.parseInt(bean.getVMOption("ConcGCThreads").getValue()));
        } catch (RuntimeException | LinkageError unknown) {
            // Not a HotSpot JVM, or one without the option: fall back to the share ZGC and G1 take by default.
        }
        return Runtime.getRuntime().availableProcessors() / 4;
    }
}
