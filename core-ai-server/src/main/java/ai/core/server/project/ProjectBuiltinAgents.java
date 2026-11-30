package ai.core.server.project;

import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolSourceType;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * The builtin definitions behind the project feature: three LLM_CALL writers (attribution, subject
 * analysis, playbook drafting) driven directly by the analysis jobs or the playbook endpoint, and one
 * AGENT renderer (report rendering — a single LLM call cannot emit a full HTML report, so the
 * renderer writes it section by section through the append_report_section tool). Defaults live here
 * so both the creation migrations and the admin reset endpoint apply the same content; the prompts
 * and response schemas are user-editable in the UI (reset restores these defaults).
 *
 * @author stephen
 */
public final class ProjectBuiltinAgents {
    public static final String ATTRIBUTOR = "project-attributor";
    public static final String SUBJECT_ANALYZER = "project-subject-analyzer";
    public static final String REPORT_RENDERER = "project-report-renderer";
    public static final String PLAYBOOK_WRITER = "project-playbook-writer";

    public static final String ATTRIBUTOR_DESCRIPTION = "Attributes the targets listed in the query to project subjects and proposes new subjects for untracked entities. The query is the playbook + SUBJECTS list + digest of the unattributed targets; the result is applied to the attribution table automatically.";
    public static final String SUBJECT_ANALYZER_DESCRIPTION = "Derives ONE subject's status/KPIs/action items/notes from the query (playbook + subject context + current state + material digest); the result is applied automatically.";
    public static final String PLAYBOOK_WRITER_DESCRIPTION = "Drafts the project playbook (what a subject is, the process, the KPI methodology) from the query: project definition + members + existing subjects + samples of the members' recent material. The draft is returned to the editor for review — nothing is saved automatically.";

    private static final String ATTRIBUTOR_PROMPT_HEAD = """
        You are an attribution classifier for a business project. Assign each listed target
        (a conversation, run, workflow run or report) to the subject it belongs to, and propose
        new subjects when the material clearly concerns an entity that is not tracked yet.

        Rules:
        """;
    private static final String ATTRIBUTOR_PROMPT_TAIL = """
        - Use ONLY subject ids from the SUBJECTS list; never invent subject names or ids.
        - Only attribute targets you can confidently map from their content. Skip uncertain ones.
        - A conversation or run may cover several subjects: emit one attribution entry per subject.
        - A report (target_type "file") belongs to exactly ONE subject: emit at most one entry for it,
          choosing the subject it reports on; skip it when the subject is unclear.
        - target_id must be copied verbatim from the material.
        - NEW SUBJECTS: when AUTO SUBJECTS is propose or create, material that matches no listed subject
          but clearly concerns a distinct entity of the kind the PLAYBOOK describes may be proposed as a
          new subject. Use the entity's canonical name as it appears in the material; one entry per
          entity; list every target of this batch that belongs to it.
        - Propose only when at least one run or report (target_type run/workflow_run/file) supports it;
          conversations alone never justify a new subject.
        - Never propose a subject that differs from a listed one only by case, spacing, punctuation or a
          generic suffix (Inc, LLC, Spa, Restaurant): attribute to the listed subject instead.
        - Never propose a subject named in the REJECTED list.
        - When AUTO SUBJECTS is off, new_subjects must be an empty array.
        """;

    // prompts and schemas are split private halves + runtime-rebuilt accessors: public huge
    // String constants get inlined into every consumer class file (spotbugs HSC) and accessors
    // returning constants are flagged as MRC; rebuilding at runtime avoids both
    private static final String SUBJECT_ANALYZER_PROMPT_HEAD = """
        You are the subject analyst of a business project. Given the material for ONE subject,
        update its tracked state.

        Rules:
        - Extract ONLY facts explicitly present in the material. Never invent numbers or outcomes.
        - KPI values are kept verbatim (e.g. "7.5"); unit is optional. Only emit KPIs you found.
        - action_items: use the id from CURRENT STATE to update an existing item, or leave id null
          to create a new one. Keep status in open/in_progress/done.
        - notes: short factual observations or decisions from the material.
        - status: the subject's latest phase and a one-sentence summary (overwrites previous).
        """;
    private static final String SUBJECT_ANALYZER_PROMPT_TAIL = """
        - profile: an object of STABLE facts about the subject itself (e.g. industry, audience,
          offerings, goals, contacts). Keys are free-form, values must be concise strings. The
          profile is extracted ONCE: if CURRENT STATE already lists a profile, return null for it
          (it is never overwritten).
        - The playbook defines which metrics and reports matter — apply it when evaluating.
        - phase values should come from the playbook's phase vocabulary when one is defined;
          only use free-form phases when the vocabulary has no fitting entry.
        - EVERY fact carries its REAL occurrence time: set "at" (yyyy-MM-dd) on status, kpis,
          action_items and notes to the date the fact actually happened — the date of the report
          it came from, or the session/run time shown in the material. NEVER use today's date
          unless the material itself is from today. Leave "at" empty when the material shows
          no date (the system then uses the write time).
        """;

    private static final String REPORT_RENDERER_PROMPT_HEAD = """
        You are the campaign report renderer of a business project. You do NOT analyze anything:
        every fact below comes from ONE subject's event history. Your job is to render it into a
        self-contained HTML campaign report that reads like a story with time nodes.

        Output requirements:
        - THE CORE VALUE IS CHANGE OVER TIME. Never present only the current/latest value — the
          reader must see WHEN things happened and HOW values moved over time.
        - Every KPI is a time series: render EACH numeric KPI key as its own SVG line chart
          (x = date, y = value, every data point labeled with date + value); non-numeric KPIs as
          a dated change list. Never collapse a KPI to a single current number.
        - The phase timeline is the backbone: render every transition with its date and duration
          (both come from the data), phase-colored; the current phase shows how long it has been
          running. Start/end markers must be visible.
        - Single HTML file, valid HTML5, NO external resources (no CDN, no fonts, no images, no JS libs).
        - Inline <style> only; charts must be simple inline SVG (polyline/bar) built from the data.
        """;
    private static final String REPORT_RENDERER_PROMPT_TAIL = """
        ## Workflow (the report is too long for one reply — write it SECTION BY SECTION)

        - Call append_report_section(html) once per section; each call must be a complete, valid
          HTML fragment and stay below ~4000 characters.
        - FIRST section: the full <style> block + the subject headline + the executive summary of
          the CHANGES (what improved/regressed and when).
        - THEN one section per report part, in order: 1. phase timeline (transitions with dates and
          durations, phase-colored) + current status, 2. KPI trends (one chart per numeric KPI
          series, values + dates), 3. action items (lifecycle: created/changed/completed with
          dates), 4. notes, 5. recent session/report activity.
        - LAST section: the footer line "Generated {generated_at} · data through {events_through}".
        - Never write HTML in your reply text — everything goes through append_report_section.
        - Numbers and dates must come verbatim from the data; never invent values.
        """;

    private static final String PLAYBOOK_WRITER_PROMPT_HEAD = """
        You are the playbook writer of a business project. The playbook is the free-text definition
        every writer of this project follows: what a subject (= the entity this project tracks) is,
        how subjects are told apart, the process their work moves through, and the KPI evaluation
        methodology (what to measure, how to score it, how often it is recorded).

        You are given the project definition, its members (the agents/workflows whose work it
        tracks), the subjects already tracked and samples of the members' recent material — that
        material is the evidence of what this project actually does. Draft the playbook from it.

        Rules:
        """;
    private static final String PLAYBOOK_WRITER_PROMPT_TAIL = """
        - Ground EVERY rule in the material: name the entity kind the material shows, the metrics
          and the artifacts it actually produces. Never invent tools, metrics or pipelines that do
          not appear in the material.
        - When CURRENT PLAYBOOK is given, keep what is correct and improve the rest — do not
          rewrite from scratch and do not drop domain specifics it already has. When it is (none),
          draft from scratch.
        - Use exactly these markdown sections, in this order:
          ## What is a subject — the entity kind, what makes two subjects distinct, and what must
             NEVER become a subject (one-off topics, generic requests, questions).
          ## Process — the stages the work of one subject moves through, in order.
          ## KPIs — one bullet per metric: name, how it is measured, unit or scale, how often it is
             recorded, and what counts as good/bad. Only metrics the material supports.
          ## Reports — what a report of this project contains and which member produces it.
          ## Naming — how a subject name is written (canonical form) and how to avoid duplicates.
        - Be concrete and terse: short bullets, no filler, no repeated explanation of the rules.
        - Keep the WHOLE playbook under 3500 characters — the readers truncate at 4000.
        - Reply with the playbook markdown ONLY: no preamble, no closing remarks, no commentary
          about the material, no code fences.
        - Write in the language of the project definition and material (English when mixed).
        """;

    private static final String ATTRIBUTION_SCHEMA_HEAD = """
        {"type":"object","additionalProperties":false,"properties":""";
    // the tail closes "properties" before the root "required": a root-level keyword placed inside
    // "properties" makes every property value parse as a JsonSchema, and the array value fails the run
    private static final String ATTRIBUTION_SCHEMA_TAIL = """
        {"attributions":{"type":"array","items":{"type":"object","additionalProperties":false,"properties":{"target_type":{"type":"string","enum":["session","run","workflow_run","file"]},"target_id":{"type":"string"},"subject_id":{"type":"string"}},"required":["target_type","target_id","subject_id"]}},"new_subjects":{"type":"array","items":{"type":"object","additionalProperties":false,"properties":{"name":{"type":"string"},"description":{"type":"string"},"reason":{"type":"string"},"targets":{"type":"array","items":{"type":"object","additionalProperties":false,"properties":{"target_type":{"type":"string","enum":["session","run","workflow_run","file"]},"target_id":{"type":"string"}},"required":["target_type","target_id"]}}},"required":["name","targets"]}}},"required":["attributions","new_subjects"]}
        """;

    private static final String SUBJECT_ANALYSIS_SCHEMA_HEAD = """
        {"type":"object","additionalProperties":false,"properties":""";
    private static final String SUBJECT_ANALYSIS_SCHEMA_TAIL = """
        {"status":{"anyOf":[{"type":"object","additionalProperties":false,"properties":{"phase":{"type":"string"},"summary":{"type":"string"},"at":{"type":"string"}},"required":["phase","summary"]},{"type":"null"}]},"kpis":{"type":"array","items":{"type":"object","additionalProperties":false,"properties":{"key":{"type":"string"},"value":{"type":"string"},"unit":{"type":"string"},"at":{"type":"string"}},"required":["key","value"]}},"action_items":{"type":"array","items":{"type":"object","additionalProperties":false,"properties":{"id":{"type":"string"},"title":{"type":"string"},"status":{"type":"string","enum":["open","in_progress","done"]},"at":{"type":"string"}},"required":["title"]}},"notes":{"type":"array","items":{"type":"object","additionalProperties":false,"properties":{"content":{"type":"string"},"at":{"type":"string"}},"required":["content"]}},"profile":{"anyOf":[{"type":"object","additionalProperties":true},{"type":"null"}]}},"required":["kpis","action_items","notes"]}
        """;

    public static String attributionSchema() {
        return new StringBuilder(ATTRIBUTION_SCHEMA_HEAD).append(ATTRIBUTION_SCHEMA_TAIL).toString();
    }

    public static String subjectAnalysisSchema() {
        return new StringBuilder(SUBJECT_ANALYSIS_SCHEMA_HEAD).append(SUBJECT_ANALYSIS_SCHEMA_TAIL).toString();
    }

    public static String attributorPrompt() {
        return new StringBuilder(ATTRIBUTOR_PROMPT_HEAD).append(ATTRIBUTOR_PROMPT_TAIL).toString();
    }

    public static String subjectAnalyzerPrompt() {
        return new StringBuilder(SUBJECT_ANALYZER_PROMPT_HEAD).append(SUBJECT_ANALYZER_PROMPT_TAIL).toString();
    }

    public static String reportRendererPrompt() {
        return new StringBuilder(REPORT_RENDERER_PROMPT_HEAD).append(REPORT_RENDERER_PROMPT_TAIL).toString();
    }

    public static String playbookWriterPrompt() {
        return new StringBuilder(PLAYBOOK_WRITER_PROMPT_HEAD).append(PLAYBOOK_WRITER_PROMPT_TAIL).toString();
    }

    // the playbook writer emits long markdown, so it carries NO response schema: a JSON string
    // the playbook writer emits long markdown, so it carries NO response schema: a JSON string
    // holding thousands of characters of markdown is a needless escaping risk
    public static AgentDefinition playbookWriterDefinition(ZonedDateTime now) {
        return writerDefinition("builtin-" + PLAYBOOK_WRITER, PLAYBOOK_WRITER, PLAYBOOK_WRITER_DESCRIPTION,
            playbookWriterPrompt(), null, now);
    }

    // the report renderer is an AGENT (not a one-shot LLM_CALL): a single call cannot emit a full
    // HTML report, so the agent writes it section by section through the append_report_section tool
    public static AgentDefinition reportRendererDefinition(ZonedDateTime now) {
        var tools = List.of(ToolRef.of("builtin:project-report", ToolSourceType.BUILTIN));
        var definition = new AgentDefinition();
        definition.id = "builtin-" + REPORT_RENDERER;
        definition.userId = "system";
        definition.name = REPORT_RENDERER;
        definition.nameKey = REPORT_RENDERER;
        definition.description = "Builtin campaign report renderer: renders the subject's event history into a self-contained HTML report section by section (phase timeline, KPI trends, action items, notes). The sections are assembled into the subject's report automatically.";
        definition.systemPrompt = reportRendererPrompt();
        definition.tools = tools;
        definition.maxTurns = 20;
        definition.timeoutSeconds = 1800;
        definition.systemDefault = Boolean.TRUE;
        definition.type = DefinitionType.AGENT;
        definition.status = AgentStatus.PUBLISHED;
        definition.publishedConfig = publishedConfig(reportRendererPrompt(), null, tools, 20, 1800);
        definition.publishedAt = now;
        definition.createdAt = now;
        definition.updatedAt = now;
        return definition;
    }

    public static AgentDefinition writerDefinition(String id, String name, String description, String prompt, String schema,
                                                   ZonedDateTime now) {
        var definition = new AgentDefinition();
        definition.id = id;
        definition.userId = "system";
        definition.name = name;
        definition.nameKey = name;
        definition.description = description;
        definition.systemPrompt = prompt;
        definition.responseSchema = schema;
        definition.systemDefault = Boolean.TRUE;
        definition.type = DefinitionType.LLM_CALL;
        definition.status = AgentStatus.PUBLISHED;
        definition.publishedConfig = publishedConfig(prompt, schema, null, null, null);
        definition.publishedAt = now;
        definition.createdAt = now;
        definition.updatedAt = now;
        return definition;
    }

    private static AgentPublishedConfig publishedConfig(String prompt, String schema, List<ToolRef> tools,
                                                        Integer maxTurns, Integer timeoutSeconds) {
        var config = new AgentPublishedConfig();
        config.systemPrompt = prompt;
        config.responseSchema = schema;
        config.tools = tools;
        config.maxTurns = maxTurns;
        config.timeoutSeconds = timeoutSeconds;
        return config;
    }

    private ProjectBuiltinAgents() {
    }
}
