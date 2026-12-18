package io.github.opencubicchunks.cubicchunks.core.server.delivery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TestSettleSaveSelection {
    @Test public void continuousDiscoveryUnderSettleSelectsOnlyASettledCube() {
        MaintenanceState settle = new MaintenanceState(true, true);
        assertFalse(settle.selectsCube(true, () -> false));
        assertTrue(settle.selectsCube(true, () -> true));
        assertFalse("a cube that needs no saving is never selected", settle.selectsCube(false, () -> true));
    }

    @Test public void aPeriodicSaveSelectsACubeThatNeverSettles() {
        // A cube that changes every tick never settles; the periodic save still writes it, so SETTLE never widens
        // what a crash can lose beyond the periodic save's.
        MaintenanceState settle = new MaintenanceState(true, true);
        settle.beginPeriodicSave(3);
        for (int i = 0; i < 3; i++) assertTrue(settle.selectsCube(true, () -> false));
        assertEquals(0, settle.periodicCubes);
        assertFalse("after the periodic pass, settling applies again", settle.selectsCube(true, () -> false));
    }

    @Test public void aPeriodicSaveCoversTheWholeIndexEvenMidWalk() {
        MaintenanceState settle = new MaintenanceState(true, true);
        settle.discoverCubes = 2; // continuous discovery has two cubes left of its walk
        settle.beginPeriodicSave(5);
        assertEquals(5, settle.discoverCubes);
        settle.selectsCube(false, () -> false); // a clean cube still uses up one of the pass's inspections
        assertEquals(4, settle.periodicCubes);
    }

    @Test public void otherModesSelectEveryCubeThatNeedsSaving() {
        MaintenanceState save = new MaintenanceState(true, false);
        assertTrue(save.selectsCube(true, () -> false));
        assertFalse(save.selectsCube(false, () -> true));
    }
}
