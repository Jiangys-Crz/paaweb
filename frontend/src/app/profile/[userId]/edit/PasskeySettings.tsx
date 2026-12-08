'use client';

import { Alert, Button, Input, Popconfirm, Typography, message } from 'antd';
import { KeyOutlined, PlusOutlined } from '@ant-design/icons';
import { useCallback, useEffect, useState } from 'react';
import { listPasskeys, passkeyError, registerPasskey, removePasskey, renamePasskey, supportsPasskeys, type PasskeyEntry } from '@/utils/passkeys';

export default function PasskeySettings() {
  const [entries,setEntries] = useState<PasskeyEntry[]>([]);
  const [name,setName] = useState('');
  const [edit,setEdit] = useState<{id:string;name:string} | null>(null);
  const [busy,setBusy] = useState(false);
  const [error,setError] = useState('');
  const [loaded,setLoaded] = useState(false);
  const reload=useCallback(async () => {
    try { setEntries(await listPasskeys()); setError(''); }
    catch (problem) { setError(passkeyError(problem)); }
    finally { setLoaded(true); }
  },[]);
  useEffect(() => { void reload(); },[reload]);

  async function change(action:()=>Promise<void>,notice:string) {
    if (busy) return;
    setBusy(true);
    try {
      await action();
      message.success(notice);
      setEdit(null);
      setName('');
      await reload();
    } catch (problem) { message.error(passkeyError(problem)); }
    finally { setBusy(false); }
  }

  return <section className="profile-passkeys" aria-label="管理通行密钥">
    <p>绑定后，可用设备的指纹、人脸或锁屏密码登录官网。</p>
    {error && <Alert type="error" showIcon title={error} action={<Button size="small" onClick={reload}>重试</Button>} />}
    <label htmlFor="new-passkey-name">新密钥名称</label>
    <div className="passkey-buttons">
      <Input id="new-passkey-name" value={name} maxLength={60} placeholder="例如：我的手机" onChange={e=>setName(e.target.value)} />
      <Button type="primary" icon={<PlusOutlined />} loading={busy} disabled={!name.trim() || !supportsPasskeys()}
        onClick={()=>change(()=>registerPasskey(name.trim()),'通行密钥已绑定')}>绑定</Button>
    </div>
    {!supportsPasskeys() && <Typography.Text type="secondary">当前浏览器不支持绑定，可用系统浏览器打开此页。</Typography.Text>}
    {loaded && !error && entries.length===0 && <Typography.Text type="secondary">尚未绑定通行密钥</Typography.Text>}
    {entries.map(key=><div className="profile-passkey-item" key={key.id}>
      {edit?.id===key.id ? <div className="passkey-buttons">
        <Input aria-label="密钥名称" autoFocus maxLength={60} value={edit.name} onChange={e=>setEdit({...edit,name:e.target.value})} />
        <Button disabled={busy || !edit.name.trim()} onClick={()=>change(()=>renamePasskey(key.id,edit.name.trim()),'名称已更新')}>保存</Button>
        <Button disabled={busy} onClick={()=>setEdit(null)}>取消</Button>
      </div> : <>
        <strong><KeyOutlined /> {key.name}</strong>
        <Typography.Text type="secondary">{key.lastUsedAt ? '上次使用 '+key.lastUsedAt.slice(0,10) : '绑定于 '+key.createdAt.slice(0,10)}</Typography.Text>
        <div className="passkey-buttons">
          <Button size="small" disabled={busy} onClick={()=>setEdit({id:key.id,name:key.name})}>重命名</Button>
          <Popconfirm title="移除这把通行密钥？" description="此密钥将无法再登录你的账号。" okText="移除" cancelText="取消"
            onConfirm={()=>change(()=>removePasskey(key.id),'通行密钥已移除')}>
            <Button danger size="small" disabled={busy}>移除</Button>
          </Popconfirm>
        </div>
      </>}
    </div>)}
  </section>;
}
