import { useEffect, useRef, useState } from 'react';
import { api, ApiRequestError } from '../../../api/client';
import type { WorkspaceChipInfo } from '../components/AgentSelector';

const POLL_MS = 5_000;

export interface WorkspaceBinding {
  sessionId: string;
  workspaceId?: string;
}

export function useWorkspaceChip(binding: WorkspaceBinding | null, running: boolean) {
  const [snapshot, setSnapshot] = useState<{ binding: WorkspaceBinding; chip: WorkspaceChipInfo } | null>(null);
  const onTurnChange = useRef<((active: boolean) => void) | null>(null);

  useEffect(() => {
    if (!binding?.workspaceId) return;
    const workspaceId = binding.workspaceId;
    let stopped = false;
    let checking = false;
    let active = false;
    let sleeping = false;
    let timer: number | undefined;
    let delay = POLL_MS;

    const refresh = async () => {
      if (stopped || checking || document.visibilityState !== 'visible') return;
      window.clearTimeout(timer);
      checking = true;
      try {
        const view = await api.workspaces.get(workspaceId);
        if (stopped) return;
        const chip = {
          id: view.id,
          name: view.name,
          runtimeStatus: view.runtime_status,
          volumeStatus: view.volume_status,
          usedBytes: view.used_bytes,
          capacityBytes: view.capacity_bytes,
          sizeGb: view.size_gb,
        };
        setSnapshot({ binding, chip });
        delay = POLL_MS;
        sleeping = false;
        if (view.deleted_at || view.volume_status === 'ERROR' || view.runtime_status === 'ERROR') return;
        const provisioning = view.runtime_status === 'PROVISIONING' || view.volume_status === 'PROVISIONING';
        sleeping = view.runtime_status === 'SLEEPING' || view.runtime_status === 'NONE';
        if (!provisioning && !(active && sleeping)) return;
      } catch (error) {
        if (stopped || (error instanceof ApiRequestError && [401, 403, 404].includes(error.status))) return;
        delay = Math.min(delay * 2, 30_000);
      } finally {
        checking = false;
      }
      timer = window.setTimeout(refresh, delay);
    };

    onTurnChange.current = isRunning => {
      active = isRunning;
      if (active || sleeping) void refresh();
    };
    window.addEventListener('focus', refresh);
    window.addEventListener('online', refresh);
    document.addEventListener('visibilitychange', refresh);
    void refresh();
    return () => {
      stopped = true;
      onTurnChange.current = null;
      window.clearTimeout(timer);
      window.removeEventListener('focus', refresh);
      window.removeEventListener('online', refresh);
      document.removeEventListener('visibilitychange', refresh);
    };
  }, [binding]);

  useEffect(() => { onTurnChange.current?.(running); }, [running, binding]);

  return snapshot?.binding === binding ? snapshot.chip : null;
}
