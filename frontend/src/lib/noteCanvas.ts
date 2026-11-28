import { useLayoutEffect, useState, type RefObject } from 'react';

export type CanvasPosition = { x: number; y: number };

export const NOTE_CANVAS_WIDTH = 1100;
export const MAX_CANVAS_X = 10_000;
export const MAX_CANVAS_Y = 100_000;

const canvasItems = new WeakMap<HTMLElement, Map<HTMLElement, number>>();

export function useCanvasScale(viewport: RefObject<HTMLDivElement | null>, enabled: boolean) {
  const [scale, setScale] = useState(1);
  useLayoutEffect(() => {
    const element = viewport.current;
    if (!enabled || !element) return;
    const fit = () => setScale(Math.min(1, element.clientWidth / NOTE_CANVAS_WIDTH) || 1);
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(fit);
    observer?.observe(element);
    fit();
    return () => observer?.disconnect();
  }, [viewport, enabled]);
  return enabled ? scale : 1;
}

export function fittedCanvasBounds(canvas: Element) {
  const rect = canvas.getBoundingClientRect();
  const width = Math.min(NOTE_CANVAS_WIDTH, rect.width);
  return { left: rect.left, top: rect.top, width, scale: width / NOTE_CANVAS_WIDTH || 1 };
}

export function canvasPosition(
  column: { left: number; top: number; width: number; scale: number },
  left: number, top: number, width: number,
): CanvasPosition {
  const travel = column.width - width;
  const fraction = travel > 0 ? (left - column.left) / travel : 0;
  return {
    x: Math.round(Math.max(0, Math.min(1, fraction)) * MAX_CANVAS_X),
    y: Math.round(Math.max(0, Math.min(MAX_CANVAS_Y, (top - column.top) / column.scale))),
  };
}

export function coordinateAttribute(name: string, attribute: string, max: number, defaultValue: number | null = null, min = 0) {
  return {
    default: defaultValue,
    parseHTML: (element: HTMLElement) => {
      const raw = element.getAttribute(attribute);
      if (raw === null || !/^\d+$/.test(raw)) return defaultValue;
      const value = Number(raw);
      return value >= min && value <= max ? value : defaultValue;
    },
    renderHTML: (attrs: Record<string, unknown>) => attrs[name] === null ? {} : { [attribute]: attrs[name] },
  };
}

export function useCanvasHeight(canvas: HTMLElement, frame: RefObject<HTMLElement | null>, y: number | null) {
  useLayoutEffect(() => {
    const item = frame.current;
    if (y === null || !item) return;
    const items = canvasItems.get(canvas) ?? new Map<HTMLElement, number>();
    canvasItems.set(canvas, items);
    const updateHeight = () => {
      const bottom = Math.max(0, ...items.values());
      canvas.style.setProperty('--note-canvas-bottom', bottom + 'px');
    };
    const measure = () => {
      items.set(item, y + item.offsetHeight);
      updateHeight();
    };
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(measure);
    observer?.observe(item);
    measure();
    return () => {
      observer?.disconnect();
      items.delete(item);
      updateHeight();
    };
  }, [canvas, frame, y]);
}
