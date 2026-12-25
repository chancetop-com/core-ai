// Stacked column chart for the Usage page: HTML boxes, so it follows the panel width and the theme
// tokens without measuring anything. Hover and arrow keys read out one column at a time.
import { axisTicks } from '../../shared/usage';

export interface ChartSeries {
  name: string;
  /** CSS color, usually a custom property. */
  color: string;
  values: number[];
}

export interface ColumnChart {
  /** Full name of each column, for the readout. */
  names: string[];
  /** Short axis label of each column. */
  labels: string[];
  /** Bottom of the stack first. */
  series: ChartSeries[];
  format: (value: number) => string;
  /** Counts never sit between two whole gridlines. */
  integer?: boolean;
  description: string;
}

const MAX_AXIS_LABELS = 8;
/** Beyond this many columns a label is wider than its column. */
const DENSE_COLUMNS = 14;

export function columnChart(chart: ColumnChart): HTMLElement {
  const columns = chart.names.map((_, index) => chart.series.reduce((sum, series) => sum + series.values[index], 0));
  const ticks = axisTicks(Math.max(0, ...columns), chart.integer === true);
  const ceiling = ticks[ticks.length - 1] || 1;

  const root = box('div', 'usage-chart');
  const axis = box('div', 'usage-chart-axis');
  const plot = box('div', 'usage-chart-plot');
  plot.tabIndex = 0;
  plot.setAttribute('role', 'img');
  plot.setAttribute('aria-label', chart.description);
  for (const tick of ticks) {
    const bottom = `${(tick / ceiling) * 100}%`;
    const label = box('span', 'usage-chart-tick', chart.format(tick));
    label.style.bottom = bottom;
    axis.append(label);
    const line = box('i', 'usage-chart-grid');
    line.style.bottom = bottom;
    plot.append(line);
  }

  const bars = box('div', 'usage-chart-columns');
  const slots = columns.map((_, index) => {
    const slot = box('div', 'usage-chart-slot');
    const stack = box('div', 'usage-chart-stack');
    // The stack is laid out top down, so the last series goes in first.
    for (const series of [...chart.series].reverse()) {
      const value = series.values[index];
      if (value <= 0) continue;
      const segment = box('i', 'usage-chart-segment');
      segment.style.height = `${(value / ceiling) * 100}%`;
      segment.style.setProperty('--segment', series.color);
      stack.append(segment);
    }
    slot.append(stack);
    return slot;
  });
  bars.append(...slots);
  plot.append(bars);

  const every = Math.ceil(chart.labels.length / MAX_AXIS_LABELS);
  const footer = box('div', `usage-chart-labels${chart.labels.length > DENSE_COLUMNS ? ' dense' : ''}`);
  chart.labels.forEach((text, index) => {
    // Count back from the last column: the newest one is the one people look for.
    const shown = (chart.labels.length - 1 - index) % every === 0;
    footer.append(box('span', undefined, shown ? text : ''));
  });

  const tip = box('div', 'usage-chart-tip');
  tip.hidden = true;
  plot.append(tip);
  let active = -1;
  const show = (index: number): void => {
    if (index === active) return;
    slots[active]?.classList.remove('active');
    active = index;
    const slot = slots[index];
    tip.hidden = !slot;
    if (!slot) return;
    slot.classList.add('active');
    tip.replaceChildren(...readout(chart, columns, index));
    const center = slot.offsetLeft + slot.offsetWidth / 2;
    const limit = plot.clientWidth - tip.offsetWidth;
    tip.style.left = `${Math.max(0, Math.min(limit, center - tip.offsetWidth / 2))}px`;
  };
  slots.forEach((slot, index) => slot.addEventListener('pointerenter', () => show(index)));
  plot.addEventListener('pointerleave', () => show(-1));
  plot.addEventListener('blur', () => show(-1));
  plot.addEventListener('keydown', (event) => {
    if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return;
    event.preventDefault();
    const from = active < 0 ? slots.length : active;
    show(Math.max(0, Math.min(slots.length - 1, from + (event.key === 'ArrowLeft' ? -1 : 1))));
  });

  root.append(axis, plot, footer);
  return root;
}

export function chartLegend(entries: Array<{ name: string; color: string; value: string }>): HTMLElement {
  const legend = box('div', 'usage-legend');
  for (const entry of entries) {
    const item = box('span', 'usage-legend-item');
    const swatch = box('i', 'usage-legend-swatch');
    swatch.style.background = entry.color;
    item.append(swatch, box('span', undefined, entry.name), box('b', undefined, entry.value));
    legend.append(item);
  }
  return legend;
}

function readout(chart: ColumnChart, columns: number[], index: number): HTMLElement[] {
  const rows = [box('div', 'usage-tip-name', chart.names[index])];
  const row = (value: number, name: string, color?: string): void => {
    const line = box('div', 'usage-tip-row');
    const key = box('i', 'usage-tip-key');
    if (color) key.style.background = color;
    line.append(key, box('b', undefined, chart.format(value)), box('span', undefined, name));
    rows.push(line);
  };
  if (chart.series.length > 1) row(columns[index], 'Total');
  for (const series of [...chart.series].reverse()) row(series.values[index], series.name, series.color);
  return rows;
}

function box<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string, text?: string): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}
