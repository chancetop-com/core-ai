package ai.core.server.yearreview;

import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.User;
import ai.core.server.yearreview.YearReviewStats.Creations;
import ai.core.server.yearreview.YearReviewStats.FavouriteAgent;
import ai.core.server.yearreview.YearReviewStatsStore.AgentUse;
import ai.core.server.yearreview.YearReviewStatsStore.MessageSlot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class YearReviewStatsServiceTest {
    private static final YearReviewPeriod PERIOD = YearReviewFixtures.PERIOD;

    private static AgentDefinition agent(String owner, AgentStatus status) {
        var agent = new AgentDefinition();
        agent.id = "a";
        agent.userId = owner;
        agent.status = status;
        agent.name = "new-name-in-the-draft";
        agent.publishedName = "menu-writer";
        return agent;
    }

    private final YearReviewStatsService service = new YearReviewStatsService();
    private final User user = new User();

    @BeforeEach
    void setUp() {
        user.id = "li.wei@example.com";
        service.statsStore = mock(YearReviewStatsStore.class);
        service.agentStore = mock(AgentDefinitionStore.class);
        when(service.statsStore.creations(any(), any(), any())).thenReturn(YearReviewFixtures.NOTHING_MADE);
        when(service.statsStore.firstRecord()).thenReturn(Optional.empty());
        when(service.agentStore.get(any())).thenReturn(Optional.empty());
    }

    @Test
    void putsTheYearTogether() {
        when(service.statsStore.messageSlots(user.id, PERIOD.from(), PERIOD.to())).thenReturn(List.of(new MessageSlot(ZonedDateTime.parse("2026-05-01T04:00:00Z"), 9)));
        when(service.statsStore.agentUse(user.id, PERIOD.from(), PERIOD.to())).thenReturn(List.of(new AgentUse("a", 3, 30), new AgentUse(null, 1, 20), new AgentUse("b", 2, 10)));
        when(service.agentStore.get("a")).thenReturn(Optional.of(agent("chef@example.com", AgentStatus.PUBLISHED)));
        when(service.statsStore.creations(user.id, PERIOD.from(), PERIOD.to())).thenReturn(new Creations(8, 3, 2));

        var stats = service.collect(user, PERIOD);

        assertEquals(9, stats.activity().messages());
        assertEquals(6, stats.conversations().total());
        assertEquals(2, stats.conversations().distinctAgents());
        assertEquals(new FavouriteAgent("menu-writer", false), stats.conversations().favourite());
        assertEquals(new Creations(8, 3, 2), stats.creations());
        assertFalse(stats.isEmpty());
    }

    @Test
    void showsAnAgentUnderTheNameThePersonKnowsItBy() {
        assertEquals("menu-writer", favouriteName(agent("chef@example.com", AgentStatus.PUBLISHED)));
        assertEquals("new-name-in-the-draft", favouriteName(agent(user.id, AgentStatus.PUBLISHED)));
        assertNull(favouriteName(agent("chef@example.com", AgentStatus.DRAFT)), "withdrawn by its owner");

        var withDisplayName = agent("chef@example.com", AgentStatus.PUBLISHED);
        withDisplayName.publishedDisplayName = "Menu Writer";
        assertEquals("Menu Writer", favouriteName(withDisplayName));
        var beforeNamesWerePublished = agent("chef@example.com", AgentStatus.PUBLISHED);
        beforeNamesWerePublished.publishedName = null;
        assertEquals("new-name-in-the-draft", favouriteName(beforeNamesWerePublished));
    }

    @Test
    void theRunnerUpIsNotTheFavouriteWhenTheFirstOneIsGone() {
        when(service.statsStore.agentUse(user.id, PERIOD.from(), PERIOD.to())).thenReturn(List.of(new AgentUse("deleted", 4, 40), new AgentUse("a", 3, 30)));
        when(service.agentStore.get("a")).thenReturn(Optional.of(agent(user.id, AgentStatus.PUBLISHED)));

        var conversations = service.collect(user, PERIOD).conversations();

        assertNull(conversations.favourite());
        assertEquals(2, conversations.distinctAgents());
    }

    @Test
    void theSharedAssistantAndTheirOwnCopyAreOneAssistant() {
        var ownCopy = PersonalAssistantService.personalAssistantId(user.id);
        when(service.statsStore.agentUse(user.id, PERIOD.from(), PERIOD.to())).thenReturn(List.of(new AgentUse("a", 9, 50),
            new AgentUse(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, 5, 30), new AgentUse(ownCopy, 4, 25)));

        var conversations = service.collect(user, PERIOD).conversations();

        assertEquals(2, conversations.distinctAgents());
        assertEquals(new FavouriteAgent("Assistant", true), conversations.favourite());
    }

    @Test
    void saysSinceWhenChatsWereKeptOnlyIfThatWasDuringTheYear() {
        assertNull(service.collect(user, PERIOD).recordsSince());
        when(service.statsStore.firstRecord()).thenReturn(Optional.of(ZonedDateTime.parse("2026-04-13T23:30:00Z")));
        assertEquals(LocalDate.of(2026, 4, 14), service.collect(user, PERIOD).recordsSince());
        when(service.statsStore.firstRecord()).thenReturn(Optional.of(ZonedDateTime.parse("2025-12-31T18:00:00Z")));
        assertNull(service.collect(user, PERIOD).recordsSince());
    }

    @Test
    void aPersonWithoutActivityHasAnEmptyYear() {
        var stats = service.collect(user, PERIOD);

        assertTrue(stats.isEmpty());
        assertEquals(0, stats.conversations().total());
        assertNull(stats.conversations().favourite());
    }

    private String favouriteName(AgentDefinition agent) {
        when(service.statsStore.agentUse(user.id, PERIOD.from(), PERIOD.to())).thenReturn(List.of(new AgentUse("a", 3, 30)));
        when(service.agentStore.get("a")).thenReturn(Optional.of(agent));
        var favourite = service.collect(user, PERIOD).conversations().favourite();
        return favourite == null ? null : favourite.name();
    }
}
