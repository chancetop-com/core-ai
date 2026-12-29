package ai.core.server.yearreview;

import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.User;
import ai.core.server.yearreview.YearReviewStats.Conversations;
import ai.core.server.yearreview.YearReviewStats.FavouriteAgent;
import ai.core.server.yearreview.YearReviewStatsStore.AgentUse;
import core.framework.inject.Inject;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Stream;

/**
 * Counts one person's year from what they did themselves. Left out on purpose, because the records do not cover the year
 * or mix in other people's and scheduled work: token usage, agent runs, files, and the date an account was created.
 *
 * @author Xander
 */
public class YearReviewStatsService {
    private static final String PERSONAL_ASSISTANT_NAME = "Assistant";

    /** Everybody shared one default assistant before they got their own copy; both are the same assistant to a person. */
    private static List<AgentUse> mergePersonalAssistant(List<AgentUse> uses, String personalAssistantId) {
        var merged = new LinkedHashMap<String, AgentUse>();
        for (var use : uses) {
            if (use.agentId() == null) continue;
            var id = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID.equals(use.agentId()) ? personalAssistantId : use.agentId();
            merged.merge(id, new AgentUse(id, use.conversations(), use.messages()),
                (left, right) -> new AgentUse(id, left.conversations() + right.conversations(), left.messages() + right.messages()));
        }
        return merged.values().stream().sorted(Comparator.comparingLong(AgentUse::messages).reversed().thenComparing(AgentUse::agentId)).toList();
    }

    /** As it is shown where agents are chosen. What others call an agent in an unpublished draft is not for everybody. */
    private static String nameFor(String userId, AgentDefinition agent) {
        if (userId.equals(agent.userId)) return firstNamed(agent.displayName, agent.name);
        return agent.status == AgentStatus.PUBLISHED ? firstNamed(agent.publishedDisplayName, agent.publishedName, agent.name) : null;
    }

    private static String firstNamed(String... names) {
        return Stream.of(names).filter(name -> name != null && !name.isBlank()).findFirst().orElse(null);
    }

    @Inject
    YearReviewStatsStore statsStore;
    @Inject
    AgentDefinitionStore agentStore;

    public YearReviewStats collect(User user, YearReviewPeriod period) {
        var from = period.from();
        var to = period.to();
        var activity = YearReviewActivity.of(statsStore.messageSlots(user.id, from, to), period.zone());
        var conversations = conversations(user.id, statsStore.agentUse(user.id, from, to));
        return new YearReviewStats(period, activity, conversations, statsStore.creations(user.id, from, to), recordsSince(period));
    }

    private Conversations conversations(String userId, List<AgentUse> uses) {
        long total = 0;
        for (var use : uses) total += use.conversations();
        var ranked = mergePersonalAssistant(uses, PersonalAssistantService.personalAssistantId(userId));
        return new Conversations(total, ranked.size(), ranked.isEmpty() ? null : favourite(userId, ranked.getFirst().agentId()));
    }

    private FavouriteAgent favourite(String userId, String agentId) {
        if (PersonalAssistantService.personalAssistantId(userId).equals(agentId)) return new FavouriteAgent(PERSONAL_ASSISTANT_NAME, true);
        // the runner-up does not become the favourite when this one is gone
        return agentStore.get(agentId).map(agent -> nameFor(userId, agent)).map(name -> new FavouriteAgent(name, false)).orElse(null);
    }

    private LocalDate recordsSince(YearReviewPeriod period) {
        return statsStore.firstRecord()
            .map(first -> first.withZoneSameInstant(period.zone()).toLocalDate())
            .filter(first -> first.isAfter(period.from().toLocalDate()))
            .orElse(null);
    }
}
