package ai.core.server.run;

import core.framework.db.Column;

/**
 * @author stephen
 */
public class PgAgentRunStatusRow {
    @Column(name = "id")
    public String id;

    @Column(name = "status")
    public String status;
}
