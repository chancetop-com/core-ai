package ai.core.server.skill;

import core.framework.db.Column;

/**
 * Single-column string projection for existence checks and alias target lookups.
 *
 * @author core-ai
 */
public class PgSkillRefRow {
    @Column(name = "ref")
    public String ref;
}
