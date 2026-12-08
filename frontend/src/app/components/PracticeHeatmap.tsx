'use client';

import { LeftOutlined, RightOutlined } from '@ant-design/icons';
import { useRef, useState, useSyncExternalStore, type CSSProperties, type ReactNode } from 'react';
import './practice-heatmap.css';

export type HeatmapLevel = {
  min?: number;
  max?: number;
  value?: number;
  label: string;
  color: string;
};

type PracticeHeatmapProps = {
  year: number;
  solved?: [string, number][];
  difficulty?: [string, number][];
  difficultyLevels: HeatmapLevel[];
  desktop: ReactNode;
};

const mobileQuery = '(max-width: 767px)';
const months = Array.from({ length: 12 }, (_, index) => index + 1);
const weekdays = ['一', '二', '三', '四', '五', '六', '日'];
const dayOffsetByKey: Readonly<Record<string, number | undefined>> = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -7, ArrowDown: 7 };
const emptyColor = '#e8eef3';
const solvedLevels: HeatmapLevel[] = [
  { value: 0, label: '0 题', color: emptyColor },
  { min: 1, max: 2, label: '1–2 题', color: '#9be9a8' },
  { min: 3, max: 4, label: '3–4 题', color: '#30a14e' },
  { min: 5, label: '5 题及以上', color: '#216e39' },
];

function subscribe(listener: () => void) {
  const media = window.matchMedia(mobileQuery);
  media.addEventListener('change', listener);
  return () => media.removeEventListener('change', listener);
}

function getMobileSnapshot() {
  return window.matchMedia(mobileQuery).matches;
}

function initialMonth(year: number) {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Shanghai', year: 'numeric', month: 'numeric',
  }).formatToParts();
  const currentYear = Number(parts.find(part => part.type === 'year')?.value);
  return year === currentYear ? Number(parts.find(part => part.type === 'month')?.value) : 1;
}

function levelLabel({ min, max, label }: HeatmapLevel) {
  if (min === undefined) return max === undefined ? label : `≤${max}`;
  return max === undefined ? `${min}+` : `${min}–${max}`;
}

function cellColors(color: string): CSSProperties {
  const [red, green, blue] = [1, 3, 5].map(offset => {
    const channel = parseInt(color.slice(offset, offset + 2), 16) / 255;
    return channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4;
  });
  return { backgroundColor: color, color: 0.2126 * red + 0.7152 * green + 0.0722 * blue > 0.179 ? '#000' : '#fff' };
}

function MonthlyHeatmap({ year, solved, difficulty, difficultyLevels }: Omit<PracticeHeatmapProps, 'desktop'>) {
  const [month, setMonth] = useState(() => initialMonth(year));
  const [mode, setMode] = useState<'solved' | 'difficulty'>('solved');
  const [selectedDay, setSelectedDay] = useState(1);
  const calendar = useRef<HTMLDivElement>(null);
  const monthKey = `${year}-${String(month).padStart(2, '0')}-`;
  const solvedByDay = new Map(solved?.filter(([date]) => date.startsWith(monthKey)));
  const difficultyByDay = new Map(difficulty?.filter(([date]) => date.startsWith(monthKey)));
  const daysInMonth = new Date(Date.UTC(year, month, 0)).getUTCDate();
  const firstWeekday = (new Date(Date.UTC(year, month - 1, 1)).getUTCDay() + 6) % 7;
  const levels = mode === 'solved' ? solvedLevels : difficultyLevels;
  const legend = mode === 'solved' ? solvedLevels : [
    { label: '无难度记录', color: emptyColor },
    ...[...difficultyLevels].reverse().map(level => ({ ...level, label: levelLabel(level) })),
  ];

  const changeMonth = (nextMonth: number) => {
    setMonth(nextMonth);
    setSelectedDay(1);
  };

  const dateDetails = (day: number) => {
    const key = `${monthKey}${String(day).padStart(2, '0')}`;
    const solvedCount = solvedByDay.get(key) ?? 0;
    const maxDifficulty = difficultyByDay.get(key);
    const value = mode === 'solved' ? solvedCount : maxDifficulty;
    const level = value === undefined ? undefined : levels.find(item => (
      (item.value === undefined || value === item.value)
      && (item.min === undefined || value >= item.min)
      && (item.max === undefined || value <= item.max)
    ));
    return { date: `${year}年${month}月${day}日`, solvedCount, maxDifficulty, color: level?.color ?? emptyColor };
  };

  const selected = dateDetails(selectedDay);
  return (
    <section className="practice-heatmap-monthly" aria-label="刷题月历">
      <div className="practice-heatmap-metrics" role="group" aria-label="统计指标">
        <button type="button" aria-pressed={mode === 'solved'} onClick={() => setMode('solved')}>每日解题数</button>
        <button type="button" aria-pressed={mode === 'difficulty'} onClick={() => setMode('difficulty')}>每日最大难度</button>
      </div>
      <div className="practice-heatmap-month-controls">
        <button type="button" aria-label="上个月" disabled={month === 1} onClick={() => changeMonth(month - 1)}><LeftOutlined /></button>
        <select aria-label="热力图月份" value={month} onChange={event => changeMonth(Number(event.target.value))}>
          {months.map(value => <option key={value} value={value}>{value}月</option>)}
        </select>
        <button type="button" aria-label="下个月" disabled={month === 12} onClick={() => changeMonth(month + 1)}><RightOutlined /></button>
      </div>
      <div className="practice-heatmap-calendar" role="group" aria-label={`${year}年${month}月`} ref={calendar}>
        {weekdays.map(weekday => <span className="practice-heatmap-weekday" aria-hidden="true" key={weekday}>周{weekday}</span>)}
        {Array.from({ length: daysInMonth }, (_, index) => {
          const day = index + 1;
          const { date, solvedCount, maxDifficulty, color } = dateDetails(day);
          const detail = mode === 'solved' ? `解题 ${solvedCount} 题` : `最高难度 ${maxDifficulty ?? '无记录'}`;
          return (
            <button
              type="button"
              key={day}
              data-day={day}
              aria-label={`${date}，${detail}`}
              aria-pressed={day === selectedDay}
              tabIndex={day === selectedDay ? 0 : -1}
              style={{ ...cellColors(color), gridColumnStart: index === 0 ? firstWeekday + 1 : undefined }}
              onClick={() => setSelectedDay(day)}
              onKeyDown={event => {
                const dayOffset = dayOffsetByKey[event.key];
                if (dayOffset === undefined) return;
                event.preventDefault();
                const nextDay = Math.max(1, Math.min(daysInMonth, day + dayOffset));
                setSelectedDay(nextDay);
                calendar.current?.querySelector<HTMLButtonElement>(`[data-day="${nextDay}"]`)?.focus();
              }}
            >{day}</button>
          );
        })}
      </div>
      <p className="practice-heatmap-day-detail" role="status">
        <strong>{selected.date}</strong>
        <span>解题 {selected.solvedCount} 题</span>
        <span>{selected.maxDifficulty === undefined ? '无难度记录' : `最高难度 ${selected.maxDifficulty}`}</span>
      </p>
      <ul className="practice-heatmap-legend" role="list" aria-label="颜色图例">
        {legend.map(({ label, color }) => <li key={label}><i aria-hidden="true" style={{ backgroundColor: color }} />{label}</li>)}
      </ul>
    </section>
  );
}

export default function PracticeHeatmap({ desktop, ...props }: PracticeHeatmapProps) {
  const mobile = useSyncExternalStore(subscribe, getMobileSnapshot, () => false);
  return mobile ? <MonthlyHeatmap key={props.year} {...props} /> : <div className="practice-heatmap-desktop">{desktop}</div>;
}
