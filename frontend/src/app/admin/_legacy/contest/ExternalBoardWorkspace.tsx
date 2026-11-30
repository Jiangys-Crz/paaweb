'use client';

import { useEffect, useState } from 'react';
import { ArrowLeftOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Spin } from 'antd';
import axios from 'axios';
import ExternalBoardConfig from './ExternalBoardConfig';
import ExternalBoardManager, { ExternalBoardCreate } from './ExternalBoardManager';
import { externalBoardsPath, withContestKeyword, type ExternalBoardView } from './externalBoardRoutes';

type EventInfo = { eventId: number; name: string; type?: string };

export default function ExternalBoardWorkspace({ eventId, view, keyword }: {
  eventId: number;
  view: ExternalBoardView;
  keyword: string;
}) {
  const [event, setEvent] = useState<EventInfo | null>(null);
  const [error, setError] = useState('');
  const [revision, setRevision] = useState(0);

  useEffect(() => {
    const request = new AbortController();
    axios.get<{ code: number; data?: EventInfo; msg?: string }>(`/api/event/detail/${eventId}`, { signal: request.signal })
      .then(({ data }) => {
        if (request.signal.aborted) return;
        if (data.code !== 200 || data.data?.eventId !== eventId) throw new Error(data.msg || '无法读取赛事信息');
        setEvent(data.data);
      })
      .catch((failure: unknown) => {
        if (!request.signal.aborted) setError(failure instanceof Error && !axios.isAxiosError(failure) ? failure.message : '赛事信息加载失败，请重试');
      });
    return () => request.abort();
  }, [eventId, revision]);

  if (!event) return (
    <Card title="外榜管理" extra={<Button href={withContestKeyword('/admin/contest', keyword)} icon={<ArrowLeftOutlined />}>赛事列表</Button>}>
      {error ? (
        <Alert type="error" showIcon title={error} action={<Button onClick={() => { setError(''); setRevision(value => value + 1); }}>重试</Button>} />
      ) : <Spin delay={150} aria-label="正在加载赛事" />}
    </Card>
  );

  if (view.mode === 'list') return <ExternalBoardManager eventId={eventId} eventName={event.name} eventType={event.type} keyword={keyword} />;
  if (view.mode === 'create') return <ExternalBoardCreate eventId={eventId} eventName={event.name} keyword={keyword} />;
  if (view.mode === 'resolver' && event.type !== 'XCPC') return (
    <Card title="滚榜设置" extra={<Button href={withContestKeyword(externalBoardsPath(eventId), keyword)} icon={<ArrowLeftOutlined />}>外榜管理</Button>}>
      <Alert type="info" showIcon title="该赛制未启用滚榜设置" />
    </Card>
  );
  return <ExternalBoardConfig boardId={view.boardId} eventId={eventId} eventType={event.type} mode={view.mode} keyword={keyword} />;
}
