package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import java.io.InterruptedIOException;

/**
 * A storage round that an interrupt aborted during its commit: the region file whose failure aborted the round failed
 * because its thread was interrupted. Nothing of the round was written; {@link #partial} names its entries, as for any
 * failed round, so the writer keeps them.
 */
final class RoundInterruptedException extends InterruptedIOException {
    private static final long serialVersionUID = 1L;

    final transient RoundWriteException partial;

    RoundInterruptedException(String message, RoundWriteException partial) {
        super(message);
        initCause(partial);
        this.partial = partial;
    }
}
