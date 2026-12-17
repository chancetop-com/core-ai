package ai.core.server;

import ai.core.server.skill.MarketplaceRepoStore;
import ai.core.server.skill.PgMarketplaceRepoStore;
import ai.core.server.skill.PgSkillNamespaceStore;
import ai.core.server.skill.PgSkillStore;
import ai.core.server.skill.SkillNamespaceStore;
import ai.core.server.skill.SkillStore;
import ai.core.server.skill.telemetry.PgSkillTelemetryStore;
import ai.core.server.skill.telemetry.SkillTelemetryStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class SkillStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(SkillStore.class, bind(PgSkillStore.class));
        bind(SkillNamespaceStore.class, bind(PgSkillNamespaceStore.class));
        bind(MarketplaceRepoStore.class, bind(PgMarketplaceRepoStore.class));
        bind(SkillTelemetryStore.class, bind(PgSkillTelemetryStore.class));
    }
}
