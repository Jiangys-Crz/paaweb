'use client';

import { useEffect, useRef, useState } from 'react';
import { useRouter } from 'next/navigation';
import { Alert, Button, Card, Col, DatePicker, Form, Input, Popconfirm, Radio, Row, Select, Space, Tag, Tooltip, Typography, message } from 'antd';
import { AdminTable as Table } from '@/app/admin/AdminTable';
import { ArrowLeftOutlined, CalculatorOutlined, DeleteOutlined, EditOutlined, PlusOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons';
import axios from 'axios';
import type { Dayjs } from 'dayjs';
import { createBoard, deleteBoard, listAdminBoards } from '@/services/leaderboard.service';
import { getExternalBoardAdminError, recalculateBoardRating } from '@/services/external-board-admin.service';
import type { AdminExternalBoardSummary, ExternalBoardType } from '@/types/leaderboard';
import { contestTypeText } from '@/utils/contestDisplay';
import { formatBoardSummaryTitle } from '@/app/utils/boardTitles';
import { boardPracticeHref, BOARD_PRACTICE_URL_MAX_LENGTH } from '@/app/utils/boardPracticeUrl';
import { externalBoardPath, externalBoardsPath } from './externalBoardRoutes';
import ExternalBoardSeasonField from './ExternalBoardSeasonField';

function RecalculateRatingButton({ board, onProcessed, feedback }: {
  board: AdminExternalBoardSummary;
  onProcessed: () => void;
  feedback: Pick<typeof message, 'success' | 'info' | 'error'>;
}) {
  const inFlight = useRef(false);
  const [pending, setPending] = useState(false);

  async function recalculate() {
    if (inFlight.current) return;
    inFlight.current = true;
    setPending(true);
    try {
      const result = await recalculateBoardRating(board.boardId);
      if (result.processed) {
        feedback.success(result.message);
        onProcessed();
      } else {
        feedback.info(result.message);
      }
    } catch (error) {
      feedback.error(getExternalBoardAdminError(error, 'Rating 重算失败，请重试'));
    } finally {
      inFlight.current = false;
      setPending(false);
    }
  }

  return (
    <Popconfirm title="重算此榜的 Rating？" description={`将重算「${formatBoardSummaryTitle(board)}」及受影响的后续比赛。`}
      styles={{ root: { maxWidth: 'calc(100vw - 24px)', overflowWrap: 'anywhere' } }}
      okText="确认重算" cancelText="取消" onConfirm={recalculate}
      okButtonProps={{ loading: pending }} cancelButtonProps={{ disabled: pending }}>
      <Button size="small" loading={pending} icon={<CalculatorOutlined />}>重算 Rating</Button>
    </Popconfirm>
  );
}

export default function ExternalBoardManager() {
  const router = useRouter();
  const [feedback, feedbackHolder] = message.useMessage();
  const [boards, setBoards] = useState<AdminExternalBoardSummary[]>([]);
  const [loading, setLoading] = useState(true);
  const [revision, setRevision] = useState(0);
  const [error, setError] = useState('');
  const [keyword, setKeyword] = useState('');

  useEffect(() => {
    let active = true;
    listAdminBoards().then(({ data }) => {
      if (!active) return;
      if (data.code !== 200) throw new Error('外榜列表加载失败');
      setBoards(data.data || []);
      setError('');
    }).catch(() => {
      if (active) setError('外榜列表加载失败，请刷新重试。');
    }).finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [revision]);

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

  const query = keyword.trim().toLocaleLowerCase();
  const matches = query ? boards.filter(board =>
    [board.boardId, board.eventId, formatBoardSummaryTitle(board)].some(value => String(value ?? '').toLocaleLowerCase().includes(query))
  ) : boards;

  return (
    <Card title="外榜管理">
      {feedbackHolder}
      {error && <Alert type="error" showIcon title={error} style={{ marginBottom: 16 }} />}
      <Space wrap style={{ marginBottom: 16 }}>
        <Button type="primary" icon={<PlusOutlined />} onClick={() => router.push(externalBoardsPath + '/new')}>添加外榜</Button>
        <Input aria-label="搜索外榜" allowClear prefix={<SearchOutlined />} placeholder="搜索外榜名称或 ID" value={keyword} onChange={event => setKeyword(event.target.value)} />
        <Button icon={<ReloadOutlined />} loading={loading} onClick={refresh}>刷新</Button>
      </Space>
      <Table<AdminExternalBoardSummary>
        rowKey="boardId" dataSource={matches} loading={loading} pagination={{ defaultPageSize: 20, showSizeChanger: true }} scroll={{ x: 980 }}
        columns={[
          { title: '外榜 ID', dataIndex: 'boardId', width: 90 },
          { title: '外榜名称', render: (_, board) => formatBoardSummaryTitle(board) },
          { title: '计入 Rating', dataIndex: 'ratingEnabled', width: 106, render: (_, board) => (
            typeof board.ratingEnabled === 'boolean' ? (
              <Tooltip title={board.ratingEnabledOverride == null ? '按赛事与外榜名称自动判定' : '由管理员手动设置'}>
                <Tag color={board.ratingEnabled ? 'blue' : 'default'}>{board.ratingEnabled ? '计入' : '不计入'}</Tag>
              </Tooltip>
            ) : <Tag>未知</Tag>
          ) },
          { title: '关联报名赛事', width: 180, render: (_, board) => board.eventId == null
            ? <Tag>独立外榜</Tag>
            : <>{board.eventName || '赛事'}（ID：{board.eventId}）</> },
          { title: '赛制', dataIndex: 'type', width: 95, render: type => contestTypeText(type) },
          { title: '状态', dataIndex: 'externalOpen', width: 86, render: value => <Tag color={value ? 'green' : 'default'}>{value ? '已开放' : '未开放'}</Tag> },
          { title: '操作', width: 390, render: (_, board) => <Space wrap>
            <Button icon={<EditOutlined />} size="small" onClick={() => router.push(externalBoardPath(board.boardId, 'settings'))}>外榜配置</Button>
            <Tooltip title={board.type !== 'XCPC' ? '该赛制未启用滚榜' : undefined}>
              <Button size="small" disabled={board.type !== 'XCPC'} onClick={() => router.push(externalBoardPath(board.boardId, 'resolver'))}>滚榜设置</Button>
            </Tooltip>
            <Button size="small" onClick={() => router.push(externalBoardPath(board.boardId, 'balloons'))}>气球分发</Button>
            <RecalculateRatingButton board={board} onProcessed={refresh} feedback={feedback} />
            <Popconfirm title={'删除外榜“' + formatBoardSummaryTitle(board) + '”？'} description="将同时删除该外榜的题目、提交记录、Reaction 录像和气球任务，无法恢复。报名赛事和其他外榜不受影响。" okText="删除" cancelText="取消" okButtonProps={{ danger: true }} onConfirm={() => remove(board.boardId)}>
              <Button danger size="small" icon={<DeleteOutlined />}>删除</Button>
            </Popconfirm>
          </Space> },
        ]}
        locale={{ emptyText: query ? '没有匹配的外榜' : '暂无外榜，点击“添加外榜”创建' }}
      />
    </Card>
  );
}

type RegistrationEvent = { eventId: number; name: string; type: ExternalBoardType; isTeam: number };

type BoardCreateForm = {
  linkMode: 'standalone' | 'registration';
  eventId?: number;
  type: ExternalBoardType;
  isTeam: 0 | 1;
  name: string;
  season: string;
  practiceUrl?: string;
  actualStartTime: Dayjs;
  actualEndTime: Dayjs;
  freezeTime?: Dayjs;
};

const dateTimeFormat = 'YYYY-MM-DD HH:mm:ss';

export function ExternalBoardCreate({ initialEventId }: { initialEventId: number | null }) {
  const router = useRouter();
  const [form] = Form.useForm<BoardCreateForm>();
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const [events, setEvents] = useState<RegistrationEvent[] | null>(null);
  const [eventsError, setEventsError] = useState('');
  const [revision, setRevision] = useState(0);
  const initialMode = initialEventId === null ? 'standalone' : 'registration';
  const linked = (Form.useWatch('linkMode', form) ?? initialMode) === 'registration';
  const selectedEventId = Form.useWatch('eventId', form);
  const standaloneType = Form.useWatch('type', form) ?? 'XCPC';
  const selectedEvent = events?.find(event => event.eventId === selectedEventId);
  const requiresFreezeTime = (linked ? selectedEvent?.type : standaloneType) === 'XCPC';

  useEffect(() => {
    if (!linked) return;
    const request = new AbortController();
    axios.get<{ code: number; data?: RegistrationEvent[] }>('/api/event/list', { signal: request.signal })
      .then(({ data }) => {
        if (request.signal.aborted) return;
        if (data.code !== 200) throw new Error();
        setEvents(data.data || []);
        setEventsError('');
      })
      .catch(() => {
        if (!request.signal.aborted) setEventsError('报名赛事加载失败，请重试。');
      });
    return () => request.abort();
  }, [linked, revision]);

  const add = async (values: BoardCreateForm) => {
    if (saving) return;
    if (values.linkMode === 'registration' && !selectedEvent) {
      setError('请选择要关联的报名赛事');
      return;
    }
    setSaving(true);
    setError('');
    try {
      const { data } = await createBoard({
        ...(values.linkMode === 'registration' && selectedEvent
          ? { eventId: selectedEvent.eventId }
          : { eventId: null, type: values.type, isTeam: values.isTeam }),
        name: values.name.trim(),
        season: values.season,
        practiceUrl: boardPracticeHref(values.practiceUrl) ?? undefined,
        actualStartTime: values.actualStartTime.format(dateTimeFormat),
        actualEndTime: values.actualEndTime.format(dateTimeFormat),
        ...(requiresFreezeTime ? { freezeTime: values.freezeTime?.format(dateTimeFormat) } : {}),
      });
      if (data.code !== 200 || !data.data?.boardId) throw new Error(data.msg || '创建外榜失败，请重试');
      message.success('外榜已创建');
      router.replace(externalBoardsPath);
    } catch (failure) {
      const detail = axios.isAxiosError<{ msg?: string; message?: string }>(failure)
        ? failure.response?.data?.msg || failure.response?.data?.message
        : failure instanceof Error ? failure.message : undefined;
      setError(detail || '创建外榜失败，请重试');
      setSaving(false);
    }
  };

  return (
    <Card title="添加外榜" extra={<Button onClick={() => router.push(externalBoardsPath)} icon={<ArrowLeftOutlined />} disabled={saving}>外榜管理</Button>}>
      {error && <Alert type="error" showIcon title={error} style={{ marginBottom: 16 }} />}
      <Form<BoardCreateForm> form={form} layout="vertical" initialValues={{ linkMode: initialMode, eventId: initialEventId ?? undefined, type: 'XCPC', isTeam: 1 }} onFinish={add} disabled={saving}>
        <Form.Item name="linkMode" label="关联比赛报名">
          <Radio.Group options={[{ label: '不关联，创建独立外榜', value: 'standalone' }, { label: '关联已有报名赛事', value: 'registration' }]} />
        </Form.Item>
        {linked ? <>
          {eventsError && <Alert type="error" showIcon title={eventsError} style={{ marginBottom: 16 }}
            action={<Button size="small" onClick={() => { setEventsError(''); setRevision(value => value + 1); }}>重试</Button>} />}
          <Form.Item name="eventId" label="报名赛事" rules={[{ required: true, message: '请选择要关联的报名赛事' }]}>
            <Select showSearch={{ optionFilterProp: 'label' }} allowClear loading={events === null && !eventsError} placeholder="输入赛事名称或比赛 ID 搜索"
              options={events?.map(event => ({ value: event.eventId, label: event.eventId + ' · ' + event.name }))} />
          </Form.Item>
          {selectedEvent && <Form.Item label="赛制与参赛方式">
            <Typography.Text>{contestTypeText(selectedEvent.type)} · {selectedEvent.isTeam ? '团队赛' : '个人赛'}</Typography.Text>
          </Form.Item>}
        </> : <Row gutter={[16, 0]}>
          <Col xs={24} md={12}>
            <Form.Item name="type" label="赛制" rules={[{ required: true, message: '请选择赛制' }]}>
              <Select options={[{ label: 'XCPC', value: 'XCPC' }, { label: '天梯赛（GPLT）', value: 'GPLT' }, { label: '蓝桥杯（LANQIAO）', value: 'LANQIAO' }]} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="isTeam" label="参赛方式" rules={[{ required: true, message: '请选择参赛方式' }]}>
              <Radio.Group options={[{ label: '个人赛', value: 0 }, { label: '团队赛', value: 1 }]} />
            </Form.Item>
          </Col>
        </Row>}
        <Form.Item name="name" label={linked ? '场次名称' : '外榜名称'} extra={linked ? '关联后的外榜名称由报名赛事名称与场次名称组成。' : undefined}
          rules={[{ required: true, whitespace: true, message: linked ? '请输入场次名称' : '请输入外榜名称' }, { max: 200 }]}>
          <Input maxLength={200} placeholder={linked ? '例如：正式赛、热身赛' : '输入独立外榜的名称'} />
        </Form.Item>
        <ExternalBoardSeasonField />
        <Form.Item name="practiceUrl" label="补题链接" rules={[{
          validator: async (_, value?: string) => {
            if (value?.trim() && !boardPracticeHref(value)) {
              throw new Error(`请输入有效的 HTTP 或 HTTPS 链接，最多 ${BOARD_PRACTICE_URL_MAX_LENGTH} 个字符`);
            }
          },
        }]}>
          <Input placeholder="https://example.com/contest" allowClear />
        </Form.Item>
        <Row gutter={[16, 0]}>
          <Col xs={24} md={12} xl={requiresFreezeTime ? 8 : 12}>
            <Form.Item name="actualStartTime" label="开始时间" rules={[{ required: true, message: '请选择开始时间' }]}>
              <DatePicker showTime format={dateTimeFormat} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12} xl={requiresFreezeTime ? 8 : 12}>
            <Form.Item name="actualEndTime" label="结束时间" dependencies={['actualStartTime']} rules={[
              { required: true, message: '请选择结束时间' },
              ({ getFieldValue }) => ({
                async validator(_, end?: Dayjs) {
                  const start = getFieldValue('actualStartTime') as Dayjs | undefined;
                  if (start && end && !end.isAfter(start)) throw new Error('结束时间必须晚于开始时间');
                },
              }),
            ]}>
              <DatePicker showTime format={dateTimeFormat} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          {requiresFreezeTime && (
            <Col xs={24} md={12} xl={8}>
              <Form.Item name="freezeTime" label="封榜时间" dependencies={['actualStartTime', 'actualEndTime']} rules={[
                { required: true, message: '请选择封榜时间' },
                ({ getFieldValue }) => ({
                  async validator(_, freeze?: Dayjs) {
                    const start = getFieldValue('actualStartTime') as Dayjs | undefined;
                    const end = getFieldValue('actualEndTime') as Dayjs | undefined;
                    if (freeze && (start && freeze.isBefore(start) || end && freeze.isAfter(end))) {
                      throw new Error('封榜时间须在比赛时间内');
                    }
                  },
                }),
              ]}>
                <DatePicker showTime format={dateTimeFormat} style={{ width: '100%' }} />
              </Form.Item>
            </Col>
          )}
        </Row>
        <Space wrap>
          <Button type="primary" htmlType="submit" loading={saving}>创建外榜</Button>
          <Button onClick={() => router.push(externalBoardsPath)}>取消</Button>
        </Space>
      </Form>
    </Card>
  );
}
