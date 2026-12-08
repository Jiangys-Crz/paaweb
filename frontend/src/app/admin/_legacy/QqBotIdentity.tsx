import { useState } from 'react';
import { Button, Input, List, Typography } from 'antd';
import { EditOutlined } from '@ant-design/icons';
import type { QqBotIdentity, QqBotIdentityKind } from '@/services/qqBot.service';
import styles from './QqBotManager.module.css';

const { Text } = Typography;
export const groupPattern = /^[A-Za-z0-9_-]{16,128}$/;

function roomNickname(identity: QqBotIdentity, groupId?: string) {
  return identity.memberGroupId && (!groupId || identity.memberGroupId === groupId) ? identity.memberNickname : null;
}

export function identityName(kind: QqBotIdentityKind, identity: QqBotIdentity, groupId?: string) {
  const nickname = kind === 'user' ? roomNickname(identity, groupId) : null;
  const name = identity.name || (nickname ? `${nickname}（群内昵称）` : null);
  if (identity.alias && !name) return `${identity.alias}（备注）`;
  if (identity.alias && identity.alias !== (identity.name || nickname)) return `${name}（备注：${identity.alias}）`;
  return name || (kind === 'group' ? '群名称未提供' : '用户昵称未提供');
}

export function IdentityDetails({ identity, kind, groupId, sourceGroup }: {
  identity: QqBotIdentity; kind: QqBotIdentityKind; groupId?: string; sourceGroup?: QqBotIdentity;
}) {
  const memberSource = kind === 'user' && !identity.name && roomNickname(identity, groupId) && sourceGroup;
  return <div className={styles.identity}>
    <Text strong>{identityName(kind, identity, groupId)}</Text>
    <Text code copyable={{ text: identity.openId, tooltips: ['复制 OpenID', '已复制'] }}>{identity.openId}</Text>
    {memberSource && <Text type="secondary" className={styles.sourceGroup}>昵称来自 {identityName('group', memberSource)} ·{' '}
      <Text code copyable={{ text: memberSource.openId, tooltips: ['复制群 OpenID', '已复制'] }}>{memberSource.openId}</Text></Text>}
  </div>;
}

interface DirectoryProps {
  kind: QqBotIdentityKind;
  entries: QqBotIdentity[];
  canEdit: boolean;
  groupFor?: (openId: string) => QqBotIdentity;
  onEdit: (kind: QqBotIdentityKind, identity: QqBotIdentity) => void;
}

export function IdentityDirectory({ kind, entries, canEdit, onEdit, groupFor }: DirectoryProps) {
  const [search, setSearch] = useState('');
  const [page, setPage] = useState(1);
  const term = search.trim().toLowerCase();
  const filtered = entries.filter(item => [item.openId, item.name, item.alias, item.memberNickname].some(value => value?.toLowerCase().includes(term)));
  const pageSize = 8;
  return <>
    {entries.length > 0 && <Input placeholder={kind === 'group' ? '搜索群名称、备注或 OpenID' : '搜索昵称、备注或 OpenID'}
      aria-label={kind === 'group' ? '搜索 QQ 群' : '搜索互动用户'} className={styles.search} allowClear value={search}
      onChange={event => { setSearch(event.target.value); setPage(1); }} />}
    <List size="small" className={styles.directory} rowKey="openId" dataSource={filtered}
      locale={{ emptyText: term ? '没有匹配的记录' : kind === 'group' ? '在目标 QQ 群中发送 @机器人 /help 后刷新。' : '用户与机器人互动后，在这里查看用户 OpenID 和昵称。' }}
      pagination={{ size: 'small', showSizeChanger: false, hideOnSinglePage: true, pageSize,
        current: Math.max(1, Math.min(page, Math.ceil(filtered.length / pageSize))), onChange: setPage }}
      renderItem={identity => <List.Item>
        <IdentityDetails kind={kind} identity={identity} sourceGroup={identity.memberGroupId ? groupFor?.(identity.memberGroupId) : undefined} />
        {canEdit && groupPattern.test(identity.openId) && <Button type="text" size="small" icon={<EditOutlined />}
          aria-label={`编辑备注 ${identity.openId}`} onClick={() => onEdit(kind, identity)}>备注</Button>}
      </List.Item>} />
  </>;
}
