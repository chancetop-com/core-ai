export const COMPOSER_MIN_HEIGHT = 120;
export const COMPOSER_MAX_HEIGHT = 360;

export interface ComposerCollapseOptions {
  expandedPlaceholder: string;
  collapsedPlaceholder: string;
}

export interface ComposerCollapseController {
  readonly expanded: boolean;
  expand(): void;
  collapse(): void;
  syncWithFocus(): void;
}

const COLLAPSED_CLASS = 'is-collapsed';
const INTERACTIVE_SELECTOR = 'button, select, input, textarea, label, a, option, [contenteditable="true"]';

/**
 * Sizes the textarea for the composer: a one-line bar while collapsed, the content height clamped to
 * the expanded range once focused. `height: auto` is the only way to measure a shrinking draft.
 */
export function fitComposerInput(composer: HTMLElement, input: HTMLTextAreaElement): void {
  if (composer.classList.contains(COLLAPSED_CLASS)) {
    input.style.height = '';
    return;
  }
  input.style.height = 'auto';
  input.style.height = `${Math.min(Math.max(input.scrollHeight, COMPOSER_MIN_HEIGHT), COMPOSER_MAX_HEIGHT)}px`;
}

/**
 * Keeps the composer a single flat bar while focus is elsewhere and restores the full editing
 * surface when focus enters. Collapsing blurs any focused descendant so the two states never disagree.
 */
export function attachComposerCollapse(composer: HTMLElement, input: HTMLTextAreaElement, options: ComposerCollapseOptions): ComposerCollapseController {
  let expanded = false;
  let blurTimer = 0;

  composer.classList.add(COLLAPSED_CLASS);
  input.placeholder = options.collapsedPlaceholder;

  const apply = (next: boolean): void => {
    if (expanded === next) return;
    expanded = next;
    composer.classList.toggle(COLLAPSED_CLASS, !expanded);
    input.placeholder = expanded ? options.expandedPlaceholder : options.collapsedPlaceholder;
    fitComposerInput(composer, input);
    if (!expanded) input.scrollTop = 0;
  };

  const controller: ComposerCollapseController = {
    get expanded() {
      return expanded;
    },
    expand() {
      apply(true);
    },
    collapse() {
      const active = document.activeElement;
      if (active instanceof HTMLElement && composer.contains(active)) active.blur();
      apply(false);
    },
    syncWithFocus() {
      apply(composer.contains(document.activeElement));
    },
  };

  composer.addEventListener('focusin', () => apply(true));
  composer.addEventListener('focusout', (event) => {
    const next = event.relatedTarget;
    if (next instanceof Node && composer.contains(next)) return;
    // A window blur keeps activeElement on the textarea; only a real focus move collapses the composer.
    window.clearTimeout(blurTimer);
    blurTimer = window.setTimeout(() => {
      if (!composer.contains(document.activeElement)) apply(false);
    }, 0);
  });
  composer.addEventListener('mousedown', (event) => {
    if (expanded || event.button !== 0) return;
    const target = event.target;
    if (target instanceof Element && target.closest(INTERACTIVE_SELECTOR)) return;
    event.preventDefault();
    input.focus();
    const end = input.value.length;
    input.setSelectionRange(end, end);
  });
  input.addEventListener('keydown', (event) => {
    if (event.key !== 'Escape' || event.isComposing || event.defaultPrevented) return;
    controller.collapse();
  });

  return controller;
}
