package io.github.opencubicchunks.cubicchunks.core.server.delivery;

import java.util.function.BooleanSupplier;
import javax.annotation.Nullable;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import net.minecraft.world.chunk.Chunk;

/**
 * Incremental maintenance: the cube and column indexes with their autosave-discovery and GC cursors.
 * A provider holds one exactly when its delivery mode inspects incrementally, so the cursors never
 * exist without the indexes they walk.
 */
public final class MaintenanceState {
    final MaintenanceIndex<Cube> cubes = new MaintenanceIndex<>();
    final MaintenanceIndex<Chunk> columns = new MaintenanceIndex<>();
    /** Autosave discovery restarts as soon as it finishes (deliveryMode SAVE and later). */
    final boolean continuousDiscovery;
    /** Continuous discovery selects a changed cube only once it has settled (deliveryMode SETTLE). */
    final boolean settleSave;
    int discoverCubes, discoverColumns, gcCubes, gcColumns;
    /** The cube inspections left that belong to a periodic save, which selects every cube that needs saving. */
    int periodicCubes;
    boolean discoveryColumnFirst, gcColumnFirst;

    public MaintenanceState(boolean continuousDiscovery) { this(continuousDiscovery, false); }

    public MaintenanceState(boolean continuousDiscovery, boolean settleSave) {
        this.continuousDiscovery = continuousDiscovery;
        this.settleSave = settleSave;
    }

    /** A periodic save begins: the next {@code cubes} cube inspections select every cube that needs saving. */
    void beginPeriodicSave(int cubes) {
        discoverCubes = Math.max(discoverCubes, cubes);
        periodicCubes = cubes;
    }

    /**
     * Takes one cube inspection of autosave discovery: whether it selects a cube that needs saving. A periodic save's
     * inspections select every such cube; continuous discovery from deliveryMode SETTLE selects only one that has
     * settled.
     */
    boolean selectsCube(boolean needsSaving, BooleanSupplier settled) {
        boolean periodic = periodicCubes > 0;
        if (periodic) periodicCubes--;
        return needsSaving && (periodic || !settleSave || settled.getAsBoolean());
    }

    /** The loaded cubes the cursors walk. */
    public MaintenanceIndex<Cube> cubes() { return cubes; }

    /** The loaded columns the cursors walk. */
    public MaintenanceIndex<Chunk> columns() { return columns; }

    /** Starts a GC pass over every indexed cube and column, unless one is under way. */
    public void beginGcPass() {
        if (gcCubes == 0 && gcColumns == 0) {
            gcCubes = cubes.size();
            gcColumns = columns.size();
        }
    }

    /** The cubes and columns the GC pass has left to inspect. */
    public int gcRemaining() { return gcCubes + gcColumns; }

    /** Whether the GC pass has cubes or columns left to inspect. */
    public boolean gcPending() { return gcCubes > 0 || gcColumns > 0; }

    /** Whether the GC pass's next inspection is a column; turns alternate while both have entries left. */
    public boolean gcColumnTurn() {
        gcColumnFirst = !gcColumnFirst;
        return gcColumns > 0 && (gcColumnFirst || gcCubes == 0);
    }

    /** The GC pass's next column, or null when the index ran out, which ends the pass's columns. */
    @Nullable public Chunk nextGcColumn() {
        gcColumns--;
        Chunk column = columns.next(false);
        if (column == null) gcColumns = 0;
        return column;
    }

    /** The GC pass's next cube, or null when the index ran out, which ends the pass's cubes. */
    @Nullable public Cube nextGcCube() {
        gcCubes--;
        Cube cube = cubes.next(false);
        if (cube == null) gcCubes = 0;
        return cube;
    }
}
