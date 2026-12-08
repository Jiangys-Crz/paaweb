"use client";

import { Badge, Card, Col, Empty, Input, List, Progress, Row, Skeleton, Space, Tabs, Tag, Typography } from 'antd';
import { CalendarOutlined, ClockCircleOutlined, SearchOutlined, TrophyOutlined } from '@ant-design/icons';
import axios from 'axios';
import dayjs from 'dayjs';
import { useRouter } from 'next/navigation';
import { useEffect, useMemo, useState } from 'react';
import MobileActivityCard from '@/app/components/MobileActivityCard';
import { getEventStatus, orderEvents } from '../../activitySchedule';
import ActivityLayout from '../ContestNav';

const { Title, Text } = Typography;

interface EventItem {
  eventId: number;
  name: string;
  categoryName?: string;
  isTeam?: number;
  signupStart: string;
  signupEnd: string;
  eventStart: string;
  eventEnd: string;
  signupCount: number;
  maxSignup: number;
}

export default function ActivitySignupPage() {
  const router = useRouter();
  const [keyword, setKeyword] = useState('');
  const [activeTab, setActiveTab] = useState('all');
  const [list, setList] = useState<EventItem[]>([]);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    axios.get('/api/event/list').then(res => {
      setList(orderEvents<EventItem>(res.data.data || []));
    }).finally(() => setLoading(false));
  }, []);

  const filtered = useMemo(() => list.filter(item => {
    const hit = !keyword || item.name.toLowerCase().includes(keyword.toLowerCase()) || item.categoryName?.toLowerCase().includes(keyword.toLowerCase());
    const status = getEventStatus(item).status;
    const tabHit = activeTab === 'all' || activeTab === status || (activeTab === 'ended' && status === 'ended');
    return hit && tabHit;
  }), [activeTab, keyword, list]);

  return (
    <ActivityLayout>
      <section className="activity-content">
        <div className="activity-toolbar">
          <Title level={3}>比赛报名</Title>
          <Input className="bits-input" prefix={<SearchOutlined />} allowClear placeholder="搜索比赛名称" value={keyword} onChange={event => setKeyword(event.target.value)} />
        </div>
        <Tabs activeKey={activeTab} onChange={setActiveTab} items={[{ key: 'all', label: '全部赛事' }, { key: 'registering', label: '正在报名' }, { key: 'pending', label: '即将开始' }, { key: 'ended', label: '历史赛事' }]} />
        <Skeleton loading={loading} active paragraph={{ rows: 8 }}>
          {filtered.length ? (
            <List dataSource={filtered} renderItem={item => {
              const status = getEventStatus(item);
              const percent = item.maxSignup > 0 ? Math.min(100, Math.round((item.signupCount / item.maxSignup) * 100)) : 0;
              return (
                <List.Item className="activity-list-entry">
                  <MobileActivityCard href={`/contest/signup/${item.eventId}`} name={item.name} start={item.eventStart} deadline={item.signupEnd} status={status.text} open={status.status === 'registering'} detail={item.isTeam ? '团队赛' : '个人赛'} count={item.signupCount} limit={item.maxSignup} />
                  <div className="public-desktop-activity" style={{ width: '100%' }}>
                    <Badge.Ribbon text={status.text} color={status.color}>
                      <Card className="bits-card activity-list-card uniform-activity-card" variant="borderless" hoverable onClick={() => router.push(`/contest/signup/${item.eventId}`)}>
                        <Row gutter={[18, 14]} align="middle">
                          <Col xs={24} md={18}>
                            <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 8, flexWrap: 'wrap' }}>
                              <Text strong className="activity-list-title" style={{ margin: 0, fontSize: 18, color: '#17212b' }}>
                                {item.name}
                              </Text>
                              <Tag color={item.isTeam ? 'purple' : 'blue'} style={{ margin: 0 }}>{item.isTeam ? '团队赛' : '个人赛'}</Tag>
                              {item.categoryName && <Tag style={{ margin: 0 }}>{item.categoryName}</Tag>}
                            </div>
                            <Space className="activity-time-row" direction="vertical" style={{ display: 'flex', marginTop: 0 }}>
                              <span><ClockCircleOutlined /> 报名：{dayjs(item.signupStart).format('YYYY-MM-DD HH:mm')} ~ {dayjs(item.signupEnd).format('YYYY-MM-DD HH:mm')}</span>
                              <span><CalendarOutlined /> 比赛：{dayjs(item.eventStart).format('YYYY-MM-DD HH:mm')} ~ {dayjs(item.eventEnd).format('YYYY-MM-DD HH:mm')}</span>
                            </Space>
                          </Col>
                          <Col xs={24} md={6}>
                            <div className="signup-progress"><span>{item.signupCount}/{item.maxSignup}</span><Progress percent={percent} showInfo={false} /></div>
                          </Col>
                        </Row>
                      </Card>
                    </Badge.Ribbon>
                  </div>
                </List.Item>
              );
            }} />
          ) : <Empty description="暂无相关赛事" />}
        </Skeleton>
      </section>
    </ActivityLayout>
  );
}
