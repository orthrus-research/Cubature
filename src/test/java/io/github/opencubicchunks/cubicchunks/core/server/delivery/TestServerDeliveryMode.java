package io.github.opencubicchunks.cubicchunks.core.server.delivery;

import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig.DeliveryMode;
import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;

public class TestServerDeliveryMode {
    @After public void restoreDefaults() {
        ServerDeliveryMode.clear();
        CubicChunksConfig.deliveryMode = DeliveryMode.MAINTENANCE;
    }

    @Test public void eachStageKeepsEverythingTheStageBeforeItDoes() {
        DeliveryMode[] stages = {DeliveryMode.MAINTENANCE, DeliveryMode.SAVE, DeliveryMode.PREFETCH, DeliveryMode.SETTLE};
        boolean[][] expected = {
                {false, false, false},  // MAINTENANCE
                {true, false, false},   // SAVE
                {true, true, false},    // PREFETCH
                {true, true, true}};    // SETTLE
        for (int i = 0; i < stages.length; i++) {
            boolean[] actual = {stages[i].continuousSave(), stages[i].prefetch(), stages[i].settleSave()};
            assertArrayEquals(stages[i].name(), expected[i], actual);
            assertEquals(stages[i], stages[i].effective());
        }
    }

    @SuppressWarnings("deprecation")
    @Test public void theRetiredBaselineRunsAsMaintenance() {
        assertEquals(DeliveryMode.MAINTENANCE, DeliveryMode.BASELINE.effective());
        CubicChunksConfig.deliveryMode = DeliveryMode.BASELINE;
        ServerDeliveryMode.resolve();
        assertEquals(DeliveryMode.MAINTENANCE, ServerDeliveryMode.get());
    }

    @Test public void worldsCannotReadTheModeBeforeTheServerResolvesIt() {
        try {
            ServerDeliveryMode.get();
            fail("A world built outside a server start must not pick a delivery mode");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("server starts"));
        }
    }

    @Test public void aConfigChangeAppliesFromTheNextServerStart() {
        CubicChunksConfig.deliveryMode = DeliveryMode.SAVE;
        ServerDeliveryMode.resolve();
        CubicChunksConfig.deliveryMode = DeliveryMode.MAINTENANCE;
        assertEquals(DeliveryMode.SAVE, ServerDeliveryMode.get());

        ServerDeliveryMode.clear();
        CubicChunksConfig.deliveryMode = DeliveryMode.PREFETCH;
        ServerDeliveryMode.resolve();
        assertEquals(DeliveryMode.PREFETCH, ServerDeliveryMode.get());
    }
}
