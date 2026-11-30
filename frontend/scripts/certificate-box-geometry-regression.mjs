import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import ts from 'typescript';

const source = readFileSync(new URL('../src/app/admin/_legacy/certificate/certificateBoxGeometry.ts', import.meta.url), 'utf8');
const { outputText } = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS } });
const geometry = {};
new Function('exports', outputText)(geometry);

const { arrangeBoxes, BOX_NUDGE_STEP, getBoxRect, moveBoxes, resizeBox, rotateBoxDelta } = geometry;
const boxes = [
  { id: 'a', x: 10, y: 20, width: 20, height: 10 },
  { id: 'b', x: 40, y: 35, width: 18, height: 7 },
  { id: 'c', x: 80, y: 80, width: 10, height: 12 },
];
const positions = (next, axis) => boxes.map(({ id }) => next.get(id)[axis]);

assert.deepEqual(positions(arrangeBoxes(boxes, 'left'), 'x'), [10, 10, 10]);
assert.deepEqual(positions(arrangeBoxes(boxes, 'horizontal-center'), 'x'), [40, 41, 45]);
assert.deepEqual(positions(arrangeBoxes(boxes, 'right'), 'x'), [70, 72, 80]);
assert.deepEqual(positions(arrangeBoxes(boxes, 'top'), 'y'), [20, 20, 20]);
assert.deepEqual(positions(arrangeBoxes(boxes, 'vertical-center'), 'y'), [51, 52.5, 50]);
assert.deepEqual(positions(arrangeBoxes(boxes, 'bottom'), 'y'), [82, 85, 80]);

assert.deepEqual(positions(arrangeBoxes([...boxes].reverse(), 'distribute-horizontal'), 'x'), [10, 46, 80]);
assert.deepEqual(positions(arrangeBoxes(boxes, 'distribute-vertical'), 'y'), [20, 51.5, 80]);
assert.equal(arrangeBoxes(boxes.slice(0, 2), 'distribute-horizontal').size, 0);
assert.equal(arrangeBoxes(boxes.slice(0, 1), 'left').size, 0);

const overlaps = boxes.map((box, index) => ({ ...box, x: [10, 16, 30][index], width: 24 }));
assert.deepEqual(positions(arrangeBoxes(overlaps, 'distribute-horizontal'), 'x'), [10, 20, 30]);
const nested = boxes.map((box, index) => ({ ...box, x: [10, 10, 60][index], width: [3, 80, 30][index] }));
assert.equal(arrangeBoxes(nested, 'distribute-horizontal').size, 0);

assert.deepEqual(arrangeBoxes(boxes, 'left', undefined, 90), arrangeBoxes(boxes, 'bottom'));
assert.deepEqual(arrangeBoxes(boxes, 'top', undefined, 270), arrangeBoxes(boxes, 'right'));
assert.deepEqual(arrangeBoxes(boxes, 'distribute-horizontal', undefined, 90), arrangeBoxes(boxes, 'distribute-vertical'));
assert.deepEqual(rotateBoxDelta(2, 3, 90), [3, -2]);
assert.deepEqual(rotateBoxDelta(2, 3, 180), [-2, -3]);
assert.deepEqual(rotateBoxDelta(2, 3, 270), [-3, 2]);
assert.deepEqual(rotateBoxDelta(2, 3), [2, 3]);

assert.deepEqual(Array.from(moveBoxes(boxes, 40, 80).values()), [{ x: 20, y: 28 }, { x: 50, y: 43 }, { x: 90, y: 88 }]);
assert.deepEqual(Array.from(moveBoxes(boxes, -40, -80).values()), [{ x: 0, y: 0 }, { x: 30, y: 15 }, { x: 70, y: 60 }]);

let nudged = boxes[0];
for (let index = 0; index < 21; index++) nudged = { ...nudged, ...moveBoxes([nudged], BOX_NUDGE_STEP, -BOX_NUDGE_STEP).get(nudged.id) };
assert.deepEqual([nudged.x, nudged.y], [11.05, 18.95]);

const legacy = { id: 'legacy', x: 90, y: 96, width: 10 };
assert.deepEqual(getBoxRect(legacy, 20), { x: 90, y: 96, width: 10, height: 4 });
assert.deepEqual(moveBoxes([legacy], 10, 1, () => 1).get('legacy'), { x: 90, y: 96 });
assert.equal(resizeBox(legacy, { y: 99 }, 3).y, 96);
assert.deepEqual(resizeBox(legacy, { width: 80, height: 80 }), { x: 90, y: 96, width: 10, height: 4 });
assert.deepEqual(resizeBox(legacy, { y: 99, width: -1, height: 0 }), { x: 90, y: 99, width: 1, height: 1 });
const bottom = { id: 'bottom', x: 80, y: 99, width: 10, height: 1 };
const aligned = arrangeBoxes([legacy, bottom], 'bottom', () => 1);
assert.deepEqual([...aligned.values()], [{ x: 90, y: 96 }, { x: 80, y: 96 }]);
assert.equal(legacy.height, undefined);

console.log('Certificate box geometry checks passed.');
