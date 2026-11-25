'use client';

import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Progress, Space } from 'antd';
import { UploadOutlined } from '@ant-design/icons';
import axios from 'axios';

type ImportResult = { imported: number; replaced: number; unmatched: number; unmatchedExamples: string[] };

export default function ReactionUpload({ boardId }: { boardId: number }) {
  const input = useRef<HTMLInputElement>(null);
  const request = useRef<AbortController | null>(null);
  const [progress, setProgress] = useState<number | null>(null);
  const [result, setResult] = useState<ImportResult | null>(null);
  const [error, setError] = useState('');

  useEffect(() => () => request.current?.abort(), []);

  const upload = async (file: File) => {
    if (request.current) return;
    const controller = new AbortController();
    request.current = controller;
    setError('');
    setResult(null);
    setProgress(0);
    try {
      const { data } = await axios.create().post<{ code: number; msg?: string; data: ImportResult }>(
        `/api/leaderboard/admin/${boardId}/reactions`, file, {
          signal: controller.signal,
          headers: { 'Content-Type': 'application/zip' },
          onUploadProgress: ({ loaded }) => setProgress(Math.min(100, Math.floor(loaded / file.size * 100))),
        });
      if (data.code !== 200) throw new Error(data.msg || '导入失败');
      setResult(data.data);
    } catch (failure) {
      if (controller.signal.aborted) return;
      const detail = axios.isAxiosError(failure)
        ? failure.response?.data?.msg || (failure.response?.status === 413 ? 'ZIP 超过上传大小限制' : '上传失败，请重试')
        : failure instanceof Error ? failure.message : '导入失败，请重试';
      setError(detail);
    } finally {
      request.current = null;
      if (!controller.signal.aborted) setProgress(null);
    }
  };

  return <Space orientation="vertical" style={{ width: '100%' }}>
    <div>选择监考平台导出的 ZIP，系统按当前外榜的 <code>rid</code> 匹配同名 MP4。开放的外榜在比赛结束并解除封榜后提供播放和下载。</div>
    <input ref={input} type="file" accept=".zip,application/zip" hidden onChange={event => {
      const file = event.currentTarget.files?.[0];
      event.currentTarget.value = '';
      if (file?.size) void upload(file);
    }} />
    <Button icon={<UploadOutlined />} loading={progress !== null} onClick={() => input.current?.click()}>上传 Reaction ZIP</Button>
    {progress !== null && <Progress percent={progress} status="active" format={percent => percent === 100 ? '正在匹配' : `${percent}%`} />}
    {error && <Alert type="error" showIcon title={error} />}
    {result && <Alert type={result.unmatched ? 'warning' : 'success'} showIcon
      title={`已导入 ${result.imported} 个，覆盖 ${result.replaced} 个，未匹配 ${result.unmatched} 个`}
      description={result.unmatchedExamples.length > 0 && `未匹配 RID（最多显示 20 个）\n${result.unmatchedExamples.join('、')}`}
      styles={{ description: { overflowWrap: 'anywhere', whiteSpace: 'pre-line' } }} />}
  </Space>;
}
