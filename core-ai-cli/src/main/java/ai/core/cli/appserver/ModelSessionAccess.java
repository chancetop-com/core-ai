package ai.core.cli.appserver;

import java.util.List;

/**
 * Narrow session boundary used by {@link ModelSettingsApi} so model RPC logic can be tested without
 * bootstrapping the full engine registry.
 *
 * @author stephen
 */
interface ModelSessionAccess {
    static ModelSessionAccess of(EngineSessionRegistry registry) {
        return new RegistryAccess(registry);
    }

    EngineSession find(String sessionId);

    SessionModelStore.Entry storedModel(String sessionId);

    EngineSessionModels.ResolvedConnection resolveStoredConnection(SessionModelStore.Entry entry);

    List<String> applyModel(String model, String connectionId, String sessionId);

    final class RegistryAccess implements ModelSessionAccess {
        private final EngineSessionRegistry registry;

        private RegistryAccess(EngineSessionRegistry registry) {
            this.registry = registry;
        }

        @Override
        public EngineSession find(String sessionId) {
            return registry.find(sessionId);
        }

        @Override
        public SessionModelStore.Entry storedModel(String sessionId) {
            return registry.storedModel(sessionId);
        }

        @Override
        public EngineSessionModels.ResolvedConnection resolveStoredConnection(SessionModelStore.Entry entry) {
            return registry.resolveStoredConnection(entry);
        }

        @Override
        public List<String> applyModel(String model, String connectionId, String sessionId) {
            return registry.applyModel(model, connectionId, sessionId);
        }
    }
}
