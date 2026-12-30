package ai.core.server.schedule;

import ai.core.schedule.ScheduledTask;
import ai.core.schedule.ScheduledTaskStore;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.PersonalAssistantStubs;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.QuotaExceededException;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentSchedule;
import ai.core.server.domain.ChannelTarget;
import ai.core.server.domain.TriggerType;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.messaging.CommandPublisher;
import ai.core.server.run.AgentRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * @author Xander
 */
class SchedulerSpendingLimitTest {
    private static final String MESSAGE = "daily spending limit of $5.00 reached";
    private final ApiUserQuotaService quotaService = mock(ApiUserQuotaService.class);
    private final AgentScheduler scheduler = new AgentScheduler();
    private final SessionScheduler sessionScheduler = new SessionScheduler();

    @BeforeEach
    void setUp() {
        var schedule = new AgentSchedule();
        schedule.id = "schedule-1";
        schedule.agentId = "agent-1";
        schedule.userId = "creator";
        schedule.cronExpression = "0 9 * * *";
        schedule.input = "daily report";
        schedule.nextRunAt = ZonedDateTime.now().minusMinutes(1);
        var definition = new AgentDefinition();
        definition.id = "agent-1";
        definition.userId = "owner";
        definition.publishedConfig = new AgentPublishedConfig();
        scheduler.agentScheduleStore = mock(AgentScheduleStore.class);
        when(scheduler.agentScheduleStore.listDue(any())).thenReturn(List.of(schedule));
        when(scheduler.agentScheduleStore.claim(eq("schedule-1"), any(), any())).thenReturn(Boolean.TRUE);
        scheduler.agentDefinitionStore = mock(AgentDefinitionStore.class);
        when(scheduler.agentDefinitionStore.get("agent-1")).thenReturn(Optional.of(definition));
        scheduler.agentRunner = mock(AgentRunner.class);
        scheduler.lifecycleTransitions = mock(AgentRunLifecycleTransitions.class);
        scheduler.personalAssistantService = PersonalAssistantStubs.passThrough();
        scheduler.apiUserQuotaService = quotaService;

        var task = new ScheduledTask();
        task.id = "task-1";
        task.sessionId = "session-1";
        task.userId = "owner";
        task.timezone = "UTC";
        task.cronExpression = "0 9 * * *";
        task.input = "check the numbers";
        sessionScheduler.scheduledTaskStore = mock(ScheduledTaskStore.class);
        when(sessionScheduler.scheduledTaskStore.findDue(any())).thenReturn(List.of(task));
        when(sessionScheduler.scheduledTaskStore.claim(eq("task-1"), any(), any())).thenReturn(Boolean.TRUE);
        sessionScheduler.commandPublisher = mock(CommandPublisher.class);
        sessionScheduler.apiUserQuotaService = quotaService;
    }

    @Test
    void runsTheScheduleBelowTheLimit() {
        scheduler.evaluate();

        verify(quotaService).checkCostQuota("owner");
        verify(scheduler.agentRunner).run(any(), eq("daily report"), eq(TriggerType.SCHEDULE), eq("schedule-1"), any(), nullable(ChannelTarget.class));
        verifyNoInteractions(scheduler.lifecycleTransitions);
    }

    @Test
    void recordsWhyTheScheduleWasSkippedAndDoesNotRepeatIt() {
        limitReached();

        scheduler.evaluate();

        verifyNothingRan();
        var run = ArgumentCaptor.forClass(AgentRun.class);
        verify(scheduler.lifecycleTransitions).insertSkippedInTransaction(run.capture());
        assertEquals(MESSAGE, run.getValue().error);
        assertEquals("schedule-1", run.getValue().scheduleId);
        verify(scheduler.agentScheduleStore, never()).rollback(any(), any(), any());
    }

    @Test
    void sendsNoScheduledChatMessageAtTheLimit() {
        sessionScheduler.evaluate();
        verify(sessionScheduler.commandPublisher).publish(any());

        limitReached();
        sessionScheduler.evaluate();
        verify(sessionScheduler.commandPublisher).publish(any());
    }

    private void verifyNothingRan() {
        verify(scheduler.agentRunner, never()).run(any(), any(), any(), any(), any(), nullable(ChannelTarget.class));
    }

    private void limitReached() {
        doThrow(new QuotaExceededException(MESSAGE)).when(quotaService).checkCostQuota("owner");
    }
}
