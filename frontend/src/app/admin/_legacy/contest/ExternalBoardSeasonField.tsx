'use client';

import { useEffect, useState } from 'react';
import { Alert, Button, Form, Select } from 'antd';
import { listExternalBoardSeasons } from '@/services/leaderboard.service';
import type { ExternalBoardSeasonOptions } from '@/types/leaderboard';

export default function ExternalBoardSeasonField() {
  const [catalog, setCatalog] = useState<ExternalBoardSeasonOptions | null>(null);
  const [failed, setFailed] = useState(false);
  const [revision, setRevision] = useState(0);

  useEffect(() => {
    const request = new AbortController();
    listExternalBoardSeasons(request.signal).then(({ data }) => {
      if (request.signal.aborted) return;
      if (data.code !== 200 || !data.data) throw new Error('赛季加载失败');
      setCatalog(data.data);
    }).catch(() => {
      if (!request.signal.aborted) setFailed(true);
    });
    return () => request.abort();
  }, [revision]);

  return <>
    {failed && <Alert type="error" showIcon title="赛季加载失败，请重试。" style={{ marginBottom: 16 }}
      action={<Button size="small" onClick={() => { setFailed(false); setRevision(value => value + 1); }}>重试</Button>} />}
    <Form.Item name="season" label="所属赛季" rules={[{ required: true, message: '请选择所属赛季' }]}>
      <Select
        placeholder="选择所属赛季"
        loading={catalog === null && !failed}
        options={catalog?.seasons.map(season => ({
          value: season,
          label: `${season}赛季${season === catalog.currentSeason ? '（当前赛季）' : ''}`,
        }))}
      />
    </Form.Item>
  </>;
}
