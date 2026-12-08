import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import ts from 'typescript';

const source = readFileSync(new URL('../src/app/utils/resolverDisplay.ts', import.meta.url), 'utf8');
const compiled = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS } }).outputText;
const api = {};
new Function('require', 'exports', compiled)(createRequire(import.meta.url), api);
const team = { name: '月亮队', organization: '示例大学', isStar: true, isGirl: true, englishName: 'Moon Team' };
assert.equal(api.decorateResolverTeamName(team), '⭐ 👧 月亮队');
assert.equal(api.formatResolverName(team), '示例大学: ⭐ 👧 月亮队');
assert.equal(api.formatResolverName(team, '{team.english_name} / {org.formal_name}'), 'Moon Team / 示例大学');
assert.equal(api.formatResolverName({ ...team, name: '<script>{org.name}</script>' }, '{team.name}'), '⭐ 👧 <script>{org.name}</script>');
assert.equal(api.formatResolverName({ ...team, name: '$& $1' }, '{team.name}'), '⭐ 👧 $& $1');
assert.deepEqual(api.resolverProblemLabel('A', { status: 'AC', tryCount: 4, time: 137 }), { attempted: true, label: "4 137'", attempts: 4, minutes: "137'" });
assert.equal(api.resolverProblemLabel('B', { status: 'WA', tryCount: 1, time: 0 }).minutes, "0'");
assert.equal(api.resolverProblemLabel('C', { status: 'PENDING', tryCount: 2, score: 3, time: 296 }).attempts, 5);
assert.equal(api.resolverProblemLabel('D').label, 'D');
const lateInMinute = api.resolverPenaltyMinutes([{ time: 0, timeMillis: 59_999, tryCount: 2 }, { timeMillis: 179_999 }]);
const earlyInMinute = api.resolverPenaltyMinutes([{ timeMillis: 100, tryCount: 2 }, { timeMillis: 120_000 }]);
assert.equal(lateInMinute, 22);
assert.equal(earlyInMinute, lateInMinute);
const candidates = [6, 6, 5, 5, 4, 4, 3].map((resolved, index) => ({
  itemId: index + 1, resolved, cost: index === 1 ? earlyInMinute : lateInMinute, submitted: true,
}));
const planned = { gold: 1, silver: 1, bronze: 1 };
assert.deepEqual(Array.from(api.allocateResolverMedals(candidates, planned).values()),
  ['Gold', 'Gold', 'Silver', 'Silver', 'Bronze', 'Bronze']);
const zeroSolved = [
  { itemId: 9, resolved: 0, cost: 0, submitted: false },
  { itemId: 7, resolved: 0, cost: 0, submitted: true },
  { itemId: 8, resolved: 0, cost: 0, submitted: true },
];
const sorted = [candidates[2], zeroSolved[0], zeroSolved[1], candidates[0], zeroSolved[2]]
  .sort(api.compareResolverStandings);
assert.deepEqual(sorted.map(row => row.itemId), [1, 3, 7, 8, 9]);
assert.deepEqual(Array.from(api.allocateResolverMedals(sorted, planned).entries()),
  [[1, 'Gold'], [3, 'Silver'], [7, 'Bronze'], [8, 'Bronze']]);
assert.deepEqual(Array.from(api.allocateResolverMedals([
  zeroSolved[1], zeroSolved[0], { ...zeroSolved[2], isStar: true },
], { ...planned, proportionalMedals: true }).entries()), [[7, 'Gold']]);
console.log('Resolver display template, identity markers, and split submission labels passed.');
