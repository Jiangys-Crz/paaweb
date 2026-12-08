"use client";

import { useEffect, useState } from 'react';
import { Alert, Card, Input, Space, Tag, Typography } from 'antd';
import { AdminTable as Table } from '@/app/admin/AdminTable';
import type { TableColumnsType } from 'antd';
import axios from 'axios';

type CertificateRow = {
  rowKey: string;
  source: 'issued' | 'legacy' | 'verified';
  competitionName: string;
  awardName: string;
  awardNameEn?: string;
  memberName: string;
  studentId?: string;
  issueDate?: string;
  certificateNo?: string;
};

type CertificatePage = { records: CertificateRow[]; current: number; size: number; total: number };

const sources = {
  issued: { label: '电子证书', color: 'blue' },
  legacy: { label: '历史证书', color: 'default' },
  verified: { label: '获奖认证', color: 'green' },
};

const columns: TableColumnsType<CertificateRow> = [
  { title: '学生姓名', dataIndex: 'memberName', width: 110 },
  { title: '学号', dataIndex: 'studentId', width: 130, render: value => value || '—' },
  { title: '竞赛名称', dataIndex: 'competitionName', width: 220 },
  {
    title: '奖项', dataIndex: 'awardName', width: 170,
    render: (value, row) => (
      <Space orientation="vertical" size={2}>
        {value || '—'}
        {row.awardNameEn && <Typography.Text type="secondary">{row.awardNameEn}</Typography.Text>}
      </Space>
    ),
  },
  {
    title: '来源', dataIndex: 'source', width: 110,
    render: (value: CertificateRow['source']) => <Tag color={sources[value]?.color}>{sources[value]?.label || '—'}</Tag>,
  },
  { title: '日期', dataIndex: 'issueDate', width: 125, render: value => value?.slice(0, 10) || '—' },
  { title: '证书编号', dataIndex: 'certificateNo', width: 170, render: value => value || '—' },
];

export default function SchoolCertificateList() {
  const [query, setQuery] = useState({ current: 1, size: 10, keyword: '' });
  const [page, setPage] = useState<CertificatePage | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');

  useEffect(() => {
    const controller = new AbortController();
    axios.get('/api/admin/school-signup/certificates', { params: query, signal: controller.signal })
      .then(({ data: result }) => {
        if (controller.signal.aborted) return;
        if (result.code !== 200) throw new Error(result.msg || '查询证书失败');
        setPage(result.data);
      })
      .catch((requestError: unknown) => {
        if (controller.signal.aborted) return;
        const apiMessage = axios.isAxiosError(requestError) ? requestError.response?.data?.msg : undefined;
        setError(apiMessage || (requestError instanceof Error && !axios.isAxiosError(requestError) ? requestError.message : '查询证书失败'));
      })
      .finally(() => { if (!controller.signal.aborted) setLoading(false); });
    return () => controller.abort();
  }, [query]);

  const search = (current: number, size: number, keyword: string = query.keyword) => {
    setLoading(true);
    setError('');
    setQuery({ current, size, keyword });
  };

  return (
    <Card title="本校证书查询">
      <Input.Search
        aria-label="搜索本校证书"
        placeholder="搜索姓名、学号、竞赛或证书编号"
        enterButton="查询"
        allowClear
        onSearch={value => search(1, query.size, value.trim())}
        style={{ maxWidth: 400, marginBottom: 16 }}
      />
      {error && <Alert type="error" showIcon message={error} style={{ marginBottom: 16 }} />}
      <Table<CertificateRow>
        rowKey="rowKey"
        columns={columns}
        dataSource={error ? [] : page?.records || []}
        loading={loading}
        scroll={{ x: 1035 }}
        locale={{ emptyText: error ? '查询失败' : '没有找到本校证书记录' }}
        pagination={{
          current: query.current,
          pageSize: query.size,
          total: error ? 0 : page?.total || 0,
          showSizeChanger: true,
          showTotal: total => `共 ${total} 条`,
          onChange: (current, size) => search(size === query.size ? current : 1, size),
        }}
      />
    </Card>
  );
}
