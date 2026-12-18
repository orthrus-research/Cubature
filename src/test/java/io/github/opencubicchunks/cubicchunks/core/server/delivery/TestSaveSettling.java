package io.github.opencubicchunks.cubicchunks.core.server.delivery;

import static io.github.opencubicchunks.cubicchunks.core.server.delivery.SaveSettling.NEVER;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TestSaveSettling {
    private static final int QUIET = 40, MAX = 600;

    private static boolean changed(long now, long changedAt, long dirtySince) {
        return SaveSettling.settled(now, true, changedAt, dirtySince, 0, QUIET, MAX);
    }

    @Test public void aChangedCubeWaitsUntilItHasGoneQuiet() {
        assertFalse(changed(1039, 1000, 1000));
        assertTrue(changed(1040, 1000, 1000));
        assertFalse("a later change starts the wait again", changed(1040, 1030, 1000));
    }

    @Test public void aCubeThatNeverGoesQuietIsStillSaved() {
        // Changed every tick since 1000: never quiet, saved once its first unsaved change is MAX old.
        for (long now = 1001; now < 1000 + MAX; now++) assertFalse(changed(now, now - 1, 1000));
        assertTrue(changed(1000 + MAX, 1000 + MAX - 1, 1000));
    }

    @Test public void aCubeWithEntitiesOnlyIsSavedAtMostOnceAWhile() {
        assertFalse(SaveSettling.settled(1000 + MAX - 1, false, NEVER, NEVER, 1000, QUIET, MAX));
        assertTrue(SaveSettling.settled(1000 + MAX, false, NEVER, NEVER, 1000, QUIET, MAX));
    }

    @Test public void aChangeTheCubeNeverStampedIsSavedAtOnce() {
        // Light that differs from the saved heights changes nothing the cube stamps.
        assertTrue(changed(5, NEVER, NEVER));
    }

    @Test public void aChangeBeforeTheLastSaveWaitsOnlyForQuiet() {
        // Stamped before the last save, which cleared its first unsaved change: only the quiet wait applies.
        assertFalse(changed(1020, 1000, NEVER));
        assertTrue(changed(1040, 1000, NEVER));
    }

    @Test public void noWaitSavesAsSoonAsFound() {
        assertTrue(SaveSettling.settled(1000, true, 1000, 1000, 0, 0, MAX));
    }
}
