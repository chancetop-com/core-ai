package ai.core.server.web.foryou;

import ai.core.server.domain.ChatSession;
import ai.core.server.domain.FileRecord;
import ai.core.server.domain.HomeTodoDigestRun;
import ai.core.server.domain.UserReport;
import ai.core.server.domain.UserTodo;
import ai.core.server.gateway.MediaJobStore;
import ai.core.server.home.HomeTodoDigestStore;
import ai.core.server.session.ChatMessageService;
import ai.core.server.trace.AnalyticsStatsStore;
import ai.core.server.trace.TraceDailyStatsStore;
import ai.core.server.trace.TraceStore;
import core.framework.inject.Inject;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

public class ForYouService {
    Clock clock = Clock.systemUTC();

    @Inject
    UserReportStore reportStore;

    @Inject
    UserTodoStore todoStore;

    @Inject
    HomeTodoDigestStore digestStore;

    @Inject
    ai.core.server.file.FileRecordStore fileRecordStore;

    @Inject
    TraceStore traceStore;

    @Inject
    TraceDailyStatsStore dailyStatsStore;

    @Inject
    AnalyticsStatsStore analyticsStatsStore;

    @Inject
    MediaJobStore mediaJobStore;

    @Inject
    ChatMessageService chatMessageService;

    // --- Dashboard ---

    public DashboardData dashboard(String userId) {
        var data = new DashboardData();
        data.reportCount = reportStore.count(userId);
        data.todoCount = todoStore.count(userId);
        data.activeTodoCount = todoStore.activeCount(userId);
        var fileQuery = new ai.core.server.file.FileRecordQuery();
        fileQuery.userId = userId;
        data.fileCount = fileRecordStore.count(fileQuery);

        data.recentSessions = chatMessageService.listSessions(userId, List.of("chat"), 0, 5);

        data.recentReports = reportStore.recent(userId, 5);

        fileQuery.limit = 10;
        data.recentFiles = fileRecordStore.find(fileQuery);

        data.activeTodos = todoStore.active(userId);

        return data;
    }

    // --- Reports ---

    public List<UserReport> listReports(String userId) {
        return reportStore.list(userId);
    }

    public UserReport createReport(String userId, String title, String content, String type, List<String> tags) {
        var report = new UserReport();
        report.id = UUID.randomUUID().toString();
        report.userId = userId;
        report.title = title;
        report.content = content;
        report.type = type;
        report.tags = tags;
        report.createdAt = ZonedDateTime.now();
        report.updatedAt = report.createdAt;
        reportStore.insert(report);
        return report;
    }

    public UserReport updateReport(String id, String userId, String title, String content, String type, List<String> tags) {
        var report = reportStore.get(id).orElse(null);
        if (report == null || !userId.equals(report.userId)) return null;
        if (title != null) report.title = title;
        if (content != null) report.content = content;
        if (type != null) report.type = type;
        if (tags != null) report.tags = tags;
        report.updatedAt = ZonedDateTime.now();
        reportStore.replace(report);
        return report;
    }

    public boolean deleteReport(String id, String userId) {
        var report = reportStore.get(id).orElse(null);
        if (report == null || !userId.equals(report.userId)) return false;
        reportStore.delete(id);
        return true;
    }

    // --- TODOs ---

    public List<UserTodo> listTodos(String userId) {
        return todoStore.list(userId);
    }

    public UserTodo createTodo(String userId, String title, String description, String priority, ZonedDateTime dueDate) {
        var todo = new UserTodo();
        todo.id = UUID.randomUUID().toString();
        todo.userId = userId;
        todo.title = title;
        todo.description = description;
        todo.completed = Boolean.FALSE;
        todo.priority = priority;
        todo.dueDate = dueDate;
        todo.source = "MANUAL";
        todo.createdAt = ZonedDateTime.now();
        todo.updatedAt = todo.createdAt;
        todoStore.insert(todo);
        return todo;
    }

    public UserTodo updateTodo(UpdateTodoRequest request) {
        var todo = todoStore.get(request.id).orElse(null);
        if (todo == null || !request.userId.equals(todo.userId)) return null;
        if (request.title != null) todo.title = request.title;
        if (request.description != null) todo.description = request.description;
        if (request.completed != null) todo.completed = request.completed;
        if (request.priority != null) todo.priority = request.priority;
        if (request.dueDate != null) todo.dueDate = request.dueDate;
        todo.updatedAt = ZonedDateTime.now();
        todoStore.replace(todo);
        return todo;
    }

    public boolean deleteTodo(String id, String userId) {
        var todo = todoStore.get(id).orElse(null);
        if (todo == null || !userId.equals(todo.userId)) return false;
        todoStore.delete(id);
        return true;
    }

    /** The daily digest run for this user/date, null when it never ran. */
    public HomeTodoDigestRun todoDigest(String userId, String date) {
        return digestStore.get(userId + ":" + date).orElse(null);
    }

    // --- Files ---

    public List<FileRecord> listFiles(String userId) {
        var query = new ai.core.server.file.FileRecordQuery();
        query.userId = userId;
        query.limit = null;
        return fileRecordStore.find(query);
    }

    // --- Token Usage ---

    public TokenUsageData tokenUsage(String userId, String range, String fromDate, String toDate) {
        var calculator = new ForYouTokenUsageCalculator(traceStore, dailyStatsStore, analyticsStatsStore, mediaJobStore);
        return calculator.compute(userId, range, fromDate, toDate, LocalDate.now(clock));
    }

    public static class TokenUsageData {
        public long totalInputTokens;
        public long totalOutputTokens;
        public long totalTokens;
        public long totalCachedTokens;
        public double totalCostUsd;
        public List<DailyUsageItem> daily;
        public List<HourlyUsageItem> hourly;
        public List<ModelUsageItem> models;
        public MediaUsageData media;
    }

    public static class MediaUsageData {
        public static MediaUsageData empty() {
            var data = new MediaUsageData();
            data.available = true;
            data.daily = List.of();
            data.hourly = List.of();
            data.models = List.of();
            return data;
        }

        public static MediaUsageData unavailable() {
            var data = new MediaUsageData();
            data.available = false;
            data.daily = List.of();
            data.hourly = List.of();
            data.models = List.of();
            return data;
        }

        public boolean available;
        public long imageJobs;
        public long imageCount;
        public double imageCostUsd;
        public long imageUnpricedJobs;
        public long videoJobs;
        public double videoSeconds;
        public long videoUnknownDurationJobs;
        public double videoCostUsd;
        public long videoUnpricedJobs;
        public double totalCostUsd;
        public List<MediaBucketItem> daily;
        public List<MediaBucketItem> hourly;
        public List<MediaModelUsageItem> models;
    }

    public static class MediaBucketItem {
        public String bucket;
        public long imageJobs;
        public long imageCount;
        public double imageCostUsd;
        public long imageUnpricedJobs;
        public long videoJobs;
        public double videoSeconds;
        public long videoUnknownDurationJobs;
        public double videoCostUsd;
        public long videoUnpricedJobs;
        public double totalCostUsd;
    }

    public static class MediaModelUsageItem {
        public String model;
        public String mediaType;
        public long jobCount;
        public long imageCount;
        public double videoSeconds;
        public long unknownDurationJobs;
        public double costUsd;
        public long unpricedJobs;
    }

    public static class HourlyUsageItem {
        public String hour;
        public long inputTokens;
        public long outputTokens;
        public long totalTokens;
        public long cachedTokens;
        public double costUsd;
    }

    public static class ModelUsageItem {
        public String model;
        public long callCount;
        public long inputTokens;
        public long outputTokens;
        public long totalTokens;
        public long cachedTokens;
        public double costUsd;
    }

    public static class DailyUsageItem {
        public String date;
        public long inputTokens;
        public long outputTokens;
        public long totalTokens;
        public long cachedTokens;
        public double costUsd;
    }

    // --- Dashboard DTO ---

    public static class DashboardData {
        public long reportCount;
        public long todoCount;
        public long activeTodoCount;
        public long fileCount;
        public List<ChatSession> recentSessions;
        public List<UserReport> recentReports;
        public List<UserTodo> activeTodos;
        public List<FileRecord> recentFiles;
    }

    public record UpdateTodoRequest(String id, String userId, String title, String description,
                                     Boolean completed, String priority, ZonedDateTime dueDate) { }
}
