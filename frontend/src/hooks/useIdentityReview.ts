import axios from 'axios';
import { useCallback, useEffect, useRef, useState } from 'react';
import { AUTH_SYNC_HEADER, refreshAuth } from '@/utils/auth';

export const IDENTITY_PROOF_GUIDANCE = '请上传学生证或者朝阳卡等包含学号姓名的证明，若无学生证朝阳卡可上传教务系统截图';
export const IDENTITY_PROOF_AI_NOTICE = '启用 AI 审核时，系统会将图片发送至配置的 AI 服务核对姓名和学号。其他个人信息可以遮挡。';

interface IdentityReview {
  status: 'pending' | 'approved' | 'rejected';
  reason?: string | null;
}

export function useIdentityReview(enabled: boolean) {
  const [review, setReview] = useState<IdentityReview | null>();
  const activeRequest = useRef<AbortController | null>(null);

  const syncReview = useCallback(async () => {
    activeRequest.current?.abort();
    const request = new AbortController();
    activeRequest.current = request;
    try {
      const { data } = await axios.get<{ code: number; data?: IdentityReview | null }>('/api/user/auth-review', {
        signal: request.signal,
        timeout: 5000,
        headers: { 'Cache-Control': 'no-cache', [AUTH_SYNC_HEADER]: '1' }
      });
      if (!request.signal.aborted && data.code === 200) setReview(data.data ?? null);
    } catch {
      // SSE 重连和待审核期间的短时轮询会再次同步状态。
    }
  }, []);

  useEffect(() => {
    if (!enabled) return;
    const sync = () => void syncReview();
    sync();
    window.addEventListener('auth-state-change', sync);
    return () => {
      window.removeEventListener('auth-state-change', sync);
      activeRequest.current?.abort();
    };
  }, [enabled, syncReview]);

  const status = review?.status;
  useEffect(() => {
    if (!enabled || status !== 'pending') return;
    const interval = window.setInterval(() => {
      if (document.visibilityState === 'visible') void syncReview();
    }, 5000);
    const end = window.setTimeout(() => window.clearInterval(interval), 60_000);
    return () => {
      window.clearInterval(interval);
      window.clearTimeout(end);
    };
  }, [enabled, status, syncReview]);

  useEffect(() => {
    if (enabled && (status === 'approved' || status === 'rejected')) void refreshAuth();
  }, [enabled, status]);

  const markSubmitted = () => {
    setReview({ status: 'pending' });
    void syncReview();
    void refreshAuth();
  };

  return { review, markSubmitted };
}
