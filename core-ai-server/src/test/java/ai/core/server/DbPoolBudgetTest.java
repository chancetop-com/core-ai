package ai.core.server;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class DbPoolBudgetTest {
    @Test
    void keepsConfiguredPoolWhenTheServerHasRoom() {
        assertEquals(50, DbPoolBudget.poolMax(50, 300, 2, 10, 0));
    }

    @Test
    void clampsPoolToOneSurgeAwareShareOfTheServer() {
        // dev server: (100 - 10) / (2 replicas + 1 surge) = 30, instead of 2 x 50 = 100 holding every slot
        assertEquals(30, DbPoolBudget.poolMax(50, 100, 2, 10, 0));
    }

    @Test
    void subtractsThePoolSharingTheSameServer() {
        assertEquals(26, DbPoolBudget.poolMax(50, 100, 2, 10, 4));
    }

    @Test
    void neverClampsBelowOneConnection() {
        assertEquals(1, DbPoolBudget.poolMax(50, 12, 2, 10, 0));
    }

    @Test
    void keepsConfiguredPoolWhenMaxConnectionsIsNotAvailable() {
        var maxConnections = DbPoolBudget.maxConnections("jdbc:postgresql://127.0.0.1:1/core_ai", "core_ai", "core_ai");

        assertTrue(maxConnections.isEmpty());
    }
}
