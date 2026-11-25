'use client';

import { useCallback, useEffect, useState, useTransition, type FormEvent } from 'react';
import { useRouter } from 'next/navigation';
import { balloonJson, balloonRequest } from '@/app/utils/balloonRequest';

export function BalloonRefresh() {
  const router = useRouter();
  const [pending, startTransition] = useTransition();
  const refresh = useCallback(() => {
    if (document.visibilityState === 'visible') startTransition(() => router.refresh());
  }, [router]);

  useEffect(() => {
    if (pending) return;
    const interval = window.setInterval(refresh, 3000);
    document.addEventListener('visibilitychange', refresh);
    return () => {
      window.clearInterval(interval);
      document.removeEventListener('visibilitychange', refresh);
    };
  }, [pending, refresh]);

  return <button type="button" className="balloon-button secondary" onClick={refresh} disabled={pending}>刷新</button>;
}

export function BalloonLogin({ base }: { base: string }) {
  const router = useRouter();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');

  async function login(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (pending) return;
    const form = new FormData(event.currentTarget);
    setPending(true);
    setError('');
    try {
      await balloonRequest(base + '/login', balloonJson({ username: form.get('username'), password: form.get('password') }));
      router.refresh();
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : '登录失败，请重试');
      setPending(false);
    }
  }

  return <form className="balloon-login balloon-panel" onSubmit={login}>
    <h1>气球分发员登录</h1>
    <label>账号<input name="username" autoComplete="username" required maxLength={64} /></label>
    <label>密码<input name="password" type="password" autoComplete="current-password" required maxLength={72} /></label>
    {error && <p className="balloon-error" role="alert">{error}</p>}
    <button className="balloon-button primary" disabled={pending}>{pending ? '登录中…' : '登录'}</button>
  </form>;
}

export function BalloonAction({ path, label, primary = false }: { path: string; label: string; primary?: boolean }) {
  const router = useRouter();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const [refreshing, startTransition] = useTransition();

  async function submit() {
    if (pending || refreshing) return;
    setPending(true);
    setError('');
    try {
      await balloonRequest(path, { method: 'POST' });
      startTransition(() => router.refresh());
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : '操作失败，请重试');
    } finally {
      setPending(false);
    }
  }

  return <div>
    <button type="button" className={`balloon-button ${primary ? 'primary' : 'secondary'}`} disabled={pending || refreshing} onClick={submit}>
      {pending || refreshing ? '处理中…' : label}
    </button>
    {error && <p className="balloon-error" role="alert">{error}</p>}
  </div>;
}
