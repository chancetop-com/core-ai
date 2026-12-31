package ai.core.cli.appserver;

import ai.core.cli.antigravity.AntigravitySessions;

record SessionSidecars(SessionTitleStore titles, EngineSessionModels models, SessionTitleResolver titleResolver,
                       AntigravitySessions antigravity, SessionApprovalMemory approvals, SessionAgentStore agents) {
}
