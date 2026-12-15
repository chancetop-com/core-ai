import { useEffect, useRef, useState, type MouseEvent, type RefObject } from 'react';
import { customWindowError } from './llmRangeInput';

interface LlmRangePickerProps {
  initialFrom: string;
  initialTo: string;
  trigger: RefObject<HTMLButtonElement | null>;
  onCancel: () => void;
  onDismiss: () => void;
  onApply: (from: string, to: string) => void;
}

function showPicker(event: MouseEvent<HTMLInputElement>) {
  try {
    event.currentTarget.showPicker?.();
  } catch {
    event.currentTarget.focus();
  }
}

export default function LlmRangePicker({ initialFrom, initialTo, trigger, onCancel, onDismiss, onApply }: LlmRangePickerProps) {
  const form = useRef<HTMLFormElement>(null);
  const [start, setStart] = useState(initialFrom);
  const [end, setEnd] = useState(initialTo);
  const error = customWindowError(start, end);

  useEffect(() => {
    function dismiss(event: Event) {
      const target = event.target as Node;
      if (!form.current?.contains(target) && !trigger.current?.contains(target)) onDismiss();
    }
    document.addEventListener('pointerdown', dismiss);
    document.addEventListener('focusin', dismiss);
    return () => {
      document.removeEventListener('pointerdown', dismiss);
      document.removeEventListener('focusin', dismiss);
    };
  }, [onDismiss, trigger]);

  return (
    <form ref={form} role="dialog" aria-label="Custom time range" className="dashboard-picker" noValidate
      onKeyDown={event => { if (event.key === 'Escape') onCancel(); }}
      onSubmit={event => {
        event.preventDefault();
        if (!error) onApply(start, end);
      }}>
      <div className="flex justify-between items-center">
        <strong>Custom time range</strong>
        <span className="text-xs">Local time</span>
      </div>
      <div className="flex flex-wrap gap-2">
        <label>Start
          <input autoFocus type="datetime-local" required value={start}
            onClick={showPicker} onChange={event => setStart(event.target.value)} />
        </label>
        <label>End
          <input type="datetime-local" required value={end}
            onClick={showPicker} onChange={event => setEnd(event.target.value)} />
        </label>
      </div>
      {error && <div role="alert">{error}</div>}
      <div className="flex justify-end gap-2">
        <button type="button" onClick={onCancel}>Cancel</button>
        <button type="submit" disabled={!!error}>Apply</button>
      </div>
    </form>
  );
}
