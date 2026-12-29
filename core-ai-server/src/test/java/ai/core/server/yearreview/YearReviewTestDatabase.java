package ai.core.server.yearreview;

import core.framework.internal.db.DatabaseImpl;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Objects;

/**
 * The PostgreSQL named by CORE_AI_PG_TEST_URL, with the tables a year review reads and the real migration of its own.
 * Other tests share that database and create the same tables only when they are missing, so these have all their columns.
 */
final class YearReviewTestDatabase {
    static DatabaseImpl open(Class<?>... views) {
        execute("CREATE SCHEMA IF NOT EXISTS app",
            "CREATE TABLE IF NOT EXISTS app.chat_sessions (id text PRIMARY KEY, user_id text NOT NULL, agent_id text, source text, comparison_id text, "
                + "comparison_pair_id text, comparison_variant text, title text, message_count bigint, created_at timestamptz NOT NULL, last_message_at timestamptz, "
                + "notify_on_complete boolean, workspace_id text, workspace_generation bigint, forked_from_session_id text, forked_from_turn_id text, "
                + "forked_from_message_seq bigint, fork_source text, forked_from_share_id text, forked_at timestamptz, detached_no_tools boolean NOT NULL DEFAULT false, "
                + "internal_access_scope text, inherited_knowledge_base_ids jsonb, deleted_at timestamptz, data jsonb NOT NULL, updated_at timestamptz NOT NULL DEFAULT now())",
            "CREATE TABLE IF NOT EXISTS app.chat_messages (id text PRIMARY KEY, session_id text NOT NULL, seq bigint NOT NULL, role text, trace_id text, content text, "
                + "created_at timestamptz NOT NULL, data jsonb NOT NULL, updated_at timestamptz NOT NULL DEFAULT now(), CONSTRAINT uq_chat_messages_session_seq UNIQUE (session_id, seq))",
            "CREATE TABLE IF NOT EXISTS app.agents (id text PRIMARY KEY, user_id text NOT NULL, name text NOT NULL, name_key text, type text NOT NULL, status text NOT NULL, "
                + "system_default boolean, forked_from text, has_published_config boolean NOT NULL DEFAULT false, created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL, data jsonb NOT NULL)",
            "CREATE TABLE IF NOT EXISTS app.media_jobs (id text PRIMARY KEY, user_id text, session_id text, agent_run_id text, state text, media_type text, cost_source text, file_id text, "
                + "artifact_state text, artifact_attempts integer, artifact_claimed_at timestamptz, artifact_next_attempt_at timestamptz, poster_file_id text, poster_attempted_at timestamptz, "
                + "artifact_stored_at timestamptz, updated_at timestamptz, created_at timestamptz, completed_at timestamptz, data jsonb NOT NULL)",
            migration("/db/migration/V84__year_review_letters.sql"));
        var database = new DatabaseImpl("year-review-test");
        database.url(url());
        database.user = user();
        database.password = password();
        for (var view : views) database.view(view);
        return database;
    }

    /** Schema changes bypass the framework, which explains every statement it runs. */
    static void execute(String... statements) {
        try (var connection = DriverManager.getConnection(url(), user(), password());
             var statement = connection.createStatement()) {
            for (var sql : statements) statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String migration(String path) {
        try (var stream = Objects.requireNonNull(YearReviewTestDatabase.class.getResourceAsStream(path))) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String url() {
        return System.getenv("CORE_AI_PG_TEST_URL");
    }

    private static String user() {
        return System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai");
    }

    private static String password() {
        return System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai");
    }

    private YearReviewTestDatabase() {
    }
}
