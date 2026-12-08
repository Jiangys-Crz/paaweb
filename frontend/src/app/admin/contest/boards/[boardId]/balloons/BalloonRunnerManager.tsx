'use client';

import { useState } from 'react';
import { Alert, Button, Form, Input, Popconfirm } from 'antd';
import FormScreen from '@/app/components/FormScreen';
import { balloonJson, balloonRequest } from '@/app/utils/balloonRequest';
import type { BalloonRunner } from '@/types/balloon';

type Credentials = { username: string; displayName?: string; password?: string };

export default function BalloonRunnerManager({ base, runners, onClose, onImport, onChanged }: {
  base: string;
  runners: BalloonRunner[];
  onClose: () => void;
  onImport: () => void;
  onChanged: (message: string) => Promise<void>;
}) {
  const [form] = Form.useForm<Credentials>();
  const [editing, setEditing] = useState<BalloonRunner | 'new'>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [query, setQuery] = useState('');
  const keyword = query.trim().toLowerCase();
  const visible = runners.filter(runner => [runner.username, runner.displayName].some(value => value.toLowerCase().includes(keyword)));

  function edit(runner: BalloonRunner | 'new') {
    setError('');
    form.setFieldsValue(runner === 'new'
      ? { username: '', displayName: '', password: '' }
      : { username: runner.username, displayName: runner.displayName, password: '' });
    setEditing(runner);
  }

  function cancelEdit() {
    form.resetFields();
    setEditing(undefined);
    setError('');
  }

  async function change(path: string, options: RequestInit, message: string) {
    setBusy(true);
    setError('');
    try {
      await balloonRequest(base + '/runners/' + path, options);
      cancelEdit();
      await onChanged(message);
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : '操作失败，请重试');
    } finally {
      setBusy(false);
    }
  }

  function save(values: Credentials) {
    if (busy || !editing) return;
    const create = editing === 'new';
    void change(create ? 'create' : String(editing.id), balloonJson(values, create ? 'POST' : 'PUT'),
      create ? '已新增分发员' : '已保存分发员账号');
  }

  return <FormScreen open title="管理气球分发员" footer={null} width={680} closable={!busy} keyboard={!busy}
    mask={{ closable: !busy }} onCancel={onClose}>
    <div className="balloon-settings">
      {error && <Alert type="error" title={error} showIcon />}
      <Form form={form} layout="vertical" disabled={busy} onFinish={save} hidden={!editing}>
        <h3>{editing === 'new' ? '新增分发员' : '编辑分发员'}</h3>
        <Form.Item name="username" label="账号" rules={[{ required: true, whitespace: true }, {
          pattern: /^[a-zA-Z0-9_.@-]{1,64}$/, message: '可使用 1–64 位字母、数字或 . _ @ -',
        }]}><Input maxLength={64} autoComplete="off" /></Form.Item>
        <Form.Item name="displayName" label="姓名"><Input maxLength={100} /></Form.Item>
        <Form.Item name="password" label={editing === 'new' ? '密码' : '重置密码'}
          extra={editing === 'new' ? undefined : '留空保留原密码。重置密码后，分发员需要重新登录。'}
          rules={[{
            validator: (_, value?: string) => {
              if (!value && editing !== 'new') return Promise.resolve();
              return value?.trim() && value.length >= 6 && new TextEncoder().encode(value).length <= 72
                ? Promise.resolve() : Promise.reject(new Error('密码须至少 6 个字符，最多 72 字节'));
            },
          }]}><Input.Password maxLength={72} autoComplete="new-password" /></Form.Item>
        <div className="balloon-toolbar">
          <Button type="primary" htmlType="submit" loading={busy}>保存</Button>
          <Button onClick={cancelEdit}>返回账号列表</Button>
        </div>
      </Form>
      {!editing && <>
        <div className="balloon-toolbar">
          <Input value={query} onChange={event => setQuery(event.target.value)} allowClear
            placeholder="搜索账号或姓名" aria-label="搜索分发员账号或姓名" />
          <Button type="primary" disabled={busy} onClick={() => edit('new')}>新增分发员</Button>
          <Button disabled={busy} onClick={onImport}>批量导入</Button>
        </div>
        <div className="balloon-account-list">
          <table className="balloon-account-table">
            <thead><tr><th>账号</th><th>姓名</th><th>操作</th></tr></thead>
            <tbody>{visible.map(runner => <tr key={runner.id}>
              <td>{runner.username}</td><td>{runner.displayName}</td>
              <td><div className="balloon-toolbar">
                <Button size="small" disabled={busy} aria-label={`编辑 ${runner.username}`} onClick={() => edit(runner)}>编辑</Button>
                <Popconfirm title={`删除 ${runner.username}？`} description="未送达任务将回到待分派，送达记录会保留。"
                  okText="删除" cancelText="取消" okButtonProps={{ danger: true }}
                  onConfirm={() => change(String(runner.id), { method: 'DELETE' }, '已删除分发员')}>
                  <Button size="small" danger disabled={busy} aria-label={`删除 ${runner.username}`}>删除</Button>
                </Popconfirm>
              </div></td>
            </tr>)}</tbody>
          </table>
          {!visible.length && <p className="balloon-account-empty">{runners.length ? '没有匹配的账号' : '暂无分发员账号'}</p>}
        </div>
      </>}
    </div>
  </FormScreen>;
}
