import org.flywaydb.gradle.task.AbstractFlywayTask
import org.flywaydb.gradle.task.FlywayMigrateTask
import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Task

plugins {
    id("org.flywaydb.flyway")
}

val traceMigrateTaskName = "flywayMigrateTrace"
val migrationDir = file("src/main/resources/db/migration")

tasks.withType<AbstractFlywayTask>()
    .matching { it.name != traceMigrateTaskName }
    .configureEach {
        notCompatibleWithConfigurationCache("https://github.com/flyway/flyway/issues/4107")

        val env = project.findProperty("env")
        val propertyFile = if (env == null) {
            file("src/main/resources/flyway.properties")
        } else {
            file("conf/${env}/resources/flyway.properties")
        }
        val flywayTask = this
        val originalActions = actions.toList()
        actions = listOf(Action<Task> {
            if (!migrationDir.exists()) throw Error("$migrationDir does not exist")

            val envUrl = DBMigration.envOrNull("FLYWAY_URL")
            val envUser = DBMigration.envOrNull("FLYWAY_USER")
            val envPassword = DBMigration.envOrNull("FLYWAY_PASSWORD")

            val fileProperties = if (propertyFile.exists()) {
                DBMigration.loadProperties(propertyFile)
            } else if (envUrl != null) {
                emptyMap()
            } else {
                throw Error("$propertyFile does not exist")
            }

            val resolvedUrl = envUrl ?: fileProperties["flyway.url"]
            val rawUser = envUser ?: fileProperties["flyway.user"]
            val rawPassword = envPassword ?: fileProperties["flyway.password"]
            val (resolvedUser, resolvedPassword) = DBMigration.resolveCredentials(resolvedUrl, rawUser, rawPassword)
            val requestedBaselineVersion = System.getProperty("flyway.baselineVersion")

            flywayTask.configurations = arrayOf("runtimeClasspath")
            flywayTask.placeholderReplacement = false
            flywayTask.url = resolvedUrl
            flywayTask.user = resolvedUser
            flywayTask.password = resolvedPassword
            if (requestedBaselineVersion != null) {
                flywayTask.baselineOnMigrate = true
                flywayTask.baselineVersion = requestedBaselineVersion
            }

            val systemOverrides = linkedMapOf<String, String>()
            if (System.getProperty("flyway.url") == null && System.getenv("FLYWAY_URL") != null && envUrl == null && resolvedUrl != null) {
                systemOverrides["flyway.url"] = resolvedUrl
            }
            if (System.getProperty("flyway.user") == null && (rawUser == "iam/gcloud" || (System.getenv("FLYWAY_USER") != null && envUser == null)) && resolvedUser != null) {
                systemOverrides["flyway.user"] = resolvedUser
            }
            if (System.getProperty("flyway.password") == null && (rawUser == "iam/gcloud" || (System.getenv("FLYWAY_PASSWORD") != null && envPassword == null)) && resolvedPassword != null) {
                systemOverrides["flyway.password"] = resolvedPassword
            }

            DBMigration.withSystemProperties(systemOverrides) {
                originalActions.forEach { it.execute(this) }
            }
        })
    }

val flywayMigrateTrace = tasks.register<FlywayMigrateTask>(traceMigrateTaskName) {
    description = "Migrates the dedicated trace PostgreSQL database configured via SYS_TRACE_DB_URL."
    notCompatibleWithConfigurationCache("https://github.com/flyway/flyway/issues/4107")
    mustRunAfter(tasks.named("flywayMigrate"))

    val flywayTask = this
    val originalActions = actions.toList()
    actions = listOf(Action<Task> {
        if (!migrationDir.exists()) throw Error("$migrationDir does not exist")

        val traceUrl = DBMigration.envOrNull("SYS_TRACE_DB_URL")
            ?: throw GradleException("SYS_TRACE_DB_URL is not set; set SYS_TRACE_DB_URL to the dedicated trace PostgreSQL")
        val rawUser = DBMigration.envOrNull("SYS_TRACE_DB_USER") ?: DBMigration.envOrNull("SYS_DB_USER")
        val rawPassword = DBMigration.envOrNull("SYS_TRACE_DB_PASSWORD") ?: DBMigration.envOrNull("SYS_DB_PASSWORD")
        val (resolvedUser, resolvedPassword) = DBMigration.resolveCredentials(traceUrl, rawUser, rawPassword)
        val requestedBaselineVersion = System.getProperty("flyway.baselineVersion")

        logger.lifecycle("Migrating dedicated trace database: {}", DBMigration.sanitizeJdbcUrl(traceUrl))

        flywayTask.configurations = arrayOf("runtimeClasspath")
        flywayTask.placeholderReplacement = false
        flywayTask.url = traceUrl
        flywayTask.user = resolvedUser
        flywayTask.password = resolvedPassword
        // V1__dataset.sql runs "ALTER ROLE core_ai SET search_path = app, dataset", so after the first
        // migration the connection's current_schema() is app; Flyway falls back to it when no schema is
        // declared and then cannot find the history table created in public, failing the next run with
        // "non-empty schema app but no schema history table". Pin it so repeated runs stay idempotent.
        flywayTask.defaultSchema = "public"
        if (requestedBaselineVersion != null) {
            flywayTask.baselineOnMigrate = true
            flywayTask.baselineVersion = requestedBaselineVersion
        }

        val systemOverrides = linkedMapOf(
            "flyway.url" to traceUrl,
            "flyway.user" to (resolvedUser ?: ""),
            "flyway.password" to (resolvedPassword ?: "")
        )
        DBMigration.withSystemProperties(systemOverrides) {
            originalActions.forEach { it.execute(this) }
        }
    })
}

tasks.register("flywayMigrateAll") {
    group = "Flyway"
    description = "Migrates the main database, and the dedicated trace database when SYS_TRACE_DB_URL is set."
    notCompatibleWithConfigurationCache("https://github.com/flyway/flyway/issues/4107")

    val traceUrl = DBMigration.envOrNull("SYS_TRACE_DB_URL")
    dependsOn("flywayMigrate")
    if (traceUrl != null) {
        dependsOn(flywayMigrateTrace)
    }
    doLast {
        if (traceUrl == null) {
            logger.info("trace database not configured, skipped")
        }
    }
}
