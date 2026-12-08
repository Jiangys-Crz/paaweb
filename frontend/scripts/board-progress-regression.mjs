import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import ts from 'typescript';

const require = createRequire(import.meta.url);
function loadUtility(name, resolve = require) {
  const source = readFileSync(new URL(`../src/app/utils/${name}.ts`, import.meta.url), 'utf8');
  const compiled = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020, esModuleInterop: true }
  }).outputText;
  const exports = {};
  new Function('require', 'exports', compiled)(resolve, exports);
  return exports;
}
const clock = loadUtility('boardClock');
const api = loadUtility('boardProgress', id => id === './boardClock' ? clock : require(id));

const board = {
  status: 'ENDED', startTime: '2026-05-24T09:30:00',
  freezeTime: '2026-05-24T13:30:00', endTime: '2026-05-24T14:30:00'
};
const startTime = Date.UTC(2026, 4, 24, 1, 30);
const freezeTime = Date.UTC(2026, 4, 24, 5, 30);
const endTime = Date.UTC(2026, 4, 24, 6, 30);
const endedTime = endTime + 30 * 60_000;
let lookups = 0;
const loadEvent = async () => { lookups++; return { unfrozen: true }; };

// All supported response contracts must show the same released, ended state.
for (const payload of [{ unfrozen: true }, { isUnfrozen: true }, {}]) {
  const unfrozen = await api.resolveBoardUnfreezeState(payload, loadEvent);
  assert.equal(api.getBoardProgressStatus({ ...board, ...payload, unfrozen }, endedTime), 'ENDED');
}
assert.equal(lookups, 1, 'Only a missing state should fetch public event details');
assert.equal(await api.resolveBoardUnfreezeState({ unfrozen: false }, loadEvent), false);
assert.equal(lookups, 1, 'An explicit frozen state must not be replaced');
assert.equal(await api.resolveBoardUnfreezeState({}, async () => ({ isUnfrozen: false })), false);

// A fresh lookup must reflect the organizer's unfreeze without reusing the old value.
let event = { unfrozen: false };
const before = await api.resolveBoardUnfreezeState({}, async () => event);
assert.equal(api.getBoardProgressStatus({ ...board, unfrozen: before }, endedTime), 'FROZEN');
event = { unfrozen: true };
const after = await api.resolveBoardUnfreezeState({}, async () => event);
assert.equal(api.getBoardProgressStatus({ ...board, unfrozen: after }, endedTime), 'ENDED');

assert.equal(api.getBoardProgressStatus({ ...board, unfrozen: true }, freezeTime), 'FROZEN');
assert.equal(api.getBoardProgressStatus({ ...board, unfrozen: true }, endTime), 'ENDED');
await assert.rejects(api.resolveBoardUnfreezeState({}, async () => { throw new Error('lookup failed'); }), /lookup failed/);
for (const type of ['GPLT', 'LANQIAO']) {
  for (const unfrozen of [false, true, undefined]) {
    const scoringBoard = { ...board, type, freezeTime: undefined, unfrozen };
    assert.equal(api.hasBoardFreezeWindow(scoringBoard), false);
    assert.equal(api.getBoardProgressStatus(scoringBoard, startTime - 1000), 'PENDING');
    assert.equal(api.getBoardProgressStatus(scoringBoard, freezeTime), 'RUNNING');
    assert.equal(api.getBoardProgressStatus(scoringBoard, endedTime), 'ENDED');
  }
  assert.equal(api.hasBoardFreezeWindow({ ...board, type }), false, 'Scoring contests ignore legacy freeze settings');
}
assert.equal(api.hasBoardFreezeWindow({ ...board, type: 'XCPC', freezeTime: undefined }), false);
assert.equal(api.getBoardProgressStatus({ ...board, type: 'XCPC', freezeTime: undefined }, endedTime), 'ENDED');
console.log('Board progress API compatibility and unfreeze regression checks passed.');

const originalTimezone = process.env.TZ;
const originalNow = Date.now;
try {
  for (const zone of ['Asia/Shanghai', 'America/Los_Angeles', 'Asia/Kathmandu', 'UTC']) {
    process.env.TZ = zone;
    assert.equal(clock.boardTimeMs('2026-05-24 09:30:00'), startTime);
    assert.equal(clock.boardTimeMs('2026-05-24T09:30'), startTime);
    assert.equal(clock.boardTimeMs('2026-05-24T09:30:00.1'), startTime + 100);
    assert.equal(clock.boardTimeMs('2026-05-24T09:30:00.012345678'), startTime + 12);
    for (const value of ['2026-05-24T01:30:00Z', '2026-05-23T18:30:00-07:00', '2026-05-24T07:15:00+0545']) {
      assert.equal(clock.boardTimeMs(value), startTime);
      assert.equal(clock.formatBoardTime(value, 'YYYY-MM-DD HH:mm:ss'), '2026-05-24 09:30:00');
    }
    assert.equal(clock.formatBoardTime('2026-05-24T17:01:02.345Z', 'YYYY-MM-DD HH:mm:ss.SSS'), '2026-05-25 01:01:02.345');
    assert.equal(clock.boardTimeMs('2024-02-29T08:00:00'), Date.UTC(2024, 1, 29));
    for (const value of [null, '', 'invalid', '2026-13-24T09:30:00', '2026-02-29T08:00:00', '2026-04-31 12:00']) {
      assert.ok(Number.isNaN(clock.boardTimeMs(value)));
      assert.equal(clock.formatBoardTime(value, 'HH:mm'), '—');
    }
    for (const wrongNow of [startTime - 86_400_000, endTime + 86_400_000]) {
      Date.now = () => wrongNow;
      const lastSecond = Date.UTC(2026, 4, 24, 15, 59, 59, 345);
      assert.equal(clock.formatBoardTime(lastSecond, 'YYYY-MM-DD HH:mm:ss'), '2026-05-24 23:59:59');
      assert.equal(clock.formatBoardTime(lastSecond + 1000, 'YYYY-MM-DD HH:mm:ss'), '2026-05-25 00:00:00');
      const contest = { ...board, status: 'RUNNING', unfrozen: true };
      assert.equal(api.getBoardProgressStatus(contest, startTime - 1), 'PENDING');
      assert.equal(api.getBoardProgressStatus(contest, startTime), 'RUNNING');
      assert.equal(api.getBoardProgressStatus(contest, freezeTime - 1), 'RUNNING');
      assert.equal(api.getBoardProgressStatus(contest, freezeTime), 'FROZEN');
      assert.equal(api.getBoardProgressStatus(contest, endTime), 'ENDED');
      for (const status of ['PENDING', 'RUNNING', 'FROZEN', 'ENDED']) {
        assert.equal(api.getBoardProgressStatus({ ...contest, status }, null), status);
      }
    }
  }
} finally {
  Date.now = originalNow;
  if (originalTimezone === undefined) delete process.env.TZ;
  else process.env.TZ = originalTimezone;
}
console.log('Board clock regression passed across four client time zones, fast and slow device clocks, and exact contest boundaries.');
