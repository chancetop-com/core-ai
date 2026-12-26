package ai.core.skill;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class FilesystemSkillProviderTest {

    @Test
    void resolvesPluginRootPathFromSiblingRoot(@TempDir Path root) throws IOException {
        writeSiblingSkills(root);

        assertEquals("# TikTok audit", readSiblingResource(root));
    }

    @Test
    void resolvesPluginRootPathWhenTheProviderRootIsASymlink(@TempDir Path base) throws IOException {
        var root = base.resolve("real-skills");
        writeSiblingSkills(root);
        var link = Files.createSymbolicLink(base.resolve("skills"), root);

        assertEquals("# TikTok audit", readSiblingResource(link));
    }

    @Test
    void readsParentRelativePathInsideTheProviderRoot(@TempDir Path root) throws IOException {
        writeSiblingSkills(root);

        assertEquals("# TikTok audit", readResource(root, "../ads/references/tiktok-audit.md"));
    }

    @Test
    void doesNotReadAboveTheProviderRoot(@TempDir Path base) throws IOException {
        var root = base.resolve("skills");
        writeSiblingSkills(root);
        Files.writeString(base.resolve("secret.txt"), "secret");

        assertReadFails(root, "secret.txt");
        assertReadFails(root, "../../../secret.txt");
        assertReadFails(root, "../ads/../../../secret.txt");
        assertReadFails(root, base.resolve("secret.txt").toString());
    }

    @Test
    void doesNotFollowSymlinksOutOfTheProviderRoot(@TempDir Path base) throws IOException {
        var root = base.resolve("skills");
        writeSiblingSkills(root);
        var outside = Files.createDirectories(base.resolve("outside"));
        Files.writeString(outside.resolve("secret.txt"), "secret");
        var namespace = root.resolve("AgriciDaniel");
        Files.createSymbolicLink(namespace.resolve("ads-tiktok").resolve("linked.txt"), outside.resolve("secret.txt"));
        Files.createSymbolicLink(namespace.resolve("linked"), outside);

        assertReadFails(root, "linked.txt");
        assertReadFails(root, "linked/secret.txt");
    }

    private void assertReadFails(Path root, String resourcePath) {
        var error = assertThrows(SkillLoadException.class, () -> readResource(root, resourcePath), resourcePath);
        assertTrue(error.getMessage().contains("failed to read resource"));
    }

    private void writeSiblingSkills(Path root) throws IOException {
        var adsTiktok = root.resolve("AgriciDaniel").resolve("ads-tiktok");
        Files.createDirectories(adsTiktok);
        Files.writeString(adsTiktok.resolve("SKILL.md"), """
            ---
            name: ads-tiktok
            description: Audit TikTok Ads
            ---

            Read `ads/references/tiktok-audit.md`.
            """);
        var ads = root.resolve("AgriciDaniel").resolve("ads");
        Files.createDirectories(ads.resolve("references"));
        Files.writeString(ads.resolve("SKILL.md"), """
            ---
            name: ads
            description: Operate paid advertising
            ---
            """);
        Files.writeString(ads.resolve("references").resolve("tiktok-audit.md"), "# TikTok audit");
    }

    private String readSiblingResource(Path root) {
        return readResource(root, "ads/references/tiktok-audit.md");
    }

    private String readResource(Path root, String resourcePath) {
        var provider = new FilesystemSkillProvider("local", root.toString(), 1);
        var skill = provider.listSkills().stream()
            .filter(candidate -> "ads-tiktok".equals(candidate.getName()))
            .findFirst().orElseThrow();
        return provider.readResource(skill, resourcePath);
    }
}
