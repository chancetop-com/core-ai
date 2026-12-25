package ai.core.cli.hub;

import java.util.Locale;

/**
 * Paste-ready guide for shell-capable agents (Claude Code, Codex, CI scripts) to
 * discover and use company tools and skills through {@code core-ai-cli}. Both
 * {@code mcp instructions} and {@code skill instructions} print the same merged
 * document; {@code --format} only changes the heading style.
 *
 * @author stephen
 */
public final class HubInstructions {
    private static final String BODY = """
            Tools:  core-ai-cli mcp search "<what you need>" --json
                    core-ai-cli mcp describe <server>/<tool> --json      # read input_schema before calling
                    core-ai-cli mcp call <server>/<tool> --args '<json>' --json
            Do NOT guess tool names.
            API tools: core-ai-cli api-tool search "<need>" --json -> api-tool describe <app>/<svc>/<op> --json -> api-tool call <app>/<svc>/<op> --args '<json>' --json
            Exit 1 with status_code >= 400 = the backend rejected the request; read "text" for the error body.
            Skills: when a task matches a known workflow, first check for a skill:
              1. Discover: core-ai-cli skill search "<topic>" --json
              2. Read:     core-ai-cli skill show <namespace>/<name> --raw   # prints SKILL.md; follow its instructions
              3. Optional: core-ai-cli skill pull <namespace>/<name> --to .claude/skills   # install for reuse
            Skill scripts: write them with the core_ai_session Python SDK — `from core_ai_session import session`
              picks the transport (session hub in a sandbox, this CLI on your machine), so one script runs in both places;
              never read *_TOKEN/*_KEY env vars or hand-roll HTTP clients. How-to: core-ai-cli skill show Stephen/core-ai-cli-manual
            Agents: when a sub-task fits a specialist better than you, delegate:
              1. core-ai-cli agent search "<capability>" --json
              2. core-ai-cli agent run <id> --task "<self-contained task with all context>" --json
                 exit 0 = done (read "output"); exit 7 = it needs input: inspect "input_request", then
                 core-ai-cli agent reply <task_id> --approve|--deny|--message "..." --json;
                 exit 6 = still running: core-ai-cli agent status <task_id>
              3. Continue the same conversation with --context-id <context_id>.
              Never send local files wholesale; send the excerpt the agent needs.
            Knowledge: check the company knowledge spaces before answering from memory or guessing:
              1. List:   core-ai-cli knowledge spaces --json            # spaces you can reach from this CLI
              2. Index:  core-ai-cli knowledge ls <space> --json        # path + title + summary of every document
              3. Search: core-ai-cli knowledge grep <space> "<keywords>" --json   # hits with snippets and citations
              4. Read:   core-ai-cli knowledge read <space> <docId|path> --json   # exact lines; follow "links"
              Propose edits to a NATIVE document with core-ai-cli knowledge propose <space> ... (an editor approves).
            Models: for a one-shot LLM call where you write the prompt yourself (no agent needed):
              core-ai-cli model list --json
              core-ai-cli model call -m <model> --system "..." --user "..." [--attach-file img.png] [--response-schema schema.json] --json
              stateless: pass prior turns with --messages-file; with a schema read "output" (exit 1 = output was not valid JSON).
            Speech: core-ai-cli speech models [--synthesis] --json
                    core-ai-cli speech transcribe <audio-file> [--language zh-CN] --json
                    core-ai-cli speech synthesize "<text>" [--voice <id> | --voice-profile <id>] [--output out.mp3] --json
                    core-ai-cli speech voice list|show|create|delete|consent-text --json
            Exit code 0 = success; parse stdout as JSON. On 4 (permission) stop and tell the user.
            """;

    public static String heading(String format) {
        return switch (format.toLowerCase(Locale.ROOT)) {
            case "claude" -> "## Company tools & skills (core-ai Hub)  # paste into CLAUDE.md";
            case "codex" -> "## Company tools & skills (core-ai Hub)  # paste into AGENTS.md";
            default -> "## Company tools & skills (core-ai Hub)";
        };
    }

    public static String merged(String format) {
        return heading(format) + "\n" + BODY;
    }

    private HubInstructions() {
    }
}
