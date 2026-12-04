package ai.core.server.speech;

import core.framework.db.Column;

/**
 * @author stephen
 */
public class PgSpeechVoiceCountRow {
    @Column(name = "total")
    public Long total;
}