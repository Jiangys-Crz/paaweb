"use client";

import React, { useEffect, useMemo, useState } from 'react';
import { Button, Card, Col, Empty, Input, Row, Skeleton, Space, Tag, Typography } from 'antd';
import { ArrowRightOutlined, SearchOutlined, TrophyOutlined } from '@ant-design/icons';
import axios from 'axios';
import SiteHeader from '../components/SiteHeader';
import PageLoader from '../components/PageLoader';
import Link from 'next/link';
import { availableHonorYears, compareHonorPeriods, fetchHonorTerms, itemYear, honorPeriodLabel, type SchoolTerm } from './academicYears';
import HonorYearSelect from './HonorYearSelect';

const { Title, Paragraph } = Typography;

// A single honor item stored in sys_intro content JSON array
interface HonorItem {
  uid: string;
  imageUrl: string;
  title?: string;
  academicYear?: string;
  termName?: string;
  sortOrder?: number;
}

const HonorWallClient = () => {
  const [rawHonors, setRawHonors] = useState<HonorItem[]>([]);
  const [terms, setTerms] = useState<SchoolTerm[]>([]);
  const [selectedYear, setSelectedYear] = useState('all');
  const [loading, setLoading] = useState(true);
  const [keyword, setKeyword] = useState('');

  useEffect(() => {
    const abort = new AbortController();
    fetchHonorTerms(abort.signal)
      .then(list => { if (!abort.signal.aborted) setTerms(list); })
      .catch(() => { /* Tagged honors remain available if the school calendar is unavailable. */ });
    return () => abort.abort();
  }, []);

  useEffect(() => {
    const abort = new AbortController();
    const fetchAll = async () => {
      setLoading(true);
      try {
        const honorsRes = await axios.get<{ code: number; data?: { content?: string } }>('/api/intro/honors', { signal: abort.signal });

        // Parse honors JSON
        let parsed: HonorItem[] = [];
        if (honorsRes.data.code === 200 && honorsRes.data.data?.content) {
          try {
            const arr = JSON.parse(honorsRes.data.data.content);
            if (Array.isArray(arr)) parsed = arr.filter(h => h && typeof h === 'object');
          } catch (e) {
            console.error('荣誉墙数据解析失败', e);
          }
        }
        if (!abort.signal.aborted) {
          setRawHonors(parsed);
        }
      } catch (error) {
        if (!abort.signal.aborted) console.error(error);
      } finally {
        if (!abort.signal.aborted) setLoading(false);
      }
    };
    void fetchAll();
    return () => abort.abort();
  }, []);

  // 2. Filter + sort client-side
  const filteredHonors = useMemo(() => {
    let list = rawHonors;

    // Academic year filter
    if (selectedYear && selectedYear !== 'all') {
      list = list.filter(h => itemYear(h) === selectedYear);
    }

    // Keyword filter
    if (keyword.trim()) {
      const q = keyword.trim().toLowerCase();
      list = list.filter(h => (h.title || '').toLowerCase().includes(q));
    }

    return [...list].sort(compareHonorPeriods);
  }, [rawHonors, selectedYear, keyword]);

  const yearOptions = useMemo(() => [
    { value: 'all', label: '全部荣誉' },
    ...availableHonorYears(terms, rawHonors).map(year => ({ value: year, label: year + '学年' })),
  ], [terms, rawHonors]);

  return (
    <>
      <PageLoader loading={loading} />
      <SiteHeader />
      <main className="content-page-shell">
        {/* Hero Section */}
        <section className="content-hero content-hero-centered content-hero-980">
          <Tag className="bits-pill" icon={<TrophyOutlined />}>HONOR WALL</Tag>
          <Title className="content-hero-title">协会荣誉墙</Title>
          <Paragraph>记录程序设计算法协会历年在各类竞赛与活动中取得的优异成绩</Paragraph>
        </section>

        {/* Filter & Search Bar */}
        <div style={{ width: 'min(1200px, 100%)', margin: '0 auto 24px' }}>
          <div style={{
            display: 'flex',
            justifyContent: 'space-between',
            alignItems: 'center',
            gap: 16,
            flexWrap: 'wrap',
            background: 'var(--paper)',
            padding: '12px 20px',
            borderRadius: 8,
            border: '1px solid var(--line)',
          }}>
            <Space size={12}>
              <span style={{ fontWeight: 600, color: 'var(--muted)' }}>学年筛选:</span>
              <HonorYearSelect
                label="学年筛选"
                disabled={loading}
                value={selectedYear}
                onChange={setSelectedYear}
                style={{ minWidth: 160 }}
                options={yearOptions}
              />
            </Space>
            <Input
              className="bits-input"
              prefix={<SearchOutlined />}
              placeholder="搜索荣誉名称..."
              value={keyword}
              onChange={e => setKeyword(e.target.value)}
              allowClear
              style={{ width: 260 }}
            />
          </div>
        </div>

        {/* Honor Cards */}
        <div style={{ width: 'min(1200px, 100%)', margin: '0 auto' }}>
          <Skeleton loading={loading} active paragraph={{ rows: 10 }}>
            {filteredHonors.length === 0 ? (
              <Card style={{
                padding: '40px 0',
              }}>
                <Empty description={keyword.trim() ? '未找到匹配的荣誉记录' : selectedYear === 'all' ? '暂无荣誉记录' : '该学年暂无荣誉记录'} />
              </Card>
            ) : (
              <Row className="public-card-gallery honor-gallery" gutter={[{ xs: 10, sm: 16, md: 24 }, { xs: 10, sm: 16, md: 24 }]}>
                {filteredHonors.map((item, idx) => (
                  <Col xs={12} sm={12} md={8} key={item.uid || idx}>
                    <Card
                      className="bits-card"
                      hoverable
                      cover={
                        item.imageUrl ? (
                          <div style={{ height: 200, overflow: 'hidden', borderRadius: '8px 8px 0 0', position: 'relative', zIndex: 1 }}>
                            <img
                              loading="lazy"
                              src={item.imageUrl}
                              alt={item.title || '荣誉'}
                              style={{
                                width: '100%',
                                height: '100%',
                                objectFit: 'cover',
                                transition: 'transform 0.4s ease',
                                position: 'relative',
                                zIndex: 2,
                              }}
                              className="honor-img"
                            />
                          </div>
                        ) : (
                          <div style={{
                            height: 160,
                            display: 'flex',
                            alignItems: 'center',
                            justifyContent: 'center',
                            background: '#e6f4ff',
                            borderRadius: '8px 8px 0 0',
                            position: 'relative',
                            zIndex: 1
                          }}>
                            <TrophyOutlined style={{ fontSize: 56, color: 'var(--accent)' }} />
                          </div>
                        )
                      }
                      style={{ overflow: 'hidden', height: '100%' }}
                      styles={{ body: { padding: '20px 20px 20px' } }}
                    >
                      <div className="honor-gallery-title" style={{
                        fontSize: 16,
                        fontWeight: 700,
                        color: '#17212b',
                        lineHeight: 1.5,
                        display: '-webkit-box',
                        WebkitLineClamp: 3,
                        WebkitBoxOrient: 'vertical',
                        overflow: 'hidden',
                        minHeight: 48,
                      }}>
                        {item.title || '协会荣誉'}
                      </div>
                      {honorPeriodLabel(item) && (
                        <Tag color="blue" style={{ marginTop: 12 }}>
                          {honorPeriodLabel(item)}
                        </Tag>
                      )}
                    </Card>
                  </Col>
                ))}
              </Row>
            )}
          </Skeleton>

          {/* Back to intro link */}
          <div style={{ textAlign: 'center', marginTop: 48 }}>
            <Link href="/intro">
              <Button
                type="dashed"
                shape="round"
                icon={<ArrowRightOutlined />}
                style={{ padding: '0 28px', height: 42 }}
              >
                了解协会更多
              </Button>
            </Link>
          </div>
        </div>
      </main>
    </>
  );
};

export default HonorWallClient;
