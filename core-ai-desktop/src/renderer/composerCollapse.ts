export const COMPOSER_MIN_HEIGHT = 28;
export const COMPOSER_MAX_HEIGHT = 220;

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

/**
 * Smoothly sizes the composer textarea from one line up to COMPOSER_MAX_HEIGHT without collapsing
 * away the action bar or causing jarring vertical jumps on focus/blur.
 */
export function fitComposerInput(_composer: HTMLElement, input: HTMLTextAreaElement): void {
  input.style.height = 'auto';
  const next = Math.min(Math.max(input.scrollHeight, COMPOSER_MIN_HEIGHT), COMPOSER_MAX_HEIGHT);
  input.style.height = `${next}px`;
}

/**
 * Preserves the controller contract while keeping the composer always ready (toolbar + Stop/Send
 * always visible, no 120px focus jump). Clicking the card background still focuses the input.
 */
export function attachComposerCollapse(
  composer: HTMLElement,
  input: HTMLTextAreaElement,
  options: ComposerCollapseOptions,
): ComposerCollapseController {
  composer.classList.remove('is-collapsed');
  input.placeholder = options.collapsedPlaceholder || options.expandedPlaceholder;
  fitComposerInput(composer, input);

  composer.addEventListener('mousedown', (event) => {
    if (event.button !== 0) return;
    const target = event.target;
    if (target instanceof Element && target.closest('button, select, input, textarea, label, a, option')) return;
    event.preventDefault();
    input.focus();
  });

  return {
    get expanded() {
      return true;
    },
    expand() {
      fitComposerInput(composer, input);
    },
    collapse() {
      fitComposerInput(composer, input);
    },
    syncWithFocus() {
      fitComposerInput(composer, input);
    },
  };
}
