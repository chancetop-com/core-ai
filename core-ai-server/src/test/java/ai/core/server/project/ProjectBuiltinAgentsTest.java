package ai.core.server.project;

import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.run.ResponseSchemaConverter;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The builtin response schemas are assembled from string halves and parsed at run time: a malformed
 * half (an unbalanced brace, a root keyword nested inside "properties") would reach the model as a
 * broken schema and take down every LLM run of that writer, and with it the whole pipeline stage.
 * Each schema is therefore parsed here through the very path a run uses.
 *
 * @author core-ai
 */
class ProjectBuiltinAgentsTest {
    @Test
    void attributionSchemaParsesWithRootLevelRequired() {
        var schema = parse(ProjectBuiltinAgents.attributionSchema());

        assertEquals(Set.of("attributions", "new_subjects"), object(schema, "properties").keySet());
        assertEquals(List.of("attributions", "new_subjects"), schema.get("required"));
    }

    @Test
    void proposalTargetsCarryTheirOwnRequiredFields() {
        var schema = parse(ProjectBuiltinAgents.attributionSchema());
        var proposal = object(schema, "properties", "new_subjects", "items", "properties", "targets", "items");

        assertEquals(List.of("target_type", "target_id"), proposal.get("required"));
        assertEquals("array", object(schema, "properties", "attributions").get("type"));
    }

    @Test
    void subjectAnalysisSchemaParsesWithRootLevelRequired() {
        var schema = parse(ProjectBuiltinAgents.subjectAnalysisSchema());

        assertEquals(Set.of("status", "kpis", "action_items", "notes", "profile"), object(schema, "properties").keySet());
        assertEquals(List.of("kpis", "action_items", "notes"), schema.get("required"));
    }

    // the writer ships without a response schema (the draft is free-form markdown) and the executor
    // reads the prompt from published_config, so the definition must carry both halves
    @Test
    void playbookWriterDefinitionIsAPublishedLlmCallWithoutSchema() {
        var definition = ProjectBuiltinAgents.playbookWriterDefinition(ZonedDateTime.now());

        assertEquals("builtin-" + ProjectBuiltinAgents.PLAYBOOK_WRITER, definition.id);
        assertEquals(DefinitionType.LLM_CALL, definition.type);
        assertEquals(AgentStatus.PUBLISHED, definition.status);
        assertNull(definition.responseSchema);
        assertNotNull(definition.systemPrompt);
        assertEquals(definition.systemPrompt, definition.publishedConfig.systemPrompt);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parse(String schema) {
        var format = ResponseSchemaConverter.fromJsonSchema(schema);
        assertNotNull(format, "response schema must be a JSON object: " + schema);
        return (Map<String, Object>) format.jsonSchema.schema;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> object(Map<String, Object> root, String... path) {
        Object current = root;
        for (var key : path) {
            assertNotNull(current, "missing schema path segment: " + key);
            current = ((Map<String, Object>) current).get(key);
        }
        assertNotNull(current, "missing schema path: " + String.join(".", path));
        return (Map<String, Object>) current;
    }
}
