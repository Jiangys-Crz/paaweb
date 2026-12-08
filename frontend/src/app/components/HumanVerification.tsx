"use client";

import { Alert, Button, Input, Modal, Spin } from 'antd';
import axios from 'axios';
import { useEffect, useRef, useState } from 'react';
import { describeRequestError } from '@/utils/errorMessage';
import { challengeActivity, challengeEnvironment } from './humanChallengeSignals';
import './auth-neumorphism.css';

type Action = 'send-login-code' | 'send-register-code' | 'send-security-code';

export type PendingHumanVerification = { action: Action; email: string; type: string; onSent: () => void };

type Mode = 'icon' | 'image' | 'audio';
type ChallengeResponse = { code: number; msg?: string; data?: {
  id: string; mediaType: string; content: string; prompt?: string; width?: number; height?: number;
} };
type IconDetails = { prompt: string; width: number; height: number };
type Challenge = { id: string; url: string } & ({ mode: 'icon'; icons: IconDetails } | { mode: 'image' | 'audio' });

const COLUMNS = 4;
const ROWS = 2;

function IconPuzzle({ challenge, onChoose, disabled }: {
  challenge: Extract<Challenge, { mode: 'icon' }>;
  onChoose: (coordinates: string) => void;
  disabled: boolean;
}) {
  const { width, height } = challenge.icons;
  const [column, setColumn] = useState(0);
  const [row, setRow] = useState(0);

  return (
    <button type="button" className="auth-neu-icon-puzzle" aria-label="图标验证码" data-challenge-focus disabled={disabled}
      aria-describedby="human-verification-hint human-verification-keyboard human-verification-data" onClick={(event) => {
        if (event.detail === 0) {
          onChoose(`${Math.floor((column + .5) * width / COLUMNS)},${Math.floor((row + .5) * height / ROWS)}`);
          return;
        }
        const bounds = event.currentTarget.querySelector('img')?.getBoundingClientRect();
        if (!bounds?.width || !bounds.height) return;
        const x = Math.max(0, Math.min(width - 1, Math.floor((event.clientX - bounds.left) * width / bounds.width)));
        const y = Math.max(0, Math.min(height - 1, Math.floor((event.clientY - bounds.top) * height / bounds.height)));
        onChoose(`${x},${y}`);
      }} onKeyDown={(event) => {
        switch (event.key) {
          case 'ArrowLeft': setColumn(Math.max(0, column - 1)); break;
          case 'ArrowRight': setColumn(Math.min(COLUMNS - 1, column + 1)); break;
          case 'ArrowUp': setRow(Math.max(0, row - 1)); break;
          case 'ArrowDown': setRow(Math.min(ROWS - 1, row + 1)); break;
          default: return;
        }
        event.preventDefault();
      }}>
      {/* The ephemeral raster is already scaled by the browser and must bypass the image optimizer. */}
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img src={challenge.url} alt="" width={width} height={height} draggable={false} />
      <span className="auth-neu-icon-cursor" aria-hidden="true" style={{ left: `${column * 100 / COLUMNS}%`, top: `${row * 100 / ROWS}%` }} />
    </button>
  );
}

function ChallengeForm({ pending, onClose }: { pending: PendingHumanVerification; onClose: () => void }) {
  const { action } = pending;
  const [mode, setMode] = useState<Mode>('icon');
  const [generation, setGeneration] = useState(0);
  const [challenge, setChallenge] = useState<Challenge | null>(null);
  const [error, setError] = useState('');
  const [answer, setAnswer] = useState('');
  const [sending, setSending] = useState(false);
  const [stepUp, setStepUp] = useState(false);
  const form = useRef<HTMLFormElement>(null);
  const restoreFocus = useRef(false);
  const submission = useRef<AbortController | null>(null);
  const activity = useRef<ReturnType<typeof challengeActivity> | null>(null);

  useEffect(() => () => submission.current?.abort(), []);

  useEffect(() => {
    if (challenge && restoreFocus.current) {
      form.current?.querySelector<HTMLElement>('[data-challenge-focus]')?.focus();
      restoreFocus.current = false;
    }
  }, [challenge]);

  useEffect(() => {
    const abort = new AbortController();
    let mediaUrl: string | undefined;
    const request = (format: Mode) => axios.post<ChallengeResponse>('/api/user/human-challenge', { action, mode: format }, {
      signal: abort.signal, headers: { 'X-Human-Environment': challengeEnvironment() },
    });
    void (async () => {
      let format = mode;
      let { data: response } = await request(format);
      // Older backend processes still accept the numeric image during a staged release.
      if (format === 'icon' && response.code !== 200 && response.msg === '人机验证类型不正确' && !abort.signal.aborted) {
        format = 'image';
        ({ data: response } = await request(format));
      }
      if (abort.signal.aborted) return;
      if (response.code !== 200 || !response.data) {
        setError(response.msg || '验证码加载失败，请重试');
        return;
      }
      const { id, mediaType, content, prompt, width, height } = response.data;
      let icons: IconDetails | undefined;
      if (format === 'icon') {
        if (!prompt || !width || !height || !Number.isSafeInteger(width) || !Number.isSafeInteger(height) || width < 1 || height < 1) {
          setError('验证码加载失败，请重试');
          return;
        }
        icons = { prompt, width, height };
      }
      const mediaBytes = Uint8Array.from(atob(content), (character) => character.charCodeAt(0));
      mediaUrl = URL.createObjectURL(new Blob([mediaBytes], { type: mediaType }));
      activity.current = challengeActivity(performance.now());
      if (icons) setChallenge({ id, url: mediaUrl, mode: 'icon', icons });
      else if (format !== 'icon') setChallenge({ id, url: mediaUrl, mode: format });
    })().catch((failure: unknown) => {
      if (!abort.signal.aborted) setError(describeRequestError(failure, '验证码加载失败，请重试'));
    });
    return () => {
      abort.abort();
      activity.current = null;
      if (mediaUrl) URL.revokeObjectURL(mediaUrl);
    };
  }, [action, mode, generation]);

  const load = (nextMode: Mode) => {
    restoreFocus.current = true;
    activity.current = null;
    setAnswer('');
    setChallenge(null);
    setError('');
    setMode(nextMode);
    setGeneration((current) => current + 1);
  };

  const submitAnswer = async (value: string) => {
    if (submission.current || !challenge) return;
    const request = new AbortController();
    submission.current = request;
    setSending(true);
    const signals = activity.current?.header(performance.now());
    activity.current = null;
    try {
      const { data } = await axios.post<{ code: number; msg?: string }>('/api/user/send-code', null, {
        params: { email: pending.email, type: pending.type },
        headers: {
          'X-Human-Challenge': challenge.id, 'X-Human-Answer': value,
          'X-Human-Environment': challengeEnvironment(), 'X-Human-Signals': signals,
        },
        signal: request.signal, timeout: 30000,
      });
      if (request.signal.aborted) return;
      if (data.code === 428) {
        setStepUp(true);
        load(challenge.mode);
      } else if (data.code === 200) {
        pending.onSent();
        onClose();
      } else {
        setError(data.msg || '验证码发送失败，请重试');
        setChallenge(null);
        setAnswer('');
      }
    } catch (failure) {
      if (!request.signal.aborted) {
        setError(describeRequestError(failure, '发送失败，请重试'));
        setChallenge(null);
        setAnswer('');
      }
    } finally {
      submission.current = null;
      if (!request.signal.aborted) setSending(false);
    }
  };
  const displayedMode = challenge?.mode ?? mode;
  const hint = displayedMode === 'icon'
    ? challenge?.mode === 'icon' && challenge.icons.prompt
    : `请输入${displayedMode === 'image' ? '图片中的' : '语音中的'} 6 位数字。`;

  return (
    <form ref={form} className="auth-neu-challenge"
      onPointerMoveCapture={event => {
        const sample = activity.current;
        if (!sample || !event.isPrimary || !event.isTrusted) return;
        // Touch browsers can keep dispatching to the form after a finger leaves it.
        const { left, right, top, bottom } = event.currentTarget.getBoundingClientRect();
        if (event.clientX < left || event.clientX > right || event.clientY < top || event.clientY > bottom) {
          sample.endPointer();
          return;
        }
        sample.move(event.pointerId, event.clientX, event.clientY, event.isTrusted);
      }}
      onPointerDownCapture={event => activity.current?.record('down', event.isTrusted)}
      onPointerUpCapture={() => activity.current?.endPointer()}
      onPointerCancelCapture={() => activity.current?.endPointer()}
      onPointerLeave={() => activity.current?.endPointer()}
      onKeyDownCapture={event => activity.current?.record('key', event.isTrusted)}
      onClickCapture={event => {
        if (event.detail === 0) activity.current?.record('activate', event.isTrusted);
      }}
      onSubmit={(event) => {
        event.preventDefault();
        if (displayedMode !== 'icon' && /^[0-9]{6}$/.test(answer)) void submitAnswer(answer);
      }}>
      <div role="status" hidden={!stepUp && !sending}>{sending ? '正在验证…' : stepUp ? '请再完成一次验证，即可继续领取邮箱验证码。' : ''}</div>
      {hint && <p id="human-verification-hint">{hint}</p>}
      <div className="auth-neu-challenge-media" aria-busy={!challenge && !error}>
        {error ? <Alert showIcon type="error" title={error} /> : !challenge ? (
          <div className="auth-neu-challenge-loading" role="status"><Spin size="small" />正在加载验证码</div>
        ) : challenge.mode === 'icon' ? (
          <IconPuzzle key={challenge.id} challenge={challenge} onChoose={submitAnswer} disabled={sending} />
        ) : challenge.mode === 'image' ? (
          // The challenge is a same-origin ephemeral blob and never cached by the image optimizer.
          // eslint-disable-next-line @next/next/no-img-element
          <img key={challenge.id} src={challenge.url} width={245} height={85} alt="数字验证码，可切换到语音验证" />
        ) : (
          <audio key={challenge.id} data-challenge-focus controls src={challenge.url} preload="none" aria-label="语音验证码，英文数字" />
        )}
      </div>
      {challenge?.mode === 'icon' && <p id="human-verification-keyboard" className="auth-neu-icon-keyboard">键盘可用方向键选区，按回车确认。也可改用语音验证。</p>}
      <div className="auth-neu-challenge-tools">
        <Button disabled={sending} onClick={() => load(mode)}>换一个</Button>
        <Button disabled={sending} onClick={() => load(mode === 'audio' ? 'icon' : 'audio')}>
          {mode === 'audio' ? '改用图片验证' : '改用语音验证'}
        </Button>
      </div>
      {displayedMode !== 'icon' && <>
        <div className="auth-neu-challenge-answer">
          <label htmlFor="human-verification-answer">人机验证码</label>
          <Input id="human-verification-answer" data-challenge-focus={displayedMode === 'image' || undefined}
            disabled={sending} aria-describedby="human-verification-hint human-verification-data" inputMode="numeric"
            autoComplete="off" maxLength={6} value={answer} onChange={(event) => {
              setAnswer(event.target.value.normalize('NFKC').replace(/[^0-9]/g, '').slice(0, 6));
            }} />
        </div>
        <Button block type="primary" htmlType="submit" disabled={sending || !challenge || !/^[0-9]{6}$/.test(answer)}>继续</Button>
      </>}
      <p id="human-verification-data" className="auth-neu-icon-keyboard">为减少误判，本次验证会参考浏览器环境和验证框内的操作摘要。</p>
    </form>
  );
}

export default function HumanVerification({ pending, onClose }: { pending: PendingHumanVerification | null; onClose: () => void }) {
  if (!pending) return null;
  return <Modal open title="人机验证" width={460} centered footer={null} onCancel={onClose}
    rootClassName="auth-neu-modal-root" className="auth-neu-dialog" classNames={{
      container: 'auth-neu-dialog-surface', header: 'auth-neu-dialog-header',
      title: 'auth-neu-dialog-title', close: 'auth-neu-dialog-close', mask: 'auth-neu-dialog-mask',
    }}>
    <ChallengeForm key={pending.action} pending={pending} onClose={onClose} />
  </Modal>;
}
