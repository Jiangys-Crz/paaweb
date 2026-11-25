import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { loadResolverAwards } from './load-resolver-awards.mjs';

const css = readFileSync(new URL('../src/app/components/ResolverAwards.css', import.meta.url), 'utf8');
const { ResolverAwardView } = loadResolverAwards();
const markup = renderToStaticMarkup(React.createElement(ResolverAwardView, { row: {
  itemId: 1, rank: 1, name: '特别长的队伍名字用于显示', organization: '特别长的组织名字用于显示', englishName: 'A very long team name', members: '张三、李四、王五', coach: '老师', firstSolveIds: ['A', 'B', 'C', 'D'], problemStatus: {}
}, awards: [{ citation: '特别长的自定义奖项名称用于验证完整横向展示', type: 'Other' }] }));
for (const text of ['特别长的队伍名字用于显示', '特别长的组织名字用于显示', 'A very long team name', '张三、李四、王五', '老师', '特别长的自定义奖项名称用于验证完整横向展示', 'A, B, C, D']) {
  assert.ok(markup.includes(`class="resolver-overflow-text">${text}</div>`), `missing scrollable value: ${text}`);
}
assert.ok(markup.includes('指导老师') && markup.includes('ORGANIZATION'));
assert.match(css, /prefers-reduced-motion:reduce[^}]*transform:scaleX\(var\(--overflow-fit\)\)/);
assert.match(css, /prefers-reduced-motion:reduce[^}]*animation:none/);

// Exercise the actual component effect and its ResizeObserver, without a browser dependency.
const viewport = { clientWidth: 100 }, text = { scrollWidth: 80 };
const observedNodes = [];
let resizeListener, fontListener, cleanup;
let slot = 0, state = { distance: 0, fit: 1 }, disconnected = false;
const fakeReact = { __esModule: true, default: React,
  useRef: () => ({ current: slot++ === 0 ? viewport : text }),
  useState: () => [state, value => { state = typeof value === 'function' ? value(state) : value; }],
  useEffect: callback => { cleanup = callback(); },
};
const originalObserver = globalThis.ResizeObserver, originalDocument = globalThis.document;
globalThis.ResizeObserver = class {
  constructor(callback) { resizeListener = callback; }
  observe(node) { observedNodes.push(node); }
  disconnect() { disconnected = true; }
};
globalThis.document = { fonts: { addEventListener: (_event, callback) => { fontListener = callback; }, removeEventListener: (_event, callback) => { if (fontListener === callback) fontListener = null; } } };
try {
  const { OverflowText } = loadResolverAwards(fakeReact);
  OverflowText({ value: 'Resize-test' });
  assert.deepEqual(state, { distance: 0, fit: 1 }, 'No movement when text fits');
  assert.deepEqual(observedNodes, [viewport, text]);
  text.scrollWidth = 240; resizeListener();
  assert.equal(state.distance, 140, 'Overflow equals the distance to the text end');
  assert.equal(state.fit, 100 / 240, 'Reduced motion fits the entire text');
  viewport.clientWidth = 300; resizeListener();
  assert.deepEqual(state, { distance: 0, fit: 1 }, 'Resizing wider stops the movement');
  viewport.clientWidth = 150; text.scrollWidth = 275; fontListener();
  assert.equal(state.distance, 125, 'Font loading triggers remeasurement');
  assert.equal(state.fit, 150 / 275);
  cleanup();
  assert.equal(disconnected, true);
  assert.equal(fontListener, null);
} finally { globalThis.ResizeObserver = originalObserver; globalThis.document = originalDocument; }
console.log('Resolver overflow values, resize measurement, font remeasurement and reduced-motion fallback passed.');
