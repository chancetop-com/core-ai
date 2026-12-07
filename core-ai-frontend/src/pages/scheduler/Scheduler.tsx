import { useEffect, useMemo, useState } from 'react';
import { Plus, Calendar, Edit2, Trash2, X, Play } from 'lucide-react';
import { api } from '../../api/client';
import type { AgentDefinition, AgentScheduleView, ChannelView, CreateScheduleRequest, ProjectSubject, ProjectSummary, SessionScheduleView, UpdateScheduleRequest } from '../../api/client';
import KeyValueVariablesEditor from '../../components/KeyValueVariablesEditor';
import CronEditor, { describeCron, isOnceCron } from './CronEditor';

type ConcurrencyPolicy = 'SKIP' | 'QUEUE' | 'PARALLEL';

interface EditorState {
  open: boolean;
  editing: AgentScheduleView | null;
  agentId: string;
  name: string;
  remark: string;
  cronExpression: string;
  timezone: string;
  input: string;
  variables?: Record<string, string>;
  channelId: string;
  channelRecipientId: string;
  // project binding: runs + artifacts of this schedule are attributed to the subject (no LLM attribution)
  projectId: string;
  subjectId: string;
  concurrencyPolicy: ConcurrencyPolicy;
  enabled: boolean;
}

const TIMEZONES = ['UTC', 'Asia/Shanghai', 'Asia/Tokyo', 'America/New_York', 'America/Los_Angeles', 'Europe/London'];

const SESSION_PAGE_SIZE = 50;

function emptyEditor(): EditorState {
  return {
    open: false,
    editing: null,
    agentId: '',
    name: '',
    remark: '',
    cronExpression: '0 * * * *',
    timezone: 'Asia/Shanghai',
    input: '',
    variables: undefined,
    channelId: '',
    channelRecipientId: '',
    projectId: '',
    subjectId: '',
    concurrencyPolicy: 'SKIP',
    enabled: true,
  };
}

function formatTime(iso: string) {
  if (!iso) return '-';
  const d = new Date(iso);
  const diff = d.getTime() - Date.now();
  const abs = Math.abs(diff);
  const future = diff > 0;
  if (abs < 60_000) return future ? 'in <1m' : 'just now';
  if (abs < 3_600_000) return `${future ? 'in ' : ''}${Math.floor(abs / 60_000)}m${future ? '' : ' ago'}`;
  if (abs < 86_400_000) return `${future ? 'in ' : ''}${Math.floor(abs / 3_600_000)}h${future ? '' : ' ago'}`;
  return d.toLocaleString();
}

export default function Scheduler() {
  const [tab, setTab] = useState<'agent' | 'session'>('agent');
  const [schedules, setSchedules] = useState<AgentScheduleView[]>([]);
  const [sessionSchedules, setSessionSchedules] = useState<SessionScheduleView[]>([]);
  const [agents, setAgents] = useState<AgentDefinition[]>([]);
  const [channels, setChannels] = useState<ChannelView[]>([]);
  const [projects, setProjects] = useState<ProjectSummary[]>([]);
  const [subjects, setSubjects] = useState<ProjectSubject[]>([]);
  const [subjectsLoading, setSubjectsLoading] = useState(false);
  const [loading, setLoading] = useState(true);
  const [sessionLoading, setSessionLoading] = useState(false);
  const [sessionOffset, setSessionOffset] = useState(0);
  const [sessionHasMore, setSessionHasMore] = useState(false);
  const [filterAgentId, setFilterAgentId] = useState<string>('');
  const [filterEnabled, setFilterEnabled] = useState<'all' | 'enabled' | 'disabled'>('all');
  const [editor, setEditor] = useState<EditorState>(emptyEditor());

  const load = () => {
    setLoading(true);
    Promise.all([
      api.schedules.list(),
      // the page only needs agent names; the full agent view is ~1.7 MB in UAT
      api.agents.listSummaries(),
      api.channels.list(),
      // projects are optional context (permission-gated): a failure must not break the scheduler page
      api.projects.list(0, 200, false).catch(() => ({ projects: [], total: 0 })),
    ])
      .then(([scheduleRes, agentRes, channelRes, projectRes]) => {
        setSchedules(scheduleRes.schedules || []);
        setAgents(agentRes.agents || []);
        setChannels(channelRes.channels || []);
        setProjects(projectRes.projects || []);
      })
      .finally(() => setLoading(false));
  };

  // subject options follow the selected project
  useEffect(() => {
    if (!editor.open || !editor.projectId) { setSubjects([]); return; }
    let cancelled = false;
    setSubjectsLoading(true);
    api.projects.subjects(editor.projectId, 0, 200)
      .then(res => { if (!cancelled) setSubjects(res.subjects || []); })
      .catch(() => { if (!cancelled) setSubjects([]); })
      .finally(() => { if (!cancelled) setSubjectsLoading(false); });
    return () => { cancelled = true; };
  }, [editor.open, editor.projectId]);

  useEffect(load, []);

  const loadSessionSchedules = (reset = false) => {
    setSessionLoading(true);
    const offset = reset ? 0 : sessionOffset;
    api.schedules.listSessionSchedules(offset, SESSION_PAGE_SIZE)
      .then(res => {
        const items = res.session_schedules || [];
        setSessionSchedules(prev => reset ? items : [...prev, ...items]);
        setSessionOffset(offset + items.length);
        setSessionHasMore((res.total ?? 0) > offset + items.length);
      })
      .finally(() => setSessionLoading(false));
  };

  useEffect(() => {
    if (tab === 'session') loadSessionSchedules(true);
  }, [tab]);

  const toggleSessionEnabled = async (s: SessionScheduleView) => {
    try {
      const updated = await api.schedules.updateSessionSchedule(s.id, { enabled: !s.enabled });
      setSessionSchedules(prev => prev.map(x => x.id === updated.id ? updated : x));
    } catch (e) {
      alert(`Failed to update: ${e instanceof Error ? e.message : e}`);
    }
  };

  const agentMap = useMemo(() => {
    const m: Record<string, AgentDefinition> = {};
    for (const a of agents) m[a.id] = a;
    return m;
  }, [agents]);

  const projectMap = useMemo(() => {
    const m: Record<string, ProjectSummary> = {};
    for (const p of projects) m[p.id] = p;
    return m;
  }, [projects]);

  // subject names for the list badges: resolved lazily per bound project (small, cached per page load)
  const [subjectNames, setSubjectNames] = useState<Record<string, string>>({});
  useEffect(() => {
    const boundProjects = Array.from(new Set(schedules.map(s => s.project_id).filter((id): id is string => !!id)));
    const missing = boundProjects.filter(pid => !schedules.some(s => s.project_id === pid && s.subject_id && subjectNames[s.subject_id]));
    if (missing.length === 0) return;
    Promise.all(missing.map(pid => api.projects.subjects(pid, 0, 200).catch(() => ({ subjects: [] as ProjectSubject[] }))))
      .then(results => {
        const next: Record<string, string> = {};
        for (const r of results) for (const sub of r.subjects || []) next[sub.id] = sub.name;
        setSubjectNames(prev => ({ ...prev, ...next }));
      });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [schedules]);
  const subjectName = (id: string) => subjectNames[id] ?? id.slice(0, 8);

  const filtered = schedules.filter(s => {
    if (filterAgentId && s.agent_id !== filterAgentId) return false;
    if (filterEnabled === 'enabled' && !s.enabled) return false;
    if (filterEnabled === 'disabled' && s.enabled) return false;
    return true;
  });

  // agent defaults are not part of the picker payload; fetch them only when the editor needs them
  const loadAgentVariables = async (agentId: string): Promise<Record<string, string> | undefined> => {
    if (!agentId) return undefined;
    try {
      const detail = await api.agents.get(agentId);
      return detail.variables && Object.keys(detail.variables).length > 0 ? detail.variables : undefined;
    } catch {
      return undefined;
    }
  };

  const openNew = async () => {
    const defaultAgentId = agents[0]?.id ?? '';
    setEditor({
      ...emptyEditor(),
      open: true,
      agentId: defaultAgentId,
      variables: await loadAgentVariables(defaultAgentId),
    });
  };

  const openEdit = (s: AgentScheduleView) => setEditor({
    open: true,
    editing: s,
    agentId: s.agent_id,
    name: s.name || '',
    remark: s.remark || '',
    cronExpression: s.cron_expression,
    timezone: s.timezone || 'UTC',
    input: s.input || '',
    variables: s.variables,
    channelId: s.channel_id || '',
    channelRecipientId: s.channel_recipient_id || '',
    projectId: s.project_id || '',
    subjectId: s.subject_id || '',
    concurrencyPolicy: (s.concurrency_policy as ConcurrencyPolicy) || 'SKIP',
    enabled: s.enabled,
  });

  const close = () => setEditor(prev => ({ ...prev, open: false }));

  const save = async () => {
    if (!editor.agentId || !editor.cronExpression.trim()) {
      alert('Agent and cron expression are required');
      return;
    }
    try {
      const variables = editor.variables && Object.keys(editor.variables).length > 0 ? editor.variables : undefined;

      if (editor.editing) {
        const payload: UpdateScheduleRequest = {
          name: editor.name.trim(),
          remark: editor.remark.trim(),
          cron_expression: editor.cronExpression,
          timezone: editor.timezone,
          input: editor.input.trim() ? editor.input : '',
          variables,
          channel_id: editor.channelId || undefined,
          channel_recipient_id: editor.channelRecipientId || undefined,
          // empty subject clears the binding on the server
          project_id: editor.projectId || '',
          subject_id: editor.subjectId || '',
          concurrency_policy: editor.concurrencyPolicy,
          enabled: editor.enabled,
        };
        await api.schedules.update(editor.editing.id, payload);
      } else {
        const payload: CreateScheduleRequest = {
          agent_id: editor.agentId,
          name: editor.name.trim() || undefined,
          remark: editor.remark.trim() || undefined,
          cron_expression: editor.cronExpression,
          timezone: editor.timezone,
          input: editor.input.trim() ? editor.input : '',
          variables,
          channel_id: editor.channelId || undefined,
          channel_recipient_id: editor.channelRecipientId || undefined,
          project_id: editor.projectId || undefined,
          subject_id: editor.subjectId || undefined,
          concurrency_policy: editor.concurrencyPolicy,
        };
        await api.schedules.create(payload);
      }
      close();
      load();
    } catch (e) {
      alert(`Save failed: ${e instanceof Error ? e.message : e}`);
    }
  };

  const toggleEnabled = async (s: AgentScheduleView) => {
    await api.schedules.update(s.id, { enabled: !s.enabled });
    load();
  };

  const remove = async (s: AgentScheduleView) => {
    if (!confirm(`Delete schedule for "${agentMap[s.agent_id]?.name ?? s.agent_id}"?`)) return;
    await api.schedules.delete(s.id);
    load();
  };

  const triggerRun = async (s: AgentScheduleView) => {
    const agentName = agentMap[s.agent_id]?.name ?? s.agent_id;
    if (!confirm(`Trigger a run now for "${s.name?.trim() || agentName}"?`)) return;
    try {
      const result = await api.schedules.trigger(s.id);
      alert(`Run triggered successfully (run_id: ${result.run_id})`);
    } catch (e) {
      alert(`Failed to trigger run: ${e instanceof Error ? e.message : e}`);
    }
  };

  return (
    <div className="p-6">
      <div className="flex items-center justify-between mb-6">
        <div>
          <h1 className="text-2xl font-semibold">Scheduler</h1>
          <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
            Schedule agents to run on a cron expression
          </p>
        </div>
        <div className="flex items-center gap-2">
          {tab === 'agent' && (
            <>
              <select value={filterAgentId} onChange={e => setFilterAgentId(e.target.value)}
                className="px-3 py-2 rounded-lg border text-sm"
                style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text)' }}>
                <option value="">All agents</option>
                {agents.map(a => <option key={a.id} value={a.id}>{a.name}</option>)}
              </select>
              <select value={filterEnabled} onChange={e => setFilterEnabled(e.target.value as 'all' | 'enabled' | 'disabled')}
                className="px-3 py-2 rounded-lg border text-sm"
                style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text)' }}>
                <option value="all">All status</option>
                <option value="enabled">Enabled</option>
                <option value="disabled">Disabled</option>
              </select>
              <button onClick={openNew} disabled={agents.length === 0}
                className="flex items-center gap-2 px-4 py-2 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-40"
                style={{ background: 'var(--color-primary)' }}>
                <Plus size={16} /> New Schedule
              </button>
            </>
          )}
        </div>
      </div>

      <div className="flex gap-1 mb-4 p-1 rounded-lg w-fit"
        style={{ background: 'var(--color-bg-tertiary)' }}>
        <button onClick={() => setTab('agent')}
          className="px-4 py-1.5 rounded-md text-sm cursor-pointer"
          style={tab === 'agent'
            ? { background: 'var(--color-bg)', color: 'var(--color-text)', fontWeight: 500 }
            : { color: 'var(--color-text-secondary)' }}>
          Agent schedules
        </button>
        <button onClick={() => setTab('session')}
          className="px-4 py-1.5 rounded-md text-sm cursor-pointer"
          style={tab === 'session'
            ? { background: 'var(--color-bg)', color: 'var(--color-text)', fontWeight: 500 }
            : { color: 'var(--color-text-secondary)' }}>
          Session schedules
        </button>
      </div>

      <div className="rounded-xl border overflow-x-auto"
        style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
        {tab === 'agent' && (loading ? (
          <div className="text-center py-12" style={{ color: 'var(--color-text-secondary)' }}>Loading...</div>
        ) : filtered.length === 0 ? (
          <div className="text-center py-12" style={{ color: 'var(--color-text-secondary)' }}>
            {schedules.length === 0 ? 'No schedules yet. Create one to get started.' : 'No schedules match the current filter.'}
          </div>
        ) : (
          <table className="w-full text-sm">
            <thead>
              <tr style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                <th className="text-left px-3 py-3 font-medium">Agent</th>
                <th className="text-left px-3 py-3 font-medium">Cron</th>
                <th className="text-left px-3 py-3 font-medium">Timezone</th>
                <th className="text-left px-3 py-3 font-medium">Channel</th>
                <th className="text-left px-3 py-3 font-medium">Policy</th>
                <th className="text-left px-3 py-3 font-medium">Next Run</th>
                <th className="text-left px-3 py-3 font-medium">Enabled</th>
                <th className="text-right px-3 py-3 font-medium">Actions</th>
              </tr>
            </thead>
            <tbody>
              {filtered.map(s => (
                <tr key={s.id} style={{ borderTop: '1px solid var(--color-border)' }}>
                  <td className="px-3 py-3 max-w-[270px] 2xl:max-w-[380px]">
                    <div className="flex items-center gap-2 min-w-0">
                      <Calendar size={14} className="shrink-0" style={{ color: 'var(--color-primary)' }} />
                      <div className="min-w-0">
                        <div className="font-medium truncate">{s.name?.trim() || (agentMap[s.agent_id]?.name ?? s.agent_id)}</div>
                        {s.name?.trim() && (
                          <div className="text-xs truncate" style={{ color: 'var(--color-text-secondary)' }}>
                            {agentMap[s.agent_id]?.name ?? s.agent_id}
                          </div>
                        )}
                        {agentMap[s.agent_id]?.has_unpublished_changes && (
                          <div className="mt-1">
                            <span className="px-1.5 py-0.5 rounded text-[10px] whitespace-nowrap"
                              title="This agent's draft has unpublished changes; scheduled runs still execute the published version"
                              style={{ background: 'rgba(217,119,6,0.12)', color: '#b45309' }}>
                              draft not published
                            </span>
                          </div>
                        )}
                        {s.remark?.trim() && (
                          <div className="text-xs truncate" style={{ color: 'var(--color-text-muted)' }} title={s.remark}>
                            {s.remark}
                          </div>
                        )}
                        {s.subject_id && (
                          <div className="text-[10px] truncate mt-0.5" title="Runs and reports of this schedule are attributed to this project subject">
                            <span className="px-1.5 py-0.5 rounded" style={{ background: 'rgba(16, 185, 129, 0.12)', color: '#047857' }}>
                              {projectMap[s.project_id || '']?.name ?? 'project'} / {subjectName(s.subject_id)}
                            </span>
                          </div>
                        )}
                      </div>
                    </div>
                  </td>
                  <td className="px-3 py-3 text-xs">
                    {isOnceCron(s.cron_expression) ? (
                      <div className="flex items-center gap-2">
                        <span className="px-1.5 py-0.5 rounded text-[10px] font-medium"
                          style={{ background: 'rgba(234, 179, 8, 0.15)', color: '#b45309' }}>ONCE</span>
                        <span>{describeCron(s.cron_expression).replace(/^Once on /, '')}</span>
                      </div>
                    ) : (
                      <span className="font-mono whitespace-nowrap">{s.cron_expression}</span>
                    )}
                  </td>
                  <td className="px-3 py-3" style={{ color: 'var(--color-text-secondary)' }}>{s.timezone}</td>
                  <td className="px-3 py-3" style={{ color: 'var(--color-text-secondary)' }}>
                    {s.channel_id ? (
                      <span className="px-2 py-0.5 rounded text-xs"
                        style={{ background: 'rgba(59, 130, 246, 0.12)', color: '#1d4ed8' }}>
                        {s.channel_id}
                      </span>
                    ) : (
                      <span className="text-xs" style={{ color: 'var(--color-text-muted)' }}>—</span>
                    )}
                  </td>
                  <td className="px-3 py-3">
                    <span className="px-2 py-0.5 rounded text-xs"
                      style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
                      {s.concurrency_policy}
                    </span>
                  </td>
                  <td className="px-3 py-3" style={{ color: 'var(--color-text-secondary)' }}>{formatTime(s.next_run_at)}</td>
                  <td className="px-3 py-3">
                    <button onClick={() => toggleEnabled(s)}
                      className="relative inline-flex items-center w-10 h-5 rounded-full cursor-pointer transition-colors"
                      style={{ background: s.enabled ? 'var(--color-primary)' : 'var(--color-bg-tertiary)' }}>
                      <span className="absolute w-4 h-4 bg-white rounded-full transition-transform"
                        style={{ transform: s.enabled ? 'translateX(22px)' : 'translateX(2px)' }} />
                    </button>
                  </td>
                  <td className="px-3 py-3 text-right whitespace-nowrap">
                    <button onClick={() => triggerRun(s)}
                      className="inline-flex items-center justify-center w-8 h-8 rounded-lg border cursor-pointer mr-1"
                      style={{ borderColor: 'var(--color-border)', color: 'var(--color-primary)' }} title="Run Now">
                      <Play size={14} />
                    </button>
                    <button onClick={() => openEdit(s)}
                      className="inline-flex items-center justify-center w-8 h-8 rounded-lg border cursor-pointer mr-1"
                      style={{ borderColor: 'var(--color-border)' }} title="Edit">
                      <Edit2 size={14} />
                    </button>
                    <button onClick={() => remove(s)}
                      className="inline-flex items-center justify-center w-8 h-8 rounded-lg border cursor-pointer"
                      style={{ borderColor: 'var(--color-border)', color: '#e5484d' }} title="Delete">
                      <Trash2 size={14} />
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        ))}
      {tab === 'session' && (sessionLoading ? (
        <div className="text-center py-12" style={{ color: 'var(--color-text-secondary)' }}>Loading...</div>
      ) : sessionSchedules.length === 0 ? (
        <div className="text-center py-12" style={{ color: 'var(--color-text-secondary)' }}>
          No session scheduled tasks yet. Ask an agent in a chat session to call the scheduled_task tool.
        </div>
      ) : (
        <>
        <table className="w-full text-sm">
          <thead>
            <tr style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
              <th className="text-left px-3 py-3 font-medium">Name</th>
              <th className="text-left px-3 py-3 font-medium">Cron</th>
              <th className="text-left px-3 py-3 font-medium">Timezone</th>
              <th className="text-left px-3 py-3 font-medium">Session</th>
              <th className="text-left px-3 py-3 font-medium">User</th>
              <th className="text-left px-3 py-3 font-medium">Next Run</th>
              <th className="text-left px-3 py-3 font-medium">Created</th>
              <th className="text-left px-3 py-3 font-medium">Enabled</th>
              <th className="text-left px-3 py-3 font-medium">Input</th>
            </tr>
          </thead>
          <tbody>
            {sessionSchedules.map(s => (
              <tr key={s.id} style={{ borderTop: '1px solid var(--color-border)' }}>
                <td className="px-3 py-3 max-w-[160px] 2xl:max-w-[220px]">
                  <div className="flex items-center gap-2 min-w-0">
                    <Calendar size={14} className="shrink-0" style={{ color: 'var(--color-primary)' }} />
                    <div className="font-medium truncate" title={s.name}>
                      {s.name || s.id.slice(0, 8)}
                    </div>
                  </div>
                </td>
                <td className="px-3 py-3"><span className="font-mono text-xs whitespace-nowrap">{s.cron_expression}</span></td>
                <td className="px-3 py-3 text-xs" style={{ color: 'var(--color-text-secondary)' }}>{s.timezone}</td>
                <td className="px-3 py-3 max-w-[140px] 2xl:max-w-[180px]">
                  <span className="font-mono text-xs block truncate" title={s.session_id}>
                    {s.session_id}
                  </span>
                </td>
                <td className="px-3 py-3 text-xs truncate max-w-[120px] 2xl:max-w-[150px]" style={{ color: 'var(--color-text-secondary)' }} title={s.user_id}>
                  {s.user_id}
                </td>
                <td className="px-3 py-3 text-xs" style={{ color: 'var(--color-text-secondary)' }}>{formatTime(s.next_run_at)}</td>
                <td className="px-3 py-3 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                  {new Date(s.created_at).toLocaleString()}
                </td>
                <td className="px-3 py-3">
                  <button onClick={() => toggleSessionEnabled(s)}
                    className="relative inline-flex items-center w-10 h-5 rounded-full cursor-pointer transition-colors"
                    style={{ background: s.enabled ? 'var(--color-primary)' : 'var(--color-bg-tertiary)' }}>
                    <span className="absolute w-4 h-4 bg-white rounded-full transition-transform"
                      style={{ transform: s.enabled ? 'translateX(22px)' : 'translateX(2px)' }} />
                  </button>
                </td>
                <td className="px-3 py-3 text-xs truncate max-w-[160px] 2xl:max-w-[220px]" title={s.input}
                  style={{ color: 'var(--color-text-secondary)' }}>{s.input || '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
        {sessionHasMore && (
          <div className="p-4 text-center">
            <button onClick={() => loadSessionSchedules(false)} disabled={sessionLoading}
              className="px-4 py-2 rounded-lg border text-sm cursor-pointer disabled:opacity-40"
              style={{ borderColor: 'var(--color-border)' }}>
              Load more
            </button>
          </div>
        )}
        </>
      ))}
      </div>

      {editor.open && (
        <div className="fixed inset-0 z-50 flex justify-end"
          style={{ background: 'rgba(0,0,0,0.4)' }}
          onClick={close}>
          <div className="w-full max-w-md h-full overflow-y-auto p-6"
            style={{ background: 'var(--color-bg)', borderLeft: '1px solid var(--color-border)' }}
            onClick={e => e.stopPropagation()}>
            <div className="flex items-center justify-between mb-6">
              <h2 className="text-lg font-semibold">{editor.editing ? 'Edit Schedule' : 'New Schedule'}</h2>
              <button onClick={close} className="p-1 rounded cursor-pointer"><X size={18} /></button>
            </div>

            <div className="space-y-4">
              <div>
                <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Name</label>
                <input value={editor.name}
                  onChange={e => setEditor({ ...editor, name: e.target.value })}
                  placeholder="Optional: a name for this schedule"
                  className="w-full px-3 py-2 rounded-lg border text-sm"
                  style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text)' }} />
              </div>

              <div>
                <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Remark</label>
                <textarea value={editor.remark}
                  onChange={e => setEditor({ ...editor, remark: e.target.value })}
                  rows={2} placeholder="Optional: notes about this schedule"
                  className="w-full px-3 py-2 rounded-lg border text-sm"
                  style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text)' }} />
              </div>

              <div>
                <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Agent</label>
                <select value={editor.agentId} disabled={!!editor.editing}
                  onChange={async e => {
                    const nextAgentId = e.target.value;
                    setEditor({
                      ...editor,
                      agentId: nextAgentId,
                      variables: await loadAgentVariables(nextAgentId),
                    });
                  }}
                  className="w-full px-3 py-2 rounded-lg border text-sm"
                  style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text)' }}>
                  <option value="">Select agent</option>
                  {agents.map(a => <option key={a.id} value={a.id}>{a.name}</option>)}
                </select>
              </div>

              <div>
                <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Schedule</label>
                <CronEditor value={editor.cronExpression}
                  onChange={cron => setEditor({ ...editor, cronExpression: cron })} />
              </div>

              <div>
                <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Timezone</label>
                <select value={editor.timezone}
                  onChange={e => setEditor({ ...editor, timezone: e.target.value })}
                  className="w-full px-3 py-2 rounded-lg border text-sm"
                  style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text)' }}>
                  {TIMEZONES.map(tz => <option key={tz} value={tz}>{tz}</option>)}
                </select>
              </div>

              <div>
                <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Concurrency Policy</label>
                <div className="flex gap-2">
                  {(['SKIP', 'QUEUE', 'PARALLEL'] as ConcurrencyPolicy[]).map(p => (
                    <button key={p} type="button"
                      onClick={() => setEditor({ ...editor, concurrencyPolicy: p })}
                      className="flex-1 px-3 py-2 rounded-lg border text-xs cursor-pointer"
                      style={{
                        borderColor: editor.concurrencyPolicy === p ? 'var(--color-primary)' : 'var(--color-border)',
                        background: editor.concurrencyPolicy === p ? 'var(--color-primary)' : 'transparent',
                        color: editor.concurrencyPolicy === p ? '#fff' : 'var(--color-text)',
                      }}>
                      {p}
                    </button>
                  ))}
                </div>
                <p className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                  SKIP: drop tick if previous still running. QUEUE: wait and run after. PARALLEL: run in parallel.
                </p>
              </div>

              <div>
                <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Project Subject (optional)</label>
                <div className="grid grid-cols-2 gap-2">
                  <select value={editor.projectId}
                    onChange={e => setEditor({ ...editor, projectId: e.target.value, subjectId: '' })}
                    className="w-full px-3 py-2 rounded-lg border text-sm"
                    style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text)' }}>
                    <option value="">No project</option>
                    {projects.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
                  </select>
                  <select value={editor.subjectId} disabled={!editor.projectId || subjectsLoading}
                    onChange={e => setEditor({ ...editor, subjectId: e.target.value })}
                    className="w-full px-3 py-2 rounded-lg border text-sm disabled:opacity-50"
                    style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text)' }}>
                    <option value="">{subjectsLoading ? 'Loading subjects...' : editor.projectId ? 'Select subject' : 'Pick a project first'}</option>
                    {subjects.map(sub => <option key={sub.id} value={sub.id}>{sub.name}{sub.status === 'proposed' ? ' (proposed)' : ''}</option>)}
                  </select>
                </div>
                <p className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                  Every run of this schedule and the reports it submits are filed under this subject directly, without LLM attribution.
                </p>
                {editor.projectId && !editor.subjectId && (
                  <p className="text-xs mt-1" style={{ color: 'var(--color-danger)' }}>Pick a subject, or the binding is not saved.</p>
                )}
              </div>

              <div>
                <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Channel Output (optional)</label>
                <select value={editor.channelId}
                  onChange={e => {
                    const cid = e.target.value;
                    const channel = channels.find(c => c.channelId === cid);
                    setEditor({
                      ...editor,
                      channelId: cid,
                      channelRecipientId: cid && !channel ? '' : editor.channelRecipientId,
                    });
                  }}
                  className="w-full px-3 py-2 rounded-lg border text-sm"
                  style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text)' }}>
                  <option value="">No channel (output saved to run history)</option>
                  {channels.filter(c => c.enabled).map(c => (
                    <option key={c.channelId} value={c.channelId}>
                      {c.channelId} ({c.channelType}{(c.mode || 'conversation') === 'output' ? ' · output' : ''})
                    </option>
                  ))}
                </select>
                {editor.channelId && (
                  <div className="mt-2">
                    <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
                      Recipient ID <span className="font-normal">(e.g. Slack channel ID, Telegram chat ID)</span>
                    </label>
                    <input value={editor.channelRecipientId}
                      onChange={e => setEditor({ ...editor, channelRecipientId: e.target.value })}
                      placeholder="Channel recipient identifier"
                      className="w-full px-3 py-2 rounded-lg border text-sm"
                      style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text)' }} />
                  </div>
                )}
                {channels.length === 0 && (
                  <p className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                    No channels configured. Configure one in channel settings to send output to a messaging platform.
                  </p>
                )}
              </div>

              <div>
                <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Input</label>
                <textarea value={editor.input}
                  onChange={e => setEditor({ ...editor, input: e.target.value })}
                  rows={4} placeholder="Optional: leave empty to use agent input_template"
                  className="w-full px-3 py-2 rounded-lg border text-sm font-mono"
                  style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text)' }} />
              </div>

              <div>
                <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>Variables</label>
                <KeyValueVariablesEditor
                  value={editor.variables}
                  onChange={value => setEditor({ ...editor, variables: value })}
                  keyPlaceholder="Variable key"
                  valuePlaceholder="Variable value"
                />
                <p className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                  Schedule variables override agent default variables for this schedule.
                </p>
              </div>

              {editor.editing && (
                <div className="flex items-center justify-between">
                  <label className="text-xs font-medium" style={{ color: 'var(--color-text-secondary)' }}>Enabled</label>
                  <button type="button" onClick={() => setEditor({ ...editor, enabled: !editor.enabled })}
                    className="relative inline-flex items-center w-10 h-5 rounded-full cursor-pointer"
                    style={{ background: editor.enabled ? 'var(--color-primary)' : 'var(--color-bg-tertiary)' }}>
                    <span className="absolute w-4 h-4 bg-white rounded-full transition-transform"
                      style={{ transform: editor.enabled ? 'translateX(22px)' : 'translateX(2px)' }} />
                  </button>
                </div>
              )}
            </div>

            <div className="flex gap-2 mt-6">
              <button onClick={close}
                className="flex-1 px-3 py-2 rounded-lg border text-sm cursor-pointer"
                style={{ borderColor: 'var(--color-border)' }}>Cancel</button>
              <button onClick={save}
                className="flex-1 px-3 py-2 rounded-lg text-sm font-medium text-white cursor-pointer"
                style={{ background: 'var(--color-primary)' }}>Save</button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
