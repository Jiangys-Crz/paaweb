'use client';

import { useEffect, useState } from 'react';
import { useRouter } from 'next/navigation';
import { Alert, Button, Card, Form, Input, Popconfirm, Space, Table, Tag, Typography, message } from 'antd';
import { ArrowLeftOutlined, DeleteOutlined, EditOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { createBoard, deleteBoard, listEventBoards } from '@/services/leaderboard.service';
import type { ExternalBoardSummary } from '@/types/leaderboard';
import { externalBoardSettingsPath, externalBoardsPath, withContestKeyword } from './externalBoardRoutes';

type EventProps = { eventId: number; eventName: string; keyword: string };

export default function ExternalBoardManager({ eventId, eventName, eventType, keyword }: EventProps & { eventType?: string }) {
  const router = useRouter();
  const contestPath = withContestKeyword('/admin/contest', keyword);
  const [boards, setBoards] = useState<ExternalBoardSummary[]>([]);
  const [loading, setLoading] = useState(true);
  const [revision, setRevision] = useState(0);
  const [error, setError] = useState('');

  useEffect(() => {
    let active = true;
    listEventBoards(eventId).then(({ data }) => {
      if (!active) return;
      if (data.code !== 200) throw new Error('外榜列表加载失败');
      setBoards(data.data || []);
      setError('');
    }).catch(() => {
      if (active) setError('外榜列表加载失败，请刷新重试。');
    }).finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [eventId, revision]);

  const refresh = () => {
    setLoading(true);
    setRevision(value => value + 1);
  };

  const remove = async (boardId: number) => {
    try {
      const { data } = await deleteBoard(boardId);
      if (data.code !== 200) throw new Error('删除外榜失败');
      message.success('外榜已删除');
      refresh();
    } catch {
      message.error('删除外榜失败，请重试');
    }
  };

  return (
    <Card title={<Typography.Title level={2} style={{ margin: 0, fontSize: 20, whiteSpace: 'normal', overflowWrap: 'anywhere' }}>
      {eventName} · 外榜管理
    </Typography.Title>} extra={<Button onClick={() => router.push(contestPath)} icon={<ArrowLeftOutlined />}>赛事列表</Button>}>
      <Alert type="info" showIcon title="同一个比赛可添加多个外榜，分别设置场次、开放状态、时间和题目。推送时请使用对应的外榜 ID。" style={{ marginBottom: 16 }} />
      {error && <Alert type="error" showIcon title={error} style={{ marginBottom: 16 }} />}
      <Space wrap style={{ marginBottom: 16 }}>
        <Button type="primary" icon={<PlusOutlined />} onClick={() => router.push(withContestKeyword(`${externalBoardsPath(eventId)}/new`, keyword))}>添加外榜</Button>
        <Button icon={<ReloadOutlined />} loading={loading} onClick={refresh}>刷新</Button>
      </Space>
      <Table<ExternalBoardSummary>
        rowKey="boardId" dataSource={boards} loading={loading} pagination={false} scroll={{ x: 680 }}
        columns={[
          { title: '外榜 ID', dataIndex: 'boardId', width: 100 },
          { title: '外榜场次', dataIndex: 'name' },
          { title: '状态', dataIndex: 'externalOpen', width: 100, render: value => <Tag color={value ? 'green' : 'default'}>{value ? '已开放' : '未开放'}</Tag> },
          { title: '操作', width: eventType === 'XCPC' ? 360 : 280, render: (_, board) => <Space wrap>
            <Button icon={<EditOutlined />} size="small" onClick={() => router.push(withContestKeyword(externalBoardSettingsPath(eventId, board.boardId, 'board'), keyword))}>外榜配置</Button>
            {eventType === 'XCPC' && <Button size="small" onClick={() => router.push(withContestKeyword(externalBoardSettingsPath(eventId, board.boardId, 'resolver'), keyword))}>滚榜设置</Button>}
            <Button size="small" href={`/admin/contest/boards/${board.boardId}/balloons`}>气球分发</Button>
            <Popconfirm title={`删除外榜“${board.name}”？`} description="将同时删除该外榜的题目、提交记录、Reaction 录像和气球任务，无法恢复。比赛和其他外榜不受影响。" okText="删除" cancelText="取消" okButtonProps={{ danger: true }} onConfirm={() => remove(board.boardId)}>
              <Button danger size="small" icon={<DeleteOutlined />}>删除</Button>
            </Popconfirm>
          </Space> },
        ]}
        locale={{ emptyText: '暂无外榜，点击“添加外榜”创建' }}
      />
    </Card>
  );
}

export function ExternalBoardCreate({ eventId, eventName, keyword }: EventProps) {
  const router = useRouter();
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const listPath = withContestKeyword(externalBoardsPath(eventId), keyword);

  const add = async ({ name }: { name: string }) => {
    if (saving) return;
    setSaving(true);
    setError('');
    try {
      const { data } = await createBoard(eventId, name.trim());
      if (data.code !== 200 || !data.data?.boardId) throw new Error(data.msg || '创建外榜失败，请重试');
      message.success('外榜已创建，可继续配置');
      router.replace(withContestKeyword(externalBoardSettingsPath(eventId, data.data.boardId, 'board'), keyword));
    } catch (failure) {
      setError(failure instanceof Error && failure.message !== 'Network Error' ? failure.message : '创建外榜失败，请重试');
      setSaving(false);
    }
  };

  return (
    <Card title={<Typography.Title level={2} style={{ margin: 0, fontSize: 20, whiteSpace: 'normal', overflowWrap: 'anywhere' }}>
      {eventName} · 添加外榜
    </Typography.Title>} extra={<Button onClick={() => router.push(listPath)} icon={<ArrowLeftOutlined />} disabled={saving}>外榜管理</Button>}>
      {error && <Alert type="error" showIcon title={error} style={{ marginBottom: 16 }} />}
      <Form<{ name: string }> layout="vertical" onFinish={add} disabled={saving}>
        <Form.Item name="name" label="外榜场次" rules={[{ required: true, whitespace: true, message: '请输入外榜场次' }, { max: 200 }]}>
          <Input maxLength={200} placeholder="例如：正式赛、热身赛或其他场次" />
        </Form.Item>
        <Space wrap>
          <Button type="primary" htmlType="submit" loading={saving}>创建并配置</Button>
          <Button onClick={() => router.push(listPath)}>取消</Button>
        </Space>
      </Form>
    </Card>
  );
}
