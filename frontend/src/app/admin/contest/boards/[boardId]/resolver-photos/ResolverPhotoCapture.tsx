'use client';

import { CameraOutlined, RotateLeftOutlined, RotateRightOutlined, SearchOutlined } from '@ant-design/icons';
import { Alert, Button, Empty, Input, Segmented, Spin } from 'antd';
import FormScreen from '@/app/components/FormScreen';
import Image from 'next/image';
import Link from 'next/link';
import { externalBoardsPath } from '@/app/admin/_legacy/contest/externalBoardRoutes';
import { useEffect, useMemo, useRef, useState } from 'react';
import styles from './capture.module.css';

type Participant = {
  id: string;
  name: string | null;
  members: string | null;
  organization: string | null;
  seatNumber: string | null;
  seats: string[];
  thumbnailUrl: string | null;
};

type Roster = {
  eventName: string;
  boardName: string;
  team: boolean;
  organizationDisplay?: 'school' | 'university';
  participants: Participant[];
};

const seatOrder = new Intl.Collator('zh-CN', { numeric: true, sensitivity: 'base' });
const filters = ['全部', '未拍摄', '已拍摄'] as const;
type Filter = typeof filters[number];
const photoWidth = 1600;
const photoHeight = 1200;

async function request<T>(url: string, fallback: string, options?: RequestInit): Promise<T> {
  const response = await fetch(url, { cache: 'no-store', ...options });
  const result = await response.json().catch(() => null);
  if (response.ok && result?.code === 200) return result.data;
  if (response.status === 429 || response.status === 503) throw new Error(result?.msg || '服务器正在处理照片，请稍后重试');
  throw new Error(result?.msg || result?.message || fallback);
}

function displayName(participant: Participant, team: boolean) {
  return participant.name || (team ? '未命名队伍' : '未填写姓名');
}

function seatLabel(seat: string | undefined) {
  return seat ? `座位 ${seat}` : '未分配座位';
}

function drawPhoto(canvas: HTMLCanvasElement, image: HTMLImageElement, turns: number) {
  canvas.width = photoWidth;
  canvas.height = photoHeight;
  const context = canvas.getContext('2d');
  if (!context) throw new Error('无法生成照片，请重试。');

  const width = image.naturalWidth;
  const height = image.naturalHeight;
  const sideways = turns % 2 !== 0;
  const scale = Math.max(photoWidth / (sideways ? height : width), photoHeight / (sideways ? width : height));
  context.fillStyle = '#fff';
  context.fillRect(0, 0, photoWidth, photoHeight);
  context.translate(photoWidth / 2, photoHeight / 2);
  context.rotate(turns * Math.PI / 2);
  context.scale(scale, scale);
  context.drawImage(image, -width / 2, -height / 2);
}

function CaptureDialog({ participant, team, endpoint, file, onCapture, onClose, onSaved }: {
  participant: Participant;
  team: boolean;
  endpoint: string;
  file: File | null;
  onCapture: () => void;
  onClose: () => void;
  onSaved: (thumbnailUrl: string) => void;
}) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const active = useRef(false);
  const uploading = useRef(false);
  const [decoded, setDecoded] = useState<{ file: File; image: HTMLImageElement } | null>(null);
  const [failedFile, setFailedFile] = useState<File | null>(null);
  const [turns, setTurns] = useState(0);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const photo = decoded?.file === file ? decoded.image : null;

  useEffect(() => {
    active.current = true;
    return () => { active.current = false; };
  }, []);

  useEffect(() => {
    if (!file) return;
    let closed = false;
    const url = URL.createObjectURL(file);
    const image = new window.Image();
    image.src = url;
    void image.decode().then(() => {
      if (closed) return;
      setTurns(0);
      setError('');
      setDecoded({ file, image });
    }).catch(() => {
      if (!closed) setFailedFile(file);
    });
    return () => {
      closed = true;
      URL.revokeObjectURL(url);
    };
  }, [file]);

  useEffect(() => {
    const preview = canvas.current;
    if (!photo || !preview) return;
    const frame = window.requestAnimationFrame(() => {
      try {
        drawPhoto(preview, photo, turns);
      } catch (failure) {
        setError(failure instanceof Error ? failure.message : '无法预览照片。');
      }
    });
    return () => window.cancelAnimationFrame(frame);
  }, [photo, turns]);

  async function save() {
    if (!photo || uploading.current) return;
    uploading.current = true;
    setSaving(true);
    setError('');
    const controller = new AbortController();
    const timeout = window.setTimeout(() => controller.abort(), 60_000);
    try {
      const output = document.createElement('canvas');
      drawPhoto(output, photo, turns);
      const blob = await new Promise<Blob>((resolve, reject) => {
        output.toBlob(value => value ? resolve(value) : reject(new Error('无法生成照片，请重试。')), 'image/jpeg', 0.9);
      });
      if (!active.current) return;
      const body = new FormData();
      body.append('file', blob, 'capture.jpg');
      const result = await request<{ thumbnailUrl: string }>(`${endpoint}/${participant.id}`, '上传失败，请重试。', {
        method: 'POST', body, signal: controller.signal,
      });
      if (active.current) onSaved(result.thumbnailUrl);
    } catch (cause) {
      if (active.current) setError(cause instanceof Error && cause.name === 'Error' && cause.message !== 'Failed to fetch'
        ? cause.message : '上传失败，请检查网络后重试。');
    } finally {
      window.clearTimeout(timeout);
      uploading.current = false;
      if (active.current) setSaving(false);
    }
  }

  const name = displayName(participant, team);
  return (
    <FormScreen open centered width={540} title={name} onCancel={onClose} closable={!saving} keyboard={!saving} mask={{ closable: false }}
      footer={[
        <Button key="cancel" onClick={onClose} disabled={saving}>取消</Button>,
        <Button key="capture" icon={<CameraOutlined />} onClick={onCapture} disabled={saving} type={photo ? 'default' : 'primary'}>
          {file ? '重拍' : '打开系统相机'}
        </Button>,
        photo && <Button key="save" type="primary" onClick={save} loading={saving}>
          {participant.thumbnailUrl ? '确认替换' : '确认上传'}
        </Button>,
      ]}>
      <p className={styles.dialogSeat}>{seatLabel(participant.seatNumber ?? undefined)}</p>
      {photo ? <>
        <canvas className={styles.photoPreview} ref={canvas} role="img" aria-label="拍摄样片" />
        <div className={styles.photoActions}>
          <Button icon={<RotateLeftOutlined />} disabled={saving} onClick={() => setTurns(value => (value + 3) % 4)}>左转 90°</Button>
          <Button icon={<RotateRightOutlined />} disabled={saving} onClick={() => setTurns(value => (value + 1) % 4)}>右转 90°</Button>
        </div>
      </> : file && failedFile !== file && <div className={styles.placeholder} role="status"><Spin /> 正在读取照片</div>}
      {file && failedFile === file && <Alert type="error" showIcon title="无法读取这张照片，请重拍或使用 JPEG 格式。" />}
      {error && <Alert className={styles.cameraError} type="error" showIcon title={error} />}
    </FormScreen>
  );
}

export default function ResolverPhotoCapture({ boardId }: { boardId: string }) {
  const endpoint = `/api/leaderboard/admin/${boardId}/resolver/capture`;
  const [roster, setRoster] = useState<Roster | null>(null);
  const [loadError, setLoadError] = useState('');
  const [revision, setRevision] = useState(0);
  const [organization, setOrganization] = useState('');
  const [query, setQuery] = useState('');
  const [filter, setFilter] = useState<Filter>('全部');
  const cameraInput = useRef<HTMLInputElement>(null);
  const [selected, setSelected] = useState<Participant | null>(null);
  const [file, setFile] = useState<File | null>(null);
  const [notice, setNotice] = useState('');

  useEffect(() => {
    const controller = new AbortController();
    request<Roster>(endpoint, '无法加载拍摄名单。', { signal: controller.signal }).then(data => {
      if (!controller.signal.aborted) setRoster(data);
    }).catch(error => {
      if (!controller.signal.aborted) setLoadError(error instanceof Error ? error.message : '无法加载拍摄名单。');
    });
    return () => controller.abort();
  }, [endpoint, revision]);

  const ordered = useMemo(() => (roster?.participants ?? []).map(participant => ({
    ...participant,
    organization: participant.organization?.trim() || null,
    seatNumber: participant.seatNumber ?? [...participant.seats].sort(seatOrder.compare)[0] ?? null,
  })).sort((a, b) => {
    if (a.seatNumber && !b.seatNumber) return -1;
    if (b.seatNumber && !a.seatNumber) return 1;
    return seatOrder.compare(a.seatNumber ?? '', b.seatNumber ?? '')
      || seatOrder.compare(a.name ?? '', b.name ?? '') || seatOrder.compare(a.id, b.id);
  }), [roster]);
  const organizationChoices = [...new Set(ordered.flatMap(row => row.organization ? [row.organization] : []))].sort(seatOrder.compare);
  const organizationLabel = roster?.organizationDisplay === 'university' ? '学校' : '学院';
  const organizationRows = organization ? ordered.filter(row => row.organization === organization) : ordered;
  const keyword = query.trim().normalize('NFKC').toLowerCase();
  const visible = organizationRows.filter(row => {
    if (filter === '已拍摄' && !row.thumbnailUrl || filter === '未拍摄' && row.thumbnailUrl) return false;
    return !keyword || [row.name, row.members, ...row.seats].some(value => value?.normalize('NFKC').toLowerCase().includes(keyword));
  });
  const photographed = organizationRows.filter(row => row.thumbnailUrl).length;

  function openCamera() {
    const input = cameraInput.current;
    if (!input) return;
    input.value = '';
    input.click();
  }

  function closeCapture() {
    setSelected(null);
    setFile(null);
  }

  function savePhoto(thumbnailUrl: string) {
    if (!selected || !roster) return;
    setRoster({ ...roster, participants: roster.participants.map(row => row.id === selected.id ? { ...row, thumbnailUrl } : row) });
    setNotice(selected.thumbnailUrl ? '照片已替换' : '照片已上传');
    closeCapture();
  }

  return (
    <main className={styles.page} data-resolver-capture>
      <input ref={cameraInput} type="file" accept="image/*" capture="environment" hidden onChange={event => {
        const captured = event.currentTarget.files?.[0];
        event.currentTarget.value = '';
        if (captured) setFile(captured);
      }} />
      <div className={styles.content}>
        <header className={styles.header}>
          <Link href={externalBoardsPath}>返回外榜管理</Link>
          <h1>拍摄滚榜照</h1>
          {roster && <p>{roster.eventName}{roster.boardName !== roster.eventName && ` · ${roster.boardName}`}</p>}
        </header>
        {loadError && <Alert type="error" showIcon title={loadError}
          action={<Button onClick={() => { setLoadError(''); setRevision(value => value + 1); }}>重试</Button>} />}
        {!roster && !loadError && <div className={styles.placeholder} role="status"><Spin /> 正在加载拍摄名单</div>}
        {roster && <>
          <section className={styles.controls} aria-label="搜索和筛选">
            <label className={styles.organizationFilter}>
              <span>{organizationLabel}</span>
              <select value={organization} onChange={event => setOrganization(event.target.value)}>
                <option value="">全部{organizationLabel}</option>
                {organizationChoices.map(name => <option key={name} value={name}>{name}</option>)}
              </select>
            </label>
            <Input size="large" allowClear value={query} onChange={event => setQuery(event.target.value)}
              prefix={<SearchOutlined />} aria-label="搜索姓名、队名或座位号" placeholder="搜索姓名、队名或座位号" />
            <Segmented block options={[...filters]} value={filter} onChange={setFilter} aria-label="拍摄状态" />
            <div className={styles.progress}>
              <span>已拍摄 {photographed} / {organizationRows.length} {roster.team ? '队' : '人'}</span>
              <span role="status">{notice}</span>
            </div>
          </section>
          {visible.length ? <div className={styles.grid}>{visible.map(row => (
            <button type="button" key={row.id} className={styles.tile} data-photographed={Boolean(row.thumbnailUrl)}
              aria-label={`${displayName(row, roster.team)}，${seatLabel(row.seatNumber ?? undefined)}，${row.thumbnailUrl ? '重新拍摄' : '拍摄'}`}
              onClick={() => { setNotice(''); setSelected(row); openCamera(); }}>
              {row.thumbnailUrl && <Image className={styles.tilePhoto} src={row.thumbnailUrl} fill unoptimized alt="" />}
              <span className={styles.seat}>{seatLabel(row.seatNumber ?? undefined)}</span>
              {!row.thumbnailUrl && <CameraOutlined className={styles.cameraIcon} />}
              <span className={styles.identity}>
                <strong>{displayName(row, roster.team)}</strong>
                {row.members && <span>{row.members}</span>}
                {row.organization && <span>{row.organization}</span>}
              </span>
            </button>
          ))}</div> : <div className={styles.placeholder}><Empty description={ordered.length ? '没有符合条件的参赛者' : '暂无可拍摄的参赛者'} /></div>}
        </>}
      </div>
      {selected && roster && <CaptureDialog participant={selected} team={roster.team} endpoint={endpoint}
        file={file} onCapture={openCamera} onClose={closeCapture} onSaved={savePhoto} />}
    </main>
  );
}
