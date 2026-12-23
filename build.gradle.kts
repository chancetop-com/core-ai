apply(plugin = "project")

plugins {
    `java-library`
    `maven-publish`
}


repositories {
    mavenCentral()
}

subprojects {
    group = "com.chancetop"

    repositories {
        mavenLocal()
        maven {
            url = uri("https://neowu.github.io/maven-repo/")
            content {
                includeGroupByRegex("core\\.framework.*")
            }
        }
        maven {
            url = uri("https://chancetop-com.github.io/maven-repo/")
            content {
                includeGroupByRegex("com\\.chancetop.*")
            }
        }
    }

    if (!plugins.hasPlugin("java")) {
        return@subprojects
    }

    if (project.name == "core-ai" || project.name == "core-ai-api" || project.name.startsWith("core-ai-vectorstore-")) {
        the<JavaPluginExtension>().withSourcesJar()
        apply(plugin = "maven-publish")
        publishing {
            publications {
                create<MavenPublication>("maven") {
                    from(components["java"])
                    pom {
                        licenses {
                            license {
                                name.set("MIT + NO CLAUDE License (MITNC-1.0)")
                                url.set("https://github.com/chancetop-com/core-ai/blob/master/LICENSE")
                            }
                        }
                    }
                }
            }

            repositories {
                maven {
                    url = uri(System.getenv("MAVEN_REPO") ?: "${System.getProperty("user.home")}/.m2/repository")
                }
            }
        }
    }
}

configure(
    subprojects.filter {
        it.name.endsWith("-service") ||
                it.name.endsWith("-server") ||
                it.name.matches(Regex("(-|\\w)+-service-v\\d+$")) ||
                it.name.endsWith("-site") ||
                it.name.matches(Regex("(-|\\w)+-site-v\\d+$")) ||
                it.name.endsWith("-portal") ||
                it.name.endsWith("-cronjob")
    }
) {
    apply(plugin = "app")
    dependencies {
        implementation("core.framework:core-ng:${Versions.CORE_FRAMEWORK_VERSION}")
        testImplementation("core.framework:core-ng-test:${Versions.CORE_FRAMEWORK_VERSION}")
    }
}


val useLocalProjects = System.getenv("CORE_AI_USE_LOCAL_PROJECTS")?.toBoolean() ?: false
project(":core-ai") {
    apply(plugin = "java-library")
    version = ProjectVersions.CORE_AI_VERSION
    dependencies {
        implementation(project(":core-ai-api"))
        implementation("core.framework:core-ng:${Versions.CORE_FRAMEWORK_VERSION}")
        compileOnly("com.github.spotbugs:spotbugs-annotations:4.9.8")
        testCompileOnly("com.github.spotbugs:spotbugs-annotations:4.9.8")
        testImplementation("core.framework:core-ng-test:${Versions.CORE_FRAMEWORK_VERSION}")
        api("com.fasterxml.jackson.core:jackson-core:${Versions.JACKSON_VERSION}")
        implementation("com.github.spullara.mustache.java:compiler:${Versions.MUSTACHE_JAVA_VERSION}")
        implementation("com.knuddels:jtokkit:${Versions.JTOKKIT_VERSION}")
        // tricky part: self-defined sse module
        implementation("com.fasterxml.jackson.core:jackson-databind:${Versions.JACKSON_VERSION}")
        implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:${Versions.JACKSON_VERSION}")
        implementation("io.undertow:undertow-core:${Versions.UNDERTOW_CORE_VERSION}")
        // previously resolved transitively via milvus-sdk-java; declared explicitly now that vector stores are split out
        implementation("com.squareup.okhttp3:okhttp:${Versions.OKHTTP_VERSION}")
        implementation("org.apache.commons:commons-lang3:3.12.0")
        implementation("org.jetbrains:annotations:13.0")
        // OpenTelemetry for tracing
        implementation("io.opentelemetry:opentelemetry-api:${Versions.OPENTELEMETRY_VERSION}")
        implementation("io.opentelemetry:opentelemetry-sdk:${Versions.OPENTELEMETRY_VERSION}")
        implementation("io.opentelemetry:opentelemetry-exporter-otlp:${Versions.OPENTELEMETRY_VERSION}")
        compileOnly("io.opentelemetry:opentelemetry-api-incubator:${Versions.OPENTELEMETRY_VERSION}-alpha")
        // mirror the incubator on the test compile classpath so spotbugsTest can resolve
        // otel classes referencing incubator types during analysis
        testCompileOnly("io.opentelemetry:opentelemetry-api-incubator:${Versions.OPENTELEMETRY_VERSION}-alpha")
        // MCP SDK — keep the Jackson 2 adapter explicit because the `mcp` convenience
        // artifact switched its default JSON implementation to Jackson 3 in SDK 1.x.
        api("io.modelcontextprotocol.sdk:mcp-core:${Versions.MCP_SDK_VERSION}")
        api("io.modelcontextprotocol.sdk:mcp-json-jackson2:${Versions.MCP_SDK_VERSION}")
        // SnakeYAML for Skills YAML frontmatter parsing
        implementation("org.yaml:snakeyaml:${Versions.SNAKEYAML_VERSION}")
        // Jsoup for HTML parsing (DuckDuckGo search provider)
        implementation("org.jsoup:jsoup:${Versions.JSOUP_VERSION}")
        implementation("com.google.auth:google-auth-library-oauth2-http:${Versions.GOOGLE_AUTH_VERSION}")
    }
    tasks.register("ciCheck") {
        group = "verification"
        description = "Runs production-focused Core AI verification for CI."
        dependsOn(
            "checkstyleMain",
            "checkstyleTest",
            "pmdMain",
            "pmdTest",
            "spotbugsMain",
            "test"
        )
    }
}


project(":core-ai-api") {
    version = ProjectVersions.CORE_AI_API_VERSION
    dependencies {
        implementation("core.framework:core-ng-api:${Versions.CORE_FRAMEWORK_VERSION}")
    }
}


project(":core-ai-vectorstore-milvus") {
    apply(plugin = "java-library")
    version = ProjectVersions.CORE_AI_VERSION
    dependencies {
        implementation(project(":core-ai"))
        implementation("core.framework:core-ng:${Versions.CORE_FRAMEWORK_VERSION}")
        implementation("org.slf4j:slf4j-api:2.0.17")
        api("io.milvus:milvus-sdk-java:${Versions.MILVUS_JAVA_VERSION}")
        // align all io.grpc artifacts (see Versions.GRPC_VERSION); published to consumers via Gradle module metadata / pom dependencyManagement
        api(platform("io.grpc:grpc-bom:${Versions.GRPC_VERSION}"))
        compileOnly("com.github.spotbugs:spotbugs-annotations:4.9.8")
        testCompileOnly("com.github.spotbugs:spotbugs-annotations:4.9.8")
        testImplementation("core.framework:core-ng-test:${Versions.CORE_FRAMEWORK_VERSION}")
    }
}


project(":core-ai-vectorstore-hnswlib") {
    apply(plugin = "java-library")
    version = ProjectVersions.CORE_AI_VERSION
    dependencies {
        implementation(project(":core-ai"))
        implementation("core.framework:core-ng:${Versions.CORE_FRAMEWORK_VERSION}")
        api("com.github.jelmerk:hnswlib-core:${Versions.HNSWLIB_JAVA_VERSION}")
        api("com.github.jelmerk:hnswlib-utils:${Versions.HNSWLIB_JAVA_VERSION}")
        compileOnly("com.github.spotbugs:spotbugs-annotations:4.9.8")
        testCompileOnly("com.github.spotbugs:spotbugs-annotations:4.9.8")
        testImplementation("core.framework:core-ng-test:${Versions.CORE_FRAMEWORK_VERSION}")
    }
}


project(":core-ai-server") {
    apply(plugin = "app")
    tasks.register<Exec>("npmInstallServer") {
        group = "build"
        workingDir = rootDir.resolve("core-ai-frontend")
        commandLine(Frontend.commandLine(listOf("npm", "install", "--legacy-peer-deps")))
    }
    tasks.register<Exec>("buildFrontendServer") {
        group = "build"
        dependsOn("npmInstallServer")
        workingDir = rootDir.resolve("core-ai-frontend")
        commandLine(Frontend.commandLine(listOf("npm", "run", "build")))
    }
    tasks.register<Copy>("copyFrontendServer") {
        group = "build"
        dependsOn("buildFrontendServer")
        from(rootDir.resolve("core-ai-frontend/build/dist"))
        into(layout.buildDirectory.dir("install/core-ai-server/web"))
    }
    tasks.named("installDist") {
        finalizedBy("copyFrontendServer")
    }
    dependencies {
        implementation(project(":core-ai"))
        implementation(project(":core-ai-api"))
        // PostgreSQL JDBC driver, only loaded when sys.dataset.store=postgresql (dataset PoC)
        runtimeOnly("org.postgresql:postgresql:${Versions.POSTGRESQL_JDBC_VERSION}")
        testRuntimeOnly("org.postgresql:postgresql:${Versions.POSTGRESQL_JDBC_VERSION}")
        // Flyway schema migrations run automatically at server startup (scripts: classpath db/migration)
        implementation("org.flywaydb:flyway-core:${Versions.FLYWAY_VERSION}")
        runtimeOnly("org.flywaydb:flyway-database-postgresql:${Versions.FLYWAY_VERSION}")
        // vector store backends discovered via ServiceLoader at runtime when sys.milvus.* / sys.hnswlib.* are configured
        runtimeOnly(project(":core-ai-vectorstore-milvus"))
        runtimeOnly(project(":core-ai-vectorstore-hnswlib"))
        implementation("core.framework:core-ng:${Versions.CORE_FRAMEWORK_VERSION}")
        // BouncyCastle for password hashing
        implementation("org.bouncycastle:bcprov-jdk18on:1.79")
        // Jackson for trace JSON serialization
        implementation("com.fasterxml.jackson.core:jackson-databind:${Versions.JACKSON_VERSION}")
        implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310:${Versions.JACKSON_VERSION}")
        // OTLP protobuf for trace ingestion
        implementation("io.opentelemetry.proto:opentelemetry-proto:${Versions.OPENTELEMETRY_PROTO_VERSION}")
        // OpenTelemetry SDK for local SpanProcessor
        implementation("io.opentelemetry:opentelemetry-sdk:${Versions.OPENTELEMETRY_VERSION}")
        implementation("io.opentelemetry:opentelemetry-api:${Versions.OPENTELEMETRY_VERSION}")
        // SpotBugs annotations for SuppressFBWarnings
        compileOnly("com.github.spotbugs:spotbugs-annotations:4.9.8")
        testCompileOnly("com.github.spotbugs:spotbugs-annotations:4.9.8")
        // SpotBugs analyzes bytecode from core-ai; expose its implementation-only types as analysis auxiliaries.
        compileOnly("io.undertow:undertow-core:${Versions.UNDERTOW_CORE_VERSION}")
        compileOnly("com.google.auth:google-auth-library-oauth2-http:${Versions.GOOGLE_AUTH_VERSION}")
        compileOnly("com.squareup.okhttp3:okhttp:${Versions.OKHTTP_VERSION}")
        compileOnly("com.knuddels:jtokkit:${Versions.JTOKKIT_VERSION}")
        testCompileOnly("com.google.auth:google-auth-library-oauth2-http:${Versions.GOOGLE_AUTH_VERSION}")
        testImplementation("org.apache.commons:commons-lang3:3.12.0")
        // Redis client for distributed messaging
        implementation("redis.clients:jedis:${Versions.JEDIS_VERSION}")
        // Kafka client for Admin hot-toggleable async invocation transport
        implementation("org.apache.kafka:kafka-clients:4.1.1")
        // Pure-Java video frame extraction for generation posters; no host ffmpeg required
        implementation("org.jcodec:jcodec:${Versions.JCODEC_VERSION}")
        implementation("org.jcodec:jcodec-javase:${Versions.JCODEC_VERSION}")
        testImplementation("core.framework:core-ng-test:${Versions.CORE_FRAMEWORK_VERSION}")
    }
    tasks.withType<Test> {
        setProperty("failOnNoDiscoveredTests", false)
    }
    // Test sources reach runtime-only types (for example undertow handlers) through core-ai;
    // without them SpotBugs aborts analysis with exit code 3 instead of reporting findings.
    tasks.named<com.github.spotbugs.snom.SpotBugsTask>("spotbugsTest") {
        auxClassPaths.from(configurations.testRuntimeClasspath.get())
    }
}

project(":core-ai-cli") {
    apply(plugin = "application")
    apply(plugin = "native-app")
    the<JavaApplication>().mainClass.set("Main")
    the<JavaApplication>().applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
    dependencies {
        implementation(project(":core-ai"))
        implementation(project(":core-ai-api"))
        implementation("core.framework:core-ng-api:${Versions.CORE_FRAMEWORK_VERSION}")
        implementation("org.slf4j:slf4j-api:2.0.17")
        implementation("com.fasterxml.jackson.core:jackson-databind:${Versions.JACKSON_VERSION}")
        // JLine 3 for modern CLI experience
        implementation("org.jline:jline-terminal:${Versions.JLINE_VERSION}")
        implementation("org.jline:jline-terminal-ffm:${Versions.JLINE_VERSION}")
        implementation("org.jline:jline-reader:${Versions.JLINE_VERSION}")
        implementation("org.jline:jline-style:${Versions.JLINE_VERSION}")
        // picocli for CLI arg parsing (GraalVM native-image friendly)
        implementation("info.picocli:picocli:${Versions.PICOCLI_VERSION}")
        annotationProcessor("info.picocli:picocli-codegen:${Versions.PICOCLI_VERSION}")
        // ACP (Agent Client Protocol) SDK — stdio transport for --acp-agent mode
        implementation("com.agentclientprotocol:acp-core:0.11.0")
        implementation("com.agentclientprotocol:acp-agent-support:0.11.0")
        // Project Reactor (required by ACP SDK)
        implementation(platform("io.projectreactor:reactor-bom:2024.0.1"))
        implementation("io.projectreactor:reactor-core")
        // GraalVM SDK for native-image Feature (compile-time only)
        compileOnly("org.graalvm.sdk:nativeimage:${Versions.GRAALVM_SDK_VERSION}")
        compileOnly("com.github.spotbugs:spotbugs-annotations:4.9.8")
        testCompileOnly("com.github.spotbugs:spotbugs-annotations:4.9.8")
        testImplementation("core.framework:core-ng-test:${Versions.CORE_FRAMEWORK_VERSION}")
    }
    tasks.register("releaseCheck") {
        group = "verification"
        description = "Runs CLI-scoped verification required before building release binaries."
        dependsOn(
            "checkstyleMain",
            "checkstyleTest",
            "pmdMain",
            "pmdTest",
            "spotbugsMain",
            "spotbugsTest",
            "test"
        )
    }
    // SpotBugs' default aux classpath is the compile classpath, which hides the CLI's
    // transitive runtime deps (core-ng, otel, google-auth pulled in by core-ai classes).
    // Missing aux types abort analysis (exit code 3), so analyze against the runtime classpath.
    tasks.named<com.github.spotbugs.snom.SpotBugsTask>("spotbugsMain") {
        auxClassPaths.from(configurations.runtimeClasspath.get())
    }
    // Test classes can reference those same types (an LLM provider subclass reaches core-ng and
    // OpenTelemetry), so the test analysis needs the runtime classpath as well.
    tasks.named<com.github.spotbugs.snom.SpotBugsTask>("spotbugsTest") {
        auxClassPaths.from(configurations.runtimeClasspath.get())
    }
    tasks.withType<JavaExec> {
        standardInput = System.`in`
        jvmArgs("--enable-native-access=ALL-UNNAMED")
        systemProperty("org.jline.terminal.type", "xterm-256color")
        System.getProperty("core.ai.debug")?.let { systemProperty("core.ai.debug", it) }
        outputs.upToDateWhen { false }
    }
}

project(":core-ai-benchmark") {
    apply(plugin = "app")
    dependencies {
        implementation(project(":core-ai"))
        implementation(project(":core-ai-api"))
        implementation("core.framework:core-ng:${Versions.CORE_FRAMEWORK_VERSION}")
        compileOnly("com.github.spotbugs:spotbugs-annotations:4.9.8")
        testCompileOnly("com.github.spotbugs:spotbugs-annotations:4.9.8")
        testImplementation("core.framework:core-ng-test:${Versions.CORE_FRAMEWORK_VERSION}")
    }
    tasks.withType<Test> {
        setProperty("failOnNoDiscoveredTests", false)
    }
}
