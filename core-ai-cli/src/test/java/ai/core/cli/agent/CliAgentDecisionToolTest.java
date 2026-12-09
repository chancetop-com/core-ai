package ai.core.cli.agent;

import ai.core.cli.decision.DecisionModelCatalog;
import ai.core.cli.decision.DecisionSupport;
import ai.core.decision.DecisionModelHint;
import ai.core.decision.DecisionProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class CliAgentDecisionToolTest {
    @Test
    void decideToolDescriptionDistinguishesDefaultTextModelFromMultimodalAutoRouting() {
        var catalog = mock(DecisionModelCatalog.class);
        when(catalog.models()).thenReturn(List.of(
                new DecisionModelHint("decision-1", "Decision 1", "azure-decision", "Decision-1"),
                new DecisionModelHint("gemini-decision-1", "Gemini Decision 1", "google-decision", "gemini-decision-1",
                        List.of("text", "image", "audio", "video", "document"))));
        when(catalog.defaultModel()).thenReturn("decision-1");
        var support = new DecisionSupport(mock(DecisionProvider.class), catalog);

        var description = CliAgent.decideTool(support).getDescription();

        assertTrue(description.contains("- decision-1 (Decision 1) — azure-decision [text]"), description);
        assertTrue(description.contains("- gemini-decision-1 (Gemini Decision 1) — google-decision [text, image, audio, video, document]"), description);
        assertTrue(description.contains("Default text decision model for this session: decision-1."), description);
        assertTrue(description.contains("do NOT explicitly pass a [text]-only model"), description);
        assertFalse(description.contains("Default decision model for this session:"), description);
    }
}
