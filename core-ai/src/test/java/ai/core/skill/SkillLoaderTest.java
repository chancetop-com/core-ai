package ai.core.skill;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class SkillLoaderTest {
    private SkillLoader loader;

    @BeforeEach
    void setUp() {
        loader = new SkillLoader(10 * 1024 * 1024);
    }

    @Test
    void loadFromSourceWithValidSkills() {
        String skillsDir = getTestResourcePath("skills");
        var skills = loader.loadFromSource(skillsDir);
        var validSkills = skills.stream().filter(s -> "web-research".equals(s.getName()) || "code-review".equals(s.getName())).toList();
        assertEquals(2, validSkills.size());
    }

    @Test
    void loadFromSourceParsesMetadataCorrectly() {
        String skillsDir = getTestResourcePath("skills");
        var skills = loader.loadFromSource(skillsDir);
        var webResearch = skills.stream().filter(s -> "web-research".equals(s.getName())).findFirst().orElse(null);
        assertNotNull(webResearch);
        assertEquals("Provides structured web research methodology with multi-source collection and synthesis", webResearch.getDescription());
        assertEquals("MIT", webResearch.getLicense());
        assertEquals("Requires web_search and write_file tools", webResearch.getCompatibility());
        assertNotNull(webResearch.getMetadata());
        assertEquals("core-ai-team", webResearch.getMetadata().get("author"));
        assertEquals("1.0", webResearch.getMetadata().get("version"));
        assertNotNull(webResearch.getAllowedTools());
        assertEquals(3, webResearch.getAllowedTools().size());
        assertTrue(webResearch.getAllowedTools().contains("ShellCommandTool"));
    }

    @Test
    void loadFromSourceLoadsSkillWithMismatchedDirectoryName() {
        String skillsDir = getTestResourcePath("skills");
        var skills = loader.loadFromSource(skillsDir);
        var mismatch = skills.stream().filter(s -> "wrong-name-here".equals(s.getName())).findFirst().orElse(null);
        assertNotNull(mismatch);
    }

    @Test
    void loadFromSourceSkipsNoFrontmatterSkill() {
        String skillsDir = getTestResourcePath("skills");
        var skills = loader.loadFromSource(skillsDir);
        var noFrontmatter = skills.stream().filter(s -> "no-frontmatter".equals(s.getName())).findFirst().orElse(null);
        assertNull(noFrontmatter);
    }

    @Test
    void loadFromSourceSkipsMissingFieldsSkill() {
        String skillsDir = getTestResourcePath("skills");
        var skills = loader.loadFromSource(skillsDir);
        var missingFields = skills.stream().filter(s -> "missing-fields".equals(s.getName())).findFirst().orElse(null);
        assertNull(missingFields);
    }

    @Test
    void loadFromSourceReturnsEmptyForNonExistentDir() {
        var skills = loader.loadFromSource("/non/existent/path");
        assertTrue(skills.isEmpty());
    }

    @Test
    void loadFromSourceLoadsRootLevelSkill(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("SKILL.md"), """
                ---
                name: pretty-mermaid
                description: Render mermaid diagrams as SVG or ASCII
                ---
                # Pretty Mermaid
                """);
        var scriptsDir = tempDir.resolve("scripts");
        Files.createDirectories(scriptsDir);
        Files.writeString(scriptsDir.resolve("render.mjs"), "// render");

        var skills = loader.loadFromSource(tempDir.toString());

        assertEquals(1, skills.size());
        var skill = skills.getFirst();
        assertEquals("pretty-mermaid", skill.getName());
        assertEquals("Render mermaid diagrams as SVG or ASCII", skill.getDescription());
        assertEquals("scripts/render.mjs", skill.getResources().getFirst());
        assertNotNull(skill.getSkillDir());
    }

    @Test
    void loadFromSourceLoadsRootAndNestedSkills(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("SKILL.md"), """
                ---
                name: root-skill
                description: Root level skill
                ---
                # Root skill
                """);
        var nestedSkillDir = tempDir.resolve("nested-skill");
        Files.createDirectories(nestedSkillDir);
        Files.writeString(nestedSkillDir.resolve("SKILL.md"), """
                ---
                name: nested-skill
                description: Nested skill
                ---
                # Nested skill
                """);

        var skills = loader.loadFromSource(tempDir.toString());

        assertEquals(2, skills.size());
        assertTrue(skills.stream().anyMatch(s -> "root-skill".equals(s.getName())));
        assertTrue(skills.stream().anyMatch(s -> "nested-skill".equals(s.getName())));
    }

    @Test
    void loadFromSourceSkipsInvalidRootLevelSkill(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("SKILL.md"), "no frontmatter here");

        var skills = loader.loadFromSource(tempDir.toString());

        assertTrue(skills.isEmpty());
    }

    @Test
    void loadAllMergesWithPriorityOverride(@TempDir Path tempDir) throws IOException {
        var source1 = tempDir.resolve("source1/web-research");
        Files.createDirectories(source1);
        Files.writeString(source1.resolve("SKILL.md"), """
                ---
                name: web-research
                description: Low priority version
                ---
                # Low priority
                """);

        var source2 = tempDir.resolve("source2/web-research");
        Files.createDirectories(source2);
        Files.writeString(source2.resolve("SKILL.md"), """
                ---
                name: web-research
                description: High priority version
                ---
                # High priority
                """);

        var sources = List.of(
                new SkillSource("low", tempDir.resolve("source1").toString(), 0),
                new SkillSource("high", tempDir.resolve("source2").toString(), 1));

        var skills = loader.loadAll(sources);
        assertEquals(1, skills.size());
        assertEquals("High priority version", skills.getFirst().getDescription());
    }

    @Test
    void loadAllReturnsEmptyForNullSources() {
        assertTrue(loader.loadAll(null).isEmpty());
        assertTrue(loader.loadAll(List.of()).isEmpty());
    }

    @Test
    void loadSkillFileSkipsOversizedFiles(@TempDir Path tempDir) throws IOException {
        var smallLoader = new SkillLoader(50);
        var skillDir = tempDir.resolve("big-skill");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), """
                ---
                name: big-skill
                description: This description is intentionally made very long to exceed the maximum file size limit that has been set very low for testing purposes
                ---
                # Big skill with lots of content that exceeds the limit
                """);

        var skills = smallLoader.loadFromSource(tempDir.toString());
        assertTrue(skills.isEmpty());
    }

    @Test
    void validateSkillNameValid() {
        assertTrue(loader.validateSkillName("web-research", "web-research"));
        assertTrue(loader.validateSkillName("code-review", "code-review"));
        assertTrue(loader.validateSkillName("a", "a"));
        assertTrue(loader.validateSkillName("arxiv-search-v2", "arxiv-search-v2"));
        assertTrue(loader.validateSkillName("name-mismatch", "different-dir"));
    }

    @Test
    void validateSkillNameInvalid() {
        assertFalse(loader.validateSkillName(null, "test"));
        assertFalse(loader.validateSkillName("", ""));
    }

    @Test
    void validateSkillNameNonConventionalLoadsWithWarning() {
        assertTrue(loader.validateSkillName("-bad-name", "-bad-name"));
        assertTrue(loader.validateSkillName("bad-name-", "bad-name-"));
        assertTrue(loader.validateSkillName("web--research", "web--research"));
        assertTrue(loader.validateSkillName("Web-Research", "Web-Research"));
        assertTrue(loader.validateSkillName("web_research", "web_research"));
        assertTrue(loader.validateSkillName("Self-Improving + Proactive Agent", "self-improving-1.2.16"));
        var longName = "a".repeat(65);
        assertTrue(loader.validateSkillName(longName, longName));
    }

    @Test
    void parseSkillMdWithValidContent() {
        String content = """
                ---
                name: test-skill
                description: A test skill
                license: MIT
                ---
                # Test
                """;
        var skill = loader.parseSkillMd(content, "/path/test-skill/SKILL.md", "test-skill");
        assertNotNull(skill);
        assertEquals("test-skill", skill.getName());
        assertEquals("A test skill", skill.getDescription());
        assertEquals("MIT", skill.getLicense());
    }

    @Test
    void parseSkillMdReturnsNullForInvalidContent() {
        assertNull(loader.parseSkillMd("no frontmatter here", "/path/SKILL.md", "test"));
        assertNull(loader.parseSkillMd("---\n---\n", "/path/SKILL.md", "test"));
    }

    @Test
    void parseSkillMdReadsUiEventsFromBlockSequenceOrInlineString() {
        String block = """
                ---
                name: test-skill
                description: A test skill
                ui-events:
                  - show_campaign_setup
                  - show_campaign_result
                ---
                # Test
                """;
        var skill = loader.parseSkillMd(block, "/path/test-skill/SKILL.md", "test-skill");
        assertNotNull(skill);
        assertEquals(List.of("show_campaign_setup", "show_campaign_result"), skill.getUiEvents());

        String inline = """
                ---
                name: test-skill
                description: A test skill
                ui-events: show_campaign_setup
                ---
                # Test
                """;
        var inlineSkill = loader.parseSkillMd(inline, "/path/test-skill/SKILL.md", "test-skill");
        assertNotNull(inlineSkill);
        assertEquals(List.of("show_campaign_setup"), inlineSkill.getUiEvents());
    }

    @Test
    void loadFromSourceKeepsUiEvents(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("SKILL.md"), """
                ---
                name: ui-skill
                description: Declares a session UI event
                ui-events:
                  - show_campaign_setup
                ---
                # UI skill
                """);

        var skills = loader.loadFromSource(tempDir.toString());

        assertEquals(1, skills.size());
        assertEquals(List.of("show_campaign_setup"), skills.getFirst().getUiEvents());
    }

    @Test
    void scanResourcesIncludesScriptsAndReferences(@TempDir Path tempDir) throws IOException {
        var skillDir = tempDir.resolve("my-skill");
        var scriptsDir = skillDir.resolve("scripts");
        var referencesDir = skillDir.resolve("references");
        Files.createDirectories(scriptsDir);
        Files.createDirectories(referencesDir);
        Files.writeString(scriptsDir.resolve("run.sh"), "#!/bin/sh");
        Files.writeString(referencesDir.resolve("guide.md"), "# Guide");
        Files.writeString(skillDir.resolve("SKILL.md"), """
                ---
                name: my-skill
                description: A skill with resources
                ---
                """);

        var skills = loader.loadFromSource(tempDir.toString());
        assertEquals(1, skills.size());
        var skill = skills.getFirst();
        var resources = skill.getResources();
        assertTrue(resources.contains("scripts/run.sh"));
        assertTrue(resources.contains("references/guide.md"));
        assertEquals(2, resources.size());
    }

    @Test
    void scanResourcesIgnoresOtherFiles(@TempDir Path tempDir) throws IOException {
        var skillDir = tempDir.resolve("my-skill");
        var assetsDir = skillDir.resolve("assets");
        Files.createDirectories(assetsDir);
        Files.writeString(assetsDir.resolve("logo.png"), "fake png");
        Files.writeString(skillDir.resolve("extra.txt"), "extra");
        Files.writeString(skillDir.resolve("SKILL.md"), """
                ---
                name: my-skill
                description: A skill without tracked resources
                ---
                """);

        var skills = loader.loadFromSource(tempDir.toString());
        assertEquals(1, skills.size());
    }

    @Test
    void scanResourcesIgnoresPythonBuildArtifacts(@TempDir Path tempDir) throws IOException {
        var skillDir = tempDir.resolve("my-skill");
        Files.createDirectories(skillDir.resolve("__pycache__"));
        Files.createDirectories(skillDir.resolve("scripts"));
        Files.writeString(skillDir.resolve("scripts/run.sh"), "#!/bin/sh");
        Files.writeString(skillDir.resolve("mod.pyc"), "junk");
        Files.writeString(skillDir.resolve("__pycache__/mod.cpython-311.pyc"), "junk");

        var resources = loader.scanResources(skillDir);

        assertEquals(List.of("scripts/run.sh"), resources);
    }

    @Test
    void scanResourcesKeepsOrdinaryFilesSorted(@TempDir Path tempDir) throws IOException {
        var skillDir = tempDir.resolve("my-skill");
        Files.createDirectories(skillDir.resolve("references"));
        Files.writeString(skillDir.resolve("references/b.md"), "b");
        Files.writeString(skillDir.resolve("references/a.md"), "a");
        Files.writeString(skillDir.resolve(".hidden"), "secret");

        var resources = loader.scanResources(skillDir);

        assertEquals(List.of("references/a.md", "references/b.md"), resources);
    }

    @Test
    void skillDirIsSetCorrectly(@TempDir Path tempDir) throws IOException {
        var skillDir = tempDir.resolve("my-skill");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), """
                ---
                name: my-skill
                description: Test skill dir
                ---
                """);

        var skills = loader.loadFromSource(tempDir.toString());
        assertEquals(1, skills.size());
        var skill = skills.getFirst();
        assertNotNull(skill.getSkillDir());
        assertTrue(skill.getSkillDir().endsWith("my-skill"));
        assertTrue(skill.getPath().endsWith("SKILL.md"));
    }

    private String getTestResourcePath(String path) {
        var resource = Thread.currentThread().getContextClassLoader().getResource(path);
        if (resource == null) throw new RuntimeException("Test resource not found: " + path);
        try {
            return Path.of(resource.toURI()).toString();
        } catch (java.net.URISyntaxException e) {
            throw new RuntimeException(e);
        }
    }
}
