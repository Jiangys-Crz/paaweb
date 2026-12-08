'use client';

import React, { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { ConfigProvider, Input, Modal, message, theme as antdTheme } from 'antd';
import { LeftOutlined, RightOutlined } from '@ant-design/icons';
import axios from 'axios';
import type { BoardVO, RankItem, ProblemStatus } from '@/types/leaderboard';
import { installResolverInput, type ResolverAction } from '@/app/utils/resolverInput';
import { getResolverLayout } from '@/app/utils/resolverLayout';
import { isAtScrollBottom, openingScrollPause, OPENING_SCROLL_SPEED, ResolverAnimator, RESOLVER_DELAY_MS, RESOLVER_ROW_MOVEMENT, RESOLVER_SCROLL_MOVEMENT } from '@/app/utils/resolverMotion';
import { collectResolverAwards, ResolverAwardView, ResolverGroupAwardView, type ResolverAward } from './ResolverAwards';
import ResolverSplash from './ResolverSplash';
import { allocateResolverMedals, compareResolverStandings, decorateResolverTeamName, formatResolverName, resolverPenaltyMinutes, resolverProblemLabel, type ResolverMedalConfig } from '@/app/utils/resolverDisplay';
import './BoardResolver.css';
import { BOARD_RESULT_STYLE } from '@/app/utils/boardResultColors';
import { withAwardGroupStanding } from '@/app/utils/boardParticipants';

type ResolverSubmission = { submissionId: number; participantId: number; problemId: string; timeMillis: number; result: string; frozen: boolean; penalized?: boolean };
type ResolverStep = {
  type: 'screen' | 'scrollTeamList' | 'selectTeam' | 'selectProblem' | 'selectSubmission' | 'judge' | 'award' | 'listAward' | 'pause' | 'scroll' | 'delay' | 'toJudge' | 'complete';
  participantId?: number | null; participantIds?: number[]; problemId?: string | null; submissionId?: number | null;
  medal?: string | null; citation?: string; citations?: string[]; photos?: boolean; row?: number; kind?: string; durationMs?: number; number?: number;
  screen?: string; top?: boolean; awards?: ResolverAward[]; selectionType?: string; selections?: Record<string, string>; awardType?: string; awardGroupId?: number;
};
type ResolverSettings = {
  awards?: { showMedals?: boolean; goldLabel?: string; silverLabel?: string; bronzeLabel?: string };
  display?: { rowsPerScreen?: number; theme?: 'dark' | 'light'; showOrganizationLogo?: boolean; showTeamPhoto?: boolean; showOrganization?: boolean; showMembers?: boolean; nameTemplate?: string };
};
type ResolverData = { coverUrl?: string; frozenBoard: BoardVO; finalBoard: BoardVO; submissions: ResolverSubmission[]; resolutionSteps: ResolverStep[]; resolverSpeed?: number; resolverSingleStep?: boolean; resolverSettings?: ResolverSettings; medalConfig?: ResolverMedalConfig };
type PhotoRow = RankItem & { photo?: string; photoThumbnail?: string; organizationLogo?: string; hasTeamPhoto?: boolean; englishName?: string; coach?: string };
type Selection = { itemId: number; problemId: string };
type Frame = { screen: string; judged: Record<string, boolean>; selection: Selection | null; focusItemId: number | null; selectedIds: number[]; selectionType: string; award: number | null; awardGroupId?: number; groupAward: { participantIds: number[]; citation: string; photos: boolean; medal?: string | null; selections?: Record<string,string>; awardGroupId?: number } | null; scrollRow: number | null; listAtTop: boolean };
const emptyFrame = (): Frame => ({ screen: 'SPLASH', judged: {}, selection: null, focusItemId: null, selectedIds: [], selectionType: 'NORMAL', award: null, groupAward: null, scrollRow: 0, listAtTop: true });
type DisplayRow = PhotoRow & { visible: Record<string, ProblemStatus>; resolved: number; cost: number; initialIndex: number; displayRank: number };
const pairKey = (itemId: number, problemId: string) => `${itemId}:${problemId}`;
const accepted = (result: string) => ['AC', 'ACCEPTED', 'CORRECT'].includes((result || '').trim().toUpperCase());
const compileError = (result: string) => ['CE', 'COMPILE ERROR', 'COMPILATION ERROR'].includes((result || '').trim().toUpperCase());
const TEAM_HEADING_GAP = 6;

/** Authorized results are kept in memory and never stored in the URL or browser storage. */
export default function BoardResolver({ boardId, unfrozen, compact, onClose, preview = false }: {
  boardId: string; unfrozen: boolean; compact: boolean; onClose: () => void; preview?: boolean;
}) {
  const [data, setData] = useState<ResolverData | null>(null);
  const [password, setPassword] = useState('');
  const [messageApi, messageHolder] = message.useMessage();
  const [loading, setLoading] = useState(false);
  const openRequest = useRef<AbortController | null>(null);
  const [fontRevision, setFontRevision] = useState(0);
  const [frame, setFrame] = useState<Frame>(emptyFrame);
  const [history, setHistory] = useState<number[]>([0]);
  const [cursor, setCursor] = useState(0);
  const [position, setPosition] = useState(0);
  const [busy, setBusy] = useState(false);
  const runId = useRef(0);
  const busyRef = useRef(false);
  const finishDelay = useRef<(() => void) | null>(null);
  const [stepSpeed, setStepSpeed] = useState(1);
  const stepSpeedRef = useRef(1);
  const [scrollFactor, setScrollFactor] = useState(1);
  const [scrollPaused, setScrollPaused] = useState(false);
  const scrollPausedRef = useRef(false);
  const [showInfo, setShowInfo] = useState(false);
  const [fastMotion, setFastMotion] = useState(false);
  const resolverRef = useRef<HTMLDivElement>(null);
  const nativeActionRef = useRef<(action: ResolverAction) => void>(() => {});
  const [scrollTop, setScrollTop] = useState(0);
  const [viewportHeight, setViewportHeight] = useState(0);
  const [viewportWidth, setViewportWidth] = useState(1200);
  const [headerHeight, setHeaderHeight] = useState(0);
  const viewportRef = useRef<HTMLDivElement>(null);
  const headerRef = useRef<HTMLDivElement>(null);
  const rowElements = useRef(new Map<number, HTMLDivElement>());
  const rowAnimators = useRef(new Map<number, ResolverAnimator>());
  const movingSelections = useRef(new Map<number, string>());
  const [movingRowsInView, setMovingRowsInView] = useState<ReadonlySet<number>>(() => new Set());
  const previousSelection = useRef({ ids: [] as number[], type: 'NORMAL' });
  const scrollAnimator = useRef(new ResolverAnimator(0, RESOLVER_SCROLL_MOVEMENT));
  const wakeMotion = useRef<() => void>(() => {});
  const prefetchedPhotos = useRef(new Set<string>());
  const display = useMemo(() => ({ ...data?.resolverSettings?.display, theme: 'dark' as const }), [data]);
  const geometry = getResolverLayout(viewportHeight, headerHeight, viewportWidth, data?.frozenBoard.problems.length || 0, compact);
  const { rowHeight } = geometry;
  const fontMetrics = useMemo(() => {
    const context = typeof document === 'undefined' ? null : document.createElement('canvas').getContext('2d');
    const markerFont = `${geometry.rowFontSize * .78}px "Apple Color Emoji","Segoe UI Emoji","Noto Color Emoji",sans-serif`;
    const markerWidths = new Map<string, number>();
    if (context) {
      context.font = markerFont;
      for (const markers of ['⭐', '👧', '⭐👧']) {
        markerWidths.set(markers, context.measureText(markers).width);
      }
      context.font = `700 ${geometry.rowFontSize}px ResolverReference,ResolverFont,sans-serif`;
    }
    const measure = (text: string) => context?.measureText(text).width ?? text.length * geometry.rowFontSize * .56;
    return {
      rank: Math.round(measure('199 ')) + 8,
      rankText: Math.round(measure('199')),
      solved: Math.round(measure('99')),
      time: Math.round(measure('9999')),
      space: Math.round(measure(' ')),
      measure, markerFont, markerWidths,
    };
  }, [geometry.rowFontSize, fontRevision]);

  useEffect(() => {
    const remeasure = (event: FontFaceSetLoadEvent) => {
      if (event.fontfaces.some(font => /Resolver(?:Reference|Font)/.test(font.family))) {
        setFontRevision(value => value + 1);
      }
    };
    document.fonts.addEventListener('loadingdone', remeasure);
    return () => document.fonts.removeEventListener('loadingdone', remeasure);
  }, []);
  useEffect(() => () => openRequest.current?.abort(), []);

  const open = async () => {
    if (openRequest.current) return;
    const controller = new AbortController();
    openRequest.current = controller;
    setLoading(true);
    try {
      const endpoint = preview ? `/api/leaderboard/admin/${boardId}/resolver/preview` : `/api/leaderboard/${boardId}/resolver`;
      const response = await axios.post<{ code: number; data: ResolverData }>(endpoint, preview ? undefined : { password }, {
        timeout: 25_000, signal: controller.signal,
      });
      if (response.data.code !== 200 || !response.data.data) throw new Error('request failed');
      if (!Array.isArray(response.data.data.resolutionSteps) || !Array.isArray(response.data.data.submissions)) throw new Error('invalid resolver data');
      const records = new Map(response.data.data.submissions.map(item => [item.submissionId, item]));
      if (response.data.data.resolutionSteps.some(step => {
        if (step.type !== 'judge') return false;
        const record = step.submissionId == null ? undefined : records.get(step.submissionId);
        return !record || !record.frozen || record.participantId !== step.participantId || record.problemId !== step.problemId;
      })) throw new Error('invalid resolver data');
      const nextData = response.data.data;
      const initialSpeed = Math.min(4, Math.max(.25, nextData.resolverSpeed || 1));
      stepSpeedRef.current = initialSpeed;
      setStepSpeed(initialSpeed);
      const firstPause = nextData.resolutionSteps.findIndex(step => step.type === 'pause') + 1;
      setFrame(nextData.resolutionSteps.slice(0, firstPause).reduce(applyStep, emptyFrame()));
      setPosition(firstPause); setHistory([firstPause]); setCursor(0);
      setData(nextData);
      setPassword('');
    } catch (error) {
      if (controller.signal.aborted) return;
      if (axios.isAxiosError(error) && (error.code === 'ECONNABORTED' || error.code === 'ETIMEDOUT')) {
        messageApi.error('滚榜准备超时，请重试');
      } else if (axios.isAxiosError(error) && (error.response?.status === 429 || error.response?.status === 503)) {
        messageApi.warning('滚榜数据正在准备，请稍后重试');
      } else if (preview) {
        messageApi.error(axios.isAxiosError(error) ? error.response?.data?.msg || '无法开始滚榜测试' : '无法开始滚榜测试');
      } else {
        messageApi.error(error instanceof Error && error.message === 'invalid resolver data' ? 'Resolver data is incomplete. Update the server before starting.' : 'Unable to start resolver. Check the password and contest settings.');
      }
    } finally {
      openRequest.current = null;
      if (!controller.signal.aborted) setLoading(false);
    }
  };

  const submissionsByCell = useMemo(() => {
    const cells = new Map<string, ResolverSubmission[]>();
    for (const submission of data?.submissions || []) {
      if (!submission.frozen) continue;
      const key = pairKey(submission.participantId, submission.problemId);
      const list = cells.get(key) || [];
      list.push(submission);
      cells.set(key, list);
    }
    for (const list of cells.values()) list.sort((a, b) => a.timeMillis - b.timeMillis || a.submissionId - b.submissionId);
    return cells;
  }, [data]);
  const finalRows = useMemo(() => new Map((data?.finalBoard.rows || []).map(row => [row.itemId, row as PhotoRow])), [data]);
  const openingPause = useMemo(() => data ? openingScrollPause(data.resolutionSteps, data.frozenBoard.rows.length) : null, [data]);
  const openingScroll = frame.screen === 'SCOREBOARD' && openingPause !== null && position === openingPause;
  const openingScrollRef = useRef(false);
  useLayoutEffect(() => { openingScrollRef.current = openingScroll; }, [openingScroll]);
  const previousSteps = useMemo(() => {
    const last = new Map<ResolverStep['type'], ResolverStep>();
    return data?.resolutionSteps.map(step => {
      const previous = last.get(step.type);
      last.set(step.type, step);
      return previous;
    }) ?? [];
  }, [data]);
  const overallGroupName = data?.finalBoard.overallGroupName || '总榜';
  const awardResults = useMemo(() => data
    ? collectResolverAwards(data.resolutionSteps, overallGroupName, data.finalBoard.awardGroups ?? []) : [],
  [data, overallGroupName]);

  const rows = useMemo<DisplayRow[]>(() => {
    if (!data) return [];
    const next = data.frozenBoard.rows.map((base, initialIndex) => {
      const row = base as PhotoRow;
      const visible = { ...row.problemStatus };
      for (const problem of data.frozenBoard.problems) {
        const key = pairKey(row.itemId, problem.id);
        if (visible[problem.id]?.status !== 'PENDING') continue;
        const events = submissionsByCell.get(key) || [];
        const judged = events.filter(event => frame.judged[event.submissionId]);
        if (!judged.length) continue;
        const solved = judged.some(event => accepted(event.result));
        const remaining = events.length - judged.length;
        if (solved || remaining <= 0 || !events.length) {
          const final = finalRows.get(row.itemId)?.problemStatus?.[problem.id];
          if (final) visible[problem.id] = final; else delete visible[problem.id];
        } else {
          const initial = row.problemStatus[problem.id];
          const errors = judged.filter(event => event.penalized ?? (!accepted(event.result) && !compileError(event.result))).length;
          visible[problem.id] = { ...initial, status: 'PENDING', tryCount: remaining, score: (initial.score || 0) + errors };
        }
      }
      const solved = Object.values(visible).filter(status => status.status === 'AC');
      return { ...row, visible, initialIndex, resolved: solved.length, cost: resolverPenaltyMinutes(solved) };
    });
    const finalOrder = new Map(data.finalBoard.rows.map((row, index) => [row.itemId, index]));
    const settled = next.every(row => Object.values(row.visible).every(status => status.status !== 'PENDING'));
    next.sort((a, b) => compareResolverStandings(a, b) || (settled
      ? (finalOrder.get(a.itemId) ?? a.initialIndex) - (finalOrder.get(b.itemId) ?? b.initialIndex)
      : a.initialIndex - b.initialIndex));
    let officialCount = 0;
    let previous: (typeof next)[number] | undefined;
    let rank = 0;
    const plannedMedals = data.medalConfig ? allocateResolverMedals(next, data.medalConfig) : undefined;
    return next.map(row => {
      const unofficial = row.isStar || row.rank === -1;
      if (!unofficial) {
        officialCount++;
        if (!previous || previous.resolved !== row.resolved || previous.cost !== row.cost) rank = officialCount;
        previous = row;
      }
      const medal: RankItem['medal'] = unofficial || data.resolverSettings?.awards?.showMedals === false ? undefined
        : plannedMedals ? plannedMedals.get(row.itemId) : row.medal;
      return { ...row, isStar: unofficial, medal, displayRank: rank };
    });
  }, [data, finalRows, frame.judged, submissionsByCell]);

  // Replay the server's ICPC ResolverLogic steps; no client-side selection heuristic is used.
  const applyStep = useCallback((current: Frame, step: ResolverStep): Frame => {
    switch (step.type) {
      case 'screen': return { ...current, screen: step.screen || current.screen };
      case 'scrollTeamList': return { ...current, listAtTop: step.top !== false };
      case 'selectTeam':
        return { ...current, focusItemId: step.participantId ?? null, selectedIds: step.participantIds || (step.participantId == null ? [] : [step.participantId]), selectionType: step.selectionType || 'NORMAL' };
      case 'selectProblem':
      case 'selectSubmission':
        return { ...current, focusItemId: step.participantId ?? current.focusItemId,
          selection: step.participantId != null && step.problemId != null ? { itemId: step.participantId, problemId: step.problemId } : null,
        };
      case 'judge': {
        if (step.participantId == null || step.problemId == null || step.submissionId == null) return current;
        return { ...current, judged: { ...current.judged, [step.submissionId]: true } };
      }
      case 'award':
        return step.participantId == null ? current : { ...current, award: step.participantId, awardGroupId: step.awardGroupId };
      case 'listAward':
        return { ...current, groupAward: { participantIds: step.participantIds || [], citation: step.citation || '', photos: !!step.photos, medal: step.awardType === 'Medal' ? step.medal : null, selections: step.selections, awardGroupId: step.awardGroupId } };
      case 'scroll':
        return { ...current, scrollRow: step.row ?? null };
      default: return current;
    }
  }, []);

  // Step speed shortens waits only; visual animations always use their own clocks.
  const waitForDelay = useCallback((duration: number) => new Promise<void>(resolve => {
    let remaining = duration;
    let previous = performance.now();
    let animationFrame = 0;
    let timeout = 0;
    const finish = () => {
      cancelAnimationFrame(animationFrame);
      window.clearTimeout(timeout);
      if (finishDelay.current === finish) finishDelay.current = null;
      resolve();
    };
    const tick = (now: number) => {
      remaining -= Math.max(0, now - previous) * stepSpeedRef.current;
      previous = now;
      if (remaining <= 0) finish();
      else animationFrame = requestAnimationFrame(tick);
    };
    animationFrame = requestAnimationFrame(tick);
    timeout = window.setTimeout(finish, duration / .25 + 250);
    finishDelay.current = finish;
  }), []);

  // One keypress runs all actions up to the next official pause, including its delays.
  const advance = useCallback(async (fast = false) => {
    if (!data || busyRef.current || position >= data.resolutionSteps.length) return;
    setScrollPaused(false);
    scrollPausedRef.current = false;
    const token = ++runId.current;
    busyRef.current = true;
    setBusy(true);
    let next = position;
    let stepsThisTurn = 0;
    try {
      while (next < data.resolutionSteps.length) {
        const step = data.resolutionSteps[next++];
        if (step.type === 'pause') break;
        setFrame(current => applyStep(current, step));
        const delay = step.type === 'delay' ? (step.durationMs ?? RESOLVER_DELAY_MS[step.kind as keyof typeof RESOLVER_DELAY_MS] ?? 0) : 0;
        if (delay && !fast) {
          await waitForDelay(delay);
          stepsThisTurn = 0;
        } else if (++stepsThisTurn >= 128) {
          await new Promise<void>(resolve => window.setTimeout(resolve, 0));
          stepsThisTurn = 0;
        }
        if (runId.current !== token) return;
      }
      setPosition(next);
      setHistory(current => [...current.slice(0, cursor + 1), next]);
      setCursor(cursor + 1);
    } finally {
      if (runId.current === token) {
        busyRef.current = false; setBusy(false);
      }
    }
  }, [applyStep, cursor, data, position, waitForDelay]);
  const back = useCallback(async (fast = false) => {
    if (!data || !cursor || busyRef.current) return;
    setScrollPaused(false);
    scrollPausedRef.current = false;
    const target = history[cursor - 1];
    const token = ++runId.current;
    busyRef.current = true; setBusy(true);
    try {
      for (let index = position - 2; index >= target; index--) {
        const step = data.resolutionSteps[index];
        if (step.type === 'delay') {
          const delay = step.durationMs ?? RESOLVER_DELAY_MS[step.kind as keyof typeof RESOLVER_DELAY_MS] ?? 0;
          if (!fast && delay) await waitForDelay(delay);
        } else if (step.type === 'judge' && step.submissionId != null) {
          setFrame(current => { const judged = { ...current.judged }; delete judged[step.submissionId!]; return { ...current, judged }; });
        } else {
          const previous = previousSteps[index];
          if (previous) setFrame(current => applyStep(current, previous));
        }
        if (runId.current !== token) return;
      }
      setPosition(target); setCursor(cursor - 1);
    } finally {
      if (runId.current === token) {
        busyRef.current = false; setBusy(false);
      }
    }
  }, [applyStep, cursor, data, history, position, previousSteps, waitForDelay]);
  useEffect(() => () => { runId.current++; finishDelay.current?.(); }, []);
  const changeStepSpeed = useCallback((value: number) => {
    const next = Math.min(4, Math.max(.25, Math.round(value * 1000) / 1000));
    stepSpeedRef.current = next;
    setStepSpeed(next);
  }, []);
  const handleNativeAction = useCallback((action: ResolverAction) => {
    switch (action) {
      case 'forward': void advance(); break;
      case 'fastForward': void advance(true); break;
      case 'reverse': void back(); break;
      case 'fastReverse': void back(true); break;
      case 'quit': onClose(); break;
      case 'reset':
        if (busyRef.current) break;
        const firstPause = data ? data.resolutionSteps.findIndex(step => step.type === 'pause') + 1 : 0;
        setFastMotion(true); setFrame(data ? data.resolutionSteps.slice(0, firstPause).reduce(applyStep, emptyFrame()) : emptyFrame()); setPosition(firstPause); setHistory([firstPause]); setCursor(0);
        setScrollPaused(false); scrollPausedRef.current = false;
        viewportRef.current?.scrollTo({ top: 0, left: 0, behavior: 'instant' });
        requestAnimationFrame(() => requestAnimationFrame(() => setFastMotion(false)));
        break;
      case 'faster': changeStepSpeed(stepSpeedRef.current * 1.25); break;
      case 'slower': changeStepSpeed(stepSpeedRef.current / 1.25); break;
      case 'scrollFaster': setScrollFactor(value => value * 1.2); break;
      case 'scrollSlower': setScrollFactor(value => value * .8); break;
      case 'resetSpeed': changeStepSpeed(data?.resolverSpeed || 1); setScrollFactor(1); break;
      case 'pauseScroll':
        scrollPausedRef.current = !scrollPausedRef.current;
        setScrollPaused(scrollPausedRef.current);
        wakeMotion.current();
        break;
      case 'info': setShowInfo(value => !value); break;
      // The native S key switches loaded contests. One external board loads one contest.
      case 'screen': break;
    }
  }, [advance, applyStep, back, changeStepSpeed, data, onClose]);
  useEffect(() => { nativeActionRef.current = handleNativeAction; }, [handleNativeAction]);
  useEffect(() => {
    if (!data || !resolverRef.current) return;
    return installResolverInput(action => nativeActionRef.current(action), resolverRef.current, () => busyRef.current,
      () => stepSpeedRef.current, compact, () => !openingScrollRef.current || isAtScrollBottom(viewportRef.current));
  }, [data, compact]);
  useEffect(() => {
    const el = viewportRef.current;
    if (!el) return;
    const measure = () => {
      setViewportHeight(el.clientHeight);
      setViewportWidth(el.clientWidth);
      setHeaderHeight(headerRef.current?.offsetHeight || 0);
    };
    const observer = new ResizeObserver(measure);
    observer.observe(el);
    if (headerRef.current) observer.observe(headerRef.current);
    measure();
    return () => observer.disconnect();
  }, [data]);
  const motionOptions = useRef({ fastMotion, scrollFactor, openingScroll, selectedIds: frame.selectedIds, rowCount: rows.length });
  useLayoutEffect(() => {
    motionOptions.current = { fastMotion, scrollFactor, openingScroll, selectedIds: frame.selectedIds, rowCount: rows.length };
    wakeMotion.current();
  }, [fastMotion, scrollFactor, openingScroll, frame.selectedIds, rows.length]);
  useLayoutEffect(() => {
    for (const [index, row] of rows.entries()) {
      const animator = rowAnimators.current.get(row.itemId) || new ResolverAnimator(index, RESOLVER_ROW_MOVEMENT);
      animator.setTarget(index);
      if (fastMotion) animator.resetToTarget();
      rowAnimators.current.set(row.itemId, animator);
      const selectedType = frame.selectedIds.includes(row.itemId) ? frame.selectionType
        : previousSelection.current.ids.includes(row.itemId) ? previousSelection.current.type : undefined;
      if (animator.isMoving() && selectedType && !fastMotion && frame.screen === 'SCOREBOARD') movingSelections.current.set(row.itemId, selectedType);
      if (!animator.isMoving() || fastMotion || frame.screen !== 'SCOREBOARD') movingSelections.current.delete(row.itemId);
      const element = rowElements.current.get(row.itemId);
      const retained = movingSelections.current.get(row.itemId);
      if (element) {
        if (retained) element.dataset.motionSelection = retained;
        else delete element.dataset.motionSelection;
        element.style.zIndex = String(retained ? rows.length + 3 : frame.selectedIds.includes(row.itemId) ? rows.length + 2 : rows.length - index);
      }
    }
    previousSelection.current = { ids: frame.selectedIds, type: frame.selectionType };
    wakeMotion.current();
  }, [rows, fastMotion, frame.selectedIds, frame.selectionType, frame.screen]);
  useLayoutEffect(() => {
    if (frame.scrollRow === null) return;
    const viewport = viewportRef.current;
    const trailingRows = compact ? Math.min(2, geometry.visibleRows) : 3;
    const lastPage = compact ? rows.length - (viewportHeight - headerHeight) / rowHeight : Infinity;
    const target = openingScroll && viewport
      ? (viewport.scrollHeight - viewport.clientHeight) / rowHeight
      : Math.min(lastPage, frame.scrollRow - geometry.visibleRows + trailingRows);
    scrollAnimator.current.setTarget(Math.max(0, target));
    if (fastMotion) scrollAnimator.current.resetToTarget();
    wakeMotion.current();
  }, [frame.scrollRow, fastMotion, compact, geometry.visibleRows, rows.length, viewportHeight, headerHeight, rowHeight, openingScroll]);
  useLayoutEffect(() => {
    if (!compact || !frame.selection) return;
    const cell = rowElements.current.get(frame.selection.itemId)?.querySelector<HTMLElement>('.selected-submission');
    const grid = cell?.parentElement;
    if (!cell || !grid || grid.scrollHeight <= grid.clientHeight) return;
    if (cell.offsetTop < grid.scrollTop) grid.scrollTop = cell.offsetTop;
    else if (cell.offsetTop + cell.offsetHeight > grid.scrollTop + grid.clientHeight) grid.scrollTop = cell.offsetTop + cell.offsetHeight - grid.clientHeight;
  }, [compact, frame.selection, geometry.problemColumns, rowHeight]);
  useEffect(() => {
    // Native aboutToShow initializes team positions and snaps the scroll animator.
    if (frame.screen === 'SCOREBOARD') {
      for (const animator of rowAnimators.current.values()) animator.resetToTarget();
      scrollAnimator.current.resetToTarget();
    }
  }, [frame.screen]);
  useEffect(() => {
    if (!data || frame.screen !== 'SCOREBOARD') return;
    let id: number | null = null;
    let previous: number | undefined;
    let scrollRemainder = 0;
    let lastMoving: ReadonlySet<number> | undefined;
    const schedule = () => { if (id === null) id = requestAnimationFrame(tick); };
    const tick = (now: number) => {
      id = null;
      const wholeTime = Math.trunc(now);
      const delta = previous === undefined ? 0 : wholeTime - previous;
      previous = wholeTime;
      const options = motionOptions.current;
      const viewport = viewportRef.current;
      const top = viewport?.scrollTop ?? 0;
      const first = Math.floor(top / rowHeight) - 5;
      const last = Math.ceil((top + (viewport?.clientHeight ?? 0)) / rowHeight) + 5;
      const moving = new Set<number>();
      let rowsMoving = false;
      for (const [itemId, animator] of rowAnimators.current) {
        const wasMoving = animator.isMoving();
        if (options.fastMotion) animator.resetToTarget(); else animator.incrementTimeMs(delta);
        if (!animator.isMoving()) movingSelections.current.delete(itemId);
        else {
          rowsMoving = true;
          if (movingSelections.current.has(itemId) || (animator.getValue() >= first && animator.getValue() <= last)) moving.add(itemId);
        }
        const element = rowElements.current.get(itemId);
        if (element && (options.fastMotion || wasMoving || !lastMoving)) {
          element.style.transform = `translateY(${Math.trunc(animator.getValue() * rowHeight)}px)`;
          const retained = movingSelections.current.get(itemId);
          if (retained) element.dataset.motionSelection = retained;
          else delete element.dataset.motionSelection;
          element.style.zIndex = String(retained ? options.rowCount + 3 : options.selectedIds.includes(itemId) ? options.rowCount + 2 : options.rowCount - animator.getTarget());
        }
      }
      const previousMoving = lastMoving;
      if (!previousMoving || moving.size !== previousMoving.size || Array.from(moving).some(itemId => !previousMoving.has(itemId))) {
        lastMoving = moving;
        setMovingRowsInView(moving);
      }
      const scroll = scrollAnimator.current;
      if (options.fastMotion) scroll.resetToTarget();
      else if (!scrollPausedRef.current && scroll.isMoving()) {
        const elapsed = delta * options.scrollFactor * (options.openingScroll ? OPENING_SCROLL_SPEED : 1) + scrollRemainder;
        const millis = Math.trunc(elapsed);
        scrollRemainder = elapsed - millis;
        scroll.incrementTimeMs(millis);
      }
      const nextTop = Math.round(scroll.getValue() * rowHeight);
      if (viewport && viewport.scrollTop !== nextTop) viewport.scrollTop = nextTop;
      if (rowsMoving || (!scrollPausedRef.current && scroll.isMoving())) schedule();
      else previous = undefined;
    };
    wakeMotion.current = schedule;
    schedule();
    return () => {
      wakeMotion.current = () => {};
      if (id !== null) cancelAnimationFrame(id);
    };
  }, [data, frame.screen, rowHeight]);
  const awardSteps = useMemo(() => data?.resolutionSteps.flatMap((step, index) =>
    step.type === 'award' || (step.type === 'listAward' && step.photos) ? [{ step, index }] : []) ?? [], [data]);
  useEffect(() => {
    if (display?.showTeamPhoto === false) return;
    const next = awardSteps.findIndex(entry => entry.index >= position);
    if (next < 0) return;
    for (const { step } of awardSteps.slice(next, next + 2)) {
      for (const id of step.participantId != null ? [step.participantId] : (step.participantIds ?? []).slice(0, 3)) {
        const row = finalRows.get(id);
        const url = step.photos ? row?.photoThumbnail : row?.photo;
        if (!url || prefetchedPhotos.current.has(url)) continue;
        prefetchedPhotos.current.add(url);
        const image = new Image();
        image.fetchPriority = 'low';
        image.decoding = 'async';
        image.src = url;
      }
    }
  }, [awardSteps, display?.showTeamPhoto, finalRows, position]);

  if (!data) return <ConfigProvider theme={{ algorithm: antdTheme.darkAlgorithm, token: { colorBgElevated: '#121e2f', colorBgContainer: '#0b1220', colorPrimary: '#4d8ee8', colorText: '#f1f5f9' } }}>{messageHolder}<Modal open centered title={preview ? '测试滚榜' : compact ? '开始滚榜' : 'Start Resolver'} onCancel={onClose} onOk={() => void open()} okText={preview || compact ? '进入滚榜' : 'Start'} cancelText={preview || compact ? '取消' : undefined} confirmLoading={loading}>
    {preview ? <p>使用当前提交和已保存的滚榜配置预览。</p> : unfrozen ? <p>{compact ? '本场榜单已解封。' : 'The leaderboard is already unfrozen.'}</p> : <><p>{compact ? '请输入滚榜密码。' : 'Enter the resolver password.'}</p><Input.Password aria-label={compact ? '滚榜密码' : 'Resolver password'} value={password} onChange={event => setPassword(event.target.value)} onPressEnter={() => void open()} autoFocus /></>}
    <p>{compact ? '使用底部的「上一步」和「下一步」控制揭榜进度。' : 'Space / F / PageDown: next · Hold Space: continuous · ↑ / ↓: step speed · R / B / PageUp: previous · Shift+Q: exit'}</p>
  </Modal></ConfigProvider>;

  const awardRow = frame.award === null ? null : rows.find(row => row.itemId === frame.award);
  const officialRow = awardRow && finalRows.get(awardRow.itemId);
  const rankWidth = fontMetrics.rank;
  const logoWidth = display?.showOrganizationLogo === false ? 0 : geometry.logoWidth;
  const timeWidth = fontMetrics.time + fontMetrics.space + 8;
  const teamWidth = viewportWidth - rankWidth - logoWidth - fontMetrics.solved - timeWidth;
  const grid = `${rankWidth}px ${logoWidth}px minmax(0,1fr) ${fontMetrics.solved}px ${timeWidth}px`;
  const first = Math.max(0, Math.floor(scrollTop / rowHeight) - 5);
  const last = Math.ceil((scrollTop + viewportHeight) / rowHeight) + 5;
  const awardDisplayRow = awardRow ? {
    ...awardRow, displayRank: officialRow?.rank ?? awardRow.displayRank, name: decorateResolverTeamName(awardRow),
    coach: awardRow.coach || awardRow.advisor,
    firstSolveIds: data.frozenBoard.problems.filter(problem => officialRow?.problemStatus?.[problem.id]?.isFirstAc).map(problem => problem.id),
  } : null;
  const currentList = frame.groupAward;
  const onAwardList = !!currentList && ['TEAM_LIST', 'TEAM_LIST_PHOTO'].includes(frame.screen);
  const resultGroup = onAwardList ? data.finalBoard.awardGroups?.find(group => group.id === currentList.awardGroupId) : undefined;
  const groupStandings = resultGroup?.standings;
  const standingsById = new Map(groupStandings?.map(row => [row.itemId, row]));
  const awardListRows = onAwardList ? currentList.participantIds.flatMap(id => {
    const row = finalRows.get(id);
    if (!row) return [];
    const standing = standingsById.get(id);
    const displayRow = standing ? withAwardGroupStanding(row, standing) : row;
    return [{ ...displayRow, name: formatResolverName(displayRow, display?.nameTemplate) }];
  }) : [];
  const personal = data.finalBoard.isTeam === 0;
  return createPortal(<div className={`icpc-resolver theme-dark${compact ? ' resolver-compact' : ''}`} style={BOARD_RESULT_STYLE} role="dialog" aria-modal="true" aria-label={compact ? '比赛滚榜' : 'Contest resolver'} ref={resolverRef} tabIndex={-1} >
    <div className="resolver-stage">
    <div className="icpc-resolver-scroll" ref={viewportRef} aria-hidden={frame.screen !== 'SCOREBOARD'} onScroll={event => setScrollTop(event.currentTarget.scrollTop)}>
      <div className="icpc-resolver-table" style={{
        '--resolver-row-height': `${rowHeight}px`,
        '--resolver-row-font-size': `${geometry.rowFontSize}px`,
        '--resolver-marker-font': fontMetrics.markerFont,
        '--resolver-heading-gap': `${TEAM_HEADING_GAP}px`,
        '--resolver-status-size': `${geometry.statusFontSize}px`,
        '--resolver-problem-size': `${geometry.problemFontSize}px`,
        '--resolver-cube-height': `${geometry.cubeHeight}px`,
        '--resolver-cube-top': `${geometry.cubeTop}px`,
      } as React.CSSProperties}>
        <div ref={headerRef} className="icpc-resolver-head" style={compact ? undefined : { gridTemplateColumns: grid, height: Math.floor(viewportHeight / 50), fontSize: Math.floor(viewportHeight * .021) }}>
          {compact ? <><span>排名</span><span>{personal ? '姓名' : '队伍'}</span><span>过题 / 罚时</span></> : <><span style={{ marginLeft: 8, width: fontMetrics.rankText }}>Rank</span><span /><span>{personal ? 'Organization / Name' : 'Organization / Team'}</span><span>Solved</span><span style={{ paddingLeft: fontMetrics.space, paddingRight: 8 }}>Time</span></>}
        </div>
        <div className="icpc-resolver-body" style={{ height: (rows.length + (compact ? 0 : 3)) * rowHeight }}>
          {viewportHeight > 0 && rows.map((row, index) => {
            const selected = frame.selectedIds.includes(row.itemId);
            if (!selected && frame.selection?.itemId !== row.itemId && !movingRowsInView.has(row.itemId) && (index < first || index > last)) return null;
            const displayedName = formatResolverName(row, display?.nameTemplate);
            const markers = `${row.isStar ? '⭐' : ''}${row.isGirl ? '👧' : ''}`;
            const markerSpace = markers ? (fontMetrics.markerWidths.get(markers) ?? 0) + TEAM_HEADING_GAP : 0;
            const organization = row.organization || '—';
            const institutionWidth = Math.max(20, Math.min(teamWidth * .47 - markerSpace, fontMetrics.measure(organization) * .95));
            // The identity also has an 8px inset and a 2px divider after the flex gap.
            const identityWidth = Math.max(1, teamWidth - markerSpace - institutionWidth - TEAM_HEADING_GAP - 10);
            const members = row.memberInfos?.map(member => member.name).filter(Boolean).join('、') || row.members?.replace(/[,，]\s*/g, '、') || '';
            const rankBadge = <strong className={`icpc-resolver-rank resolver-rank-badge${!row.isStar && row.medal ? ` rank-${row.medal.toLowerCase()}` : ''}`} style={compact ? undefined : { marginLeft: 8, width: fontMetrics.rankText }}>{row.isStar ? '*' : row.displayRank}</strong>;
            const logo = display?.showOrganizationLogo !== false && row.organizationLogo && <img src={row.organizationLogo} alt="" decoding="async" />;
            const teamMarkers = markers && <span className="resolver-team-markers" aria-label={`${row.isStar ? '打星队伍 ' : ''}${row.isGirl ? '女生队伍' : ''}`}>{markers}</span>;
            const tiles = <div className="icpc-resolver-problems" style={{ gridTemplateColumns: `repeat(${geometry.problemColumns}, ${compact ? 'minmax(0, 1fr)' : `${geometry.cubeWidth}px`})` }}>
              {data.frozenBoard.problems.map(problem => {
                const status = row.visible[problem.id];
                const selectedSubmission = frame.selection?.itemId === row.itemId && frame.selection.problemId === problem.id;
                const label = resolverProblemLabel(problem.id, status);
                return <span key={problem.id} className={`icpc-resolver-cell ${status?.status || 'NONE'}${status?.isFirstAc ? ' first-ac' : ''}${selectedSubmission ? ' selected-submission' : ''}`} aria-label={`${problem.id}: ${label.label}${status?.isFirstAc ? ', First Solve' : ''}`}>
                  <span className="icpc-resolver-cell-fill">
                    {compact && <strong className="resolver-cell-letter">{problem.id}</strong>}
                    {label.attempted ? <><span className="resolver-attempts">{label.attempts}</span><span className="resolver-minutes">{label.minutes}</span></> : !compact && problem.id}
                  </span>
                </span>;
              })}
            </div>;
            return <div className={`icpc-resolver-row${selected ? ` selected selected-${frame.selectionType}` : ''}`} key={row.itemId} aria-label={displayedName} ref={element => {
              if (!element) { rowElements.current.delete(row.itemId); return; }
              rowElements.current.set(row.itemId, element);
              const animatedIndex = rowAnimators.current.get(row.itemId)?.getValue() ?? index;
              element.style.transform = `translateY(${Math.trunc(animatedIndex * rowHeight)}px)`;
            }} style={{ gridTemplateColumns: compact ? undefined : grid, zIndex: rows.length - index }}>
              {compact ? <>
                <div className="resolver-mobile-team">
                  {rankBadge}{logo}
                  <div className="resolver-mobile-identity">
                    <strong>{teamMarkers}{row.name}</strong>
                    <span>{[display.showOrganization !== false && row.organization, display.showMembers !== false && members].filter(Boolean).join(' · ')}</span>
                  </div>
                  <div className="resolver-mobile-score"><strong>{row.resolved} 题</strong><span>{row.cost}′</span></div>
                </div>
                {tiles}
              </> : <>
              {rankBadge}
              <div className="icpc-resolver-logo">{logo}</div>
              <div className="icpc-resolver-team">
                <div className="resolver-team-heading">
                  {teamMarkers}
                  <div className="resolver-institution" style={{ width: institutionWidth }}><strong style={{ transform: `scaleX(${Math.min(1, institutionWidth / Math.max(1, fontMetrics.measure(organization) * .95))})` }}>{organization}</strong></div>
                  <div className="resolver-team-identity">
                    <strong className="resolver-team-name" style={{ transform: `scaleX(${Math.min(1, identityWidth / Math.max(1, fontMetrics.measure(row.name) * .75))})` }}>{row.name}</strong>
                    <span className="resolver-team-members" style={{ transform: `scaleX(${Math.min(1, identityWidth / Math.max(1, fontMetrics.measure(members) * .45))})` }}>{members}</span>
                  </div>
                </div>
                {tiles}
              </div>
              <strong className="icpc-resolver-score">{row.resolved || ''}</strong><strong className="icpc-resolver-score" style={{ paddingLeft: fontMetrics.space, paddingRight: 8 }}>{row.resolved ? row.cost : ''}</strong>
              </>}
            </div>;
          })}
        </div>
      </div>
    </div>
    {frame.screen === 'TEAM_AWARD' && awardDisplayRow && <ResolverAwardView
      key={`${frame.awardGroupId ?? ''}-${awardDisplayRow.itemId}`} row={awardDisplayRow}
      groups={awardResults} display={display} personal={personal} />}
    {onAwardList && <ResolverGroupAwardView key={`${currentList.awardGroupId ?? ''}-${currentList.citation}-${currentList.photos}`} compact={compact} rows={awardListRows} citation={currentList.citation} photos={frame.screen === 'TEAM_LIST_PHOTO'} medal={currentList.medal} selections={currentList.selections} display={display} scrollToTop={frame.listAtTop} scrollPaused={scrollPaused} speed={scrollFactor} groupName={resultGroup?.name ?? overallGroupName} showRank={!!groupStandings} />}
    {frame.screen === 'SPLASH' && <ResolverSplash compact={compact} cover={data.coverUrl} title={data.frozenBoard.title} subtitle={data.frozenBoard.sessionName} pending={data.submissions.filter(sub => sub.frozen && !frame.judged[sub.submissionId]).length} />}
    {showInfo && frame.screen === 'SCOREBOARD' && frame.selection && <div className="icpc-resolver-info">
      <strong>{rows.find(row => row.itemId === frame.selection?.itemId)?.name} · {frame.selection.problemId}</strong>
      <div>{(submissionsByCell.get(pairKey(frame.selection.itemId, frame.selection.problemId)) || []).map(submission => <span key={submission.submissionId}>{Math.floor(submission.timeMillis / 60000)}: {frame.judged[submission.submissionId] ? submission.result : 'Pending'}　</span>)}</div>
      <small>Step speed {stepSpeed.toFixed(2)}× · ↑ faster / ↓ slower{scrollPaused ? ' · Scrolling paused' : ''}</small>
    </div>}

    </div>
    {compact && <nav className="resolver-mobile-controls" aria-label="滚榜播放控制">
      <button type="button" disabled={busy || cursor === 0} onClick={() => void back()}><LeftOutlined aria-hidden="true" />上一步</button>
      <button type="button" className="resolver-next" disabled={busy || position >= data.resolutionSteps.length} onClick={() => void advance()}>{position >= data.resolutionSteps.length ? '已结束' : busy ? '揭晓中…' : frame.screen === 'SPLASH' ? '开始揭榜' : '下一步'}<RightOutlined aria-hidden="true" /></button>
      <button type="button" onClick={onClose}>退出</button>
    </nav>}
  </div>, document.body);
}
