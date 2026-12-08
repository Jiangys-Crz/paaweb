"use client";

import TrainingTeachers, { type TrainingTeacher } from '@/app/components/TrainingTeachers';
import { Card, Col, Empty, List, Progress, Row, Skeleton, Space, Tag, Typography } from 'antd';
import { AudioOutlined, BookOutlined, CalendarOutlined, ClockCircleOutlined, TeamOutlined, UserOutlined } from '@ant-design/icons';
import axios from 'axios';
import dayjs from 'dayjs';
import { useRouter } from 'next/navigation';
import { useEffect, useState } from 'react';
import MobileActivityCard from '@/app/components/MobileActivityCard';
import { getTrainingStatus, orderTrainings } from '../activitySchedule';
import ActivityLayout from '../contest/ContestNav';

const { Title, Text } = Typography;

interface TrainingItem {
  trainId: number;
  name: string;
  signupStart: string;
  signupEnd: string;
  trainStart: string;
  trainEnd: string;
  termName: string;
  teachers?: TrainingTeacher[];
  teacherName: string;
  publisherName: string;
  signupCount: number;
  maxCount: number;
}

export default function ActivityTrainingPage() {
  const router = useRouter();
  const [filter, setFilter] = useState(0);
  const [list, setList] = useState<TrainingItem[]>([]);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    axios.get('/api/training/list').then(res => {
      setList(orderTrainings<TrainingItem>(res.data.data || []));
    }).finally(() => setLoading(false));
  }, []);

  return (
    <ActivityLayout>
      <section className="activity-content">
        <div className="activity-toolbar">
          <Title level={3}>培训</Title>
        </div>
        <div className="public-segment public-training-filter" role="group" aria-label="培训状态">
          {['全部培训', '正在报名', '即将报名', '已结束'].map((label, index) => {
            const value = [0, 1, 2, 5][index];
            return <button key={label} type="button" aria-pressed={filter === value} onClick={() => setFilter(value)}>{label}</button>;
          })}
        </div>
        <Skeleton loading={loading} active paragraph={{ rows: 8 }}>
          {list.length ? (
            <List
              locale={{ emptyText: '暂无符合条件的培训' }}
              dataSource={filter ? list.filter(item => getTrainingStatus(item).order === filter) : list}
              renderItem={item => {
                const status = getTrainingStatus(item);
                const percent = item.maxCount > 0 ? Math.min(100, Math.round((item.signupCount / item.maxCount) * 100)) : 0;
                return (
                  <List.Item className="activity-list-entry">
                    <MobileActivityCard href={`/training/${item.trainId}`} name={item.name} start={item.trainStart} deadline={item.signupEnd} status={status.text} open={status.order === 1} detail={<TrainingTeachers teachers={item.teachers} fallback={item.teacherName || item.termName} />} count={item.signupCount} limit={item.maxCount} />
                    <div className="public-desktop-activity" style={{ width: '100%' }}>
                      <Card
                        className="bits-card training-card uniform-activity-card"
                        variant="borderless"
                        hoverable
                        onClick={() => router.push(`/training/${item.trainId}`)}
                      >
                        <Row gutter={[18, 14]} align="middle" style={{ width: '100%' }}>
                          <Col xs={24} md={18}>
                            <div style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 8, flexWrap: 'wrap' }}>
                              <Text strong className="activity-list-title" style={{ margin: 0, fontSize: 18, color: '#17212b' }}>
                                {item.name}
                              </Text>
                              <Tag color={status.color} style={{ margin: 0 }}>{status.text}</Tag>
                            </div>
                            <Space wrap className="activity-meta-row" style={{ marginBottom: 8, gap: '8px 16px' }}>
                              <span><CalendarOutlined /> 学期：{item.termName}</span>
                              <span><UserOutlined /> 讲师：<TrainingTeachers teachers={item.teachers} fallback={item.teacherName} /></span>
                              <span><AudioOutlined /> 发布：{item.publisherName}</span>
                            </Space>
                            <Space className="activity-time-row" direction="vertical" style={{ display: 'flex', marginTop: 0 }}>
                              <span><ClockCircleOutlined /> 报名：{dayjs(item.signupStart).format('YYYY-MM-DD HH:mm')} ~ {dayjs(item.signupEnd).format('YYYY-MM-DD HH:mm')}</span>
                              <span><ClockCircleOutlined /> 课程：{dayjs(item.trainStart).format('YYYY-MM-DD HH:mm')} ~ {dayjs(item.trainEnd).format('YYYY-MM-DD HH:mm')}</span>
                            </Space>
                          </Col>
                          <Col xs={24} md={6}>
                            <div className="signup-progress">
                              <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 4 }}>
                                <span>报名人数</span>
                                <span style={{ fontWeight: 700, color: '#262626' }}>{item.signupCount}/{item.maxCount}</span>
                              </div>
                              <Progress percent={percent} showInfo={false} />
                            </div>
                          </Col>
                        </Row>
                      </Card>
                    </div>
                  </List.Item>
                );
              }}
            />
          ) : <Empty description="暂无培训安排" />}
        </Skeleton>
      </section>
    </ActivityLayout>
  );
}
