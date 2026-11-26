import { useEffect, useRef, type PointerEvent, type RefObject } from 'react';

type CanvasDrag = {
  pointerId: number;
  startX: number;
  startY: number;
  offsetX: number;
  offsetY: number;
  width: number;
  height: number;
  source: HTMLElement;
  handle: HTMLElement;
  preview: HTMLElement | null;
  x: number;
  y: number;
  scrollFrame: number;
};

export function useCanvasDrag(
  canvas: HTMLElement,
  frame: RefObject<HTMLElement | null>,
  previewSelector: string,
  onDrop: (left: number, top: number, width: number) => void,
) {
  const activeDrag = useRef<CanvasDrag | null>(null);

  function stop() {
    const drag = activeDrag.current;
    if (!drag) return;
    activeDrag.current = null;
    cancelAnimationFrame(drag.scrollFrame);
    drag.preview?.remove();
    drag.source.classList.remove('note-canvas-dragging');
    if (drag.handle.hasPointerCapture(drag.pointerId)) drag.handle.releasePointerCapture(drag.pointerId);
  }

  useEffect(() => stop, []);

  function trackScroll(drag: CanvasDrag) {
    const scrollPanel = canvas.closest<HTMLElement>('.main-pane-scroll');
    if (!scrollPanel || activeDrag.current !== drag) return;
    const bounds = scrollPanel.getBoundingClientRect();
    const edge = 48;
    const delta = drag.y > bounds.bottom - edge ? (drag.y - bounds.bottom + edge) / 4
      : drag.y < bounds.top + edge ? (drag.y - bounds.top - edge) / 4 : 0;
    if (delta !== 0) scrollPanel.scrollTop += Math.max(-18, Math.min(18, delta));
    drag.scrollFrame = requestAnimationFrame(() => trackScroll(drag));
  }

  function onPointerDown(event: PointerEvent<HTMLElement>) {
    if (event.button !== 0 || event.pointerType === 'touch' || activeDrag.current !== null) return;
    const source = frame.current;
    if (!source?.querySelector(previewSelector)) return;
    const handle = event.currentTarget;
    const box = source.getBoundingClientRect();
    event.preventDefault();
    handle.setPointerCapture(event.pointerId);
    activeDrag.current = {
      pointerId: event.pointerId,
      startX: event.clientX,
      startY: event.clientY,
      offsetX: event.clientX - box.left,
      offsetY: event.clientY - box.top,
      width: box.width,
      height: box.height,
      source,
      handle,
      preview: null,
      x: event.clientX,
      y: event.clientY,
      scrollFrame: 0,
    };
  }

  function onPointerMove(event: PointerEvent<HTMLElement>) {
    const drag = activeDrag.current;
    if (!drag || drag.pointerId !== event.pointerId) return;
    drag.x = event.clientX;
    drag.y = event.clientY;
    if (!drag.preview) {
      if (Math.hypot(drag.x - drag.startX, drag.y - drag.startY) < 4) return;
      const preview = canvas.ownerDocument.createElement('div');
      const content = drag.source.querySelector(previewSelector);
      if (!content) return;
      const copy = content.cloneNode(true);
      if (copy instanceof HTMLElement && !(copy instanceof HTMLImageElement)) {
        copy.style.zoom = String(canvas.getBoundingClientRect().width / canvas.clientWidth || 1);
      }
      preview.append(copy);
      preview.className = 'note-canvas-drag-preview';
      preview.setAttribute('aria-hidden', 'true');
      preview.style.width = drag.width + 'px';
      preview.style.height = drag.height + 'px';
      canvas.ownerDocument.body.append(preview);
      drag.preview = preview;
      drag.source.classList.add('note-canvas-dragging');
      drag.scrollFrame = requestAnimationFrame(() => trackScroll(drag));
    }
    const column = canvas.getBoundingClientRect();
    const left = Math.max(column.left, Math.min(drag.x - drag.offsetX, column.right - drag.width));
    const top = Math.max(column.top, drag.y - drag.offsetY);
    drag.preview.style.transform = 'translate(' + left + 'px, ' + top + 'px)';
  }

  function onPointerUp(event: PointerEvent<HTMLElement>) {
    const drag = activeDrag.current;
    if (!drag || drag.pointerId !== event.pointerId) return;
    const moved = drag.preview !== null;
    stop();
    if (!moved) return;
    onDrop(event.clientX - drag.offsetX, event.clientY - drag.offsetY, drag.width);
  }

  return { onPointerDown, onPointerMove, onPointerUp, onPointerCancel: stop, onLostPointerCapture: stop };
}
