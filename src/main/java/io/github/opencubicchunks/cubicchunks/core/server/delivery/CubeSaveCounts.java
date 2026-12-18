package io.github.opencubicchunks.cubicchunks.core.server.delivery;

/**
 * How many cubes one provider has saved, by what saved them. A cube saved as it unloads is counted once, under the
 * first reason that applies: it changed since it was last saved (blocks, light or its own state), it has entities,
 * it holds block entities, or it has scheduled ticks. Only the server thread counts.
 */
public final class CubeSaveCounts {
    long background, explicit, unloadChanged, unloadEntities, unloadBlockEntities, unloadScheduled;

    /** Saved by the paced autosave while loaded. */
    public long background() { return background; }

    /** Saved by an explicit save of everything dirty: {@code save-all}, the periodic save without pacing, a stop. */
    public long explicit() { return explicit; }

    /** Saved as it unloaded because it changed since it was last saved. */
    public long unloadChanged() { return unloadChanged; }

    /** Saved as it unloaded because it has entities, which may have moved. */
    public long unloadEntities() { return unloadEntities; }

    /** Saved as it unloaded because it holds block entities, which change without marking the cube. */
    public long unloadBlockEntities() { return unloadBlockEntities; }

    /** Saved as it unloaded only because it has scheduled ticks. */
    public long unloadScheduled() { return unloadScheduled; }

    /** Every cube saved as it unloaded. */
    public long unload() { return unloadChanged + unloadEntities + unloadBlockEntities + unloadScheduled; }

    public void countBackground() { background++; }

    public void countExplicit() { explicit++; }

    /** Counts a cube saved as it unloads, under its first reason. */
    public void countUnload(boolean changed, boolean entities, boolean blockEntities) {
        if (changed) unloadChanged++;
        else if (entities) unloadEntities++;
        else if (blockEntities) unloadBlockEntities++;
        else unloadScheduled++;
    }

    @Override public String toString() {
        return "background " + background + ", explicit " + explicit + ", unload " + unload() + " (changed " + unloadChanged
                + ", entities " + unloadEntities + ", block entities " + unloadBlockEntities + ", scheduled ticks "
                + unloadScheduled + ")";
    }
}
