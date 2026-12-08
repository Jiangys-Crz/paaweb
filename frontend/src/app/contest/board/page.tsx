"use client";

import { Alert, Button, Card, Col, Empty, Input, List, Pagination, Row, Select, Skeleton, Space, Tag, Typography } from 'antd';
import { CalendarOutlined, EyeOutlined, SearchOutlined, UserOutlined } from '@ant-design/icons';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useEffect, useState } from 'react';
import type { ExternalBoardListPage, ExternalBoardSummary } from '@/types/leaderboard';
import { listPublicBoardPage } from '@/services/leaderboard.service';
import { formatBoardSummaryTitle } from '@/app/utils/boardTitles';
import { boardTimeMs, formatBoardTime } from '@/app/utils/boardClock';
import { useBoardClock } from '@/app/utils/useBoardClock';
import ActivityLayout from '../ContestNav';

const { Title, Text } = Typography;

const getStatusTag = (event: ExternalBoardSummary, now: number | null) => {
  const start = boardTimeMs(event.actualStartTime || event.eventStart);
  const end = boardTimeMs(event.actualEndTime || event.eventEnd);
  if (now === null || !Number.isFinite(start) || !Number.isFinite(end)) return null;
  if (now < start) return <Tag color="gold">未开始</Tag>;
  if (now > end) return <Tag color="green">已结束</Tag>;
  const freeze = event.freezeTime ? boardTimeMs(event.freezeTime) : end - 3_600_000;
  if (event.unfrozen === false && now > freeze) return <Tag color="red">封榜中</Tag>;
  return <Tag color="blue">进行中</Tag>;
};

export default function BoardListPage() {
  const router = useRouter();
  const [query, setQuery] = useState({ season: 'latest', keyword: '', page: 1, pageSize: 50 });
  const [result, setResult] = useState<ExternalBoardListPage | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const now = useBoardClock(Boolean(result?.boards.length));

  useEffect(() => {
    const request = new AbortController();
    listPublicBoardPage(query, request.signal).then(({ data }) => {
      if (request.signal.aborted) return;
      if (data.code !== 200 || !data.data) throw new Error();
      setResult(data.data);
    }).catch(() => {
      if (!request.signal.aborted) setError('榜单加载失败，请刷新页面重试。');
    }).finally(() => {
      if (!request.signal.aborted) setLoading(false);
    });
    return () => request.abort();
  }, [query]);

  const updateQuery = (next: Partial<typeof query>) => {
    setLoading(true);
    setError('');
    setQuery(current => ({ ...current, ...next }));
  };
  const latest = result?.seasons[0];
  const seasons = [
    { value: 'all', label: '全部赛季' },
    { value: 'latest', label: latest ? `${latest}赛季` : '最新赛季' },
    ...(result?.seasons.slice(1).map(season => ({ value: season, label: `${season}赛季` })) ?? []),
  ];

  return (
    <ActivityLayout>
      <section className="activity-content">
        <div className="activity-toolbar board-list-toolbar">
          <Title level={3} style={{ whiteSpace: 'nowrap' }}>外榜</Title>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0, width: 'min(100%, 480px)' }}>
            <Select className="bits-select" aria-label="赛季" style={{ width: '12em', flexShrink: 0 }} value={query.season}
              options={seasons} onChange={season => updateQuery({ season, page: 1 })} />
            <Input className="bits-input" aria-label="搜索榜单" style={{ minWidth: 0 }} prefix={<SearchOutlined />} allowClear placeholder="搜索榜单"
              value={query.keyword} onChange={event => updateQuery({ keyword: event.target.value, page: 1 })} />
          </div>
        </div>
        {error && <Alert type="error" showIcon title={error} style={{ marginBottom: 16 }} />}
        <Skeleton loading={loading} active paragraph={{ rows: 8 }}>
          {!error && (result?.boards.length ? <>
            <List rowKey="boardId" dataSource={result.boards} renderItem={item => (
              <List.Item className="activity-list-entry">
                <Link className="public-board-entry" href={`/contest/board/${item.boardId}`}>
                  <span className="public-board-when"><CalendarOutlined aria-hidden="true" /> {formatBoardTime(item.actualStartTime || item.eventStart, 'YYYY-MM-DD HH:mm')}</span>
                  <strong>{formatBoardSummaryTitle(item)}</strong>
                  <span className="public-board-terms">{getStatusTag(item, now)}{item.type && <span>{item.type}</span>}<span>{item.signupCount || 0} {item.isTeam ? '队' : '人'}参赛</span></span>
                </Link>
                <div className="public-desktop-activity" style={{ width: '100%' }}>
                  <Card className="bits-card board-list-card uniform-activity-card" variant="borderless" hoverable onClick={() => router.push(`/contest/board/${item.boardId}`)}>
                    <Row gutter={[18, 14]} align="middle" style={{ width: '100%' }}>
                      <Col xs={24} md={18}>
                        <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 8, flexWrap: 'wrap' }}>
                          <Text strong className="activity-list-title" style={{ margin: 0, fontSize: 18, color: '#17212b' }}>
                            {formatBoardSummaryTitle(item)}
                          </Text>
                          <Tag color="orange" style={{ margin: 0 }}>外榜</Tag>
                          {getStatusTag(item, now)}
                          {item.type && <Tag color="geekblue" style={{ margin: 0 }}>{item.type}</Tag>}
                        </div>
                        <Space wrap className="activity-meta-row" style={{ marginBottom: 0, gap: '8px 16px' }}>
                          <span><CalendarOutlined /> 比赛：{formatBoardTime(item.actualStartTime || item.eventStart, 'YYYY-MM-DD HH:mm')} ~ {formatBoardTime(item.actualEndTime || item.eventEnd, 'YYYY-MM-DD HH:mm')}</span>
                          <span><UserOutlined /> 参赛数：{item.signupCount || 0} {item.isTeam ? '队' : '人'}</span>
                          <Tag style={{ margin: 0 }}>{item.isTeam ? '团队赛' : '个人赛'}</Tag>
                        </Space>
                      </Col>
                      <Col xs={24} md={6} style={{ display: 'flex', justifyContent: 'flex-end' }}>
                        <Button type="primary" className="bits-primary-button" icon={<EyeOutlined />} style={{ minWidth: 120 }}>
                          查看榜单
                        </Button>
                      </Col>
                    </Row>
                  </Card>
                </div>
              </List.Item>
            )} />
            <Pagination align="end" style={{ marginTop: 12 }} current={result.page} pageSize={result.pageSize}
              total={result.total} hideOnSinglePage showSizeChanger={false} onChange={page => updateQuery({ page })} />
          </> : <Empty description={query.keyword.trim() ? '没有匹配的榜单' : '暂无开放榜单'} />)}
        </Skeleton>
      </section>
    </ActivityLayout>
  );
}
