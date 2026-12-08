import assert from 'node:assert/strict';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { loadResolverAwards } from './load-resolver-awards.mjs';

const api = loadResolverAwards();
const row = { itemId: 7, rank: 1, name: '⭐ 👧 星河队', organization: '测试大学', members: '甲、乙、丙', coach: '李老师', solved: 8, problemStatus: {}, photo: '/default.jpg', hasTeamPhoto: false, firstSolveIds: ['A', 'B', 'K'] };
const render = (override = {}, medal = 'Gold', groupName) => renderToStaticMarkup(React.createElement(api.ResolverAwardView, { row: { ...row, ...override }, medal, groupName, awards: [{ citation: `${medal} Medal`, type: 'Medal' }, { citation: 'First Solve A, B and K', type: 'First to Solve' }] }));
const missing = render();
assert.ok(missing.includes('<svg class="resolver-medal-illustration"'));
assert.ok(!missing.includes('/default.jpg'), 'Default photo must never replace a missing team photo.');
for (const value of ['测试大学', '李老师', '甲、乙、丙', '金奖', 'Gold', 'A, B, K']) assert.ok(missing.includes(value), value);
assert.ok(!missing.includes('First Solve A, B and K'), 'First solve must appear only in the bottom statistic, not as an award plaque.');
assert.ok(missing.includes('FIRST SOLVE'));
assert.ok(!missing.includes('SCHOOL / ORGANIZATION'));
assert.ok(!missing.includes('ALT. TEAM NAME'), 'Do not invent an alternate team name.');
const photo = render({ photo: '/team.jpg', hasTeamPhoto: true, englishName: 'Star Team' });
assert.ok(photo.includes('resolver-award-view-photo'));
assert.ok(photo.includes('/team.jpg'));
assert.ok(!photo.includes('<svg class="resolver-medal-illustration"'));
assert.ok(photo.includes('ALT. TEAM NAME') && photo.includes('Star Team'));
const missingCoach = render({ coach: '', advisor: '' });
assert.ok(missingCoach.includes('指导老师') && missingCoach.includes('无'));
const silver = render({}, 'Silver');
assert.ok(silver.includes('银奖') && silver.includes('Silver'));
const grouped = render({}, 'Gold', '测试组别奖项');
const plaqueStart = grouped.indexOf('class="resolver-award-plaque');
const groupNameIndex = grouped.indexOf('resolver-award-group-name');
const plaqueTextIndex = grouped.indexOf('resolver-award-plaque-text');
assert.ok(plaqueStart >= 0 && groupNameIndex > plaqueStart && plaqueTextIndex > groupNameIndex,
  'Group award name must be inside the award plaque, before the citation.');
assert.ok(grouped.includes('测试组别奖项'));

const results = api.collectResolverAwards([
  { type: 'listAward', awardGroupId: 22, participantIds: [7], citation: '校友特别奖', awardType: 'Other' },
  { type: 'award', participantId: 7, medal: 'Gold', awards: [
    { citation: 'Silver Medal', type: 'Medal', medal: 'Silver', awardGroupId: 11 },
    { citation: 'Gold Medal', type: 'Medal' },
    { citation: '最佳新人', type: 'Other', awardGroupId: 11 },
  ] },
  { type: 'listAward', participantIds: [7, 9], citation: 'Gold Medal', awardType: 'Medal', medal: 'Gold' },
  { type: 'listAward', awardGroupId: 11, participantIds: [7, 8], citation: 'Silver Medal', awardType: 'Medal', medal: 'Silver' },
  { type: 'listAward', awardGroupId: 11, participantIds: [8], citation: 'First Solve B', awardType: 'First to Solve' },
], '总榜', [{ id: 11, name: '新生组' }, { id: 22, name: '校友组' }, { id: 33, name: '空组' }]);
assert.deepEqual(results.map(group => group.name), ['总榜', '新生组', '校友组']);
assert.equal(results[0].awards.length, 1);
assert.deepEqual(results[0].awards[0].participantIds, [7, 9]);
assert.equal(results[1].awards.filter(award => award.citation === 'Silver Medal').length, 1);
const teamPage = renderToStaticMarkup(React.createElement(api.ResolverAwardView, { row, groups: results }));
assert.ok(teamPage.indexOf('总榜') < teamPage.indexOf('新生组') && teamPage.indexOf('新生组') < teamPage.indexOf('校友组'));
assert.ok(teamPage.indexOf('指导老师') < teamPage.indexOf('resolver-award-prizes') &&
  teamPage.indexOf('resolver-award-prizes') < teamPage.indexOf('正式排名'));
for (const value of ['resolver-award-plaque gold', 'resolver-award-plaque silver', '最佳新人', '校友特别奖']) assert.ok(teamPage.includes(value), value);
assert.ok(!teamPage.includes('First Solve B'), 'The team view excludes prizes earned by other teams.');
const personalPage = renderToStaticMarkup(React.createElement(api.ResolverAwardView, {
  row: { ...row, name: '张同学' }, groups: results, personal: true,
}));
assert.ok(personalPage.includes('>姓名<') && personalPage.includes('张同学') && !personalPage.includes('>队名<'));
console.log('Resolver ceremony photo gating, medal fallback, team fields, group award placement, and combined first solves passed.');
