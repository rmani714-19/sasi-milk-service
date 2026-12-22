/**
 * Tells the hovered button where the cursor is, as the CSS variables `--mx` / `--my`.
 * The theme draws a soft light there. One listener for the whole app, so no button needs extra code.
 */
export function installButtonSpotlight(): () => void {
  const onMove = (e: PointerEvent) => {
    if (e.pointerType === 'touch' || !(e.target instanceof Element)) return;
    const button = e.target.closest<HTMLElement>('.MuiButton-root, .MuiToggleButton-root');
    if (!button) return;
    const box = button.getBoundingClientRect();
    button.style.setProperty('--mx', `${e.clientX - box.left}px`);
    button.style.setProperty('--my', `${e.clientY - box.top}px`);
  };
  document.addEventListener('pointermove', onMove, { passive: true });
  return () => document.removeEventListener('pointermove', onMove);
}
