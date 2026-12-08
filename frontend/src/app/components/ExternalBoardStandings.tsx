'use client';

import { useLayoutEffect, useRef, useState, type CSSProperties, type Ref } from 'react';
import { createPortal } from 'react-dom';
import { Empty, Modal, Tooltip } from 'antd';
import { PushpinFilled } from '@ant-design/icons';
import type { ProblemStatus } from '@/types/leaderboard';
import type { BoardDisplayRowMeta } from '@/app/utils/boardParticipants';
import { BoardParticipantDetails, BoardParticipantOrganization, BoardParticipantTeam, BoardParticipantWatermark, BoardParticipantMetadata, boardParticipantMemberNames, type BoardParticipant } from './BoardParticipantIdentity';
import './ExternalBoardStandings.css';
import type { BoardProblemHoverHandlers } from './BoardProblemHover';
import { BOARD_RESULT_STYLE } from '@/app/utils/boardResultColors';
import { getBoardScoreLevel } from '@/app/utils/boardScoreColors';
import { formatTwoDecimalScore } from '@/app/utils/boardScoreFormatting';

type StandingRow = BoardParticipant & BoardDisplayRowMeta & {
  solved?: number; penalty?: number; totalScore?: number; medal?: 'Gold' | 'Silver' | 'Bronze';
  problemStatus: Record<string, ProblemStatus>;
};
type StandingProblem = {
  id: string; name: string; color?: string | null; submitted: number; attempted: number; accepted: number;
  firstSolved: number; lastSolved: number; score?: number;
  avgScore?: number; maxScore?: number; minScore?: number;
};

type FloatingHeader = { left: number; top: number; width: number; height: number; naturalWidth: number; scale: number };

export function GpltGroupLabel({ group }: { group: string }) {
  return <span className="gplt-group-label" data-gplt-group={group}>{group}</span>;
}

function problemBadgeStyle(color?: string | null): CSSProperties | undefined {
  if (!color || !/^#[\da-f]{6}$/i.test(color)) return;
  const [r, g, b] = [1, 3, 5].map(start => {
    const value = parseInt(color.slice(start, start + 2), 16) / 255;
    return value <= .04045 ? value / 12.92 : ((value + .055) / 1.055) ** 2.4;
  });
  return { '--problem-color': color, '--problem-ink': .2126 * r + .7152 * g + .0722 * b > .179 ? '#000' : '#fff' } as CSSProperties;
}

/** Measure screen coordinates because the board can live inside scaled/clipped wrappers. */
function useFloatingHeader() {
  const sectionRef = useRef<HTMLElement>(null);
  const headerRef = useRef<HTMLDivElement>(null);
  const [floating, setFloating] = useState<FloatingHeader | null>(null);
  useLayoutEffect(() => {
    const section = sectionRef.current, header = headerRef.current;
    if (!section || !header) return;
    let active = true, frame = 0;
    const measure = () => {
      if (!active) return;
      const bounds = header.getBoundingClientRect(), end = section.getBoundingClientRect().bottom;
      if (bounds.top >= 0 || end <= 0 || !bounds.width || !header.offsetWidth) {
        setFloating(previous => previous === null ? previous : null);
        return;
      }
      const next = { left: bounds.left, top: Math.min(0, end - bounds.height), width: bounds.width, height: bounds.height, naturalWidth: header.offsetWidth, scale: bounds.width / header.offsetWidth };
      setFloating(previous => previous && (Object.keys(next) as (keyof FloatingHeader)[]).every(key => Math.abs(previous[key] - next[key]) < .1) ? previous : next);
    };
    const schedule = () => {
      if (!active) return;
      cancelAnimationFrame(frame);
      frame = requestAnimationFrame(measure);
    };
    const observer = new ResizeObserver(schedule);
    observer.observe(section); observer.observe(header);
    const fittedContainer = section.closest('.rank-container');
    const fitObserver = new MutationObserver(schedule);
    if (fittedContainer) fitObserver.observe(fittedContainer, { attributes: true, attributeFilter: ['style'] });
    window.addEventListener('scroll', schedule, { capture: true, passive: true });
    window.addEventListener('resize', schedule);
    void document.fonts.ready.then(schedule);
    measure();
    return () => {
      active = false;
      cancelAnimationFrame(frame);
      observer.disconnect();
      fitObserver.disconnect();
      window.removeEventListener('scroll', schedule, true);
      window.removeEventListener('resize', schedule);
    };
  }, []);
  return { sectionRef, headerRef, floating };
}

/** Presentation only: rankings, frozen cells and summary values come from the board. */
export default function ExternalBoardStandings<R extends StandingRow, P extends StandingProblem>({ rows, problems, isTeam, mobile, scored = false, gplt = false, twoDecimalScores = gplt, showProblemScores = true, awardGroupName, gpltRankGroup, categories, getProblemHoverProps }: {
  rows: R[]; problems: P[]; isTeam: boolean; mobile: boolean; scored?: boolean; gplt?: boolean; twoDecimalScores?: boolean; showProblemScores?: boolean; awardGroupName?: string; gpltRankGroup?: string; categories?: readonly string[]; getProblemHoverProps: (row: R, problem: P) => BoardProblemHoverHandlers;
}) {
  const { sectionRef, headerRef, floating } = useFloatingHeader();
  const [detailId, setDetailId] = useState<number>();
  const detailRow = detailId === undefined ? undefined : rows.find(row => row.itemId === detailId);
  const gpltTeam = gplt && isTeam;
  const teamTotalColumn = gpltTeam && !mobile;
  const gpltTeamClass = gpltTeam ? ' external-standing-gplt-team' : '';
  const scoreLabel = gpltTeam ? '团体总分' : '总分';
  const formatScore = twoDecimalScores ? formatTwoDecimalScore : String;
  const badgeStyles = mobile && !scored ? problems.map(problem => problemBadgeStyle(problem.color)) : [];
  const style = { ...BOARD_RESULT_STYLE, '--standing-problems': Math.max(1, problems.length), '--standing-metric-columns': scored ? '58px minmax(0,1fr)' : '58px 57px minmax(0,1fr)', '--mobile-result-width': scored ? '3.8rem' : '5rem' } as CSSProperties;
  const stats = scored ? [
    { label: '提交', english: 'Submitted', key: 'submitted' },
    { label: '尝试', english: 'Attempted', key: 'attempted' },
    { label: '平均分', english: 'Average', key: 'avgScore' },
    { label: '最高分', english: 'Maximum', key: 'maxScore' },
    { label: '最低分', english: 'Minimum', key: 'minScore' },
  ] as const : [
    { label: '提交', english: 'Submitted', key: 'submitted' },
    { label: '尝试', english: 'Attempted', key: 'attempted' },
    { label: '通过', english: 'Accepted', key: 'accepted' },
    { label: '首答', english: 'First solve', key: 'firstSolved' },
    { label: '末答', english: 'Last solve', key: 'lastSolved' },
  ] as const;
  const statValue = (problem: P, key: (typeof stats)[number]['key']) => {
    const value = problem[key];
    if (value == null) return '—';
    if (key === 'firstSolved' || key === 'lastSolved') return value < 0 ? '—' : `${value}′`;
    if (key === 'avgScore' || key === 'maxScore' || key === 'minScore') {
      if (!problem.submitted && !problem.attempted) return '—';
      if (twoDecimalScores) return formatTwoDecimalScore(value);
      if (key === 'avgScore') return value.toFixed(1);
    }
    return value;
  };
  const pinnedRows = rows.filter(row => row.isPinned);
  const rankedRows = rows.filter(row => !row.isPinned);
  const renderProblem = (row: R, problem: P, index: number) => {
    const status = row.problemStatus[problem.id];
    const trigger = getProblemHoverProps(row, problem);
    if (scored) {
      const hasScore = status?.status === 'Scored' && status.score != null;
      const frozen = status?.status === 'PENDING';
      const score = status?.score ?? 0;
      const maximum = status?.maxScore ?? problem.score ?? 100;
      const level = getBoardScoreLevel(score, maximum);
      return <button key={problem.id} type="button" className={`external-standing-problem score${hasScore ? '' : frozen ? ' frozen' : ' empty'}`}
        style={hasScore ? { background: level.color, color: level.textColor } : undefined} {...trigger}
        aria-label={`${row.name}，${problem.id}，${hasScore ? `${formatScore(score)} / ${formatScore(maximum)} 分` : frozen ? '封榜待揭晓' : '未提交'}，查看提交记录`}>
        {mobile && (hasScore || frozen) && <span>{problem.id}</span>}
        {hasScore ? <strong>{formatScore(score)}</strong> : frozen ? '?' : problem.id}
      </button>;
    }
    const kind = status?.status === 'AC' ? status.isFirstAc ? 'first-ac' : 'ac' : status?.status === 'WA' ? 'wa' : status?.status === 'PENDING' ? 'frozen' : 'empty';
    const verdict = { 'first-ac': '首答', ac: '通过', wa: '未通过', frozen: '封榜待揭晓', empty: '未提交' }[kind];
    return <button key={problem.id} type="button" className={`external-standing-problem ${kind}`} style={badgeStyles[index]} {...trigger}
      aria-label={`${row.name}，${problem.id}，${verdict}，查看提交记录`}>
      {mobile || kind === 'empty' ? <span>{problem.id}</span> : <>
        <span className="external-standing-attempts">{status?.tryCount ?? 0}</span>
        <span className="external-standing-minute">{status?.time ?? 0}′</span>
      </>}
      {kind === 'first-ac' && <span className="external-standing-first-solve" aria-hidden="true">★</span>}
    </button>;
  };
  const renderRow = (row: R) => {
    const unofficial = row.isStar || row.rank === -1;
    const medal = !unofficial && row.medal ? row.medal.toLowerCase() : '';
    const medalName = medal === 'gold' ? '金奖' : medal === 'silver' ? '银奖' : medal === 'bronze' ? '铜奖' : '';
    const category = categories && (row.group && categories.includes(row.group) ? row.group : '未归类');
    const gradeBadge = gplt && category && <GpltGroupLabel group={category} />;
    const labels = mobile ? [
      (row.isGirl || row.group === 'girl') && (isTeam ? '女生队伍' : '女生选手'),
      unofficial && '打星', !gplt && category
    ].filter(Boolean).join(' · ') : '';
    const rankContext = awardGroupName || gpltRankGroup || category || '正式排名';
    const rankLabel = unofficial ? '打星参赛' : [`${rankContext}第 ${row.rank} 名`, medalName].filter(Boolean).join(' · ');
    const rank = <span className={`external-standing-rank ${unofficial ? 'unofficial' : medal}`} title={rankLabel}>{unofficial ? '*' : row.rank}</span>;
    const scores = scored ? <span className="external-standing-score" title={scoreLabel}>{formatScore(row.totalScore ?? 0)}</span> : <><span className="external-standing-solved" title="解题数">{row.solved ?? 0}</span><span className="external-standing-penalty" title="罚时（分钟）">{row.penalty ?? 0}</span></>;
    const cells = showProblemScores && problems.length > 0 && <div className="external-standing-problems">{problems.map((problem, index) => renderProblem(row, problem, index))}</div>;
    const members = gpltTeam && <span className="external-standing-team-members" role="group" aria-label="队伍成员" tabIndex={0}>{boardParticipantMemberNames(row) || '无'}</span>;
    return <article key={row.boardRowKey} className={`external-standing-row${row.isPinned ? ' is-pinned' : ''}${gpltTeamClass}`} aria-label={`${row.organization || ''} ${row.name}，${rankLabel}`}>
      {mobile ? <>
        {medal && <span className={`external-standing-medal ${medal}`} role="img" aria-label={medalName}>★</span>}
        <button type="button" className="external-standing-team-button" aria-haspopup="dialog" aria-label={`查看${row.name}的详情`} onClick={() => setDetailId(row.itemId)}>
          <BoardParticipantWatermark row={row} />
          <span className="external-standing-team-text">
            <span className="external-standing-team-line">
              {labels && <span className={`external-standing-group-tag${unofficial ? ' unofficial' : ''}`}>{labels}</span>}
              {gradeBadge}
              <strong>{row.name}</strong>
            </span>
            {row.organization && <small>{row.organization}</small>}
          </span>
        </button>
        <div className="external-standing-metrics">{scores}</div>
        {rank}{members}{cells}
      </> : <>
        <div className="external-standing-sidebar">
          <BoardParticipantWatermark row={row} />
          <div className="external-standing-people"><BoardParticipantMetadata row={row} isTeam={isTeam} showMembers={!gpltTeam} usesMemberAccounts={gpltTeam} /></div>
          <div className="external-standing-metrics">{rank}{!teamTotalColumn && scores}</div>
        </div>
        <div className="external-standing-content">
          <div className="external-standing-info">
            <BoardParticipantOrganization row={row} isTeam={isTeam} />
            <BoardParticipantTeam row={row} isTeam={isTeam} watermark={false} compact />
            {gradeBadge || (category && <span className="external-standing-category">{category}</span>)}
          </div>
          {members}
          {cells}
        </div>
        {teamTotalColumn && <div className="external-standing-team-total">{scores}</div>}
      </>}
    </article>;
  };
  const renderHeader = (ref?: Ref<HTMLDivElement>) => <div ref={ref} className={`external-standing-head${gpltTeamClass}`}>
    {mobile ? <><span>名次</span><span>{isTeam ? '队伍' : '选手'}</span><span>{scored ? scoreLabel : '过题 / 罚时'}</span></> : <>
      <div className="external-standing-head-metrics"><span>排名<small>Rank</small></span>{!teamTotalColumn && (scored ? <span>总分<small>Score</small></span> : <><span>题数<small>Solved</small></span><span>罚时<small>Penalty</small></span></>)}</div>
      {teamTotalColumn && <span className="external-standing-team-total">{scoreLabel}<small>Score</small></span>}
      {showProblemScores && <div className="external-standing-problems">{problems.map(problem => <Tooltip key={problem.id} title={scored ? `${problem.id}. ${problem.name} · 满分 ${formatScore(problem.score ?? 100)}${isTeam ? ' 分/人，格子显示全队成员得分之和' : ' 分'}` : `${problem.id}. ${problem.name} · ${problem.accepted} accepted / ${problem.submitted} submitted`}>
        <span className="external-standing-problem-heading"><strong>{problem.id}</strong><small>{scored ? `${formatScore(problem.score ?? 100)}${isTeam ? '分/人' : '分'}` : `${problem.accepted}/${problem.submitted}`}</small></span>
      </Tooltip>)}</div>}
    </>}
    </div>;
  return <><section ref={sectionRef} className="external-standings" style={style} aria-label="比赛榜单">
    {renderHeader(headerRef)}
    <div className="external-standing-rows">
      {pinnedRows.map(renderRow)}
      {pinnedRows.length > 0 && <div className="external-standing-pin-divider" role="separator" aria-label="筛选置顶结果"><PushpinFilled /><strong>筛选置顶结果</strong><small>Pinned Filtered Rows</small><span /></div>}
      {rankedRows.map(renderRow)}
      {!rows.length && <Empty description="暂无符合条件的参赛者" />}
    </div>
    {showProblemScores && (mobile ? <details className="external-standing-mobile-summary">
      <summary>题目统计</summary>
      <table><thead><tr><th scope="col">题号</th>{stats.map(stat => <th scope="col" key={stat.key}>{stat.label}</th>)}</tr></thead>
        <tbody>{problems.map(problem => <tr key={problem.id}><th scope="row" title={problem.name}>{problem.id}</th>{stats.map(stat => <td key={stat.key}>{statValue(problem, stat.key)}</td>)}</tr>)}</tbody>
      </table>
    </details> : <div className="external-standing-summary" aria-label="题目统计">
      {stats.map(stat => <div className="external-standing-summary-row" key={stat.key}>
        <span className="external-standing-summary-label">{stat.label}<small>{stat.english}</small></span>
        <div className="external-standing-problems">{problems.map(problem =>
          <span key={problem.id} title={stat.key === 'accepted' && problem.submitted ? `${(problem.accepted / problem.submitted * 100).toFixed(1)}%` : undefined}>{statValue(problem, stat.key)}</span>
        )}</div>
      </div>)}
    </div>)}
  </section>
  {detailRow && <Modal open centered title={detailRow.name} footer={null} width={420} rootClassName="external-board-modal external-standing-detail-modal" onCancel={() => setDetailId(undefined)}>
    <BoardParticipantDetails row={detailRow} isTeam={isTeam} usesMemberAccounts={gpltTeam} />
  </Modal>}
  {floating && createPortal(<div className="external-standing-sticky-holder" aria-hidden="true" style={{ ...style, left: floating.left, top: floating.top, width: floating.width, height: floating.height }}>
    <div style={{ width: floating.naturalWidth, transform: `scale(${floating.scale})`, transformOrigin: 'top left' }}>{renderHeader()}</div>
  </div>, document.body)}</>;
}
