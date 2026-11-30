package ai.core.server.domain;

/**
 * One outbound caller header mapping: header name + caller attribute source.
 * Embedded in SystemSettings; not a standalone collection.
 *
 * @author stephen
 */
public class OutboundCallerHeaderConfig {
    public String headerName;

    public String valueSource;
}
