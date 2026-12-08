'use client';

import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { Alert, Button, ColorPicker, Input, Modal, Pagination, QRCode, Select, Spin } from 'antd';
import FormScreen from '@/app/components/FormScreen';
import Link from 'next/link';
import { externalBoardsPath } from '@/app/admin/_legacy/contest/externalBoardRoutes';
import BalloonTaskIdentity from '@/app/components/BalloonTaskIdentity';
import { balloonJson, balloonRequest } from '@/app/utils/balloonRequest';
import type { BalloonAdminSnapshot, BalloonOrganization, BalloonProblem, BalloonRunner, BalloonTask } from '@/types/balloon';
import BalloonRunnerManager from './BalloonRunnerManager';

type Tab = 'accounts' | 'runners' | 'colors' | 'qr';
const pageSize = 30;

function detail(error: unknown) {
  return error instanceof Error ? error.message : '操作失败，请重试';
}

async function tableRows(source: File | string): Promise<string[][]> {
  const xlsx = await import('xlsx');
  if (typeof source !== 'string' && source.size > 1024 * 1024) throw new Error('导入表格最多 1 MB');
  const workbook = typeof source === 'string'
    ? xlsx.read(source.trim(), { type: 'string', raw: true })
    : xlsx.read(await source.arrayBuffer(), { type: 'array', raw: true });
  const sheet = workbook.Sheets[workbook.SheetNames[0]];
  if (!sheet) throw new Error('表格为空');
  return xlsx.utils.sheet_to_json<string[]>(sheet, { header: 1, raw: false, defval: '', blankrows: false })
    .map(row => row.map(cell => String(cell).trim())).filter(row => row.some(Boolean));
}

function runnerRows(rows: string[][]) {
  return rows.filter(([username]) => !['账号', '用户名', 'username'].includes(username?.toLowerCase()))
    .map(([username, password, displayName, role], index) => {
      if (!username || !password) throw new Error(`第 ${index + 1} 条记录缺少账号或密码`);
      if (role && role.toUpperCase() !== 'BALLOON') throw new Error(`第 ${index + 1} 条记录的角色应为 BALLOON`);
      return { username, password, displayName };
    });
}

function ColorEditor({ problems, edits, onChange, disabled }: {
  problems: BalloonProblem[];
  edits: Record<string, string>;
  onChange: (id: string, color: string) => void;
  disabled: boolean;
}) {
  const [selectedId, setSelectedId] = useState<string>();
  const selected = problems.find(problem => problem.id === selectedId);

  if (!problems.length) return <p>暂无题目，请先向外榜推送题目。</p>;
  const customColor = selected && (Object.hasOwn(edits, selected.id) ? edits[selected.id] : selected.customColor);
  const color = customColor || selected?.sourceColor;
  return <div className="balloon-settings">
    <Select value={selected?.id} onChange={setSelectedId} placeholder="选择题号" aria-label="题号"
      disabled={disabled} showSearch={{ optionFilterProp: 'label' }}
      options={problems.map(problem => ({ value: problem.id, label: `${problem.id} · ${problem.name}` }))} />
    {selected && <div className="balloon-color-row">
      <ColorPicker key={selected.id} value={color || null} format="hex" disabledFormat disabledAlpha disabled={disabled}
        onChange={value => onChange(selected.id, value.toHexString().toUpperCase())}>
        <Button disabled={disabled} aria-label={`选择题目 ${selected.id} 的气球颜色`}>
          {color && <span className="balloon-swatch" aria-hidden="true" style={{ backgroundColor: color }} />}
          {color || '选择颜色'}
        </Button>
      </ColorPicker>
      {selected.sourceColor && <span>接口颜色 {selected.sourceColor}</span>}
      <Button disabled={disabled || !customColor} onClick={() => onChange(selected.id, '')}>
        {selected.sourceColor ? '恢复接口颜色' : '清除自定义颜色'}
      </Button>
    </div>}
    {Object.keys(edits).length > 0 && <p role="status">{Object.keys(edits).length} 道题的颜色待保存</p>}
  </div>;
}

function AdminTask({ task, runners, base, updated, organization }: {
  task: BalloonTask; runners: BalloonRunner[]; base: string; updated: () => void; organization?: string;
}) {
  const [runner, setRunner] = useState<number>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  async function submit(action: 'assign' | 'complete') {
    if (busy || (action === 'assign' && !runner)) return;
    setBusy(true);
    setError('');
    try {
      await balloonRequest(`${base}/${task.submissionId}/${action}`, action === 'assign'
        ? balloonJson({ runnerId: runner, organization: organization || undefined }) : { method: 'POST' });
      updated();
    } catch (failure) {
      setError(detail(failure));
    } finally {
      setBusy(false);
    }
  }

  return <article className="balloon-panel balloon-task">
    <BalloonTaskIdentity task={task} />
    {task.status === 'PENDING' && task.organization && <p className="balloon-task-organization">{task.organization}</p>}
    {task.status === 'PENDING' && <div className="balloon-task-form">
      <Select value={runner} onChange={setRunner} aria-label={`选择 ${task.participant} 的分发员`}
        placeholder={runners.length ? '选择分发员' : '请先导入分发员'}
        options={runners.map(item => ({ value: item.id, label: `${item.displayName}（${item.username}）` }))} />
      <Button type="primary" disabled={!runner} loading={busy} onClick={() => void submit('assign')}>分派</Button>
    </div>}
    {task.status !== 'PENDING' && <div className="balloon-task-form">
      <span>分发员 {task.runnerName}</span>
      {task.status === 'ASSIGNED' && <Button size="small" loading={busy} onClick={() => void submit('complete')}>确认送达</Button>}
    </div>}
    {error && <p role="alert" className="balloon-error">{error}</p>}
  </article>;
}

function TaskColumn({ title, tasks, empty, base, runners, updated, variant, filter, filterKey = '', loading }: {
  title: string;
  tasks: BalloonTask[];
  empty: string;
  base: string;
  runners: BalloonRunner[];
  updated: () => void;
  variant: 'pending' | 'assigned' | 'completed';
  filter?: ReactNode;
  filterKey?: string;
  loading?: boolean;
}) {
  const [pagination, setPagination] = useState({ filterKey, page: 1 });
  const current = Math.min(pagination.filterKey === filterKey ? pagination.page : 1, Math.max(1, Math.ceil(tasks.length / pageSize)));
  const list = useRef<HTMLDivElement>(null);
  return <section className={`balloon-panel balloon-task-column balloon-column-${variant}`}>
    <h2>{title} {!loading && <span className="balloon-count">{tasks.length}</span>}</h2>
    {filter}
    <div key={filterKey} ref={list} className={variant === 'completed' ? 'balloon-card-grid' : 'balloon-task-list'}>
      {loading ? <p className="balloon-empty" role="status">正在加载待分派任务</p> : tasks.length === 0 ? <p className="balloon-empty">{empty}</p> :
        tasks.slice((current - 1) * pageSize, current * pageSize).map(task =>
          <AdminTask key={task.submissionId} task={task} base={base} runners={runners} updated={updated} organization={filterKey} />)}
    </div>
    {tasks.length > pageSize && <Pagination className="balloon-task-pagination" size="small" simple current={current}
      total={tasks.length} pageSize={pageSize} showSizeChanger={false} onChange={next => {
        setPagination({ filterKey, page: next });
        if (list.current) list.current.scrollTop = 0;
      }} />}
  </section>;
}

export default function BalloonAdmin({ boardId }: { boardId: string }) {
  const base = `/api/leaderboard/admin/${boardId}/balloons`;
  const runnerPath = `/board/${boardId}/balloons`;
  const [result, setResult] = useState<{ snapshot: BalloonAdminSnapshot; organization: string }>();
  const snapshot = result?.snapshot;
  const [selection, setSelection] = useState<BalloonOrganization>();
  const organization = selection?.value ?? '';
  const activeOrganization = useRef('');
  const [error, setError] = useState('');
  const [success, setSuccess] = useState('');
  const [tab, setTab] = useState<Tab>();
  const [settingsError, setSettingsError] = useState('');
  const [saving, setSaving] = useState(false);
  const [text, setText] = useState('');
  const [file, setFile] = useState<File>();
  const [edits, setEdits] = useState<Record<string, string>>({});
  const [runnerUrl, setRunnerUrl] = useState('');
  const request = useRef<AbortController | null>(null);

  const refresh = useCallback(async (force = false) => {
    if (request.current) {
      if (!force) return;
      request.current.abort();
    }
    const controller = new AbortController();
    request.current = controller;
    const organization = activeOrganization.current;
    try {
      const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(8000)]);
      const url = organization ? `${base}?${new URLSearchParams({ organization })}` : base;
      const value = await balloonRequest<BalloonAdminSnapshot>(url, { signal });
      if (!controller.signal.aborted) {
        setResult({ snapshot: value, organization });
        setError('');
      }
    } catch (failure) {
      if (!controller.signal.aborted) setError(detail(failure));
    } finally {
      if (request.current === controller) request.current = null;
    }
  }, [base]);

  useEffect(() => {
    const visibleRefresh = () => {
      if (document.visibilityState === 'visible') void refresh();
    };
    const initial = window.setTimeout(visibleRefresh, 0);
    const interval = window.setInterval(visibleRefresh, 3000);
    document.addEventListener('visibilitychange', visibleRefresh);
    return () => {
      window.clearTimeout(initial);
      window.clearInterval(interval);
      document.removeEventListener('visibilitychange', visibleRefresh);
      request.current?.abort();
      request.current = null;
    };
  }, [refresh]);

  function filterPending(next: string) {
    if (activeOrganization.current === next) return;
    const option = organizations.find(item => item.value === next);
    if (next && !option) return;
    activeOrganization.current = next;
    setSelection(option);
    setError('');
    void refresh(true);
  }

  function open(next: Tab) {
    setSettingsError('');
    setSuccess('');
    setText('');
    setFile(undefined);
    setEdits({});
    if (next === 'qr') setRunnerUrl(new URL(runnerPath, window.location.origin).href);
    setTab(next);
  }

  async function importColors() {
    if (!file && !text.trim()) return;
    setSettingsError('');
    try {
      const rows = await tableRows(file ?? text);
      const colors: Record<string, string> = Object.create(null);
      for (const [problemId, color = ''] of rows) {
        if (['题号', 'problemid', 'problem id'].includes(problemId?.toLowerCase())) continue;
        if (!snapshot?.problems.some(problem => problem.id === problemId)) throw new Error(`此外榜没有题目 ${problemId || '（空）'}`);
        if (Object.hasOwn(colors, problemId)) throw new Error(`题号重复 ${problemId}`);
        if (color && !/^#[0-9a-f]{6}$/i.test(color)) throw new Error(`题目 ${problemId} 的颜色须为 #RRGGBB`);
        colors[problemId] = color;
      }
      if (!Object.keys(colors).length) throw new Error('表格中没有颜色配置');
      setEdits(previous => ({ ...previous, ...colors }));
      setText('');
      setFile(undefined);
    } catch (failure) {
      setSettingsError(detail(failure));
    }
  }

  async function save() {
    if (saving || !tab) return;
    setSaving(true);
    setSettingsError('');
    try {
      if (tab === 'runners') {
        const rows = runnerRows(await tableRows(file ?? text));
        const count = await balloonRequest<number>(base + '/runners', balloonJson(rows));
        setSuccess(`已导入 ${count} 个分发员账号`);
      }
      if (tab === 'colors') {
        const colors = Object.entries(edits).map(([problemId, color]) => ({ problemId, color }));
        await balloonRequest(base + '/colors', balloonJson(colors, 'PUT'));
        setSuccess('已保存气球颜色');
      }
      setTab(tab === 'runners' ? 'accounts' : undefined);
      await refresh(true);
    } catch (failure) {
      setSettingsError(detail(failure));
    } finally {
      setSaving(false);
    }
  }

  const pendingMatchesFilter = result?.organization === organization;
  const pending = pendingMatchesFilter ? snapshot?.tasks.filter(task =>
    task.status === 'PENDING' && (!organization || task.organizationKey === organization)) ?? [] : [];
  const assigned = snapshot?.tasks.filter(task => task.status === 'ASSIGNED') ?? [];
  const completed = snapshot?.tasks.filter(task => task.status === 'COMPLETED') ?? [];
  const organizationLabel = snapshot?.organizationDisplay === 'university' ? '学校' : '学院';
  const organizations = snapshot?.organizations?.slice() ?? [];
  if (selection && !organizations.some(option => option.value === selection.value)) organizations.push(selection);
  const updateTasks = () => { void refresh(true); };
  const SettingsSurface = tab === 'qr' ? Modal : FormScreen;
  const tableInput = <>
    <Input.TextArea value={text} disabled={saving} onChange={event => { setText(event.target.value); setFile(undefined); }}
      rows={3} maxLength={20000} placeholder={tab === 'runners' ? '粘贴 Excel 表格或 CSV' : '例如 A,#E63946'} aria-label="粘贴表格" />
    <input type="file" accept=".xlsx,.xls,.csv,.tsv" disabled={saving} aria-label="选择导入表格"
      onChange={event => { setFile(event.currentTarget.files?.[0]); setText(''); event.currentTarget.value = ''; }} />
    {file && <p>{file.name}</p>}
  </>;

  return <main className="balloon-page">
    <header className="balloon-header">
      <div><h1>气球分发后台</h1><p>{snapshot?.name ?? `外榜 #${boardId}`}</p></div>
      <div className="balloon-toolbar">
        <Link href={externalBoardsPath}>返回外榜管理</Link>
        <Button onClick={() => open('qr')}>分发员入口</Button>
        <Button disabled={!snapshot} onClick={() => open('accounts')}>管理分发员</Button>
        <Button disabled={!snapshot} onClick={() => open('colors')}>题目气球颜色</Button>
        <Button type="primary" onClick={updateTasks}>刷新</Button>
      </div>
    </header>
    {error && <Alert type="error" title={error} showIcon style={{ marginBottom: 16 }} />}
    {success && <Alert type="success" title={success} showIcon closable style={{ marginBottom: 16 }} onClose={() => setSuccess('')} />}
    {!snapshot && !error && <Spin />}
    {snapshot && <>
      <section className="balloon-panel balloon-legend">
        <h2>题目气球颜色</h2>
        {snapshot.problems.length ? <ul className="balloon-legend-items">
          {snapshot.problems.map(problem => <li key={problem.id} title={problem.name}>
            <strong>{problem.id}</strong>
            <span className="balloon-swatch" aria-hidden="true" style={{ backgroundColor: problem.color ?? '#f1f5f9' }} />
            <span>{problem.color ?? '未设置'}</span>
          </li>)}
        </ul> : <p>暂无已同步的题目。</p>}
      </section>
      <p className="balloon-task-summary">{pendingMatchesFilter && `${organization ? '当前显示' : '共'} ${snapshot.tasks.length} 项气球任务，`}每位选手或队伍每题首次通过计 1 项。</p>
      <div className="balloon-admin-columns">
        <TaskColumn title="待分派" variant="pending" tasks={pending} filterKey={organization}
          empty={!pendingMatchesFilter && error ? '无法加载待分派任务，请刷新重试' : organization ? `所选${organizationLabel}暂无待分派任务` : '暂无待分派任务'}
          loading={!pendingMatchesFilter && !error}
          filter={<div className="balloon-organization-filter">
            <span>{organizationLabel}</span>
            <Select value={organization} onChange={filterPending} aria-label={`筛选待分派${organizationLabel}`}
              showSearch={{ optionFilterProp: 'label' }}
              options={[{ value: '', label: `全部${organizationLabel}` }, ...organizations]} />
          </div>}
          base={base} runners={snapshot.runners} updated={updateTasks} />
        <TaskColumn title="配送中" variant="assigned" empty="暂无配送中的任务" tasks={assigned}
          base={base} runners={snapshot.runners} updated={updateTasks} />
      </div>
      <TaskColumn title="已送达记录" variant="completed" empty="暂无已送达记录" tasks={completed}
        base={base} runners={snapshot.runners} updated={updateTasks} />
    </>}

    {(tab === 'accounts' || tab === 'runners') && <BalloonRunnerManager base={base} runners={snapshot?.runners ?? []} onClose={() => setTab(undefined)}
      onImport={() => open('runners')} onChanged={async message => { setSuccess(message); await refresh(true); }} />}
    <SettingsSurface open={!!tab && tab !== 'accounts'} onCancel={() => { if (!saving) setTab(tab === 'runners' ? 'accounts' : undefined); }} onOk={() => void save()}
      title={tab === 'runners' ? '导入气球分发员' : tab === 'colors' ? '题目气球颜色' : '分发员入口'}
      footer={tab === 'qr' ? null : undefined} confirmLoading={saving} okText={tab === 'runners' ? '导入' : '保存'} cancelText={tab === 'runners' ? '返回账号列表' : '取消'}
      okButtonProps={{ disabled: tab === 'runners' ? !file && !text.trim() : !Object.keys(edits).length }} destroyOnHidden>
      {tab === 'qr' ? <div className="balloon-settings" style={{ justifyItems: 'center' }}>
        <QRCode value={runnerUrl} /><Link href={runnerPath} target="_blank" rel="noopener noreferrer">{runnerUrl}</Link>
      </div> : <div className="balloon-settings">
        {tab === 'runners' && <>
          <p>按「账号、密码、姓名」导入，支持 NovaJudge 的第四列 BALLOON。再次导入同一账号会更新密码并退出旧会话。</p>
          {tableInput}
        </>}
        {tab === 'colors' && <>
          <ColorEditor problems={snapshot?.problems ?? []} edits={edits} disabled={saving}
            onChange={(id, color) => setEdits(previous => ({ ...previous, [id]: color }))} />
          <details className="balloon-color-import">
            <summary>批量导入颜色</summary>
            <div className="balloon-settings">
              <p>按「题号、颜色」导入，颜色使用 #RRGGBB。颜色留空会清除自定义颜色，恢复使用接口颜色。</p>
              {tableInput}
              <Button disabled={saving || (!file && !text.trim())} onClick={() => void importColors()}>载入颜色表</Button>
            </div>
          </details>
        </>}
        {settingsError && <Alert type="error" title={settingsError} showIcon />}
      </div>}
    </SettingsSurface>
  </main>;
}
