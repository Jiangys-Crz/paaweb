'use client';

import { useState } from 'react';
import { Popover } from 'antd';
import { TeamOutlined, UserOutlined } from '@ant-design/icons';
import type { RankItem } from '@/types/leaderboard';
import './BoardParticipantIdentity.css';
import { formatAdvisor } from '@/utils/advisorNames';

export type BoardParticipant = Pick<RankItem, 'itemId' | 'contestAccount' | 'teamContestAccount' | 'rank' | 'name' | 'organization' | 'organizationLogo' | 'members' | 'memberInfos' | 'advisor' | 'coach' | 'englishName' | 'isStar' | 'isGirl' | 'group'>;
type Participant = BoardParticipant;
type Props = { row: Participant; isTeam: boolean; usesMemberAccounts?: boolean };
const isUnofficial = (row: Pick<Participant, 'isStar' | 'rank' | 'group'>) => row.isStar || row.group === 'star' || row.rank === -1;
export const boardParticipantMemberNames = (row: Participant) => row.memberInfos?.map(member => member.name).filter(Boolean).join('、') || row.members?.replace(/[,，]\s*/g, '、') || '';
const coachName = (row: Participant) => formatAdvisor(row.coach || row.advisor, '无');
export function boardContestAccount(row: Pick<RankItem, 'contestAccount' | 'teamContestAccount'>, isTeam: boolean, usesMemberAccounts = false) {
  const account = row.contestAccount === undefined && isTeam ? row.teamContestAccount : row.contestAccount;
  return account?.trim() || (usesMemberAccounts ? '按队员账号参赛' : '—');
}

export function BoardParticipantMarkers({ row }: { row: Pick<Participant, 'isStar' | 'isGirl' | 'rank' | 'group'> }) {
  return <>{(row.isGirl || row.group === 'girl') && <span className="board-participant-marker" role="img" aria-label="女生队伍">👧</span>}{isUnofficial(row) && <span className="board-participant-marker" role="img" aria-label="打星参赛">⭐</span>}</>;
}

export function BoardParticipantDetails({ row, isTeam, usesMemberAccounts }: Props) {
  const unofficial = isUnofficial(row);
  const fields = [
    ['学校/组织', 'School / Org', row.organization || '—'],
    [isTeam ? '参赛队伍编号' : '参赛者编号', 'Contest account', boardContestAccount(row, isTeam, usesMemberAccounts)],
    [isTeam ? '队名' : '姓名', isTeam ? 'Team name' : 'Name', row.name],
    ['指导老师', 'Coach', coachName(row)],
    [isTeam ? '队伍成员' : '选手', isTeam ? 'Members' : 'Participant', boardParticipantMemberNames(row) || (isTeam ? '无' : row.name)],
  ];
  return <section className="board-participant-details" aria-label={isTeam ? '队伍详情' : '参赛者详情'}>
    <header><strong>{isTeam ? '队伍信息' : '选手信息'} <small>{isTeam ? 'Team details' : 'Participant details'}</small></strong><span className={`board-participant-kind${unofficial ? ' unofficial' : ''}`}>{unofficial ? '⭐ 打星' : '◆ 正式'}{row.isGirl ? ' · 👧 女生' : ''}</span></header>
    <dl>{fields.map(([label, english, value]) => <div key={english}><dt>{label}<small>{english}</small></dt><dd>{value}</dd></div>)}</dl>
  </section>;
}

export function BoardParticipantOrganization({ row, watermark = false }: Props & { watermark?: boolean }) {
  return <div className="board-participant-organization">{watermark && <BoardParticipantWatermark row={row} />}<span className="board-participant-name" title={row.organization}>{row.organization || '—'}</span></div>;
}

export function BoardParticipantWatermark({ row }: { row: Pick<Participant, 'organizationLogo'> }) {
  const [failedLogo, setFailedLogo] = useState<string>();
  return row.organizationLogo && failedLogo !== row.organizationLogo ? <img className="board-participant-watermark" src={row.organizationLogo} alt="" aria-hidden="true" loading="lazy" decoding="async" onError={() => setFailedLogo(row.organizationLogo)} /> : null;
}

export function BoardParticipantMetadata({ row, isTeam, showMembers = true, usesMemberAccounts }: Props & { showMembers?: boolean }) {
  const members = showMembers && (boardParticipantMemberNames(row) || (isTeam ? '无' : row.name));
  return <Popover trigger={['hover', 'focus']} placement="topLeft" arrow={false} content={<BoardParticipantDetails row={row} isTeam={isTeam} usesMemberAccounts={usesMemberAccounts} />} mouseEnterDelay={.15}>
    <button type="button" className="board-participant-details-trigger" aria-label={`查看${row.name}的${isTeam ? '队伍' : '参赛者'}详情`}>
      <span className="board-participant-meta" aria-label={`指导老师：${coachName(row)}`}><UserOutlined aria-hidden /><span>{coachName(row)}</span></span>
      {showMembers && <span className="board-participant-meta" aria-label={`${isTeam ? '队伍成员' : '选手'}：${members}`}><TeamOutlined aria-hidden /><span>{members}</span></span>}
    </button>
  </Popover>;
}

export function BoardParticipantTeam({ row, isTeam, watermark = true, compact = false }: Props & { watermark?: boolean; compact?: boolean }) {
  return <div className="board-participant-identity">
    {watermark && <BoardParticipantWatermark row={row} />}
    <div className="board-participant-foreground">
      <div className="board-participant-heading"><span className="board-participant-name board-participant-team-name" title={row.name}>{row.name}</span><BoardParticipantMarkers row={row} /></div>
      {!compact && <BoardParticipantMetadata row={row} isTeam={isTeam} />}
    </div>
  </div>;
}
