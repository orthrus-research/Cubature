package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.storage.ICubicStorage;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.ChunkPos;

import java.io.IOException;
import java.util.Map;

/**
 * A storage whose {@link #writeBatch} writes the whole batch as one round across region files: each file commits once
 * and their forces run together, and the round commits in every file or in none. {@link PendingCubeWrites} hands such a storage a whole gather round, many regions at
 * once, instead of one region's bounded batch, serialized first so that it can bound the round's bytes. A partly
 * written round is reported as a {@link RoundWriteException}, or as a {@link RoundInterruptedException} when only
 * interrupts failed it.
 */
interface CubeRoundStorage extends ICubicStorage {
    /** The bytes the storage keeps for a value, which {@link #writeRound} takes. */
    byte[] serializeValue(NBTTagCompound nbt) throws IOException;

    /**
     * Whether the storage takes a write of the column now. One it does not (its region file failed for good in this
     * process) stays pending in the writer, which leaves it out of its rounds so that the rest are saved.
     */
    default boolean writable(ChunkPos pos) { return true; }

    /** Whether the storage takes a write of the cube now; see {@link #writable(ChunkPos)}. */
    default boolean writable(CubePos pos) { return true; }

    /** Whether the storage takes writes of every column and cube now: no region file of it failed for good. */
    default boolean allWritable() { return true; }

    /**
     * Why a round of {@code rawBytes} serialized bytes should wait instead of being written now, or null to write it.
     * After a round failed for lack of space, a round that would fail the same way waits for the space to come back.
     * It only paces rounds: a failure for lack of space does not count toward ending a region file.
     */
    default String waitForSpace(long rawBytes) { return null; }

    /**
     * Takes back region files that failed for good, once it is time to try them again; their entries are writable
     * afterwards ({@link #writable(ChunkPos)}). Called between rounds, on the thread that writes them, never during one.
     *
     * @return whether a file takes writes again
     */
    default boolean reviveFiles() throws IOException { return false; }

    /** Whether a file {@link #reviveFiles} took back is still on probation: not yet proven by a write. */
    default boolean onProbation() { return false; }

    /**
     * Ends the probation of every file that has no pending entry, as no round would write it. Called between rounds,
     * on the thread that writes them.
     *
     * @param pendingColumns at least one pending column of each region file that has any
     * @param pendingCubes at least one pending cube of each region file that has any
     */
    default void endIdleProbation(Iterable<ChunkPos> pendingColumns, Iterable<CubePos> pendingCubes) { }

    /** Milliseconds until {@link #reviveFiles} would take a file back: 0 when it would now, -1 when it never will. */
    default long reviveDelayMillis() { return -1; }

    /**
     * How many times a round has ended a region file (left it taking no more writes) so far; it only grows. A failed
     * round that raised it is followed by another at once, without those files, so it must count each ending once.
     */
    default long filesEnded() { return 0; }

    /** The storage's failure counters, for the writer's reports, or null when it keeps none. */
    @javax.annotation.Nullable
    default String failureCounters() { return null; }

    /** Writes serialized values as one round; {@code serializeNanos} is how long serializing them took. */
    void writeRound(Map<ChunkPos, byte[]> columns, Map<CubePos, byte[]> cubes, long serializeNanos) throws IOException;
}
