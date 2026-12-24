package ai.core.context;

import ai.core.llm.domain.Message;

import java.util.List;

/**
 * @author xander
 */
public record CompressionSnapshot(boolean forced, List<Message> syntheticMessages, List<Message> keptMessages) {
}
