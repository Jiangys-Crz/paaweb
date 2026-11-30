export type BoxPosition = { x: number; y: number };
export type BoxRect = BoxPosition & { width: number; height: number };
export type BoxGeometry = Omit<BoxRect, 'height'> & { id: string; height?: number | null };

export type BoxArrangement = 'left' | 'horizontal-center' | 'right' | 'top' | 'vertical-center' | 'bottom'
  | 'distribute-horizontal' | 'distribute-vertical';

export const BOX_NUDGE_STEP = 0.05;

const PAGE_SIZE = 100;
const MIN_BOX_SIZE = 1;
const LEGACY_Y_LIMIT = 96;
const DEFAULT_BOX_HEIGHT = 8;

function hasHeight(box: BoxGeometry) {
  return typeof box.height === 'number' && Number.isFinite(box.height);
}

function latestTop(box: BoxGeometry, height: number) {
  return Math.min(hasHeight(box) ? PAGE_SIZE : LEGACY_Y_LIMIT, PAGE_SIZE - height);
}

function clamp(value: number, min: number, max: number, fallback = min) {
  return Math.max(min, Math.min(max, Number.isFinite(value) ? value : fallback));
}

function roundCoordinate(value: number) {
  return Number(value.toFixed(6));
}

export function getBoxRect(box: BoxGeometry, legacyHeight = DEFAULT_BOX_HEIGHT): BoxRect {
  const x = clamp(box.x, 0, PAGE_SIZE - MIN_BOX_SIZE, 10);
  const y = clamp(box.y, 0, hasHeight(box) ? PAGE_SIZE - MIN_BOX_SIZE : LEGACY_Y_LIMIT, 40);
  return {
    x,
    y,
    width: clamp(box.width, MIN_BOX_SIZE, PAGE_SIZE - x, 80),
    height: clamp(box.height ?? legacyHeight, MIN_BOX_SIZE, PAGE_SIZE - y, DEFAULT_BOX_HEIGHT),
  };
}

export function resizeBox(box: BoxGeometry, patch: Partial<BoxRect>, legacyHeight?: number): BoxRect {
  const current = getBoxRect(box, legacyHeight);
  return getBoxRect({ id: box.id, ...current, height: box.height, ...patch }, legacyHeight);
}

export function rotateBoxDelta(dx: number, dy: number, rotation?: number): [number, number] {
  switch (rotation) {
    case 90: return [dy, -dx];
    case 180: return [-dx, -dy];
    case 270: return [-dy, dx];
    default: return [dx, dy];
  }
}

export function moveBoxes<T extends BoxGeometry>(boxes: readonly T[], dx: number, dy: number,
                                                 getLegacyHeight?: (box: T) => number): Map<string, BoxPosition> {
  if (boxes.length === 0) return new Map();
  const rectangles = boxes.map(box => getBoxRect(box, getLegacyHeight?.(box)));
  const left = Math.min(...rectangles.map(rect => rect.x));
  const top = Math.min(...rectangles.map(rect => rect.y));
  const roomRight = Math.min(...rectangles.map(rect => PAGE_SIZE - rect.x - rect.width));
  const roomBelow = Math.min(...rectangles.map((rect, index) => latestTop(boxes[index], rect.height) - rect.y));
  const deltaX = clamp(dx, -left, roomRight, 0);
  const deltaY = clamp(dy, -top, roomBelow, 0);
  return new Map(boxes.map((box, index) => [box.id, {
    x: roundCoordinate(rectangles[index].x + deltaX),
    y: roundCoordinate(rectangles[index].y + deltaY),
  }]));
}

const arrangements = {
  left: { axis: 'x', anchor: 0 },
  'horizontal-center': { axis: 'x', anchor: 0.5 },
  right: { axis: 'x', anchor: 1 },
  top: { axis: 'y', anchor: 0 },
  'vertical-center': { axis: 'y', anchor: 0.5 },
  bottom: { axis: 'y', anchor: 1 },
  'distribute-horizontal': { axis: 'x', anchor: null },
  'distribute-vertical': { axis: 'y', anchor: null },
} as const;

function rotateRect(rect: BoxRect, rotation?: number): BoxRect {
  const { x, y, width, height } = rect;
  switch (rotation) {
    case 90: return { x: PAGE_SIZE - y - height, y: x, width: height, height: width };
    case 180: return { x: PAGE_SIZE - x - width, y: PAGE_SIZE - y - height, width, height };
    case 270: return { x: y, y: PAGE_SIZE - x - width, width: height, height: width };
    default: return rect;
  }
}

type ArrangementItem = { id: string; start: number; size: number; min: number; max: number };

function distribute(items: readonly ArrangementItem[], start: number, end: number): Map<string, number> | null {
  const sorted = [...items].sort((a, b) => a.start + a.size / 2 - (b.start + b.size / 2));
  const totalSize = sorted.reduce((total, item) => total + item.size, 0);
  const gap = (end - start - totalSize) / (items.length - 1);
  const positions = new Map<string, number>();
  let cursor = start;
  for (let index = 0; index < sorted.length; index++) {
    const item = sorted[index];
    // A signed gap supports overlapping boxes as long as their visual order stays meaningful.
    const nextSize = sorted[index + 1]?.size;
    const exceedsBounds = roundCoordinate(cursor) < roundCoordinate(Math.max(start, item.min))
      || roundCoordinate(cursor) > roundCoordinate(Math.min(end - item.size, item.max));
    const reversesOrder = nextSize !== undefined && (item.size + nextSize) / 2 + gap < 0;
    if (exceedsBounds || reversesOrder) return null;
    positions.set(item.id, cursor);
    cursor += item.size + gap;
  }
  return positions;
}

export function arrangeBoxes<T extends BoxGeometry>(boxes: readonly T[], action: BoxArrangement,
  getLegacyHeight?: (box: T) => number, rotation?: number): Map<string, BoxPosition> {
  const { axis, anchor } = arrangements[action];
  if (boxes.length < (anchor === null ? 3 : 2)) return new Map();

  const size = axis === 'x' ? 'width' : 'height';
  const rawRects = boxes.map(box => getBoxRect(box, getLegacyHeight?.(box)));
  const rectangles = rawRects.map(rect => rotateRect(rect, rotation));
  const items = rectangles.map((rect, index) => {
    const box = boxes[index];
    const raw = rawRects[index];
    const first = rotateRect({ ...raw, x: 0, y: 0 }, rotation)[axis];
    const last = rotateRect({ ...raw, x: PAGE_SIZE - raw.width, y: latestTop(box, raw.height) }, rotation)[axis];
    return { id: box.id, start: rect[axis], size: rect[size], min: Math.min(first, last), max: Math.max(first, last) };
  });
  const start = Math.min(...items.map(item => item.start));
  const end = Math.max(...items.map(item => item.start + item.size));
  const minimumAnchor = anchor === null ? start : Math.max(...items.map(item => item.min + item.size * anchor));
  const maximumAnchor = anchor === null ? end : Math.min(...items.map(item => item.max + item.size * anchor));
  if (minimumAnchor > maximumAnchor) return new Map();
  const positions = anchor === null
    ? distribute(items, start, end)
    : new Map(items.map(item => [item.id, clamp(start + (end - start) * anchor, minimumAnchor, maximumAnchor) - item.size * anchor]));
  if (!positions) return new Map();

  const inverseRotation = rotation === undefined ? undefined : (360 - rotation) % 360;
  return new Map(boxes.map((box, index) => {
    const raw = rotateRect({ ...rectangles[index], [axis]: positions.get(box.id) ?? rectangles[index][axis] }, inverseRotation);
    return [box.id, { x: roundCoordinate(clamp(raw.x, 0, PAGE_SIZE - raw.width)), y: roundCoordinate(clamp(raw.y, 0, latestTop(box, raw.height))) }];
  }));
}
