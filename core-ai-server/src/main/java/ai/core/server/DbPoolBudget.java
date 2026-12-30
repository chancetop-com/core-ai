package ai.core.server;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.OptionalInt;
import java.util.Properties;

/**
 * Sizes a pool to the connections the server actually has. With {@code rollingUpdate.maxSurge=1} a rolling
 * update runs one extra pod beside the replicas, so one pod may hold at most
 * {@code (max_connections - reserve) / (replicas + 1)} connections. A pool sized for the replicas alone fills
 * the server, and the extra pod of the next rolling update cannot open even the single connection its startup
 * migration needs: the rollout deadlocks in CrashLoopBackOff while the old pods keep the connections (#168).
 *
 * @author stephen
 */
public final class DbPoolBudget {
    private static final Logger LOGGER = LoggerFactory.getLogger(DbPoolBudget.class);
    static final String MAX_CONNECTIONS_SQL = "SELECT current_setting('max_connections')";
    private static final String CONNECT_TIMEOUT_SECONDS = "5";
    private static final String SOCKET_TIMEOUT_SECONDS = "5";

    /**
     * @return max_connections of the server, empty when it cannot be read and the caller keeps the configured pool
     */
    public static OptionalInt maxConnections(String url, String user, String password) {
        var properties = new Properties();
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        properties.setProperty("connectTimeout", CONNECT_TIMEOUT_SECONDS);
        properties.setProperty("socketTimeout", SOCKET_TIMEOUT_SECONDS);
        try (var connection = DriverManager.getConnection(url, properties);
             var statement = connection.createStatement();
             var result = statement.executeQuery(MAX_CONNECTIONS_SQL)) {
            return result.next() ? parse(result.getString(1)) : OptionalInt.empty();
        } catch (SQLException e) {
            LOGGER.warn("max_connections is not available, the pool keeps the configured max, error={}", e.getMessage());
            return OptionalInt.empty();
        }
    }

    /**
     * @param siblingPoolMax connections of another pool on the same server (the trace pool when it inherits the main
     *                        database), 0 when the other pool runs on its own server
     * @return the configured max lowered to this pod's share, so replicas plus one surge pod stay inside max_connections
     */
    public static int poolMax(int configuredMax, int maxConnections, int replicas, int reserve, int siblingPoolMax) {
        var share = (maxConnections - reserve) / (replicas + 1) - siblingPoolMax;
        if (share >= configuredMax) return configuredMax;
        return Math.max(share, 1);
    }

    private static OptionalInt parse(String value) {
        try {
            return OptionalInt.of(Integer.parseInt(value.strip()));
        } catch (NumberFormatException e) {
            LOGGER.warn("unexpected max_connections value, the pool keeps the configured max, value={}", value);
            return OptionalInt.empty();
        }
    }

    private DbPoolBudget() {
    }
}
