import { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, AutoComplete, Button, Card, Empty, Form, Input, Space, Switch, Tag, Typography, message } from 'antd';
import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import FormScreen from '@/app/components/FormScreen';
import { AdminTable as Table } from '@/app/admin/AdminTable';
import { canManageQqBot } from '@/security/qqBotAccess';
import { readStoredUser } from '@/utils/auth';
import { describeRequestError } from '@/utils/errorMessage';
import {
  getQqGroupGovernance, updateQqGroupPolicy,
  type QqBotIdentity, type QqGroupCapability, type QqGovernanceConfig, type QqGovernanceOutcome, type QqGovernanceRecord, type QqGroupPolicy,
} from '@/services/qqBot.service';
import { groupPattern, identityName, IdentityDetails } from './QqBotIdentity';
import styles from './QqBotManager.module.css';

const { Text } = Typography;
const outcomes: Record<QqGovernanceOutcome, { label: string; color?: string }> = {
  pending: { label: '待处理', color: 'processing' }, approved: { label: '已同意', color: 'success' },
  declined: { label: '已拒绝', color: 'error' }, recalled: { label: '已撤回', color: 'success' },
  manual: { label: '待人工处理', color: 'warning' }, kept: { label: '已保留' }, failed: { label: '处理失败', color: 'error' },
};

function isJoinPoll(record: QqGovernanceRecord) {
  return record.kind === 'join' && !record.userId;
}

function auditOutcome(record: QqGovernanceRecord) {
  if (isJoinPoll(record)) {
    if (record.outcome === 'failed') return { label: '检查失败', color: 'warning' };
    if (record.outcome === 'pending') return { label: '检查中', color: 'processing' };
  }
  return outcomes[record.outcome] ?? { label: '待确认' };
}

type PolicyForm = Omit<QqGroupPolicy, 'allowedGroups'> & { allowedText: string };

interface Props {
  appId: string | null;
  groups: QqBotIdentity[];
  users: QqBotIdentity[];
}

const dateFormat = new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', dateStyle: 'short', timeStyle: 'medium', hour12: false });
function formatTime(value: string) {
  const date = new Date(/(?:Z|[+-]\d{2}:?\d{2})$/i.test(value) ? value : value + '+08:00');
  return Number.isNaN(date.valueOf()) ? '—' : dateFormat.format(date);
}

function allowedEntries(value = '') {
  return [...new Set(value.split(/\r?\n/).map(line => line.trim().split('#', 1)[0]).filter(Boolean))];
}

function isGroupInvitation(value: string) {
  if (value.length > 1024) return false;
  if (/^[1-9]\d{4,11}$/.test(value)) return true;
  try {
    const url = new URL(value);
    if (url.username || url.password || url.port || /\s/.test(value)) return false;
    if (url.protocol === 'mqqapi:') return url.hostname === 'card' && url.pathname === '/show_pslcard' && url.search.length > 1;
    if (url.protocol !== 'https:') return false;
    if (url.hostname === 'qq.cn') return /^\/qqgroup\/.+/.test(url.pathname);
    return ['qun.qq.com', 'qm.qq.com', 'jq.qq.com'].includes(url.hostname) && (url.pathname.length > 1 || url.search.length > 1);
  } catch {
    return false;
  }
}

const roleLabels: Record<string, string> = { owner: '群主', admin: '管理员', member: '普通成员' };
const receiveLabels: Record<string, string> = { all: '全量群消息', only_mention: '仅 @ 消息', mention_and_context: '@ 消息与上下文' };

function GroupCapability({ capability }: { capability?: QqGroupCapability }) {
  if (!capability) return <Text type="secondary">群权限尚未核实</Text>;
  const role = roleLabels[capability.role || ''] || '角色未知';
  const mode = receiveLabels[capability.receiveMode || ''] || '收信范围未知';
  const canModerate = (capability.role === 'admin' || capability.role === 'owner') && capability.receiveMode === 'all';
  return <span title={capability.checkedAt ? `核实时间 ${formatTime(capability.checkedAt)}` : undefined}>
    <Tag color={canModerate ? 'success' : 'warning'}>{role} · {mode}</Tag>
  </span>;
}

export default function QqBotGovernance({ appId, groups, users }: Props) {
  const [config, setConfig] = useState<QqGovernanceConfig | null>(null);
  const [error, setError] = useState('');
  const [editing, setEditing] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [form] = Form.useForm<PolicyForm>();
  const chosenGroup = Form.useWatch('groupId', form);
  const sequence = useRef(0);
  const refresh = useCallback(async () => {
    if (!canManageQqBot(readStoredUser())) return;
    const number = ++sequence.current;
    try {
      const data = await getQqGroupGovernance();
      if (number === sequence.current && canManageQqBot(readStoredUser())) {
        setConfig(data);
        setError('');
      }
    } catch (cause) {
      if (number === sequence.current) setError(describeRequestError(cause, '读取群管理配置失败'));
    }
  }, []);

  useEffect(() => {
    const initial = window.setTimeout(refresh, 0);
    const timer = window.setInterval(() => {
      if (document.visibilityState === 'visible') void refresh();
    }, 15000);
    return () => { window.clearTimeout(initial); window.clearInterval(timer); };
  }, [refresh]);

  const groupsById = new Map([...groups, ...(config?.groups || [])].map(identity => [identity.openId, identity]));
  const usersById = new Map([...users, ...(config?.users || [])].map(identity => [identity.openId, identity]));
  const groupFor = (openId: string) => groupsById.get(openId) || { openId, name: null, alias: null };
  const groupOptions = [...groupsById.values()].filter(identity => groupPattern.test(identity.openId))
    .map(group => ({ value: group.openId, label: `${identityName('group', group)} · ${group.openId}` }));
  const capabilities = new Map((config?.capabilities || []).map(item => [item.groupId, item]));
  const memberCards = new Map((config?.memberCards || []).map(card => [`${card.groupId}:${card.userId}`, card.memberNickname]));
  function renderSender(row: QqGovernanceRecord) {
    if (!row.userId) return '—';
    const username = row.username || usersById.get(row.userId)?.name;
    const nickname = row.memberNickname || memberCards.get(`${row.groupId}:${row.userId}`);
    return <div className={styles.identity}>
      {username && <Text>QQ 昵称　{username}{!row.username && <Text type="secondary">（历史资料）</Text>}</Text>}
      {nickname && <Text>群名片　{nickname}{!row.memberNickname && <Text type="secondary">（历史资料）</Text>}</Text>}
      <Text code copyable={{ text: row.userId, tooltips: ['复制 OpenID', '已复制'] }}>{row.userId}</Text>
    </div>;
  }
  const policies = config?.policies || [];
  const ready = !!appId && config?.appId === appId && !error;

  function edit(policy?: QqGroupPolicy) {
    form.setFieldsValue(policy ? { ...policy, allowedText: policy.allowedGroups.join('\n') } : {
      groupId: '', joinEnabled: false, joinPolicy: '', recallEnabled: false, allowedText: '',
    });
    setEditing(policy?.groupId || '');
  }

  async function save() {
    if (!ready || !canManageQqBot(readStoredUser())) return;
    try {
      const data = await form.validateFields();
      setSaving(true);
      await updateQqGroupPolicy({
        groupId: data.groupId.trim(), joinEnabled: data.joinEnabled, joinPolicy: (data.joinPolicy || '').trim(),
        recallEnabled: data.recallEnabled, allowedGroups: allowedEntries(data.allowedText),
      }, appId);
      message.success('群管理策略已保存');
      setEditing(null);
      await refresh();
    } catch (cause) {
      if (!(cause && typeof cause === 'object' && 'errorFields' in cause)) message.error(describeRequestError(cause, '保存群管理策略失败'));
    } finally {
      setSaving(false);
    }
  }

  return <Space orientation="vertical" size="large" style={{ width: '100%', minWidth: 0 }}>
    {error && <Alert type="error" showIcon title={error} action={<Button onClick={refresh}>重试</Button>} />}
    <Card className={styles.status} title="群管理策略" extra={<Button type="primary" icon={<PlusOutlined />} disabled={!ready} onClick={() => edit()}>添加群策略</Button>}>
      <Typography.Paragraph type="secondary">请先在 QQ 群内授予机器人管理权限。识别普通群消息中的广告还需要开放平台的群消息接收权限。</Typography.Paragraph>
      <Table<QqGroupPolicy> size="small" rowKey="groupId" loading={!config && !error} dataSource={policies}
        pagination={{ pageSize: 8, hideOnSinglePage: true, showSizeChanger: false }} locale={{ emptyText: <Empty description="暂无群管理策略" /> }}
        columns={[
          { title: 'QQ 群', key: 'group', render: (_, row) => <IdentityDetails kind="group" identity={groupFor(row.groupId)} /> },
          { title: '群内权限', key: 'capability', render: (_, row) => <GroupCapability capability={capabilities.get(row.groupId)} /> },
          { title: '入群审批', key: 'join', render: (_, row) => <Tag color={row.joinEnabled ? 'success' : undefined}>{row.joinEnabled ? '已开启' : '已关闭'}</Tag> },
          { title: '推广消息撤回', key: 'recall', render: (_, row) => <Tag color={row.recallEnabled ? 'success' : undefined}>{row.recallEnabled ? '已开启' : '已关闭'}</Tag> },
          { title: '操作', key: 'actions', render: (_, row) => <Button type="link" disabled={!ready} onClick={() => edit(row)}>编辑</Button> },
        ]} />
    </Card>
    <Card className={styles.status} title="最近处理记录" extra={<Button icon={<ReloadOutlined />} onClick={refresh}>刷新</Button>}>
      <Table<QqGovernanceRecord> rowKey="id" size="small" loading={!config && !error} dataSource={config?.records || []}
        scroll={{ x: 880 }} pagination={{ pageSize: 10, showSizeChanger: false, hideOnSinglePage: true }} locale={{ emptyText: <Empty description="暂无处理记录" /> }}
        columns={[
          { title: '时间', dataIndex: 'createdAt', render: value => formatTime(value) },
          { title: 'QQ 群', key: 'group', render: (_, row) => <IdentityDetails kind="group" identity={groupFor(row.groupId)} /> },
          { title: '发送者 / 申请人', key: 'user', render: (_, row) => renderSender(row) },
          { title: '类型', key: 'type', render: (_, row) => isJoinPoll(row) ? '入群审批巡检' : row.kind === 'join' ? '入群申请' : '推广消息审核' },
          { title: '结果', key: 'outcome', render: (_, row) => {
            const { label, color } = auditOutcome(row);
            return <Tag color={color}>{label}</Tag>;
          } },
          { title: '处理原因', dataIndex: 'reason', render: reason => <Text className={styles.reason}>{reason || '—'}</Text> },
        ]} />
    </Card>
    <FormScreen title={editing ? '编辑群管理策略' : '添加群管理策略'} open={editing !== null} onCancel={() => setEditing(null)} onOk={save}
      confirmLoading={saving} okButtonProps={{ disabled: !ready }} cancelButtonProps={{ disabled: saving }} closable={!saving} okText="保存" width={740} destroyOnHidden>
      <Form form={form} layout="vertical" disabled={saving} onFinish={save}>
        <Form.Item name="groupId" label="管理的 QQ 群" extra={chosenGroup && <Space wrap>{identityName('group', groupFor(chosenGroup))}<GroupCapability capability={capabilities.get(chosenGroup)} /></Space>}
          rules={[{ required: true, message: '请选择或输入群 OpenID' }, { pattern: groupPattern, message: '请输入 QQ 官方群 OpenID' },
            { validator: (_, id?: string) => editing !== '' || !policies.some(policy => policy.groupId === id)
                ? Promise.resolve() : Promise.reject(new Error('该群已有策略，请在列表中编辑')) }]}>
          <AutoComplete disabled={!!editing || saving} options={groupOptions} placeholder="按群名搜索或输入群 OpenID"
            showSearch={{ filterOption: (value, option) => Boolean(option?.label.toLowerCase().includes(value.trim().toLowerCase())) }} />
        </Form.Item>
        <Form.Item name="joinEnabled" label="入群 AI 自动审批" valuePropName="checked"><Switch /></Form.Item>
        <Form.Item name="joinPolicy" label="入群审批规则" dependencies={['joinEnabled']}
          extra="机器人读取每条申请的加群方式、问题和回答。请填写标准答案或通过条件，信息不足时转人工处理。"
          rules={[({ getFieldValue }) => ({ required: Boolean(getFieldValue('joinEnabled')), whitespace: true, message: '开启自动审批时，请填写审批规则' }),
            { validator: (_, value?: string) => (value || '').length <= 2000 ? Promise.resolve() : Promise.reject(new Error('审批规则最多 2000 字')) }]}>
          <Input.TextArea rows={4} />
        </Form.Item>
        <Form.Item name="recallEnabled" label="自动撤回普通成员的推广消息" valuePropName="checked"
          extra="AI 根据群消息内容识别外群拉人、招聘兼职、商品和服务推广。即使没有群号或链接也会审核。协会通知、普通求助、日常联络和允许名单中的群邀请会保留。"><Switch /></Form.Item>
        <Form.Item name="allowedText" label="允许推广的群" extra="每行一个 5 至 12 位 QQ 群号或完整的 QQ 加群邀请链接，最多 100 条。"
          rules={[{ validator: (_, value?: string) => {
            const entries = allowedEntries(value);
            if (entries.length > 100) return Promise.reject(new Error('最多允许 100 条群号或邀请链接'));
            return entries.every(isGroupInvitation) ? Promise.resolve() : Promise.reject(new Error('请逐行填写 QQ 群号或官方加群链接，例如 https://qm.qq.com/q/…'));
          } }]}>
          <Input.TextArea rows={4} />
        </Form.Item>
      </Form>
    </FormScreen>
  </Space>;
}
