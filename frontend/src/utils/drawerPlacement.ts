export function drawerSideForTrigger(trigger: HTMLElement): 'left' | 'right' {
  const button = trigger.getBoundingClientRect();
  const viewport = trigger.ownerDocument.defaultView?.visualViewport;
  const midpoint = viewport
    ? viewport.offsetLeft + viewport.width / 2
    : trigger.ownerDocument.documentElement.clientWidth / 2;
  return button.left + button.width / 2 < midpoint ? 'left' : 'right';
}
