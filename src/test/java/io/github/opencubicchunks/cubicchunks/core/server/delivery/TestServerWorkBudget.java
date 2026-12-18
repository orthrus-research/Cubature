package io.github.opencubicchunks.cubicchunks.core.server.delivery;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TestServerWorkBudget {

    @Test public void theBudgetIsTheProcessorsLessTheServerThreadAndTheCollector() {
        ServerWorkBudget.Shares shares = ServerWorkBudget.shares(32, 8, 0, -1, -1, -1);
        assertEquals(23, shares.total());
        assertEquals(11, shares.generation());
        assertEquals(5, shares.build());
        assertEquals("Compression takes the budget, at most four", 4, shares.compression());
        assertEquals(5, shares.reads());
        assertTrue("The shares fit the budget on a large host",
                shares.generation() + shares.build() + shares.compression() <= shares.total());
        assertEquals("Saving keeps the four compressors it had on a host of eight",
                4, ServerWorkBudget.shares(8, 2, 0, -1, -1, -1).compression());
    }

    @Test public void anIntegratedServerLeavesTheClientItsThreads() {
        int client = 1 + ServerWorkBudget.clientPool(-1, 16);
        assertEquals(5, client);
        ServerWorkBudget.Shares shares = ServerWorkBudget.shares(16, 4, client, -1, -1, -1);
        assertEquals(6, shares.total());
        assertEquals(3, shares.generation());
        assertEquals(1, shares.build());
        assertEquals(4, shares.compression());
    }

    @Test public void everyShareIsAtLeastOneThreadOnTheSmallestHost() {
        for (int processors = 1; processors <= 4; processors++) {
            ServerWorkBudget.Shares shares = ServerWorkBudget.shares(processors, processors / 4, 0, -1, -1, -1);
            assertTrue(shares.total() >= 1);
            assertEquals(Math.min(4, shares.total()), shares.compression());
            assertEquals(1, shares.reads());
            assertTrue(shares.generation() >= 1);
            assertTrue(shares.build() >= 1);
        }
        // A collector that would take every processor still leaves one worker.
        assertEquals(1, ServerWorkBudget.shares(2, 4, 0, -1, -1, -1).total());
    }

    @Test public void settingsReplaceTheBudgetAndItsShares() {
        ServerWorkBudget.Shares set = ServerWorkBudget.shares(32, 8, 0, 8, -1, -1);
        assertEquals(8, set.total());
        assertEquals(4, set.generation());
        assertEquals(2, set.build());
        assertEquals(4, set.compression());

        ServerWorkBudget.Shares pools = ServerWorkBudget.shares(32, 8, 0, -1, 0, 3);
        assertEquals("Zero turns generation workers off", 0, pools.generation());
        assertEquals(3, pools.build());
        assertEquals(23, pools.total());
    }

    @Test public void clientPoolsAreAQuarterOfTheProcessorsOneToFourUnlessSet() {
        assertEquals(1, ServerWorkBudget.clientPool(-1, 2));
        assertEquals(2, ServerWorkBudget.clientPool(-1, 8));
        assertEquals(4, ServerWorkBudget.clientPool(-1, 64));
        assertEquals(1, ServerWorkBudget.clientPool(0, 64));
        assertEquals(16, ServerWorkBudget.clientPool(40, 64));
    }

    @Test public void theRunningJvmReportsItsCollectorThreads() {
        int collector = ServerWorkBudget.collectorThreads();
        assertTrue(collector >= 0);
        assertTrue(collector <= Runtime.getRuntime().availableProcessors());
    }
}
