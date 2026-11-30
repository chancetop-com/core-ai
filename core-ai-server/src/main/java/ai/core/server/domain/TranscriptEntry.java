package ai.core.server.domain;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class TranscriptEntry {
    public ZonedDateTime timestamp;

    public String role;

    public String content;

    public String name;

    public String args;

    public String status;

    public String result;
}
