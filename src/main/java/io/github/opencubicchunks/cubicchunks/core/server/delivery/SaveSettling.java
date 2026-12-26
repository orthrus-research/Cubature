package io.github.opencubicchunks.cubicchunks.core.server.delivery;

/**
 * When the background save of deliveryMode SETTLE writes a cube that needs saving. Saving a cube as soon as it is
 * found saves one that changes often again and again; saving it only as it unloads puts the save on the unloading
 * tick. Settling saves a changed cube once it has gone quiet, and still saves one that never does.
 */
public final class SaveSettling {
    /** A world time that never happened: the cube has no such change. */
    public static final long NEVER = Long.MIN_VALUE;

    private SaveSettling() { }

    /**
     * Whether a cube that needs saving is written now.
     *
     * @param now the world time
     * @param changed whether the cube itself changed since its last save (blocks, light or its own state), rather
     *     than only its entities
     * @param changedAt when it last changed, or {@link #NEVER}
     * @param dirtySince when it first changed after its last save, or {@link #NEVER}
     * @param savedAt when it was last saved, made or read
     * @param quietTicks how long a changed cube must go without a change
     * @param maxDelayTicks how long a change, or a cube with only entities to save, waits at most
     */
    public static boolean settled(long now, boolean changed, long changedAt, long dirtySince, long savedAt,
            int quietTicks, int maxDelayTicks) {
        if (changed) {
            return changedAt == NEVER || now - changedAt >= quietTicks
                    || dirtySince != NEVER && now - dirtySince >= maxDelayTicks;
        }
        return now - savedAt >= maxDelayTicks;
    }
}
