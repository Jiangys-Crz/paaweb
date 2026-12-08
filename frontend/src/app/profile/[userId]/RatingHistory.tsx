'use client';

import { Card, Empty, Typography } from 'antd';
import ReactECharts from 'echarts-for-react';
import { useMemo, useRef, useState } from 'react';
import type { RatingHistoryItem } from '@/types/rating';
import { ratingTiers } from '@/utils/ratingAppearance';
import styles from './rating-history.module.css';

const zone = 'Asia/Shanghai';
const fullDate = new Intl.DateTimeFormat('zh-CN', { timeZone: zone, dateStyle: 'medium', timeStyle: 'short', hourCycle: 'h23' });
const bands = ratingTiers.filter((tier, index) => !index || ratingTiers[index - 1].color !== tier.color);
const day = 86400000;

function toTime(value: string) {
  // The site's LocalDateTime values use the school timezone.
  const date = String(value).replace(' ', 'T');
  if (/^\d{4}-\d\d-\d\d$/.test(date)) return Date.parse(date + 'T00:00:00+08:00');
  return Date.parse(/(?:Z|[+-]\d\d:?\d\d)$/i.test(date) ? date : date + '+08:00');
}

function pointsFrom(history: RatingHistoryItem[]) {
  return history.map(row => ({ ...row, time: toTime(row.date) }))
    .filter(row => Number.isFinite(row.time) && Number.isInteger(row.oldRating) && row.oldRating >= 0
      && Number.isInteger(row.newRating) && row.newRating >= 0)
    .sort((a, b) => a.time - b.time);
}
type Point = ReturnType<typeof pointsFrom>[number];
const rankText = (p: Point) => p.rank == null ? '—' : `第 ${p.rank} 名` + (p.participants ? ` / ${p.participants}` : '');
const deltaText = (p: Point) => (p.newRating > p.oldRating ? '+' : '') + (p.newRating - p.oldRating);
const deltaClass = (p: Point) => p.newRating > p.oldRating ? styles.up : p.newRating < p.oldRating ? styles.down : styles.even;

function tooltip(points: Point[]) {
  const tip = document.createElement('div');
  tip.className = styles.tip;
  for (const point of points) {
    const title = document.createElement('strong');
    title.textContent = point.contestName;
    const fields = document.createElement('dl');
    for (const [label, value] of [
      ['结束时间', fullDate.format(point.time)], ['计分排名', rankText(point)],
      ['等级分', `${point.oldRating} → ${point.newRating}`], ['变化', deltaText(point)],
    ]) {
      const dt = document.createElement('dt'), dd = document.createElement('dd');
      dt.textContent = label;
      dd.textContent = value;
      if (label === '变化') dd.className = deltaClass(point);
      fields.append(dt, dd);
    }
    tip.append(title, fields);
  }
  return tip;
}

function historyOption(points: Point[], compact: boolean) {
  if (!points.length) return {};
  let low = points[0].newRating, high = low;
  for (const { newRating } of points) {
    low = Math.min(low, newRating);
    high = Math.max(high, newRating);
  }
  const pad = Math.max(75, (high - low) * 0.08);
  const unit = 10 ** Math.floor(Math.log10(pad));
  const min = Math.max(0, Math.floor((low - pad) / unit) * unit), max = Math.ceil((high + pad) / unit) * unit;
  const boundaries = bands.map(band => band.min).filter(tick => tick > min && tick < max);
  const ticks = boundaries.length > 1 ? [min, ...boundaries, max] : undefined;
  const first = points[0].time, last = points[points.length - 1].time, span = last - first;
  const dateLabel = new Intl.DateTimeFormat('zh-CN', { timeZone: zone, ...(span > 180 * day
    ? { year: 'numeric', month: 'short' } : span && span < day
      ? { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' } : { month: 'short', day: 'numeric' }) });
  const overlapping = new Map<string, Point[]>();
  const key = (p: Point) => p.time + '/' + p.newRating;
  const data = points.map((p, i) => {
    if (!overlapping.has(key(p))) overlapping.set(key(p), []);
    overlapping.get(key(p))!.push(p);
    const band = bands.findLast(tier => p.newRating >= tier.min)!;
    return { value: [span ? p.time : 0, p.newRating], symbolSize: i === points.length - 1 ? 9 : 7,
      itemStyle: { color: '#fff', borderWidth: 2, borderColor: band.color } };
  });
  const areas = bands.flatMap((band, i) => {
    const bottom = Math.max(min, band.min), top = Math.min(max, bands[i + 1]?.min ?? max);
    return bottom < top ? [[{ yAxis: bottom, itemStyle: { color: band.color, opacity: 0.26 } }, { yAxis: top }]] : [];
  });
  const ink = '#424c58', grid = 'rgba(64,79,94,.19)';
  return {
    animation: false,
    textStyle: { color: ink },
    grid: { top: 14, right: 16, bottom: 33, left: 44 },
    xAxis: {
      ...(span ? { type: 'time', min: first - span * 0.025, max: last + span * 0.025 } : { type: 'category', data: [first], boundaryGap: true }),
      splitNumber: compact ? 3 : 6, axisTick: { show: false },
      axisLabel: { color: ink, fontSize: 11, margin: 11, hideOverlap: true, formatter: (v: number) => dateLabel.format(span ? v : first) },
      splitLine: { show: true, lineStyle: { color: grid } }, axisLine: { lineStyle: { color: grid } },
    },
    yAxis: { type: 'value', min, max, splitNumber: 4, axisLabel: { color: ink, fontSize: 11, hideOverlap: true, customValues: ticks },
      splitLine: { lineStyle: { color: grid } }, axisTick: { show: false, customValues: ticks } },
    tooltip: { trigger: 'item', triggerOn: 'mousemove|click', confine: true, transitionDuration: 0, padding: 0,
      backgroundColor: '#fff', borderColor: grid, textStyle: { color: ink },
      extraCssText: 'max-width:calc(100% - 12px);white-space:normal;pointer-events:none;',
      formatter: ({ dataIndex }: { dataIndex: number }) => tooltip(overlapping.get(key(points[dataIndex]))!) },
    series: [{ type: 'line', data, showSymbol: true, showAllSymbol: true, symbol: 'circle', lineStyle: { color: '#e7971b', width: 2.5 },
      emphasis: { scale: 1.5 }, markArea: { silent: true, label: { show: false }, data: areas } }],
  };
}

export default function RatingHistory({ history }: { history: RatingHistoryItem[] }) {
  const points = useMemo(() => pointsFrom(history), [history]);
  const chart = useRef<ReactECharts>(null);
  const [narrow, setNarrow] = useState(false);
  const [announcement, setAnnouncement] = useState('');
  const position = useRef<number | null>(null);
  const option = useMemo(() => historyOption(points, narrow), [points, narrow]);

  function select(index: number) {
    const i = Math.min(points.length - 1, Math.max(0, index));
    position.current = i;
    chart.current?.getEchartsInstance()?.dispatchAction({ type: 'showTip', seriesIndex: 0, dataIndex: i });
    const p = points[i];
    setAnnouncement(`${p.contestName}，${fullDate.format(p.time)}，${rankText(p)}，等级分从 ${p.oldRating} 到 ${p.newRating}，变化 ${deltaText(p)}`);
  }
  const ref = useMemo(() => (node: HTMLDivElement | null) => {
    if (!node) return;
    const observer = new ResizeObserver(() => setNarrow(node.clientWidth < 500));
    observer.observe(node);
    return () => observer.disconnect();
  }, []);

  return <Card className="soft-panel analysis-chart-card" variant="borderless">
    <div className="panel-title-row"><Typography.Title level={4}>Rating 走势</Typography.Title>
      {!!points.length && <span className={styles.count}>{points.length} 场计分比赛</span>}
    </div>
    {!points.length ? <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无可展示的计分比赛记录" /> : <>
      <div ref={ref} className={styles.plot} tabIndex={0} role="group" aria-label="Rating 走势图，使用左右方向键逐场查看"
        onFocus={e => { if (e.currentTarget.matches(':focus-visible')) select(position.current ?? points.length - 1); }}
        onBlur={() => chart.current?.getEchartsInstance()?.dispatchAction({ type: 'hideTip' })}
        onKeyDown={event => {
          const index = position.current ?? points.length - 1;
          const moves: Record<string, number> = { ArrowLeft: index - 1, ArrowRight: index + 1, Home: 0, End: points.length - 1 };
          if (Object.hasOwn(moves, event.key)) { event.preventDefault(); select(moves[event.key]); }
          if (event.key === 'Escape') chart.current?.getEchartsInstance()?.dispatchAction({ type: 'hideTip' });
        }}>
        <ReactECharts ref={chart} option={option} notMerge style={{ width: '100%', height: '100%' }}
          onEvents={{ mouseover: ({ dataIndex, componentType }: { dataIndex: number; componentType: string }) => {
            if (componentType === 'series') position.current = dataIndex;
          } }} />
      </div>
      <span className={styles.reader} role="status">{announcement}</span>
      <details className={styles.details}><summary>比赛明细</summary><div className={styles.scroll}>
        <table><thead><tr>{['比赛', '结束时间', '计分排名', '赛前', '赛后', '变化'].map(label => <th scope="col" key={label}>{label}</th>)}</tr></thead>
          <tbody>{points.map((p, i) => <tr key={p.boardId ?? i}>
            <th scope="row">{p.contestName}</th><td>{fullDate.format(p.time)}</td><td>{rankText(p)}</td>
            <td>{p.oldRating}</td><td>{p.newRating}</td><td className={deltaClass(p)}>{deltaText(p)}</td>
          </tr>)}</tbody>
        </table>
      </div></details>
    </>}
  </Card>;
}
