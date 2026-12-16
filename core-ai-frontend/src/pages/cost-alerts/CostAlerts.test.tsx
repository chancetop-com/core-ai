import { act, fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { api, type ListCostAlertEventsResponse } from '../../api/client';
import CostAlerts from './CostAlerts';

const rule = {
  id: 'budget', name: 'Daily budget', enabled: true, metric: 'COST_USD', scope: 'GLOBAL',
  scope_value: '', threshold: 50, targets: '[]', created_at: '2026-12-01', updated_at: '2026-12-01',
};
const history = {
  events: [{
    id: 'alert', rule_id: rule.id, rule_name: rule.name, date: '2026-12-02', scope: rule.scope,
    scope_value: '', metric: rule.metric, threshold: rule.threshold, actual_value: 60, detail: '',
    status: 'SENT', created_at: '2026-12-02T12:00:00Z',
  }],
};

function tab(name: string) {
  return screen.getByRole('tab', { name });
}

beforeEach(async () => {
  vi.spyOn(api.costAlerts, 'listRules').mockResolvedValue({ rules: [rule] });
  vi.spyOn(api.channels, 'list').mockResolvedValue({ channels: [] });
  vi.spyOn(api.costAlerts, 'listEvents').mockResolvedValue({ events: [] });
  vi.spyOn(api.costAlerts, 'createRule').mockResolvedValue({ rule });
  render(<CostAlerts />);
  await screen.findByText(rule.name);
});

describe('Cost Alerts', () => {
  it('keeps New Rule outside the tabs and moves focus and selection together', async () => {
    const rules = tab('Rules');
    const alerts = tab('Alert History');
    const newRule = screen.getByRole('button', { name: 'New Rule' });
    expect(screen.getByRole('tablist').contains(newRule)).toBe(false);
    expect(screen.getByRole('tabpanel', { name: 'Rules' }).id).toBe(rules.getAttribute('aria-controls'));
    expect(api.costAlerts.listEvents).not.toHaveBeenCalled();
    fireEvent.click(newRule);
    expect(screen.getByRole('heading', { name: 'New Rule' })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(screen.queryByRole('heading', { name: 'New Rule' })).toBeNull();
    expect(api.costAlerts.createRule).not.toHaveBeenCalled();

    fireEvent.keyDown(rules, { key: 'ArrowRight' });
    expect(document.activeElement).toBe(alerts);
    expect(screen.getByRole('tab', { selected: true })).toBe(alerts);
    expect(screen.getByRole('tabpanel', { name: 'Alert History' }).id).toBe(alerts.getAttribute('aria-controls'));
    expect(screen.queryByRole('button', { name: 'New Rule' })).toBeNull();
    fireEvent.keyDown(alerts, { key: 'Home' });
    expect(document.activeElement).toBe(rules);
    expect(screen.getByRole('button', { name: 'New Rule' })).toBeTruthy();
    fireEvent.keyDown(rules, { key: 'End' });
    expect(document.activeElement).toBe(alerts);
    await screen.findByText('No alerts fired yet.');
  });

  it('allows a failed rules refresh to be retried', async () => {
    vi.spyOn(api.costAlerts, 'updateRule').mockResolvedValue({ rule });
    vi.mocked(api.costAlerts.listRules).mockRejectedValueOnce(new Error('Timeout'));
    fireEvent.click(screen.getByRole('switch', { name: rule.name, checked: true }));
    await screen.findByRole('alert');
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await screen.findByText(rule.name);
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('keeps the rule and date filters when returning to history', async () => {
    fireEvent.click(tab('Alert History'));
    fireEvent.change(screen.getByPlaceholderText('Filter by rule id'), { target: { value: rule.id } });
    fireEvent.change(screen.getByLabelText('Start date'), { target: { value: '2026-12-01' } });
    fireEvent.change(screen.getByLabelText('End date'), { target: { value: '2026-12-03' } });
    fireEvent.click(tab('Rules'));
    fireEvent.click(tab('Alert History'));
    await screen.findByText('No alerts match these filters.');
    expect(screen.getByDisplayValue(rule.id)).toBeTruthy();
    expect(screen.getByDisplayValue('2026-12-01')).toBeTruthy();
    expect(screen.getByDisplayValue('2026-12-03')).toBeTruthy();
    expect(api.costAlerts.listEvents).toHaveBeenLastCalledWith({
      ruleId: rule.id, dateFrom: '2026-12-01', dateTo: '2026-12-03', limit: 200,
    });
  });

  it('shows loading on first visit and ignores a late response after filtering', async () => {
    let finish!: (data: ListCostAlertEventsResponse) => void;
    const slow = new Promise<ListCostAlertEventsResponse>(resolve => { finish = resolve; });
    vi.mocked(api.costAlerts.listEvents).mockReturnValueOnce(slow).mockResolvedValueOnce(history);
    fireEvent.click(tab('Alert History'));
    expect(screen.getByText(/Loading/i)).toBeTruthy();
    expect(screen.queryByText('No alerts fired yet.')).toBeNull();
    fireEvent.change(screen.getByPlaceholderText('Filter by rule id'), { target: { value: rule.id } });
    await screen.findByRole('cell', { name: 'SENT' });
    await act(async () => finish({ events: [] }));
    expect(screen.getByRole('cell', { name: 'SENT' })).toBeTruthy();
  });

  it('lets users retry a failed history request without showing an empty result', async () => {
    vi.mocked(api.costAlerts.listEvents).mockRejectedValueOnce(new Error('Timeout')).mockResolvedValueOnce(history);
    fireEvent.click(tab('Alert History'));
    await screen.findByRole('alert');
    expect(screen.queryByText('No alerts fired yet.')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await screen.findByRole('cell', { name: 'SENT' });
    expect(screen.queryByRole('alert')).toBeNull();
  });
});
