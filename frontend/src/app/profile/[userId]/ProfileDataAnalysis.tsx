"use client";

import { Card, Empty, Select, Skeleton, Typography } from 'antd';
import ReactECharts from 'echarts-for-react';
import dayjs from 'dayjs';
import { useState } from 'react';
import type { RatingHistoryItem } from '@/types/rating';
import RatingHistory from './RatingHistory';
import PracticeHeatmap, { type HeatmapLevel } from '../../components/PracticeHeatmap';

const { Title } = Typography;

interface PlatformStat {
  name: string;
  count: number;
  color?: string;
}

interface DashboardData {
  totalSolved?: number;
  last7DaysSolved?: number;
  last30DaysSolved?: number;
  lastYearSolved?: number;
  platformStats?: PlatformStat[];
  dailyHeatmap?: [string, number][];
  maxDifficultyHeatmap?: [string, number][];
}

interface ProfileDataAnalysisProps {
  loading?: boolean;
  dashboard: DashboardData | null;
  ratingHistory: RatingHistoryItem[];
}

const difficultyLevels: HeatmapLevel[] = [
  { min: 3000, label: '3000+', color: '#aa0000' },
  { min: 2400, max: 2999, label: 'Red+', color: '#ff3333' },
  { min: 1900, max: 2399, label: 'Master', color: '#ff88ff' },
  { min: 1600, max: 1899, label: 'Expert', color: '#aaaaff' },
  { min: 1200, max: 1599, label: 'Pupil', color: '#77d977' },
  { max: 1199, label: 'Newbie', color: '#d2dae2' },
];

const ProfileDataAnalysis = ({ loading, dashboard, ratingHistory }: ProfileDataAnalysisProps) => {
  const [heatYear, setHeatYear] = useState(dayjs().year());

  const getHeatmapOption = (source: [string, number][] = [], isDifficulty: boolean) => ({
    tooltip: {
      position: 'top',
      formatter: (params: { data: [string, number] }) => (
        isDifficulty ? `${params.data[0]} 最大难度：${params.data[1]}` : `${params.data[0]}：${params.data[1]} 题`
      )
    },
    visualMap: isDifficulty ? {
      type: 'piecewise',
      orient: 'horizontal',
      left: 'center',
      bottom: 0,
      pieces: difficultyLevels,
      textStyle: { color: '#6d8495', fontSize: 10 }
    } : {
      type: 'piecewise',
      orient: 'horizontal',
      left: 'center',
      bottom: 0,
      pieces: [
        { min: 5, label: 'More', color: '#216e39' },
        { min: 3, max: 4, label: '3-4', color: '#30a14e' },
        { min: 1, max: 2, label: '1-2', color: '#9be9a8' },
        { value: 0, label: 'Less', color: '#e8eef3' }
      ],
      textStyle: { color: '#6d8495', fontSize: 10 }
    },
    calendar: {
      top: 26,
      left: 38,
      right: 22,
      cellSize: ['auto', 14],
      range: String(heatYear),
      itemStyle: { color: '#e8eef3', borderWidth: 2, borderColor: 'rgba(255,255,255,0.9)' },
      yearLabel: { show: false },
      dayLabel: { nameMap: 'en', firstDay: 1, color: '#7890a2' },
      monthLabel: { nameMap: 'en', color: '#7890a2' },
      splitLine: { show: false }
    },
    series: [{ type: 'heatmap', coordinateSystem: 'calendar', data: source }]
  });

  const yearOptions = Array.from({ length: 5 }, (_, index) => dayjs().year() - index).map(year => ({
    value: year,
    label: `${year}年`
  }));

  return (
    <Skeleton loading={loading} active paragraph={{ rows: 8 }}>
      <div className="profile-analysis">
        <RatingHistory history={ratingHistory} />

        <Card className="soft-panel analysis-chart-card practice-heatmap-card" variant="borderless">
          <div className="panel-title-row">
            <Title level={4}>年度刷题热力图</Title>
            <Select aria-label="热力图年份" value={heatYear} onChange={setHeatYear} options={yearOptions} style={{ width: 104 }} />
          </div>
          {dashboard ? (
            <PracticeHeatmap year={heatYear} solved={dashboard.dailyHeatmap} difficulty={dashboard.maxDifficultyHeatmap}
              difficultyLevels={difficultyLevels} desktop={(
                <>
                  <div className="heatmap-title">每日解题数</div>
                  <ReactECharts option={getHeatmapOption(dashboard.dailyHeatmap, false)} style={{ height: 180 }} />
                  <div className="heatmap-title">每日最大难度</div>
                  <ReactECharts option={getHeatmapOption(dashboard.maxDifficultyHeatmap, true)} style={{ height: 180 }} />
                </>
              )} />
          ) : <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无刷题数据" />}
        </Card>
      </div>
    </Skeleton>
  );
};

export default ProfileDataAnalysis;
