import { useState, type MouseEvent } from 'react';
import { Loader2, Square } from 'lucide-react';
import { api, type Trace } from '../../api/client';
import { useAuth } from '../../api/auth';
import { isTraceStoppable } from './traceViewModel';

interface StopRunButtonProps {
  trace: Trace;
  onStopped: () => void;
}

export default function StopRunButton({ trace, onStopped }: StopRunButtonProps) {
  const { user } = useAuth();
  const [stopping, setStopping] = useState(false);

  if (user?.role !== 'admin' || !isTraceStoppable(trace)) return null;

  const stop = async (event: MouseEvent<HTMLButtonElement>) => {
    event.stopPropagation();
    event.preventDefault();
    if (!window.confirm(`Stop agent run ${trace.agentRunId}? Its agent is interrupted and the run is marked cancelled.`)) return;
    setStopping(true);
    try {
      await api.traces.stop(trace.traceId || trace.id);
      onStopped();
    } catch (error) {
      window.alert(`Failed to stop the agent run: ${error instanceof Error ? error.message : String(error)}`);
    } finally {
      setStopping(false);
    }
  };

  return (
    <button onClick={stop} disabled={stopping}
      className="inline-flex items-center gap-1 px-2 py-0.5 rounded-md text-xs font-medium cursor-pointer disabled:opacity-60 disabled:cursor-default"
      style={{ color: 'var(--color-error)', background: 'var(--color-error-bg)', border: '1px solid var(--color-error)' }}
      title="Stop the running agent run behind this trace (admin only)">
      {stopping ? <Loader2 size={12} className="animate-spin" /> : <Square size={12} />} Stop
    </button>
  );
}
