"use client";

/* eslint-disable react-hooks/set-state-in-effect */

import React, { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  ConfigProvider,
  Descriptions,
  Dropdown,
  Empty,
  Input,
  Modal,
  Radio,
  Row,
  Select,
  Slider,
  Spin,
  Statistic,
  Table,
  Tabs,
  Tag,
  Tooltip,
  Typography,
  message
} from 'antd';
import enUS from 'antd/locale/en_US';
import zhCN from 'antd/locale/zh_CN';
import type { ColumnsType } from 'antd/es/table';
import {
  ArrowLeftOutlined,
  CheckCircleOutlined,
  ClockCircleOutlined,
  CloseCircleOutlined,
  ExclamationCircleOutlined,
  BankOutlined,
  ExportOutlined,
  FilterOutlined,
  DownOutlined,
  DownloadOutlined,
  FileExcelOutlined,
  FilePdfOutlined,
  LinkOutlined,
  NumberOutlined,
  MoreOutlined,
  PlayCircleOutlined,
  SearchOutlined,
  SolutionOutlined,
  SyncOutlined,
  TeamOutlined
} from '@ant-design/icons';
import axios from 'axios';
import { boardTimeMs, formatBoardTime } from '@/app/utils/boardClock';
import { useBoardClockReading, useBoardClockSample } from '@/app/utils/useBoardClock';
import dynamic from 'next/dynamic';
import { useParams, useRouter } from 'next/navigation';
import { exportBoardPdf } from '@/app/utils/exportBoardPdf';
import { useBoardModalScrollLock } from '@/app/utils/useBoardModalScrollLock';
import type { BoardAwardGroup, SubmissionVO } from '@/types/leaderboard';
import SubmissionCodeBlock from '@/app/components/SubmissionCodeBlock';
import { BOARD_RESULT_COLORS } from '@/app/utils/boardResultColors';
import { BOARD_SCORE_LEVELS as GPLT_SCORE_LEVELS } from '@/app/utils/boardScoreColors';
import { formatTwoDecimalSubmissionScore, usesTwoDecimalScores } from '@/app/utils/boardScoreFormatting';
import { boardPracticeHref } from '@/app/utils/boardPracticeUrl';
import { formatBoardTitle } from '@/app/utils/boardTitles';
import ExternalBoardStandings, { GpltGroupLabel } from '@/app/components/ExternalBoardStandings';
import BoardParticipantCard from '@/app/components/BoardParticipantCard';
import { useBoardProblemHover } from '@/app/components/BoardProblemHover';
import { BoardParticipantMarkers, boardContestAccount } from '@/app/components/BoardParticipantIdentity';
import { getBoardProgressStatus, hasBoardFreezeWindow, readBoardUnfreezeState, resolveBoardUnfreezeState } from '@/app/utils/boardProgress';
import { boardParticipantsAtInstitutions, buildBoardDisplayRows, compareBoardRank, formatBoardSubmissionActivity, matchesBoardParticipantSearch, matchesBoardParticipantType, withAwardGroupStanding, type BoardParticipantFilter } from '@/app/utils/boardParticipants';
import { desktopModalStyle, useBoardDesktopLayout, useViewportSize } from '@/app/utils/useBoardDesktopLayout';
import './mobile.css';

const ReactECharts = dynamic(() => import('echarts-for-react'), {
  ssr: false,
  loading: () => <div style={{ height: 400, display: 'grid', placeItems: 'center' }}><Spin /></div>
});
const BoardResolver = dynamic(() => import('@/app/components/BoardResolver'), {
  ssr: false,
  loading: () => <Spin fullscreen />
});

const { Option } = Select;
const { Title } = Typography;

const BOARD_COLORS = {
  ...BOARD_RESULT_COLORS,
  gold: '#e4b011', silver: '#b6c1d1', bronze: '#b9783c'
};

const SCORED_CATEGORIES = {
  GPLT: ['星芒初绽', '长风破浪', '凌霄问鼎'],
  LANQIAO: ['C/C++程序设计', 'Python程序设计', 'Java软件开发']
};

interface BoardProblem {
  id: string;
  name: string;
  color?: string | null;
  score: number;
  accepted: number;
  submitted: number;
  attempted: number;
  firstSolved: number;
  lastSolved: number;
  avgScore?: number;
  maxScore?: number;
  minScore?: number;
}

interface ProblemStatus {
  status: 'AC' | 'WA' | 'PENDING' | 'NONE' | 'Scored';
  score?: number;
  maxScore?: number;
  time?: number;
  tryCount?: number;
  isFirstAc?: boolean;
}

interface MemberInfo {
  name: string;
  numberId: string;
}

interface RankItem {
  submitted?: boolean;
  rank: number;
  itemId: number;
  contestAccount?: string | null;
  teamContestAccount?: string | null;
  name: string;
  members?: string;
  memberInfos?: MemberInfo[];
  avatar?: string;
  organization?: string;
  organizationLogo?: string;
  advisor?: string;
  coach?: string;
  englishName?: string;
  isStar?: boolean;
  isGirl?: boolean;
  medal?: 'Gold' | 'Silver' | 'Bronze';
  group?: string;
  solved?: number;
  penalty?: number;
  totalScore?: number;
  problemStatus: Record<string, ProblemStatus>;
}

interface BoardVO {
  boardId: number;
  eventId: number | null;
  title: string;
  sessionName?: string;
  overallGroupName?: string;
  practiceUrl?: string | null;
  type: 'XCPC' | 'GPLT' | 'LANQIAO';
  scorePrecision?: number | null;
  status: 'PENDING' | 'RUNNING' | 'FROZEN' | 'ENDED';
  isTeam?: number;
  unfrozen?: boolean;
  isUnfrozen?: boolean;
  resolverEnabled?: boolean;
  startTime: string;
  endTime: string;
  freezeTime?: string;
  problems: BoardProblem[];
  rows: RankItem[];
  awardGroups?: BoardAwardGroup[];
  exportGroupAwards?: Record<number, Record<number, string[]>>;
  exportScoredGroups?: Record<string, BoardAwardGroup['standings']>;
}

interface ParticipantSearchOption {
  value: number;
  label: string;
  participant: RankItem;
}

interface BoardStats {
  totalSubmissions: number;
  problemCount: number;
  participantCount: number;
  organizationCount: number;
  submissionChart: { problemId: string; acCount: number; waCount: number }[];
  problemPassChart: { problemId: string; passCount: number }[];
  teamPassChart: { solvedCount: number; teamCount: number }[];
}

function useDebounce<T>(value: T, delay: number): T {
  const [debouncedValue, setDebouncedValue] = useState(value);
  useEffect(() => {
    const handler = window.setTimeout(() => setDebouncedValue(value), delay);
    return () => window.clearTimeout(handler);
  }, [value, delay]);
  return debouncedValue;
}

const CustomTableStyles = () => (
  <style>{`
    .board-page-fit-viewport.external-board-centered { width:80%; margin-inline:auto; }
    @media (max-width:767px), (pointer:coarse) { .board-page-fit-viewport.external-board-centered { width:100%; } }
    .rank-container, .rank-fit-inner, .rank-fit-slot { transition:none !important; animation:none !important; }
    .rank-container { display: flow-root; min-width: 0; max-width: 100%; color: #111827; font-family: 'Times New Roman', 'Microsoft YaHei', sans-serif !important; }
    .rank-table, .rank-table .ant-table { font-family: Menlo, Monaco, 'Microsoft YaHei', monospace; font-size: 12px; color: #111827; }
    .rank-table .ant-table-tbody > tr { height: 60px; background-color: #ffffff; }
    .rank-table .ant-table-tbody > tr:nth-child(even) { background-color: #eff5fa; }
    .rank-table .ant-table-tbody > tr:hover { background-color: #dbeafe; }
    .rank-table .ant-table-tbody > tr.rank-row-pinned { background-color: transparent; }
    .rank-table .ant-table-tbody > tr.rank-row-pinned:last-of-type > td,
    .rank-table .ant-table-tbody > tr.rank-row-pinned:has(+ tr:not(.rank-row-pinned)) > td { border-bottom: 1px solid #d1d5db !important; }
    .rank-table .ant-table-tbody > tr > td { font-weight: 400; }
    .rank-table .rank-number { display: inline-flex; align-items: center; min-width: 0; height: auto; border-radius: 0; background: transparent; color: inherit; font-family: 'Times New Roman', 'Microsoft YaHei', serif; font-size: 16px; font-weight: 700; }
    .rank-table .rank-solved, .rank-table .rank-score { color: #1f2937; font-size: 16px; font-weight: 700; }
    .rank-table .rank-penalty { color: #4b5563; font-size: 14px; font-weight: 600; }
    .rank-table .rank-institution { color: #111827; font-size: 12px; }
    .rank-container .main-symbol { font-size: 18px; font-weight: 700; line-height: 1; margin-bottom: 2px; }
    .rank-container .frozen-symbol { font-size: 16px; font-weight: 700; line-height: 1; margin-bottom: 2px; }
    .rank-container .sub-info { font-size: 11px; font-weight: 400; line-height: 1.25; opacity: 0.8; white-space: nowrap; }
    .rank-page-progress { position: relative; margin-top: 8px; --progress-color: ${BOARD_RESULT_COLORS.ac}; }
    .rank-page-progress[data-status="FROZEN"] { --progress-color: ${BOARD_RESULT_COLORS.frozen}; }
    .rank-page-progress[data-status="ENDED"] { --progress-color: #3b82f6; }
    .rank-page-progress[data-freeze="false"] { --progress-color: ${BOARD_RESULT_COLORS.ac}; }
    .rank-page-progress .contest-slider { height: 20px; margin: 0; padding: 0; }
    .rank-page-progress .contest-slider .ant-slider-rail { height: 20px; background: #f3f4f6; border-radius: 999px; border: 1px solid #e5e7eb; }
    .rank-page-progress .contest-slider .ant-slider-track { height: 20px; background: var(--progress-color); border-radius: 999px; }
    .rank-page-progress[data-status="PENDING"] .ant-slider-rail { background: #ffffff; }
    .rank-page-progress[data-status="PENDING"] .ant-slider-track, .rank-page-progress[data-status="PENDING"] .ant-slider-handle { display: none; }
    .rank-page-progress .contest-slider .ant-slider-handle { inset-block-start: 3px; width: 14px; height: 14px; margin-top: 0; opacity: 1; z-index: 3; }
    .rank-page-progress .contest-slider .ant-slider-handle::before { inset: -12px; width: 38px; height: 38px; }
    .rank-page-progress .contest-slider .ant-slider-handle::after { inset: 0; width: 14px; height: 14px; box-sizing: border-box; border: 1px solid #ffffff59; background: color-mix(in srgb, var(--progress-color) 88%, #000000); box-shadow: none; outline: none; transition: box-shadow .15s ease; }
    .rank-page-progress .contest-slider .ant-slider-handle:hover::after,
    .rank-page-progress .contest-slider .ant-slider-handle:focus-visible::after,
    .rank-page-progress .contest-slider .ant-slider-handle:active::after { inset: 0; width: 14px; height: 14px; box-shadow: 0 0 0 2px color-mix(in srgb, var(--progress-color) 20%, transparent); outline: none; }
    .rank-page-progress-caption { position: absolute; left: 14px; top: 50%; transform: translateY(-50%); pointer-events: none; color: #6b7280; font-family: Arial, 'Microsoft YaHei', sans-serif; font-size: 13px; font-weight: 700; }
    .freeze-mark { position: absolute; top: 0; height: 20px; width: 2px; background-color: #f59e0b; z-index: 2; }
    .rank-table.ant-table-bordered > .ant-table-container { border: none !important; }
    .rank-table.ant-table-bordered > .ant-table-container > .ant-table-header > table,
    .rank-table.ant-table-bordered > .ant-table-container > .ant-table-body > table { border: none !important; }
    .rank-table .ant-table-thead > tr > th {
      background-color: #ffffff !important;
      color: #374151 !important;
      text-align: center !important;
      height: 60px;
      font-family: 'Times New Roman', 'Microsoft YaHei', serif;
      font-size: 16px;
      font-weight: 700;
      padding: 4px 1px !important;
      border: none !important;
      border-bottom: 2px solid #9ca3af !important;
    }
    /* Ordinary cells share the row background; verdict and medal cells override it below. */
    .rank-table .ant-table-tbody > tr > td {
      background-color: transparent !important;
      padding: 4px 1px !important;
      border: none !important;
    }
    .rank-table .ant-table-tbody > tr > td.rank-medal-gold { background-color: ${BOARD_COLORS.gold} !important; color: #422006; }
    .rank-table .ant-table-tbody > tr > td.rank-medal-silver { background-color: ${BOARD_COLORS.silver} !important; color: #020617; }
    .rank-table .ant-table-tbody > tr > td.rank-medal-bronze { background-color: ${BOARD_COLORS.bronze} !important; color: #ffffff; }
    .rank-table .ant-table-tbody > tr > td[class*="rank-medal-"] { box-shadow: inset 0 -2px 0 #ffffff; }
    .rank-fit-viewport {
      max-width: 100%;
      overflow: clip;
    }
    .rank-fit-inner {
      display: flow-root;
    }
    .rank-fit-slot {
      overflow: visible;
    }
    .rank-table .ant-table,
    .rank-table .ant-table-container,
    .rank-table .ant-table-content {
      overflow: visible !important;
    }
    .rank-table table {
      width: max-content !important;
      min-width: 100%;
      table-layout: auto !important;
    }
    .rank-table .ant-table-cell,
    .rank-table .ant-table-cell * {
      white-space: nowrap;
      overflow-wrap: normal;
      word-break: normal;
    }
    .rank-entry {
      display: flex;
      align-items: center;
      gap: 8px;
    }
    .rank-entry-text {
      min-width: 0;
      display: flex;
      flex-direction: column;
      align-items: flex-start;
      gap: 2px;
      line-height: 1.25;
    }
    .rank-entry-title {
      color: #1e3a8a;
      display: flex;
      align-items: center;
      gap: 4px;
      flex-wrap: nowrap;
      flex-shrink: 0;
      font-weight: 700;
      white-space: nowrap;
    }
    .rank-entry-members {
      color: #111827;
      font-size: 12px !important;
      font-weight: 400 !important;
      line-height: 1.25;
      margin-top: 0;
      flex-shrink: 0;
      white-space: nowrap;
    }
    .rank-table .ant-table-tbody > tr > td.cell-problem-empty { background-color: transparent !important; }
    .rank-table .ant-table-tbody > tr > td.cell-problem-ac { background-color: ${BOARD_COLORS.ac} !important; }
    .rank-table .ant-table-tbody > tr > td.cell-problem-first-ac { background-color: ${BOARD_COLORS.firstAc} !important; }
    .rank-table .ant-table-tbody > tr > td.cell-problem-wa { background-color: ${BOARD_COLORS.wa} !important; }
    .rank-table .ant-table-tbody > tr > td.cell-problem-frozen { background-color: ${BOARD_COLORS.frozen} !important; color:#ffffff !important; }
    .rank-table .ant-table-tbody > tr > td.cell-gplt-level-1 { background-color: #ffccc7 !important; }
    .rank-table .ant-table-tbody > tr > td.cell-gplt-level-2 { background-color: #bae7ff !important; }
    .rank-table .ant-table-tbody > tr > td.cell-gplt-level-3 { background-color: #d9f7be !important; }
    .rank-table .ant-table-tbody > tr > td.cell-gplt-level-4 { background-color: #52c41a !important; color: #fff !important; }
    .rank-table .ant-table-tbody > tr > td:is(.cell-problem-ac, .cell-problem-first-ac, .cell-problem-wa, .cell-gplt-level-4) { color: #ffffff !important; }
    .rank-table .problem-cell-content { display: flex; flex-direction: column; gap: 4px; align-items: center; justify-content: center; min-height: 56px; color: inherit; font-weight: 700; }
    .rank-table .ant-table-cell.problem-col { padding: 2px !important; border: 1px solid #ffffff !important; }
    .rank-table .ant-table-summary { background-color: transparent !important; }
    .rank-table .ant-table-summary .ant-table-cell {
      text-align: center !important;
      padding: 6px 2px !important;
      border-radius: 0;
      border-right: 2px solid #ffffff !important;
      border-bottom: 2px solid #ffffff !important;
    }
    .rank-table .ant-table-summary .ant-table-cell:first-child { border-left: 2px solid #ffffff !important; }
    .rank-table .ant-table-summary .ant-table-cell:last-child { border-right: 2px solid #ffffff !important; }
    .summary-bg-dark { background-color: #dbeafe !important; }
    .summary-bg-light { background-color: #eff5fa !important; }
    .summary-empty-cell { background-color: transparent !important; border: none !important; }
    .rank-table .problem-history-cell { cursor: help; }
    .rank-table .problem-history-cell:focus-visible { outline: 2px solid #1d4ed8; outline-offset: -2px; }
    .rank-page-header { margin: 12px 24px; padding: 12px 20px; background: #ffffff; border: 1px solid #f3f4f6; border-radius: 4px; box-shadow: 0 1px 3px rgba(0,0,0,0.1); }
    .rank-page-heading { display: block; }
    .rank-page-title { min-width: 0; text-align: center; }
    .rank-page-title h3 { color: #111827; font-family: 'Times New Roman', 'Microsoft YaHei', serif; font-size: 26px; font-weight: 700; line-height: 1.2; white-space: nowrap; margin: 0 0 6px !important; }
    .rank-page-meta { display: flex; flex-wrap: nowrap; justify-content: center; gap: 8px 16px; color: #6b7280; font-family: Arial, 'Microsoft YaHei', sans-serif; font-size: 14px; }
    .rank-page-meta-id { color: #374151; font-family: Menlo, Monaco, monospace; }
    .rank-page-meta-type { color: #1d4ed8; font-weight: 700; }
    .rank-page-meta-status { color: #dc2626; font-weight: 700; }
    .rank-page-timeline { margin-top: 12px; }
    .rank-page-timeline-bottom { display: flex; flex-wrap: nowrap; align-items: center; justify-content: space-between; gap: 10px 20px; margin-top: 8px; }
    .rank-page-time-progress { margin-right: auto; display: flex; align-items: center; gap: 12px; font-family: Menlo, Monaco, monospace; font-size: 16px; white-space: nowrap; color: #15803d; }
    .rank-page-time-progress[data-replay="true"] { color: #b45309; }
    .rank-page-time-progress-total { color: #9ca3af; }
    .rank-page-legend { display: flex; flex-wrap: nowrap; justify-content: flex-end; align-items: center; gap: 12px 24px; font-size: 12px; }
    .rank-page-times { display: flex; justify-content: space-between; flex-wrap: nowrap; gap: 4px 16px; font-size: 16px; font-weight: 700; color: #555; margin-bottom: 4px; }
    .rank-page-content { margin: 24px; padding: 24px; min-width: 0; background: #ffffff; border: 1px solid #f3f4f6; border-radius: 4px; box-shadow: 0 1px 3px rgba(0,0,0,0.1); }
    .rank-page-back { margin-bottom: 2px; }
    .rank-page-filters, .board-submission-filters { display: flex; align-items: center; flex-wrap: nowrap; gap: 8px; overflow-x: auto; scrollbar-width: thin; }
    .rank-page-filters { padding-block: 2px 12px; border-bottom: 1px solid #f0f0f0; }
    .board-submission-filters { padding-block: 2px 12px; margin-bottom: 12px; }
    .rank-page-filters .ant-radio-group { display: inline-flex; white-space: nowrap; }
    .rank-page-filters > .ant-select { flex-shrink: 1; min-width: 93px; }
    .rank-page-filters > .ant-select-multiple { min-width: 134px; }
    .rank-page-filters .ant-radio-button-wrapper { padding-inline: 10px; }
    .rank-page-filters > * { max-width: 100%; }
    .rank-overall-group { font-weight: 600; max-width: 180px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .rank-participant-search { flex: 1 1 220px; min-width: 0; }
    .rank-participant-option { display: flex; flex-direction: column; gap: 2px; line-height: 1.4; }
    .rank-participant-option-meta { color: #6b7280; font-size: 12px; }
    .rank-container .main-content-box {
      width: 100%;
      margin: 0;
      background: transparent;
    }
  `}</style>
);

const formatDuration = (seconds: number) => {
  if (seconds < 0) return '-';
  const h = Math.floor(seconds / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  const s = seconds % 60;
  return `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
};

const renderParticipantName = (name: string, record: RankItem) => (
  <>
    <span>{name}</span>
    <BoardParticipantMarkers row={record} />
  </>
);

const formatSubmissionParticipant = (record: SubmissionVO, isPersonal: boolean) => {
  return (isPersonal ? record.userName : record.teamName) || '-';
};

const getTwoDecimalSubmissionScore = (record: SubmissionVO, board: BoardVO) => {
  const maximum = board.problems.find(problem => problem.id === record.displayId)?.score;
  return formatTwoDecimalSubmissionScore(record, maximum);
};

const SUBMISSION_VERDICTS: Record<string, { text: string; color: string; icon: React.ReactNode }> = {
  ACCEPTED: { text: 'Accepted', color: BOARD_RESULT_COLORS.ac, icon: <CheckCircleOutlined /> },
  WRONG_ANSWER: { text: 'Wrong Answer', color: BOARD_RESULT_COLORS.wa, icon: <CloseCircleOutlined /> },
  TIME_LIMIT_EXCEEDED: { text: 'Time Limit Exceeded', color: '#ea580c', icon: <ClockCircleOutlined /> },
  MEMORY_LIMIT_EXCEEDED: { text: 'Memory Limit Exceeded', color: '#ea580c', icon: <ExclamationCircleOutlined /> },
  OUTPUT_LIMIT_EXCEEDED: { text: 'Output Limit Exceeded', color: '#ea580c', icon: <ExclamationCircleOutlined /> },
  RUNTIME_ERROR: { text: 'Runtime Error', color: '#9333ea', icon: <ExclamationCircleOutlined /> },
  COMPILE_ERROR: { text: 'Compile Error', color: '#ca8a04', icon: <ExclamationCircleOutlined /> },
  PRESENTATION_ERROR: { text: 'Presentation Error', color: '#f97316', icon: <ExclamationCircleOutlined /> },
  SYSTEM_ERROR: { text: 'System Error', color: '#111827', icon: <ExclamationCircleOutlined /> },
  CANCELLED: { text: 'Cancelled', color: '#6b7280', icon: <CloseCircleOutlined /> },
  IGNORED: { text: 'Ignored', color: '#6b7280', icon: <ExclamationCircleOutlined /> },
  HACKED: { text: 'Hacked', color: '#dc2626', icon: <CloseCircleOutlined /> },
  HACK_SUCCESSFUL: { text: 'Hack Successful', color: '#16a34a', icon: <CheckCircleOutlined /> },
  HACK_UNSUCCESSFUL: { text: 'Hack Unsuccessful', color: '#dc2626', icon: <CloseCircleOutlined /> },
  FETCHED: { text: 'Fetched', color: '#2563eb', icon: <SyncOutlined spin /> },
  FROZEN: { text: 'Frozen', color: BOARD_RESULT_COLORS.frozen, icon: <span aria-hidden="true">❄</span> },
  PENDING: { text: 'Pending', color: '#6b7280', icon: <SyncOutlined spin /> },
  JUDGING: { text: 'Judging', color: '#2563eb', icon: <SyncOutlined spin /> },
  COMPILING: { text: 'Compiling', color: '#2563eb', icon: <SyncOutlined spin /> }
};

const renderStatusTag = (status: string) => {
  // The public board API uses uppercase PENDING for hidden frozen results.
  const normalized = status === 'PENDING' ? 'FROZEN' : status.trim().toUpperCase().replace(/[ -]+/g, '_');
  const aliases: Record<string, string> = {
    AC: 'ACCEPTED', CORRECT: 'ACCEPTED', WA: 'WRONG_ANSWER',
    TLE: 'TIME_LIMIT_EXCEEDED', TIME_EXCEEDED: 'TIME_LIMIT_EXCEEDED', TIME_LIMIT_EXCEED: 'TIME_LIMIT_EXCEEDED',
    MLE: 'MEMORY_LIMIT_EXCEEDED', MEMORY_EXCEEDED: 'MEMORY_LIMIT_EXCEEDED',
    OLE: 'OUTPUT_LIMIT_EXCEEDED', OUTPUT_EXCEEDED: 'OUTPUT_LIMIT_EXCEEDED',
    RE: 'RUNTIME_ERROR', CE: 'COMPILE_ERROR', COMPILATION_ERROR: 'COMPILE_ERROR',
    PE: 'PRESENTATION_ERROR', FE: 'PRESENTATION_ERROR', FORMAT_ERROR: 'PRESENTATION_ERROR',
    SE: 'SYSTEM_ERROR', UNKNOWN_ERROR: 'SYSTEM_ERROR',
    CANCELED: 'CANCELLED', IGN: 'IGNORED', HK: 'HACKED',
    WAITING: 'PENDING', RUNNING: 'JUDGING'
  };
  const verdict = SUBMISSION_VERDICTS[aliases[normalized] || normalized];
  return <span className="board-submission-verdict" style={{ color: verdict?.color || '#9ca3af' }}>{verdict?.icon}<span>{verdict?.text || status}</span></span>;
};

export default function BoardDetailPage() {
  const { id } = useParams<{ id: string }>();
  return <BoardDetail key={id} id={id} />;
}

function BoardDetail({ id }: { id: string }) {
  const router = useRouter();

  useLayoutEffect(() => {
    document.documentElement.classList.add('external-board-page');
    document.body.classList.add('external-board-page');
    return () => {
      document.documentElement.classList.remove('external-board-page');
      document.body.classList.remove('external-board-page');
    };
  }, []);

  const [loading, setLoading] = useState(false);
  const [board, setBoard] = useState<BoardVO | null>(null);
  const [submissions, setSubmissions] = useState<SubmissionVO[]>([]);
  const [subTotal, setSubTotal] = useState(0);
  const [subPage, setSubPage] = useState(1);
  const [stats, setStats] = useState<BoardStats | null>(null);
  const [statsLoading, setStatsLoading] = useState(false);
  const [displayTime, setDisplayTime] = useState(0);
  const [isLiveMode, setIsLiveMode] = useState(true);
  const [historyTimePoint, setHistoryTimePoint] = useState<number>();
  const [activeTab, setActiveTab] = useState('rank');
  const [filtersOpen, setFiltersOpen] = useState(false);
  const [resolverOpen, setResolverOpen] = useState(false);
  const wasResolverOpen = useRef(false);
  const closingResolverRef = useRef(false);
  const closeResolver = useCallback(async () => {
    if (closingResolverRef.current) return;
    closingResolverRef.current = true;
    try {
      if (document.fullscreenElement) await document.exitFullscreen();
      // Keep the resolver covering the board while responsive layouts settle.
      if (!document.hidden) await new Promise<void>(resolve => {
        const timer = window.setTimeout(resolve, 200);
        requestAnimationFrame(() => requestAnimationFrame(() => {
          window.clearTimeout(timer);
          resolve();
        }));
      });
      setResolverOpen(false);
    } catch {
      setResolverOpen(false);
    } finally {
      closingResolverRef.current = false;
    }
  }, []);
  const [filterType, setFilterType] = useState<BoardParticipantFilter>('all');
  const [searchText, setSearchText] = useState('');
  const [searchOpen, setSearchOpen] = useState(false);
  const [selectedParticipantIds, setSelectedParticipantIds] = useState<number[]>([]);
  const [selectedInstitutions, setSelectedInstitutions] = useState<string[]>([]);
  const [gpltGroup, setGpltGroup] = useState<string>('all');
  const [gpltScope, setGpltScope] = useState<'team' | 'personal'>('team');
  const [awardGroupId, setAwardGroupId] = useState<number | 'overall'>('overall');
  const isPersonalBoard = board?.isTeam !== 1 || (board?.type === 'GPLT' && gpltScope === 'personal');
  const participantLabel = isPersonalBoard ? 'Person' : 'Team';

  const [subProblemId, setSubProblemId] = useState<string | undefined>(undefined);
  const [subStatus, setSubStatus] = useState<string | undefined>(undefined);
  const [subKeyword, setSubKeyword] = useState('');
  const boardRequest = useRef<AbortController | null>(null);
  const submissionsRequest = useRef<AbortController | null>(null);
  const submissionsViewRef = useRef<HTMLDivElement>(null);
  useEffect(() => () => submissionsRequest.current?.abort(), []);
  useEffect(() => () => boardRequest.current?.abort(), []);
  const [codeModalOpen, setCodeModalOpen] = useState(false);
  const [codeContent, setCodeContent] = useState('');
  const [codeLanguage, setCodeLanguage] = useState('');
  const [codeLoading, setCodeLoading] = useState(false);
  const [codeError, setCodeError] = useState('');
  const submissionCodeRequest = useRef<AbortController | null>(null);
  const [currentSubmission, setCurrentSubmission] = useState<SubmissionVO | null>(null);
  const [reaction, setReaction] = useState<SubmissionVO | null>(null);
  const [reactionError, setReactionError] = useState(false);
  const playReaction = useCallback((record: SubmissionVO) => {
    setReactionError(false);
    setReaction(record);
  }, []);
  useEffect(() => {
    setCodeModalOpen(false);
    setReaction(null);
    return () => submissionCodeRequest.current?.abort();
  }, [id]);
  const [exportLoading, setExportLoading] = useState(false);
  const [pdfExporting, setPdfExporting] = useState(false);
  const viewportSize = useViewportSize();
  const mobile = viewportSize.mobile;
  const { viewportRef: boardExportRef, contentRef: boardContentRef, fit: boardFit } = useBoardDesktopLayout(`${board ? formatBoardTitle(board) : ''}:${activeTab}:${gpltScope}`, !mobile);

  useBoardModalScrollLock(codeModalOpen || reaction !== null);
  const reactionUrl = reaction ? `/api/leaderboard/${id}/reactions/${reaction.submissionId}` : '';

  const debouncedKeyword = useDebounce(subKeyword, 500);
  const submissionKeyword = subKeyword.trim() ? debouncedKeyword : '';
  const lastSliderUpdateRef = useRef(0);


  const loadData = useCallback(async (silent = false, timePoint?: number) => {
    if (!id || (silent && boardRequest.current && !boardRequest.current.signal.aborted)) return;
    boardRequest.current?.abort();
    const controller = new AbortController();
    boardRequest.current = controller;
    if (!silent) setLoading(true);
    try {
      const params: Record<string, string | number> = {};
      if (timePoint !== undefined) params.timePoint = timePoint;
      params.scope = gpltScope;
      if (gpltGroup !== 'all') params.group = gpltGroup;
      const res = await axios.get<{ code: number; data: BoardVO }>(`/api/leaderboard/${id}`, { params, signal: controller.signal, timeout: 12_000 });
      if (res.data.code === 200) {
        const nextBoard = res.data.data;
        const eventId = nextBoard.eventId;
        const unfrozen = eventId != null && hasBoardFreezeWindow(nextBoard) ? await resolveBoardUnfreezeState(nextBoard, async () => {
          const event = await axios.get<{ code: number; data: { unfrozen?: boolean; isUnfrozen?: boolean } }>(
            `/api/event/detail/${eventId}`, { signal: controller.signal, timeout: 5_000 }
          );
          if (event.data.code !== 200) throw new Error('Failed to load contest unfreeze status');
          return event.data.data;
        }) : readBoardUnfreezeState(nextBoard);
        if (controller.signal.aborted) return;
        setBoard({ ...nextBoard, unfrozen });
        setSubProblemId(current => nextBoard.problems.some(problem => problem.id === current) ? current : undefined);
      }
    } catch (error) {
      if (!silent && !controller.signal.aborted) {
        console.error(error);
        message.error('Failed to load leaderboard');
      }
    } finally {
      if (boardRequest.current === controller) {
        boardRequest.current = null;
        if (!silent && !controller.signal.aborted) setLoading(false);
      }
    }
  }, [gpltGroup, gpltScope, id]);

  const loadStats = useCallback(async (signal: AbortSignal, timePoint?: number) => {
    setStats(null);
    setStatsLoading(true);
    try {
      const res = await axios.get<{ code: number; data: BoardStats }>(`/api/leaderboard/${id}/stats`, { params: { timePoint }, signal, timeout: 12_000 });
      if (!signal.aborted && res.data.code === 200) setStats(res.data.data);
    } catch {
      if (!signal.aborted) message.error('Failed to load statistics');
    } finally {
      if (!signal.aborted) setStatsLoading(false);
    }
  }, [id]);

  const awardGroup = board?.awardGroups?.find(group => group.id === awardGroupId);
  const rankedRows = useMemo(() => {
    const rows = board?.rows ?? [];
    if (!awardGroup) return rows;
    const rowsById = new Map(rows.map(row => [row.itemId, row]));
    return awardGroup.standings.flatMap(standing => {
      const row = rowsById.get(standing.itemId);
      return row ? [withAwardGroupStanding(row, standing)] : [];
    });
  }, [board, awardGroup]);
  const filteredRows = useMemo(() => rankedRows.filter(row => matchesBoardParticipantType(row, filterType)), [rankedRows, filterType]);

  const participantOptions = useMemo<ParticipantSearchOption[]>(() => [...filteredRows].sort(compareBoardRank).map(row => ({
    value: row.itemId,
    label: row.name,
    participant: row
  })), [filteredRows]);

  const institutionOptions = useMemo(() => {
    const counts = new Map<string, number>();
    for (const row of filteredRows) {
      if (row.organization) counts.set(row.organization, (counts.get(row.organization) ?? 0) + 1);
    }
    return [...counts].sort(([a], [b]) => a.localeCompare(b, 'zh-CN'))
      .map(([value, count]) => ({ value, label: `${value}（${count}${isPersonalBoard ? ' 人' : ' 队'}）` }));
  }, [filteredRows, isPersonalBoard]);

  const processedRows = useMemo(() => (
    buildBoardDisplayRows(filteredRows, [...selectedParticipantIds, ...boardParticipantsAtInstitutions(filteredRows, selectedInstitutions)])
  ), [filteredRows, selectedParticipantIds, selectedInstitutions]);

  useEffect(() => {
    setSearchText('');
    setSearchOpen(false);
    setSelectedParticipantIds([]);
  }, [gpltScope]);

  const startMs = boardTimeMs(board?.startTime);
  const endMs = boardTimeMs(board?.endTime);
  const clockSample = useBoardClockSample();
  const now = useBoardClockReading(clockSample, endMs);
  const hasSchedule = Number.isFinite(startMs) && Number.isFinite(endMs);
  const totalDuration = hasSchedule ? Math.max(1, Math.floor((endMs - startMs) / 1000)) : 1;
  const pending = board && (now !== null && hasSchedule ? now < startMs : board.status === 'PENDING');
  const ended = board && (now !== null && hasSchedule ? now >= endMs : board.status === 'ENDED');

  const refreshedStart = useRef<number | null>(null);
  useEffect(() => {
    if (pending) refreshedStart.current = null;
    if (!board || pending || !hasSchedule || !isLiveMode || resolverOpen || document.hidden
        || board.status !== 'PENDING' || refreshedStart.current === startMs) return;
    // A request made before the start can finish after it. Replace that snapshot immediately.
    refreshedStart.current = startMs;
    void loadData();
  }, [pending, board, hasSchedule, isLiveMode, loadData, resolverOpen, startMs]);

  useEffect(() => {
    if (hasSchedule && now !== null && isLiveMode) {
      setDisplayTime(Math.max(0, Math.floor((Math.min(now, endMs) - startMs) / 1000)));
    }
  }, [now, startMs, endMs, hasSchedule, isLiveMode]);

  useEffect(() => {
    const resuming = wasResolverOpen.current && !resolverOpen;
    wasResolverOpen.current = resolverOpen;
    if (resolverOpen) {
      boardRequest.current?.abort();
      setLoading(false);
      return;
    }
    void loadData(resuming, historyTimePoint);
  }, [loadData, historyTimePoint, resolverOpen]);

  useEffect(() => {
    if (!isLiveMode || pdfExporting || resolverOpen) return;
    let timer: number;
    const refresh = () => {
      if (!document.hidden) void loadData(true);
    };
    const schedule = () => {
      timer = window.setTimeout(() => {
        refresh();
        schedule();
      }, (ended ? 118_000 : 28_000) + Math.random() * 4_000);
    };
    schedule();
    window.addEventListener('focus', refresh);
    document.addEventListener('visibilitychange', refresh);
    return () => {
      window.clearTimeout(timer);
      window.removeEventListener('focus', refresh);
      document.removeEventListener('visibilitychange', refresh);
    };
  }, [isLiveMode, loadData, pdfExporting, resolverOpen, ended]);

  const problemRevision = JSON.stringify(board?.problems.map(({ id, name, score }) => [id, name, score]));
  const searchProblem = submissionKeyword
    ? board?.problems.find(p => p.name.toLowerCase().includes(submissionKeyword.toLowerCase()) || p.id.toLowerCase() === submissionKeyword.toLowerCase())?.id
    : undefined;
  const loadSubmissions = useCallback(async (page = 1) => {
    if (!id) return;
    submissionsRequest.current?.abort();
    const controller = new AbortController();
    submissionsRequest.current = controller;
    setSubPage(page);
    const params: Record<string, string | number | undefined> = { page, pageSize: 20 };
    if (subProblemId) params.problemId = subProblemId;
    if (subStatus) params.status = subStatus;
    const submissionTime = historyTimePoint;
    if (submissionTime !== undefined) params.timePoint = submissionTime;
    if (submissionKeyword) {
      if (searchProblem) params.problemId = searchProblem;
      else params.keyword = submissionKeyword;
    }
    try {
      const res = await axios.get<{ code: number; data: { records: SubmissionVO[]; total: number } }>(`/api/leaderboard/submissions/${id}`, { params, signal: controller.signal, timeout: 12_000 });
      if (!controller.signal.aborted && res.data.code === 200) {
        setSubmissions(res.data.data.records);
        setSubTotal(res.data.data.total || 0);
      }
    } catch {
      if (!controller.signal.aborted) message.error('Failed to load submissions');
    } finally {
      if (submissionsRequest.current === controller) submissionsRequest.current = null;
    }
  }, [searchProblem, submissionKeyword, id, subProblemId, subStatus, historyTimePoint]);

  useEffect(() => {
    if (resolverOpen) submissionsRequest.current?.abort();
    else if (activeTab === 'submissions') void loadSubmissions(1);
  }, [activeTab, loadSubmissions, problemRevision, resolverOpen]);

  useEffect(() => {
    if (!id || activeTab !== 'statistics' || resolverOpen) return;
    const controller = new AbortController();
    void loadStats(controller.signal, historyTimePoint);
    return () => controller.abort();
  }, [activeTab, id, loadStats, historyTimePoint, problemRevision, resolverOpen]);



  const handleViewCode = useCallback(async (record: SubmissionVO) => {
    submissionCodeRequest.current?.abort();
    const controller = new AbortController();
    submissionCodeRequest.current = controller;
    setCurrentSubmission(record);
    setCodeContent('');
    setCodeLanguage(record.language || '');
    setCodeError('');
    setCodeLoading(true);
    setCodeModalOpen(true);
    try {
      const res = await axios.get<{ code: number; msg?: string; data: { content: string; language: string } }>(`/api/leaderboard/submission/${record.submissionId}/code`, { signal: controller.signal });
      if (controller.signal.aborted) return;
      if (res.data.code === 200) {
        const content = res.data.data?.content;
        if (content?.trim()) setCodeContent(content);
        else setCodeError('这条提交没有附带源代码。');
        setCodeLanguage(res.data.data?.language || record.language || '');
      } else setCodeError(res.data.msg || '暂时无法查看该提交的代码');
    } catch (error: unknown) {
      if (!controller.signal.aborted) setCodeError(axios.isAxiosError(error) ? (error.response?.data as { msg?: string })?.msg || '暂时无法查看该提交的代码' : '暂时无法查看该提交的代码');
    } finally {
      if (!controller.signal.aborted) setCodeLoading(false);
    }
  }, []);

  const twoDecimalScores = usesTwoDecimalScores(board);
  const { getTriggerProps: getProblemHoverProps, popup: problemPopup } = useBoardProblemHover<RankItem, BoardProblem>({ boardId: id, isTeam: !isPersonalBoard, mobile, timePoint: historyTimePoint, clockSample, scored: board?.type === 'GPLT' || board?.type === 'LANQIAO', twoDecimalScores, revision: processedRows, onViewSubmission: handleViewCode, onPlayReaction: playReaction });

  const onSliderChange = (val: number) => {
    setIsLiveMode(false);
    const current = performance.now();
    if (current - lastSliderUpdateRef.current > 40) {
      setDisplayTime(val);
      lastSliderUpdateRef.current = current;
    }
  };

  const onSliderAfterChange = (val: number) => {
    if (!board) return;
    setIsLiveMode(false);
    setDisplayTime(val);
    const targetTimeMs = startMs + val * 1000;
    setHistoryTimePoint(targetTimeMs);
    if (!mobile) message.info(`Viewing leaderboard at ${formatDuration(val)}`);
  };

  const handleResetLive = () => {
    setIsLiveMode(true);
    setHistoryTimePoint(undefined);
    if (!mobile) message.success('Back to Live');
  };

  const handleExportPdf = async () => {
    if (!board || !boardExportRef.current || loading || pdfExporting || exportLoading) return;
    setPdfExporting(true);
    const hide = message.loading(mobile ? '正在生成榜单 PDF…' : 'Generating leaderboard PDF...', 0);
    try {
      await exportBoardPdf(boardExportRef.current, [formatBoardTitle(board), awardGroup?.name].filter(Boolean).join(' · '));
      message.success(mobile ? '榜单 PDF 已导出' : 'PDF exported successfully');
    } catch (error) {
      console.error(error);
      message.error(error instanceof Error ? error.message : 'PDF export failed. Please try again.');
    } finally {
      hide();
      setPdfExporting(false);
    }
  };

  const handleExport = async () => {
    if (!board || loading || exportLoading || pdfExporting) return;
    setExportLoading(true);
    const hide = message.loading(mobile ? '正在导出榜单…' : 'Exporting leaderboard...', 0);
    try {
      const XLSX = await import('xlsx');
      const wb = XLSX.utils.book_new();

      const getAwardName = (medal: string | null | undefined) => {
        if (medal === 'Gold') return 'Gold';
        if (medal === 'Silver') return 'Silver';
        if (medal === 'Bronze') return 'Bronze';
        return '';
      };
      const formatRank = (rank: number) => rank === -1 ? '*' : rank;
      const fetchBoard = async (scope?: 'team' | 'personal', group?: string) => {
        const params = { scope, group, timePoint: historyTimePoint, exportGroupAwards: true };
        const res = await axios.get<{ code: number; data: BoardVO }>(`/api/leaderboard/${id}`, { params });
        if (res.data.code !== 200) throw new Error('Failed to load rankings for export');
        return res.data.data;
      };

      const appendRankingSheet = (name: string, snapshot: BoardVO, participants: RankItem[], data: Record<string, string | number>[]) => {
        const sheet = XLSX.utils.json_to_sheet(data);
        if (usesTwoDecimalScores(snapshot) && sheet['!ref']) {
          const { s: start, e: end } = XLSX.utils.decode_range(sheet['!ref']);
          for (let column = start.c; column <= end.c; column += 1) {
            const header = sheet[XLSX.utils.encode_cell({ r: start.r, c: column })]?.v;
            if (header !== 'Score' && header !== 'Total Score') continue;
            for (let row = start.r + 1; row <= end.r; row += 1) {
              const cell = sheet[XLSX.utils.encode_cell({ r: row, c: column })];
              if (cell?.t === 'n') cell.z = '0.00';
            }
          }
        }
        const groups = snapshot.awardGroups ?? [];
        if (groups.length) {
          const firstColumn = data.length && sheet['!ref'] ? XLSX.utils.decode_range(sheet['!ref']).e.c + 1 : 0;
          XLSX.utils.sheet_add_aoa(sheet, [
            groups.map(group => group.name),
            ...participants.map(row => groups.map(group => snapshot.exportGroupAwards?.[group.id]?.[row.itemId]?.join('、')))
          ], { origin: { r: 0, c: firstColumn } });
        }
        XLSX.utils.book_append_sheet(wb, sheet, name.replaceAll('/', '_'));
      };

      const appendScoredSheet = (label: string, snapshot: BoardVO, entries: RankItem[], personal: boolean) => {
        const data = entries.map((row, index) => {
          const item: Record<string, string | number> = {
            'No.': index + 1,
            'Rank': formatRank(row.rank),
            'Institution': row.organization || '',
            ...(personal ? { 'Name': row.name } : { 'Team': row.name, 'Members': row.members?.replace(/, /g, '、') || '' }),
            '提交情况': formatBoardSubmissionActivity(row),
            [personal ? 'Total Score' : 'Score']: row.totalScore ?? 0,
            'Medal': getAwardName(row.medal)
          };
          if (personal && row.memberInfos?.[0]) {
            item.Name = row.memberInfos[0].name;
            item['Student ID'] = row.memberInfos[0].numberId;
          } else if (!personal) {
            row.memberInfos?.forEach((member, memberIndex) => {
              item[`Member ${memberIndex + 1} Name`] = member.name;
              item[`Member ${memberIndex + 1} Student ID`] = member.numberId;
            });
          }
          return item;
        });
        appendRankingSheet(label, snapshot, entries, data);
      };
      const exportedGroupRows = (snapshot: BoardVO, group: string, rows: RankItem[]) => {
        const standings = snapshot.exportScoredGroups?.[group];
        if (!standings) return rows;
        const byId = new Map(standings.map(standing => [standing.itemId, standing]));
        return rows.map(row => {
          const standing = byId.get(row.itemId);
          return standing ? withAwardGroupStanding(row, standing) : row;
        });
      };
      const appendUncategorized = (snapshot: BoardVO, categories: string[], personal: boolean, suffix = '') => {
        const uncategorized = exportedGroupRows(snapshot, '', snapshot.rows.filter(row => !row.group || !categories.includes(row.group)));
        if (uncategorized.length) appendScoredSheet(`未归类${suffix}`, snapshot, uncategorized, personal);
      };

      if (awardGroup) {
        const snapshot = await fetchBoard(gpltScope, gpltGroup === 'all' ? undefined : gpltGroup);
        const group = snapshot.awardGroups?.find(entry => entry.id === awardGroup.id);
        if (!group) throw new Error('Award group is no longer available');
        const rowsById = new Map(snapshot.rows.map(row => [row.itemId, row]));
        const participants = group.standings.flatMap(standing => {
          const row = rowsById.get(standing.itemId);
          return row ? [withAwardGroupStanding(row, standing)] : [];
        });
        const data = participants.map((row, index) => ({
          'No.': index + 1,
          'Rank': formatRank(row.rank),
          'Institution': row.organization || '',
          [participantLabel]: row.name,
          ...(!isPersonalBoard && { 'Members': row.members?.replace(/, /g, '、') || '' }),
          '提交情况': formatBoardSubmissionActivity(row),
          ...(board.type === 'XCPC'
            ? { 'Solved': row.solved ?? 0, 'Penalty': row.penalty ?? 0 }
            : { 'Score': row.totalScore ?? 0 }),
          'Medal': getAwardName(row.medal)
        }));
        appendRankingSheet('Award Group', snapshot, participants, data);
      } else if (board.type === 'XCPC') {
        const snapshot = await fetchBoard();
        const excelData = snapshot.rows.map((row, index) => {
          const item: Record<string, string | number> = {
            'No.': index + 1,
            'Rank': formatRank(row.rank),
            'Institution': row.organization || '',
            ...(isPersonalBoard ? { 'Name': row.name } : { 'Team': row.name, 'Members': row.members?.replace(/, /g, '、') || '' }),
            '提交情况': formatBoardSubmissionActivity(row),
            'Solved': row.solved || 0,
            'Penalty': row.penalty || 0,
            'Medal': getAwardName(row.medal)
          };
          row.memberInfos?.forEach((member, memberIndex) => {
            item[`Member ${memberIndex + 1} Name`] = member.name;
            item[`Member ${memberIndex + 1} Student ID`] = member.numberId;
          });
          return item;
        });
        appendRankingSheet('Rank', snapshot, snapshot.rows, excelData);
      } else if (board.type === 'GPLT') {
        const categories = SCORED_CATEGORIES.GPLT;
        const [teamBoard, personalBoard] = await Promise.all([board.isTeam === 1 ? fetchBoard('team') : null, fetchBoard('personal')]);
        for (const category of categories) {
          if (teamBoard) appendScoredSheet(`${category}-Team`, teamBoard, exportedGroupRows(teamBoard, category, teamBoard.rows.filter(row => row.group === category)), false);
          appendScoredSheet(`${category}-Person`, personalBoard, exportedGroupRows(personalBoard, category, personalBoard.rows.filter(row => row.group === category)), true);
        }
        if (teamBoard) appendUncategorized(teamBoard, categories, false, '-Team');
        appendUncategorized(personalBoard, categories, true, '-Person');
      } else if (board.type === 'LANQIAO') {
        const categories = SCORED_CATEGORIES.LANQIAO;
        const snapshot = await fetchBoard();
        for (const category of categories) {
          appendScoredSheet(category, snapshot, snapshot.rows.filter(row => row.group === category), isPersonalBoard);
        }
        appendUncategorized(snapshot, categories, isPersonalBoard);
      }

      const exportTitle = [formatBoardTitle(board), awardGroup?.name].filter(Boolean).join('_');
      XLSX.writeFile(wb, `Contest_Rank_${exportTitle || 'Export'}.xlsx`);
      message.success(mobile ? '榜单已导出' : 'Exported successfully');
    } catch (error) {
      console.error(error);
      message.error(mobile ? '榜单导出失败' : 'Export failed');
    } finally {
      hide();
      setExportLoading(false);
    }
  };

  const progressStatus = board ? getBoardProgressStatus(
    board,
    isLiveMode ? now : startMs + displayTime * 1000
  ) : undefined;

  const freezePoint = useMemo(() => {
    if (!board || !hasBoardFreezeWindow(board)) return null;
    const freeze = boardTimeMs(board.freezeTime);
    const total = endMs - startMs;
    return total > 0 ? ((freeze - startMs) / total) * 100 : null;
  }, [board, startMs, endMs]);

  const submissionColumns = useMemo((): ColumnsType<SubmissionVO> => {
    const resultButton = (record: SubmissionVO) => (
      <button type="button" className="board-result-code-trigger" title="查看源代码"
        aria-label={`${record.status}，查看提交 #${record.submissionId} 的源代码`} onClick={() => handleViewCode(record)}>
        {renderStatusTag(record.status)}
      </button>
    );
    if (mobile) return [
      { title: '题目 / 参赛者', key: 'entry', render: (_, record) => <div className="board-mobile-submission">
        <strong>{record.displayId} · {record.problemName}</strong>
        <span>{formatSubmissionParticipant(record, isPersonalBoard)}</span>
        <small>#{record.submissionId} · {formatBoardTime(record.submitTime, 'MM-DD HH:mm:ss')}</small>
      </div> },
      { title: '结果', key: 'result', width: '38%', render: (_, record) => <>
        {resultButton(record)}
        {board?.type !== 'XCPC' && <div>{board && twoDecimalScores ? getTwoDecimalSubmissionScore(record, board) : record.scoreDisplay ?? record.score}</div>}
        {record.hasReaction && <Button type="text" size="small" icon={<PlayCircleOutlined />} aria-label="播放录像" onClick={() => playReaction(record)} />}
      </> }
    ];
    const cols: ColumnsType<SubmissionVO> = [
      { title: 'ID', dataIndex: 'submissionId', width: 80 },
      { title: 'Problem', width: 200, render: (_, record) => <span className="board-submission-problem">{record.displayId} - {record.problemName}</span> },
      { title: 'Status', dataIndex: 'status', width: 120, render: (_, record) => resultButton(record) }
    ];
    if (board?.type === 'GPLT' || board?.type === 'LANQIAO') {
      cols.push({
        title: 'Score',
        width: 120,
        align: 'center',
        render: (_, record) => {
          if (twoDecimalScores) return <span style={{ fontWeight: 'bold' }}>{getTwoDecimalSubmissionScore(record, board)}</span>;
          if (record.scoreDisplay) return <span style={{ fontWeight: 'bold' }}>{record.scoreDisplay}</span>;
          const maxScore = board.problems.find(problem => problem.id === record.displayId)?.score ?? 0;
          return <span style={{ fontWeight: 'bold' }}>{Math.ceil(((record.score || 0) / 100) * maxScore)} / {maxScore}</span>;
        }
      });
    }
    cols.push(
      { title: participantLabel, render: (_, record) => <span className="board-submission-person">{formatSubmissionParticipant(record, isPersonalBoard)}</span> },
      { title: 'Time', dataIndex: 'time', render: value => value || '-' },
      { title: 'Memory', dataIndex: 'memory', render: value => value ?? '-' },
      { title: 'Date', dataIndex: 'submitTime', width: 160, render: value => formatBoardTime(value, 'YYYY-MM-DD HH:mm:ss') },
      { title: 'Details', width: 124, render: (_, record) => <>
        <Button type="link" size="small" onClick={() => handleViewCode(record)}>View Details</Button>
        {record.hasReaction && <Button type="text" size="small" icon={<PlayCircleOutlined />} aria-label="播放 Reaction" title="播放 Reaction" onClick={() => playReaction(record)} />}
      </> }
    );
    return cols.map(column => ({ ...column, align: 'center' }));
  }, [board, handleViewCode, isPersonalBoard, mobile, participantLabel, playReaction, twoDecimalScores]);

  const submissionChart = stats ? {
    title: { text: mobile ? '各题提交结果' : 'Submission Status by Problem', left: 'center' },
    tooltip: { trigger: 'axis', axisPointer: { type: 'shadow' } },
    legend: { top: 45 },
    grid: { top: 85, left: '3%', right: '4%', bottom: '3%', containLabel: true },
    xAxis: { type: 'category', data: stats.submissionChart.map(item => item.problemId) },
    yAxis: { type: 'value' },
    series: [
      { name: mobile ? '通过' : 'Passed', type: 'bar', stack: 'total', data: stats.submissionChart.map(item => item.acCount), itemStyle: { color: '#52c41a' } },
      { name: mobile ? '未通过' : 'Failed', type: 'bar', stack: 'total', data: stats.submissionChart.map(item => item.waCount), itemStyle: { color: '#ff4d4f' } }
    ]
  } : null;
  const problemPassChart = stats ? {
    title: { text: mobile ? '各题通过数' : 'Accepted Count by Problem (Sorted)', left: 'center' },
    tooltip: { trigger: 'axis' },
    xAxis: { type: 'category', data: stats.problemPassChart.map(item => item.problemId) },
    yAxis: { type: 'value' },
    series: [{ data: stats.problemPassChart.map(item => item.passCount), type: 'bar', itemStyle: { color: '#1890ff' }, label: { show: true, position: 'top' } }]
  } : null;
  const teamPassChart = stats ? {
    title: { text: mobile ? '过题数分布' : 'Team Distribution by Solved Count', left: 'center' },
    tooltip: { trigger: 'axis' },
    xAxis: { type: 'category', name: mobile ? '' : 'Solved', data: stats.teamPassChart.map(item => item.solvedCount) },
    yAxis: { type: 'value', name: mobile ? '参赛者' : 'Teams' },
    series: [{ data: stats.teamPassChart.map(item => item.teamCount), type: 'bar', itemStyle: { color: '#722ed1' }, label: { show: true, position: 'top' } }]
  } : null;

  const exportDisabled = loading || exportLoading || pdfExporting || !board;
  const exportItems = [
    { key: 'excel', label: '导出表格', icon: <FileExcelOutlined />, disabled: exportDisabled },
    { key: 'pdf', label: '导出 PDF', icon: <FilePdfOutlined />, disabled: exportDisabled }
  ];
  const canResolve = board?.type === 'XCPC' && board.resolverEnabled;
  const startResolver = () => {
    void document.documentElement.requestFullscreen?.({ navigationUI: 'hide' }).catch(() => {});
    setResolverOpen(true);
  };
  const boardActions = <Dropdown trigger={['click']} menu={{
    items: mobile ? [
      { key: 'refresh', label: '刷新榜单', icon: <SyncOutlined /> },
      ...exportItems,
      ...(canResolve ? [{ key: 'resolver', label: '开始滚榜', icon: <PlayCircleOutlined /> }] : [])
    ] : exportItems,
    onClick: ({ key }) => {
      if (key === 'refresh') void loadData(false, historyTimePoint);
      if (key === 'excel') void handleExport();
      if (key === 'pdf') void handleExportPdf();
      if (key === 'resolver') startResolver();
    }
  }}>{mobile
    ? <Button icon={<MoreOutlined rotate={90} />} aria-label="榜单操作" />
    : <Button icon={<ExportOutlined />} loading={exportLoading}>导出榜单 <DownOutlined /></Button>}
  </Dropdown>;
  const practiceHref = boardPracticeHref(board?.practiceUrl);
  const practiceAction = practiceHref && <Button href={practiceHref} target="_blank" rel="noopener noreferrer" icon={<LinkOutlined />}>前往补题</Button>;
  const filterCount = Number(!!awardGroup) + Number(filterType !== 'all') + Number(gpltGroup !== 'all') + selectedInstitutions.length + selectedParticipantIds.length;
  const submissionInfo = currentSubmission && <Descriptions bordered size="small" column={mobile ? 1 : 2}>
    <Descriptions.Item label={mobile ? '参赛者' : participantLabel}>{formatSubmissionParticipant(currentSubmission, isPersonalBoard)}</Descriptions.Item>
    <Descriptions.Item label={mobile ? '题目' : 'Problem'}><span className="board-submission-problem">{currentSubmission.displayId} - {currentSubmission.problemName}</span></Descriptions.Item>
    <Descriptions.Item label={mobile ? '结果' : 'Status'}>{renderStatusTag(currentSubmission.status)}</Descriptions.Item>
    <Descriptions.Item label={mobile ? '得分' : 'Score'}>{board && twoDecimalScores ? getTwoDecimalSubmissionScore(currentSubmission, board) : currentSubmission.scoreDisplay || currentSubmission.score}</Descriptions.Item>
    <Descriptions.Item label={mobile ? '用时' : 'Time'}>{currentSubmission.time || '-'}</Descriptions.Item>
    <Descriptions.Item label={mobile ? '内存' : 'Memory'}>{currentSubmission.memory || '-'}</Descriptions.Item>
    <Descriptions.Item label={mobile ? '语言' : 'Language'}>{codeLanguage || '-'}</Descriptions.Item>
    {currentSubmission.hasReaction && <Descriptions.Item label="Reaction" span={mobile ? 1 : 2}>
      <Button size="small" icon={<PlayCircleOutlined />} onClick={() => playReaction(currentSubmission)}>播放录像</Button>
    </Descriptions.Item>}
    <Descriptions.Item label={mobile ? '提交时间' : 'Date'}>{formatBoardTime(currentSubmission.submitTime, 'YYYY-MM-DD HH:mm:ss')}</Descriptions.Item>
  </Descriptions>;

  return (
    <ConfigProvider locale={mobile ? zhCN : enUS}>
    <div className="board-page-fit-viewport external-board-centered" ref={boardExportRef} style={mobile ? undefined : { height: boardFit.height }}>
    <div className="rank-container" ref={boardContentRef} style={mobile ? undefined : { width: boardFit.width, maxWidth: 'none', transform: `scale(${boardFit.scale})`, transformOrigin: 'top left' }}>
      <CustomTableStyles />
      <div className="main-content-box">
        <div className="rank-page-header">
          <div className="rank-page-back">
            <Button type="link" icon={<ArrowLeftOutlined />} onClick={() => router.push('/contest/board')}>{mobile ? '榜单列表' : 'Back'}</Button>
          </div>
          <div className="rank-page-heading">
            <div className="rank-page-title">
              <Title level={3}>{board ? formatBoardTitle(board) : 'Loading Contest...'}</Title>
              {board && (mobile ? <div className="rank-mobile-status">
                {isLiveMode ? { PENDING: '未开始', RUNNING: '进行中', FROZEN: '封榜中', ENDED: '已结束' }[progressStatus ?? board.status] : `回放 ${formatDuration(displayTime)}`}
              </div> :
                <div className="rank-page-meta">
                  <span>ID: <span className="rank-page-meta-id">{board.boardId}</span></span>
                  <span>Type: <span className="rank-page-meta-type">{board.type}</span></span>
                  <span>Status: <span className="rank-page-meta-status">{progressStatus}</span></span>
                  {!isLiveMode && <Tag color="orange" icon={<PlayCircleOutlined />}>REPLAY MODE</Tag>}
                </div>
              )}
            </div>
          </div>
          <div className="rank-page-timeline">
              <div className="rank-page-times">
                <span>{board ? formatBoardTime(board.startTime, 'YYYY-MM-DD HH:mm') : '--:--'}</span>
                <span>{board ? formatBoardTime(board.endTime, 'YYYY-MM-DD HH:mm') : '--:--'}</span>
              </div>
              <div className="rank-page-progress" data-status={progressStatus} data-freeze={board ? hasBoardFreezeWindow(board) : undefined}>
                <Slider className="contest-slider" disabled={!board || progressStatus === 'PENDING'} ariaLabelForHandle={mobile ? '比赛时间回放' : 'Contest time replay'} ariaValueTextFormatterForHandle={formatDuration} min={0} max={totalDuration} value={displayTime} onChange={onSliderChange} onChangeComplete={onSliderAfterChange} tooltip={{ formatter: value => formatDuration(value || 0) }} />
                <span className="rank-page-progress-caption" aria-live="polite">
                  {progressStatus && progressStatus !== 'PENDING' ? (isLiveMode ? { PENDING: '', RUNNING: 'Contest Running', FROZEN: 'Contest Frozen', ENDED: 'Contest Ended' }[progressStatus] : `Replay ${formatDuration(displayTime)}`) : ''}
                </span>
                {progressStatus !== 'PENDING' && freezePoint !== null && <Tooltip title={`Freeze at ${formatBoardTime(board?.freezeTime, 'HH:mm')}`}><div className="freeze-mark" style={{ left: `${freezePoint}%` }} /></Tooltip>}
              </div>
              <div className="rank-page-timeline-bottom">
                <div className="rank-page-time-progress" data-replay={!isLiveMode}>
                  {!mobile && <span>{formatDuration(displayTime)}<span className="rank-page-time-progress-total"> / {formatDuration(totalDuration)}</span></span>}
                  {!isLiveMode && <Button type="primary" size="small" icon={<SyncOutlined />} onClick={handleResetLive}>{mobile ? '返回实时榜' : 'Return to Live'}</Button>}
                </div>
                {((board?.type === 'GPLT' && gpltScope === 'personal') || board?.type === 'LANQIAO') && (
                  <div className="rank-page-legend">
                    {GPLT_SCORE_LEVELS.map(level => (
                      <Tag
                        key={level.label}
                        style={{ backgroundColor: level.color, borderColor: level.color, color: level.textColor }}
                      >
                        {level.label}
                      </Tag>
                    ))}
                  </div>
                )}
                {board?.type === 'XCPC' && !mobile && (
                  <div className="rank-page-legend">
                    <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}><div style={{ width: 16, height: 16, background: BOARD_COLORS.firstAc, borderRadius: 3 }} /> First AC</div>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}><div style={{ width: 16, height: 16, background: BOARD_COLORS.ac, borderRadius: 3 }} /> AC</div>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}><div style={{ width: 16, height: 16, background: BOARD_COLORS.frozen, borderRadius: 3 }} /> Frozen</div>
                    <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}><div style={{ width: 16, height: 16, background: BOARD_COLORS.wa, borderRadius: 3 }} /> WA</div>
                  </div>
                )}
              </div>
            </div>
        </div>

        <div className="rank-page-content">
          {!board ? <div style={{ textAlign: 'center', padding: 48 }}><Spin /></div> : pending ? (
            <div className="board-prestart">
              <div className="board-countdown" aria-label="Time until contest begins">
                <div>距离比赛开始还有：</div>
                <div className="board-countdown-units">
                  {(() => {
                    const seconds = now !== null && hasSchedule ? Math.max(0, Math.ceil((startMs - now) / 1000)) : null;
                    return [[seconds === null ? '--' : Math.floor(seconds / 3600), '小时'], [seconds === null ? '--' : Math.floor(seconds / 60) % 60, '分钟'], [seconds === null ? '--' : seconds % 60, '秒']].map(([value, label]) => (
                      <div className="board-countdown-unit" key={label}><strong>{String(value).padStart(2, '0')}</strong><span>{label}</span></div>
                    ));
                  })()}
                </div>
              </div>
              <div className="board-participant-grid">
                {board.rows.map(row => (
                  <BoardParticipantCard key={row.itemId} row={row} isTeam={!isPersonalBoard}>
                    <div>{isPersonalBoard ? '参赛者编号' : '参赛队伍编号'}：{boardContestAccount(row, !isPersonalBoard, board.type === 'GPLT' && !isPersonalBoard)}</div>
                  </BoardParticipantCard>
                ))}
              </div>
              {!board.rows.length && <Empty description="暂无参赛人员" />}
            </div>
          ) : <>
          <Tabs activeKey={activeTab} onChange={setActiveTab} items={[{ label: '排名', key: 'rank' }, { label: '提交记录', key: 'submissions' }, { label: '统计', key: 'statistics' }]} />

          {activeTab === 'rank' && (
            <>
              {mobile && <div className="rank-mobile-toolbar">
                <Button icon={<FilterOutlined aria-hidden />} aria-expanded={filtersOpen} aria-controls="rank-filters" onClick={() => setFiltersOpen(open => !open)}>筛选{filterCount ? ` (${filterCount})` : ''}<DownOutlined aria-hidden rotate={filtersOpen ? 180 : 0} /></Button>
                {awardGroup && <span>{awardGroup.name}</span>}
                <div className="rank-mobile-actions">
                  {practiceAction}
                  {boardActions}
                </div>
              </div>}
              <div className="rank-page-filters" id="rank-filters" hidden={mobile && !filtersOpen}>
                {(board?.type === 'GPLT' || board?.type === 'LANQIAO') && (
                  <>
                    <Select aria-label="赛项筛选" style={{ width: 180 }} value={gpltGroup} onChange={setGpltGroup}>
                      <Option value="all">全部赛项</Option>
                      {SCORED_CATEGORIES[board.type].map(category => <Option key={category} value={category}>
                        {board.type === 'GPLT' ? <GpltGroupLabel group={category} /> : category}
                      </Option>)}
                    </Select>
                    {board.type === 'GPLT' && board.isTeam === 1 && <Radio.Group value={gpltScope} onChange={event => setGpltScope(event.target.value)} buttonStyle="solid"><Radio.Button value="team">队伍排名</Radio.Button><Radio.Button value="personal">个人排名</Radio.Button></Radio.Group>}
                  </>
                )}
                {!!board?.awardGroups?.length ? <Select<number | 'overall'>
                  aria-label="奖项排名分组"
                  style={{ width: 170 }}
                  value={awardGroup?.id ?? 'overall'}
                  options={[{ value: 'overall', label: board.overallGroupName || '总榜' }, ...board.awardGroups.map(group => ({ value: group.id, label: group.name }))]}
                  onChange={setAwardGroupId}
                /> : <span className="rank-overall-group" title={board.overallGroupName || '总榜'}>{board.overallGroupName || '总榜'}</span>}
                <Select aria-label="参赛类型" value={filterType} onChange={setFilterType} style={{ width: 150 }}>
                  <Option value="all">所有参赛</Option><Option value="official">正式参赛</Option><Option value="star">打星参赛</Option>{board.type === 'XCPC' && (!mobile || filterType === 'girl' || board.rows.some(row => row.isGirl)) && <Option value="girl">女生参赛</Option>}
                </Select>
                <Select<string[]>
                  mode="multiple"
                  allowClear
                  maxTagCount="responsive"
                  placeholder="选择学校或学院置顶"
                  aria-label="筛选并置顶学校或学院"
                  style={{ width: 230 }}
                  value={selectedInstitutions}
                  onChange={setSelectedInstitutions}
                  options={institutionOptions}
                  showSearch={{ optionFilterProp: 'label' }}
                  notFoundContent="没有匹配的学校或学院"
                />
                <Select<number[], ParticipantSearchOption>
                  className="rank-participant-search"
                  mode="multiple"
                  allowClear
                  maxTagCount="responsive"
                  placeholder={isPersonalBoard ? '按姓名搜索选手并置顶' : '按队名搜索队伍并置顶'}
                  aria-label={isPersonalBoard ? '搜索并置顶选手' : '搜索并置顶队伍'}
                  prefix={<SearchOutlined style={{ color: '#9ca3af' }} />}
                  value={selectedParticipantIds}
                  options={participantOptions}
                  disabled={!board || loading}
                  showSearch={{
                    searchValue: searchText,
                    onSearch: value => { setSearchText(value); setSearchOpen(true); },
                    autoClearSearchValue: true,
                    filterOption: (input, option) => !!option && matchesBoardParticipantSearch({ name: option.participant.name }, input)
                  }}
                  open={searchOpen && !!searchText.trim()}
                  onOpenChange={setSearchOpen}
                  onChange={setSelectedParticipantIds}
                  onSelect={() => setSearchText('')}
                  onClear={() => { setSearchText(''); setSearchOpen(false); }}
                  notFoundContent="No matching participants"
                  optionRender={({ data }) => (
                    <div className="rank-participant-option">
                      <span>{renderParticipantName(data.participant.name, data.participant)}</span>
                      <span className="rank-participant-option-meta">
                        {data.participant.organization || 'Unknown institution'} · Rk {data.participant.rank === -1 ? '*' : data.participant.rank}
                      </span>
                    </div>
                  )}
                />
                {!mobile && <><div style={{ flex: 1 }} />{boardActions}{practiceAction}
                {canResolve && <Button icon={<PlayCircleOutlined />} onClick={startResolver}>Start Resolver</Button>}
                <Button icon={<SyncOutlined />} onClick={() => loadData(false, historyTimePoint)}>刷新</Button>
                </>}
              </div>
              {awardGroup && !processedRows.length ? <Empty description="当前筛选下没有该组参赛者" style={{ margin: '40px 0' }} /> : board && <ExternalBoardStandings key={mobile ? 'mobile' : 'desktop'} mobile={mobile} rows={processedRows} problems={board.problems} isTeam={!isPersonalBoard} scored={board.type !== 'XCPC'} gplt={board.type === 'GPLT'} twoDecimalScores={twoDecimalScores} showProblemScores={board.type !== 'GPLT' || isPersonalBoard} awardGroupName={awardGroup?.name}
                gpltRankGroup={board.type === 'GPLT' ? gpltGroup === 'all' ? board.overallGroupName || '总榜' : gpltGroup : undefined}
                categories={board.type === 'GPLT' || (board.type === 'LANQIAO' && gpltGroup === 'all' && !awardGroup) ? SCORED_CATEGORIES[board.type] : undefined}
                getProblemHoverProps={getProblemHoverProps}
              />}
            </>
          )}

          {activeTab === 'submissions' && (
            <div ref={submissionsViewRef}>
              <div className="board-submission-filters">
                <Select aria-label="提交题目" placeholder={mobile ? '题目' : 'Problem'} allowClear style={{ width: 140 }} value={subProblemId} onChange={setSubProblemId}>{board?.problems.map(problem => <Option key={problem.id} value={problem.id}>{problem.id}. {problem.name}</Option>)}</Select>
                <Select aria-label="提交结果" placeholder={mobile ? '结果' : 'Status'} allowClear style={{ width: 140 }} value={subStatus} onChange={setSubStatus}>{['Accepted', 'Wrong Answer', 'Time Exceeded', 'Runtime Error', 'Compile Error', 'Pending'].map(status => <Option key={status} value={status}>{status}</Option>)}</Select>
                <Input aria-label="搜索提交记录" placeholder={mobile ? '搜索提交' : 'Search...'} prefix={<SearchOutlined />} value={subKeyword} onChange={event => setSubKeyword(event.target.value)} style={{ width: 240 }} />
                <Button icon={<SyncOutlined />} onClick={() => { void loadSubmissions(1); }}>刷新</Button>
              </div>
              <Table className="board-submissions-table" dataSource={submissions} rowKey="submissionId" size="small" pagination={{ current: subPage, total: subTotal, pageSize: 20, ...(mobile ? { simple: true, showSizeChanger: false } : {}), onChange: loadSubmissions }} columns={submissionColumns} />
            </div>
          )}

          {activeTab === 'statistics' && (
            <div className="board-statistics" style={{ padding: '16px 0' }}>
              {statsLoading && !stats ? <div style={{ textAlign: 'center', padding: 50 }}><Spin /></div> : stats ? (
                <>
                  <Row gutter={mobile ? [8, 8] : 16} style={{ marginBottom: mobile ? 12 : 32 }}>
                    <Col span={mobile ? 12 : 6}><Card><Statistic title={mobile ? '题目' : 'Problems'} value={stats.problemCount} prefix={<SolutionOutlined />} /></Card></Col>
                    <Col span={mobile ? 12 : 6}><Card><Statistic title={mobile ? '学校 / 组织' : 'Organizations'} value={stats.organizationCount} prefix={<BankOutlined />} /></Card></Col>
                    <Col span={mobile ? 12 : 6}><Card><Statistic title={mobile ? '参赛者' : 'Participants'} value={stats.participantCount} prefix={<TeamOutlined />} /></Card></Col>
                    <Col span={mobile ? 12 : 6}><Card><Statistic title={mobile ? '总提交数' : 'Total Submissions'} value={stats.totalSubmissions} prefix={<NumberOutlined />} /></Card></Col>
                  </Row>
                  <Row gutter={mobile ? [0, 12] : [24, 24]}>
                    <Col span={24}>{submissionChart && <Card variant="borderless">{<ReactECharts option={submissionChart} style={{ height: 400 }} />}</Card>}</Col>
                    <Col span={24}>{problemPassChart && <Card variant="borderless">{<ReactECharts option={problemPassChart} style={{ height: 400 }} />}</Card>}</Col>
                    <Col span={24}>{teamPassChart && <Card variant="borderless">{<ReactECharts option={teamPassChart} style={{ height: 400 }} />}</Card>}</Col>
                  </Row>
                </>
              ) : <Empty description="No statistics available" />}
            </div>
          )}
          </>}
        </div>
      </div>

      {resolverOpen && board && <BoardResolver boardId={id} unfrozen={!!board.unfrozen} compact={mobile || (viewportSize.width <= 960 && viewportSize.height <= 540)} onClose={() => { void closeResolver(); }} />}
      {problemPopup}

      <Modal transitionName="" rootClassName={`external-board-modal board-submission-detail-modal ${mobile ? 'board-mobile-code-modal' : 'board-desktop-modal'}`} style={mobile ? undefined : desktopModalStyle(900, viewportSize)} title={`源代码 · 提交 #${currentSubmission?.submissionId || ''}`} open={codeModalOpen} onCancel={() => { submissionCodeRequest.current?.abort(); setCodeModalOpen(false); }} width={900} footer={null} centered destroyOnHidden>
        {mobile ? <>
          {currentSubmission && <div className="board-code-context"><strong>{currentSubmission.displayId} · {currentSubmission.problemName}</strong>{renderStatusTag(currentSubmission.status)}</div>}
          <details className="board-code-metadata" key={currentSubmission?.submissionId}><summary>提交详情</summary>{submissionInfo}</details>
        </> : <div className="board-submission-info">{submissionInfo}</div>}
        {codeLoading ? <div className="board-problem-loading" role="status"><Spin size="small" />正在读取源代码</div>
          : codeError ? <Alert type="info" showIcon title={codeError} /> : <SubmissionCodeBlock code={codeContent} language={codeLanguage} />}
      </Modal>
      <Modal title={`Reaction · 提交 #${reaction?.submissionId || ''}`} open={reaction !== null} onCancel={() => setReaction(null)}
        width={560} centered destroyOnHidden rootClassName="external-board-modal"
        footer={reactionUrl && <Button href={`${reactionUrl}?download=true`} icon={<DownloadOutlined />}>下载录像</Button>}>
        {reaction && <>
          {reactionError && <Alert type="error" showIcon title="录像暂时无法播放，请刷新提交记录后重试。" />}
          <video key={reactionUrl} src={reactionUrl} controls autoPlay playsInline onError={() => setReactionError(true)}
            style={{ display: 'block', width: '100%', maxHeight: '68dvh', background: '#000', borderRadius: 8 }} />
        </>}
      </Modal>
    </div>
    </div>
    </ConfigProvider>
  );
}
