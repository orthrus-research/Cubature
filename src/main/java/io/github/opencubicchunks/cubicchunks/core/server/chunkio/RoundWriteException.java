package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import net.minecraft.util.math.ChunkPos;

import java.io.IOException;
import java.util.Collections;
import java.util.Set;
import javax.annotation.Nullable;

/**
 * A storage round that did not write all of its batch. Every entry not named here is durable. The {@code failed}
 * entries were not written because a region file of their round failed; since a round commits in every file or in
 * none, that is every entry the round held, and the writer keeps them to write again. The {@code refused} entries are
 * over the record size limit and can never be written as they are.
 */
final class RoundWriteException extends IOException {
    private static final long serialVersionUID = 1L;

    final transient Set<ChunkPos> failedColumns;
    final transient Set<CubePos> failedCubes;
    final transient Set<ChunkPos> refusedColumns;
    final transient Set<CubePos> refusedCubes;

    RoundWriteException(String message, @Nullable Throwable cause, Set<ChunkPos> failedColumns, Set<CubePos> failedCubes,
            Set<ChunkPos> refusedColumns, Set<CubePos> refusedCubes) {
        super(message, cause);
        this.failedColumns = Collections.unmodifiableSet(failedColumns);
        this.failedCubes = Collections.unmodifiableSet(failedCubes);
        this.refusedColumns = Collections.unmodifiableSet(refusedColumns);
        this.refusedCubes = Collections.unmodifiableSet(refusedCubes);
    }

    /** Whether a region file failed: an I/O failure the writer retains and reports, not only refusals. */
    boolean anyFailed() {
        return !failedColumns.isEmpty() || !failedCubes.isEmpty();
    }
}
