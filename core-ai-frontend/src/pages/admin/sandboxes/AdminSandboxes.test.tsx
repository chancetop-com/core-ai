import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { api } from '../../../api/client';
import AdminSandboxes from './AdminSandboxes';
import { formatTime } from './sandboxFormatting';

vi.mock('../../../api/client', () => ({
  api: {
    adminSandboxes: {
      overview: vi.fn(),
      list: vi.fn(),
      detail: vi.fn(),
      logs: vi.fn(),
      events: vi.fn(),
      captureSnapshot: vi.fn(),
      renew: vi.fn(),
      delete: vi.fn(),
      pruneOrphans: vi.fn(),
    },
  },
}));

const mockedApi = vi.mocked(api.adminSandboxes);

describe('AdminSandboxes', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mockedApi.overview.mockResolvedValue({
      enabled: true,
      providerType: 'agent-sandbox',
      claimsLive: 2,
      directCrsLive: 1,
      podsLive: 0,
      bindingsTotal: 2,
      orphansTotal: 1,
      danglingBindingsTotal: 0,
      warmPoolReady: 3,
      warmPoolDesired: 4,
      createsTotal: 10,
      createsFailedTotal: 1,
      evictedTotal: 0,
      rejectedTotal: 0,
      oomCount24h: 2,
      replacedCount24h: 1,
      evictedOrScheduledFailed24h: 0,
      snapshotFailed24h: 0,
    });
    mockedApi.list.mockResolvedValue({
      enabled: true,
      providerType: 'agent-sandbox',
      total: 1,
      items: [
        {
          sandboxId: 'claim-oom-1',
          kind: 'claim',
          status: 'ERROR',
          reconciliationState: 'BOUND',
          userId: 'user-1',
          sessionId: 'sess-1',
          podName: 'sb-oom-1',
          podPhase: 'Running',
          podIp: '10.0.0.9',
          restartCount: 2,
          exitCode: 137,
          k8sReason: 'OOMKilled',
          failureCode: 'CONTAINER_OOM_KILLED',
          failureSummary: 'Container sandbox OOMKilled (exit code 137, limit 2Gi, restarts=2)',
          memoryUsageBytes: 1800 * 1024 * 1024,
          memoryLimitBytes: 2048 * 1024 * 1024,
          oomKillCount: 2,
        },
      ],
    });
    mockedApi.detail.mockResolvedValue({
      sandbox: {
        sandboxId: 'claim-oom-1',
        kind: 'claim',
        status: 'ERROR',
        reconciliationState: 'BOUND',
        userId: 'user-1',
        sessionId: 'sess-1',
        podName: 'sb-oom-1',
        podPhase: 'Running',
        podIp: '10.0.0.9',
        restartCount: 2,
        exitCode: 137,
        k8sReason: 'OOMKilled',
        failureCode: 'CONTAINER_OOM_KILLED',
        failureSummary: 'Container sandbox OOMKilled (exit code 137, limit 2Gi, restarts=2)',
        memoryUsageBytes: 1800 * 1024 * 1024,
        memoryLimitBytes: 2048 * 1024 * 1024,
        oomKillCount: 2,
      },
      runtimeVersion: '1.0.64',
      runtimeBound: true,
      maxAsyncTasks: 4,
      workspaceAvailBytes: 1024 * 1024 * 1024,
      tmpAvailBytes: 512 * 1024 * 1024,
      uptimeSeconds: 1200,
      containers: [
        {
          name: 'sandbox',
          ready: true,
          restartCount: 2,
          lastTerminatedReason: 'OOMKilled',
          exitCode: 137,
        },
      ],
      k8sEvents: [
        {
          type: 'Warning',
          reason: 'OOMKilling',
          message: 'Memory cgroup out of memory: Killed process 42 (python3)',
          count: 1,
        },
      ],
      snapshots: [],
      events: [],
    });
    mockedApi.logs.mockResolvedValue({
      sandboxId: 'claim-oom-1',
      podName: 'sb-oom-1',
      previous: true,
      logs: 'Killed\nOut of memory',
    });
    mockedApi.events.mockResolvedValue({
      total: 1,
      items: [
        {
          id: 'ev-1',
          sandboxId: 'claim-oom-1',
          sessionId: 'sess-1',
          eventType: 'REPLACED',
          severity: 'ERROR',
          failureCode: 'CONTAINER_OOM_KILLED',
          summary: 'Container sandbox OOMKilled (exit code 137)',
          exitCode: 137,
          k8sReason: 'OOMKilled',
        },
      ],
    });
    mockedApi.pruneOrphans.mockResolvedValue({
      dryRun: true,
      orphanResources: ['direct-orphan-1'],
      danglingBindingSessions: [],
      deletedCount: 0,
    });
  });

  it('renders overview metrics, OOM diagnostics, detail drawer and previous logs', async () => {
    render(
      <MemoryRouter initialEntries={['/admin/sandboxes']}>
        <AdminSandboxes />
      </MemoryRouter>,
    );

    await waitFor(() => {
      expect(screen.getByText('claim-oom-1')).toBeTruthy();
    });
    expect(screen.getByText('OOMKilled (Container)')).toBeTruthy();
    expect(screen.getByText(/Container sandbox OOMKilled/)).toBeTruthy();
    expect(screen.getByText('OOM Kills (24h)')).toBeTruthy();

    fireEvent.click(screen.getByText('claim-oom-1'));
    await waitFor(() => {
      expect(screen.getByLabelText('Sandbox detail drawer')).toBeTruthy();
      expect(screen.getByText(/Memory cgroup out of memory/)).toBeTruthy();
    });

    fireEvent.click(screen.getByRole('button', { name: /Container Logs/i }));
    fireEvent.click(screen.getByRole('button', { name: /Previous \(Before OOM/i }));
    await waitFor(() => {
      expect(mockedApi.logs).toHaveBeenCalledWith('claim-oom-1', { tailLines: 300, previous: true });
      expect(screen.getByText(/Out of memory/)).toBeTruthy();
    });
  });

  it('opens dry-run preview before pruning orphans', async () => {
    render(
      <MemoryRouter initialEntries={['/admin/sandboxes']}>
        <AdminSandboxes />
      </MemoryRouter>,
    );

    await waitFor(() => {
      expect(screen.getByText('claim-oom-1')).toBeTruthy();
    });

    fireEvent.click(screen.getByRole('button', { name: /Prune Orphans/i }));
    await waitFor(() => {
      expect(mockedApi.pruneOrphans).toHaveBeenCalledWith(true);
      expect(screen.getByRole('dialog')).toBeTruthy();
      expect(screen.getByText('direct-orphan-1')).toBeTruthy();
    });
  });

  it('shows compact stale-binding metadata and hides snapshot/renew on DANGLING_BINDING drawer', async () => {
    mockedApi.list.mockResolvedValue({
      enabled: true,
      providerType: 'agent-sandbox',
      total: 1,
      items: [
        {
          sandboxId: 'ws-stale-1',
          kind: 'unknown',
          status: 'TERMINATED',
          reconciliationState: 'DANGLING_BINDING',
          sessionId: 'sess-old',
          bindingUpdatedAt: '2026-12-01T07:26:30Z',
          failureCode: 'POD_GONE',
          failureSummary: 'Binding points to sandbox that no longer exists in cluster',
        },
      ],
    });
    mockedApi.detail.mockResolvedValue({
      sandbox: {
        sandboxId: 'ws-stale-1',
        kind: 'unknown',
        status: 'TERMINATED',
        reconciliationState: 'DANGLING_BINDING',
        sessionId: 'sess-old',
        bindingUpdatedAt: '2026-12-01T07:26:30Z',
        failureCode: 'POD_GONE',
        failureSummary: 'Binding points to sandbox that no longer exists in cluster',
      },
      containers: [],
      k8sEvents: [],
      snapshots: [],
      events: [],
    });

    render(
      <MemoryRouter initialEntries={['/admin/sandboxes']}>
        <AdminSandboxes />
      </MemoryRouter>,
    );

    await waitFor(() => {
      expect(screen.getByText('ws-stale-1')).toBeTruthy();
    });
    fireEvent.click(screen.getByText('ws-stale-1'));
    await waitFor(() => {
      expect(screen.getByText('Last Binding Update')).toBeTruthy();
      expect(screen.getByRole('button', { name: /Remove Stale Binding/i })).toBeTruthy();
    });
    expect(screen.queryByRole('button', { name: /Capture Snapshot/i })).toBeNull();
    expect(screen.queryByText(/v-/)).toBeNull();
  });

  it('jumps from OOM 24h card to events with combined container and subprocess OOM filter', async () => {
    render(
      <MemoryRouter initialEntries={['/admin/sandboxes']}>
        <AdminSandboxes />
      </MemoryRouter>,
    );

    await waitFor(() => {
      expect(screen.getByText('OOM Kills (24h)')).toBeTruthy();
    });

    fireEvent.click(screen.getByText('OOM Kills (24h)'));
    await waitFor(() => {
      expect(mockedApi.events).toHaveBeenCalledWith(
        expect.objectContaining({
          failureCode: 'CONTAINER_OOM_KILLED,SUBPROCESS_OOM_KILLED',
          onlyFailures: true,
        }),
      );
    });
  });

  it('parses ZonedDateTime timestamps with bracketed zone IDs and renders pagination once on events tab', async () => {
    expect(formatTime('2026-12-07T07:06:21.572109Z[Etc/UTC]')).not.toContain('[Etc/UTC]');
    mockedApi.events.mockResolvedValue({
      total: 75,
      items: [
        {
          id: 'ev-1',
          sandboxId: 'claim-oom-1',
          eventType: 'CREATED',
          severity: 'INFO',
          summary: 'Sandbox ready in 300ms',
          createdAt: '2026-12-07T07:06:21.572109Z[Etc/UTC]',
        },
      ],
    });

    render(
      <MemoryRouter initialEntries={['/admin/sandboxes']}>
        <AdminSandboxes />
      </MemoryRouter>,
    );

    await waitFor(() => {
      expect(screen.getByText('claim-oom-1')).toBeTruthy();
    });
    expect(screen.queryAllByRole('button', { name: 'Next' })).toHaveLength(0);

    fireEvent.click(screen.getByRole('button', { name: /Events & Incidents/i }));
    await waitFor(() => {
      expect(screen.getAllByRole('button', { name: 'Next' })).toHaveLength(1);
    });
  });
});
