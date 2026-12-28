import ai.core.bootstrap.PropertiesFileSource;
import ai.core.cli.CliApp;
import ai.core.cli.CliAppOptions;
import ai.core.cli.DebugLog;
import ai.core.cli.appserver.AppServerCommand;
import ai.core.cli.auth.AuthConfig;
import ai.core.cli.auth.LoginCommand;
import ai.core.cli.hub.McpCommand;
import ai.core.cli.hub.agent.AgentCommand;
import ai.core.cli.hub.apitool.ApiToolCommand;
import ai.core.cli.hub.catalog.CatalogCommand;
import ai.core.cli.hub.dataset.DatasetCommand;
import ai.core.cli.hub.decision.DecisionCommand;
import ai.core.cli.hub.knowledge.KnowledgeCommand;
import ai.core.cli.hub.model.ModelCommand;
import ai.core.cli.hub.plugin.PluginCommand;
import ai.core.cli.hub.report.ReportCommand;
import ai.core.cli.hub.skill.SkillCommand;
import ai.core.cli.speech.SpeechCommand;
import ai.core.cli.tool.ToolCommand;
import ai.core.cli.upgrade.UpgradeChecker;
import ai.core.cli.upgrade.UpgradeDownloader;
import ai.core.cli.utils.PathUtils;
import ai.core.internal.http.InsecureTlsHosts;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.concurrent.Callable;

/**
 * @author stephen
 */
@Command(name = "core-ai-cli", versionProvider = VersionProvider.class, description = "Core-AI CLI agent",
        subcommands = {McpCommand.class, SkillCommand.class, ApiToolCommand.class, AgentCommand.class, ModelCommand.class,
            ReportCommand.class, DatasetCommand.class, DecisionCommand.class, PluginCommand.class, CatalogCommand.class,
            ToolCommand.class, SpeechCommand.class, AppServerCommand.class, KnowledgeCommand.class})
public class Main implements Callable<Integer> {
    public static void main(String[] args) {
        initSlf4j();
        initTls();
        System.exit(new CommandLine(new Main()).execute(args));
    }

    private static void initSlf4j() {
        System.setProperty("slf4j.provider", "ai.core.cli.log.CliLoggerServiceProvider");
        var stderr = System.err;
        System.setErr(new PrintStream(OutputStream.nullOutputStream(), false, stderr.charset()));
        LoggerFactory.getILoggerFactory();
        System.setErr(stderr);
    }

    /** For every command, also those that start no agent and so never read the config file. */
    private static void initTls() {
        InsecureTlsHosts.source(AuthConfig::insecureHosts);
        InsecureTlsHosts.environment(System.getenv(InsecureTlsHosts.ENVIRONMENT));
        if (!Files.isReadable(PathUtils.DEFAULT_CONFIG)) return;
        try {
            var config = PropertiesFileSource.fromFile(PathUtils.DEFAULT_CONFIG);
            InsecureTlsHosts.configure(config.property(InsecureTlsHosts.PROPERTY).orElse(null));
        } catch (UncheckedIOException | IllegalArgumentException e) {
            LoggerFactory.getLogger(Main.class).warn("failed to read {}: {}", PathUtils.DEFAULT_CONFIG, e.getMessage());
        }
    }

    private static Instant parseDeadline(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("invalid deadline '" + value
                    + "'; use ISO-8601, e.g. 2026-10-20T10:34:00Z", e);
        }
    }

    @Option(names = {"-h", "--help"}, usageHelp = true, description = "Show help")
    boolean helpRequested;

    @Option(names = {"-V", "--version"}, versionHelp = true, description = "Show version")
    boolean versionRequested;

    @Option(names = "--debug", description = "Enable debug output")
    boolean debug;

    @Option(names = "--model", description = "Override LLM model name")
    String model;

    @Option(names = "--prompt", description = "Send one prompt, print the response, and exit")
    String prompt;

    @Option(names = "--config", description = "Config file path")
    Path configFile;

    @Option(names = "--dangerously-skip-permissions", description = "Skip all tool approval prompts")
    boolean skipPermissions;

    @Option(names = {"-c", "--continue"}, description = "Resume the most recent session")
    boolean continueSession;

    @Option(names = "--resume", arity = "0..1", fallbackValue = "", paramLabel = "session-id",
            description = "Resume a session: pass a session id to resume it, omit the id to pick from recent sessions")
    String resumeSessionId;

    @Option(names = "--fork", description = "Fork the resumed or continued session into a new session")
    boolean forkSession;

    @Option(names = "--workspace", description = "Set the working directory for the agent session")
    Path workspace;

    @Option(names = "--login", arity = "0..1", fallbackValue = "", paramLabel = "server-url",
            description = "Login to a core-ai-server and exit (optionally pass the server URL; usable outside the REPL)")
    String loginServerUrl;

    @Option(names = "--insecure", description = "Login: accept a self-signed certificate (local server) and remember it")
    boolean loginInsecure;

    @Option(names = "--acp-agent", description = "Start in ACP (Agent Client Protocol) stdio mode for editor integration")
    boolean acpAgent;

    @Option(names = "--upgrade", description = "Download and install the latest CLI version")
    boolean upgrade;

    @Option(names = "--upgrade-dir", description = "Install directory for --upgrade (default: current binary dir or ~/.core-ai/bin/)")
    Path upgradeDir;

    @Option(names = "--time-limit-seconds", description = "Wall-clock time limit for agent execution. Extraction and cleanup run after the agent returns.")
    Integer timeLimitSeconds;

    @Option(names = "--time-budget-seconds", description = "Run budget in wall-clock seconds (0 disables)")
    Integer timeBudgetSeconds;

    @Option(names = "--time-budget-reserve-seconds", description = "Seconds kept in reserve by the time budget")
    Long timeBudgetReserveSeconds;

    @Option(names = "--deadline", description = "Absolute deadline (ISO-8601, e.g. 2026-10-20T10:34:00Z)")
    String deadline;

    @Option(names = "--token-budget", description = "Run budget in prompt+completion tokens (0 disables)")
    Integer tokenBudget;

    @Option(names = "--output-token-budget", description = "Optional cap on completion tokens within the token budget")
    Integer outputTokenBudget;

    @Option(names = "--cost-budget-usd", description = "Run budget in USD (0 disables)")
    Double costBudgetUsd;

    @Option(names = "--budget-reserve-percent", description = "Percentage of the token/cost budget kept in reserve")
    Double budgetReservePercent;

    @Option(names = "--budget-reserve-tokens", description = "Tokens kept in reserve by the token budget")
    Long budgetReserveTokens;

    @Option(names = "--budget-reserve-cost-usd", description = "USD kept in reserve by the cost budget")
    Double budgetReserveCostUsd;

    @Option(names = "--budget-estimate-safety-factor", description = "Prompt-token estimate safety factor (default 1.10)")
    Double budgetEstimateSafetyFactor;

    @Option(names = "--debug-transcript", description = "Print transcript records to stderr as they are written")
    void debugTranscript(boolean enabled) {
        if (enabled) System.setProperty("core.ai.transcript.debug", "true");
    }

    @Override
    public Integer call() {
        if (upgrade) {
            checkUpgrade();
            return 0;
        }
        if (loginServerUrl != null) {
            return LoginCommand.run(loginServerUrl.isEmpty() ? null : loginServerUrl, loginInsecure);
        }
        if (debug) {
            DebugLog.enable();
            System.setProperty("core.ai.debug", "true");
        }
        checkSessionOptions();
        var startedAt = Instant.now();
        var startedAtNanos = System.nanoTime();
        var deadlineValue = parseDeadline(deadline);
        var options = new CliAppOptions(configFile, model, prompt, skipPermissions, continueSession, resumeSessionId, workspace,
                timeLimitSeconds, timeBudgetSeconds, timeBudgetReserveSeconds, deadlineValue, tokenBudget, outputTokenBudget,
                costBudgetUsd, budgetReserveTokens, budgetReserveCostUsd, budgetReservePercent,
                budgetEstimateSafetyFactor, startedAt, startedAtNanos, forkSession);
        if (acpAgent) {
            new CliApp(options).startAcpAgent();
            return 0;
        }
        return new CliApp(options).start();
    }

    void checkSessionOptions() {
        if (continueSession && resumeSessionId != null) {
            throw new CommandLine.ParameterException(new CommandLine(this),
                    "--continue and --resume cannot be used together");
        }
        if (forkSession && !continueSession && resumeSessionId == null) {
            throw new CommandLine.ParameterException(new CommandLine(this),
                    "--fork requires --resume <session-id> or --continue");
        }
    }

    @SuppressWarnings("PMD.SystemPrintln")
    private void checkUpgrade() {
        var checker = new UpgradeChecker();
        var info = checker.check();
        if (info.latestVersion() == null) {
            System.out.println("Failed to check for updates. Please try again later.");
            System.exit(1);
            return;
        }
        if (!info.isNewer()) {
            System.out.println("You are up to date (v" + info.currentVersion() + ")");
            return;
        }

        System.out.println("New version available: v" + info.latestVersion() + " (current: v" + info.currentVersion() + ")");
        System.out.println("Package: " + UpgradeDownloader.archiveFileName());

        Path installDir = upgradeDir != null ? upgradeDir : UpgradeDownloader.resolveInstallDir();
        try {
            System.out.println("Downloading to " + installDir + "...");
            Path downloaded = UpgradeDownloader.download(info.latestVersion(), installDir);

            Path currentBinary = UpgradeDownloader.findCurrentBinary();
            if (currentBinary != null) {
                Path replaced = UpgradeDownloader.tryReplaceCurrent(downloaded, currentBinary);
                if (UpgradeDownloader.isUpgradeScheduled(currentBinary)) {
                    System.out.println("Update scheduled — it completes automatically; restart to use v" + info.latestVersion() + ".");
                } else if (replaced.equals(currentBinary)) {
                    System.out.println("Replaced " + currentBinary.getFileName() + ". Restart to use v" + info.latestVersion());
                } else {
                    System.out.println("Saved as " + replaced);
                    System.out.println("Start it to use v" + info.latestVersion());
                }
            } else {
                System.out.println("Downloaded to " + downloaded);
                System.out.println("Run: " + downloaded);
            }

            if (!UpgradeDownloader.isInPath(installDir)) {
                System.out.println();
                System.out.println("Install directory is not in PATH:");
                System.out.println(UpgradeDownloader.pathSetupInstructions(installDir));
            }
        } catch (UpgradeDownloader.UpgradeException e) {
            System.err.println("Upgrade failed: " + e.getMessage());
            System.exit(1);
        }
    }
}
