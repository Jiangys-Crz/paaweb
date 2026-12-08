"use client";

import { useCallback, useEffect, useRef, useState } from 'react';
import {
  Alert, AutoComplete, Button, Card, Col, DatePicker, Descriptions, Empty, Form, Input,
  InputNumber, Popconfirm, Result, Row, Select, Space, Spin, Switch,
   Tabs, Tag, Typography, message,
} from 'antd';
import styles from './QqBotManager.module.css';
import { IdentityDetails, IdentityDirectory, groupPattern, identityName } from './QqBotIdentity';
import QqBotGovernance from './QqBotGovernance';
import FormScreen from '@/app/components/FormScreen';
import { AdminTable as Table } from '@/app/admin/AdminTable';
import { PlusOutlined, ReloadOutlined, SaveOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import utc from 'dayjs/plugin/utc';
import timezone from 'dayjs/plugin/timezone';
import { readStoredUser } from '@/utils/auth';
import { describeRequestError } from '@/utils/errorMessage';
import { canManageQqBot } from '@/security/qqBotAccess';
import {
  createQqBotTask, deleteQqBotTask, getQqBotConfig, getQqBotStatus,
  getQqBotTasks, reconnectQqBot, updateQqBotIdentityAlias, updateQqBotConfig, updateQqBotTask,
  type QqBotConfig, type QqBotIdentity, type QqBotIdentityKind, type QqBotRecurrence, type QqBotStatus,
  type QqBotTask, type QqBotTaskInput,
} from '@/services/qqBot.service';

dayjs.extend(utc);
dayjs.extend(timezone);

const { Text, Paragraph, Title } = Typography;
const SHANGHAI = 'Asia/Shanghai';
const legacyGroupPattern = /^[1-9][0-9]{4,14}$/;
const defaults: QqBotConfig = {
  enabled: false,
  appId: null,
  appSecretConfigured: false,
  hydroBaseUrl: '',
  hydroApiKeyConfigured: false,
  reconnectSeconds: 10,
  typingMillisPerChar: 60,
  minReplyDelayMillis: 600,
  maxReplyDelayMillis: 12000,
  queryGroups: [],
  pushGroups: [],
  pushOffline: false,
  pushOnline: false,
  pushTraining: false,
  pushBoard: false,
};

const recurrenceOptions: { value: QqBotRecurrence; label: string }[] = [
  { value: 'ONCE', label: '仅一次' },
  { value: 'DAILY', label: '每天' },
  { value: 'WEEKLY', label: '每周' },
  { value: 'INTERVAL', label: '每隔 N 分钟' },
];

const commands = [
  ['/help', '查看全部指令及用法'],
  ['/offline', '查看近期线下比赛与报名状态'],
  ['/online', '查看协会 OJ 及 CP Tracker 的近期线上比赛'],
  ['/training', '查看协会近期培训及报名信息'],
  ['/notice', '查看最近 5 条协会通知'],
  ['/news', '查看最近 5 条协会新闻'],
  ['/publicity', '查看最近 5 条协会公示'],
  ['/board', '查看最近 5 条外榜及比赛时间'],
  ['/Rating 用户名', '查看官网校内线下赛 Rating 卡片'],
  ['/OJRating 用户名', '查看协会 OJ Rating 卡片'],
  ['/tracker 用户名', '查看官网用户的五平台刷题统计卡片'],
];

interface TaskFormValues {
  title: string;
  groupId: string;
  content?: string;
  imageText?: string;
  dueAt: Dayjs;
  recurrence: QqBotRecurrence;
  intervalMinutes?: number | null;
  enabled: boolean;
}

function errorText(error: unknown, fallback: string) {
  return describeRequestError(error, error instanceof Error && error.message ? error.message : fallback);
}

function isFormError(error: unknown) {
  return Boolean(error && typeof error === 'object' && 'errorFields' in error);
}

function formatTime(value?: string | null) {
  if (!value) return '—';
  // 服务端无时区时间为上海本地时间，有时区时间转换为上海时间。
  const time = /(?:Z|[+-]\d{2}:?\d{2})$/i.test(value)
    ? dayjs(value).tz(SHANGHAI) : dayjs.tz(value, SHANGHAI);
  return time.isValid() ? time.format('YYYY-MM-DD HH:mm:ss') : '—';
}

function validateUrl(value: string, protocols: string[]) {
  try {
    const url = new URL(value);
    return protocols.includes(url.protocol) && !url.username && !url.password && !url.hash;
  } catch {
    return false;
  }
}

export default function QqBotManager() {
  const [form] = Form.useForm<QqBotConfig>();
  const [taskForm] = Form.useForm<TaskFormValues>();
  const [authorized, setAuthorized] = useState<boolean | null>(null);
  const [loading, setLoading] = useState(true);
  const [loaded, setLoaded] = useState(false);
  const [loadError, setLoadError] = useState('');
  const [saving, setSaving] = useState(false);
  const [reconnecting, setReconnecting] = useState(false);
  const statusRequest = useRef(0);
  const [aliasTarget, setAliasTarget] = useState<{ kind: QqBotIdentityKind; identity: QqBotIdentity; appId: string } | null>(null);
  const [aliasForm] = Form.useForm<{ alias: string }>();
  const [aliasSaving, setAliasSaving] = useState(false);
  const [status, setStatus] = useState<QqBotStatus | null>(null);
  const [tasks, setTasks] = useState<QqBotTask[]>([]);
  const [taskModalOpen, setTaskModalOpen] = useState(false);
  const [editingTask, setEditingTask] = useState<QqBotTask | null>(null);
  const [taskSaving, setTaskSaving] = useState(false);
  const [changingTaskId, setChangingTaskId] = useState<string | null>(null);
  const [secretState, setSecretState] = useState({ appId: null as string | null, appSecretConfigured: false, hydroApiKeyConfigured: false });
  const [savedGroups, setSavedGroups] = useState<Pick<QqBotConfig, 'queryGroups' | 'pushGroups'>>({ queryGroups: [], pushGroups: [] });
  const enabled = Form.useWatch('enabled', form);
  const appId = Form.useWatch('appId', form);
  const queryGroups = Form.useWatch('queryGroups', form);
  const pushGroups = Form.useWatch('pushGroups', form);
  const recurrence = Form.useWatch('recurrence', taskForm);
  const appSecretConfigured = secretState.appSecretConfigured && secretState.appId === appId?.trim();
  const taskGroup = Form.useWatch('groupId', taskForm);
  const groupMap = new Map((status?.groups || []).map(identity => [identity.openId, identity]));
  const groupFor = (id: string): QqBotIdentity => groupMap.get(id) || { openId: id, name: null, alias: null };
  const groupIds = [...new Set([...groupMap.keys(), ...(status?.observedGroups || []), ...savedGroups.queryGroups,
    ...savedGroups.pushGroups, ...tasks.map(task => task.groupId)])].filter(Boolean);
  const groups = groupIds.map(groupFor);
  const users = status?.users || [];
  const optionIds = new Set([...groupIds, ...(queryGroups || []), ...(pushGroups || [])]);
  const groupOptions = [...optionIds].map(value => ({ value, label: `${identityName('group', groupFor(value))} · ${value}` }));
  const groupSearch = { filterOption: (input: string, option?: { label: string }) =>
    Boolean(option?.label.toLowerCase().includes(input.trim().toLowerCase())) };
  const needsGroupRemap = [...(queryGroups || []), ...(pushGroups || [])].some(group => !groupPattern.test(group));

  useEffect(() => {
    const sync = () => setAuthorized(canManageQqBot(readStoredUser()));
    sync();
    window.addEventListener('auth-state-change', sync);
    return () => window.removeEventListener('auth-state-change', sync);
  }, []);

  const refreshStatus = useCallback(async () => {
    const request = ++statusRequest.current;
    const fresh = await getQqBotStatus();
    if (request === statusRequest.current && canManageQqBot(readStoredUser())) setStatus(fresh);
  }, []);

  const load = useCallback(async () => {
    if (!canManageQqBot(readStoredUser())) return;
    setLoading(true);
    setLoadError('');
    try {
      const [config, nextTasks] = await Promise.all([
        getQqBotConfig(), getQqBotTasks(), refreshStatus(),
      ]);
      if (!canManageQqBot(readStoredUser())) return;
      // 凭据只在更换时填写，不将任何服务端返回的凭据放进表单。
      form.setFieldsValue({ ...defaults, ...config, appSecret: '', hydroApiKey: '' });
      setSecretState({
        appId: config.appId,
        appSecretConfigured: Boolean(config.appSecretConfigured),
        hydroApiKeyConfigured: Boolean(config.hydroApiKeyConfigured),
      });
      setSavedGroups({ queryGroups: config.queryGroups || [], pushGroups: config.pushGroups || [] });
      setTasks(nextTasks);
      setLoaded(true);
    } catch (error) {
      setLoadError(errorText(error, '读取机器人配置失败'));
    } finally {
      setLoading(false);
    }
  }, [form, refreshStatus]);

  useEffect(() => {
    if (!authorized) return;
    const initialLoad = window.setTimeout(() => void load(), 0);
    const timer = window.setInterval(() => {
      if (!canManageQqBot(readStoredUser())) return;
      void refreshStatus().catch(() => undefined);
    }, 15000);
    return () => {
      window.clearTimeout(initialLoad);
      window.clearInterval(timer);
    };
  }, [authorized, load, refreshStatus]);

  const save = async () => {
    if (!canManageQqBot(readStoredUser())) return;
    try {
      const values = await form.validateFields();
      setSaving(true);
      await updateQqBotConfig({
        enabled: values.enabled,
        appId: values.appId?.trim() || null,
        appSecret: values.appSecret?.trim() || null,
        hydroBaseUrl: values.hydroBaseUrl.trim().replace(/\/+$/, ''),
        hydroApiKey: values.hydroApiKey?.trim() || null,
        reconnectSeconds: values.reconnectSeconds,
        typingMillisPerChar: values.typingMillisPerChar,
        minReplyDelayMillis: values.minReplyDelayMillis,
        maxReplyDelayMillis: values.maxReplyDelayMillis,
        queryGroups: [...new Set(values.queryGroups || [])],
        pushGroups: [...new Set(values.pushGroups || [])],
        pushOffline: values.pushOffline,
        pushOnline: values.pushOnline,
        pushTraining: values.pushTraining,
        pushBoard: values.pushBoard,
      });
      const config = await getQqBotConfig();
      form.setFieldsValue({ appId: config.appId, appSecret: '', hydroApiKey: '' });
      setSecretState({
        appId: config.appId,
        appSecretConfigured: Boolean(config.appSecretConfigured),
        hydroApiKeyConfigured: Boolean(config.hydroApiKeyConfigured),
      });
      setSavedGroups({ queryGroups: config.queryGroups || [], pushGroups: config.pushGroups || [] });
      message.success('机器人配置已保存');
      await refreshStatus();
    } catch (error) {
      if (!isFormError(error)) message.error(errorText(error, '保存配置失败'));
    } finally {
      setSaving(false);
    }
  };

  const reconnect = async () => {
    if (!canManageQqBot(readStoredUser())) return;
    setReconnecting(true);
    try {
      await reconnectQqBot();
      await refreshStatus();
      message.success('已发起重新连接');
    } catch (error) {
      message.error(errorText(error, '重新连接失败'));
    } finally {
      setReconnecting(false);
    }
  };

  const editAlias = (kind: QqBotIdentityKind, identity: QqBotIdentity) => {
    if (!status?.appId) return;
    aliasForm.setFieldsValue({ alias: identity.alias || '' });
    setAliasTarget({ kind, identity, appId: status.appId });
  };

  const saveAlias = async () => {
    if (!aliasTarget || !canManageQqBot(readStoredUser())) return;
    try {
      const values = await aliasForm.validateFields();
      setAliasSaving(true);
      await updateQqBotIdentityAlias(aliasTarget.kind, aliasTarget.identity.openId, aliasTarget.appId, (values.alias || '').trim());
      setAliasTarget(null);
      message.success('备注已保存');
      await refreshStatus().catch(() => message.warning('备注已保存，请刷新运行状态以查看。'));
    } catch (error) {
      if (!isFormError(error)) message.error(errorText(error, '保存备注失败'));
    } finally {
      setAliasSaving(false);
    }
  };

  const openTask = (task?: QqBotTask) => {
    setEditingTask(task || null);
    taskForm.resetFields();
    taskForm.setFieldsValue(task ? {
      ...task,
      enabled: task.enabled && groupPattern.test(task.groupId),
      imageText: (task.images || []).join('\n'),
      // DatePicker 编辑的是上海墙上时间，不受管理员浏览器时区影响。
      dueAt: dayjs(formatTime(task.dueAt)),
    } : {
      title: '', groupId: '', content: '', imageText: '',
      dueAt: dayjs(dayjs().tz(SHANGHAI).add(5, 'minute').format('YYYY-MM-DD HH:mm:ss')),
      recurrence: 'ONCE', intervalMinutes: 60, enabled: true,
    });
    setTaskModalOpen(true);
  };

  const saveTask = async () => {
    if (!canManageQqBot(readStoredUser())) return;
    try {
      const values = await taskForm.validateFields();
      const content = values.content?.trim() || '';
      const images = (values.imageText || '').split(/\r?\n/).map(item => item.trim()).filter(Boolean);
      if (!content && images.length === 0) {
        message.error('请至少填写消息文字或一张图片');
        return;
      }
      setTaskSaving(true);
      const task: QqBotTaskInput = {
        title: values.title.trim(), groupId: values.groupId.trim(), content, images,
        dueAt: values.dueAt.format('YYYY-MM-DDTHH:mm:ss'), recurrence: values.recurrence,
        intervalMinutes: values.recurrence === 'INTERVAL' ? values.intervalMinutes || null : null,
        enabled: values.enabled,
      };
      if (editingTask) await updateQqBotTask(editingTask.id, task);
      else await createQqBotTask(task);
      setTasks(await getQqBotTasks());
      setTaskModalOpen(false);
      message.success('定时消息已保存');
    } catch (error) {
      if (!isFormError(error)) message.error(errorText(error, '保存定时消息失败'));
    } finally {
      setTaskSaving(false);
    }
  };

  const changeTask = async (task: QqBotTask, nextEnabled?: boolean) => {
    if (!canManageQqBot(readStoredUser())) return;
    setChangingTaskId(task.id);
    try {
      if (nextEnabled === undefined) await deleteQqBotTask(task.id);
      else await updateQqBotTask(task.id, {
        title: task.title, groupId: task.groupId, content: task.content, images: task.images,
        dueAt: task.dueAt, recurrence: task.recurrence,
        intervalMinutes: task.intervalMinutes, enabled: nextEnabled,
      });
      setTasks(await getQqBotTasks());
      message.success(nextEnabled === undefined ? '定时消息已删除' : nextEnabled ? '定时消息已启用' : '定时消息已停用');
    } catch (error) {
      message.error(errorText(error, '更新定时消息失败'));
    } finally {
      setChangingTaskId(null);
    }
  };

  if (authorized === null) return <Spin />;
  if (!authorized) return <Result status="403" title="仅超级管理员可管理 QQ 机器人" subTitle="请使用状态正常的超级管理员账号登录。" />;

  const groupRules = (previous: string[]) => [{
    validator: (_: unknown, groups: string[] | undefined) => {
      if (groups && new Set(groups).size > 100) return Promise.reject(new Error('最多可指定 100 个群'));
      const valid = (groups || []).every(group => groupPattern.test(group) || (legacyGroupPattern.test(group) && previous.includes(group)));
      return valid
        ? Promise.resolve() : Promise.reject(new Error('请填写 QQ 官方群 OpenID'));
    },
  }];

  return (
    <Space orientation="vertical" size="large" style={{ width: '100%', minWidth: 0 }}>
      <div>
        <Title level={3} style={{ margin: 0 }}>QQ 机器人管理</Title>
        <Text type="secondary">通过 QQ 开放平台连接机器人并管理群查询、信息推送及定时消息。所有时间均为北京时间。</Text>
      </div>
      {loadError && <Alert type="error" showIcon title={loadError} action={<Button size="small" onClick={() => void load()}>重新加载</Button>} />}
      <Card className={styles.status} title="运行状态" extra={<Space wrap>
        <Button icon={<ReloadOutlined />} onClick={() => void refreshStatus().catch(error => message.error(errorText(error, '刷新状态失败')))}>刷新状态</Button>
        <Button onClick={reconnect} loading={reconnecting} disabled={!loaded || !status?.enabled}>重新连接</Button>
      </Space>}>
        <Descriptions size="small" column={{ xs: 1, sm: 2, lg: 3 }} items={[
          { key: 'connection', label: '连接', children: <Tag color={status?.connected ? 'success' : status?.connecting ? 'processing' : 'default'}>{status?.connected ? '已连接' : status?.connecting ? '连接中' : status?.enabled ? '未连接' : '未启用'}</Tag> },
          { key: 'account', label: 'QQ 账号', children: status?.self?.user_id ? <IdentityDetails kind="user" identity={{ openId: String(status.self.user_id), name: status.self.nickname || null, alias: null }} /> : '—' },
          { key: 'appId', label: 'AppID', children: status?.appId || '—' },
          { key: 'queue', label: '待发送消息', children: status?.queueSize ?? '—' },
          { key: 'connectedAt', label: '最近连接', children: formatTime(status?.lastConnectedAt) },
          { key: 'tasks', label: '定时任务总数', children: status?.scheduledTasks ?? '—' },
          { key: 'error', label: '最近错误', children: status?.lastError || '无' },
        ]} />
        <Tabs size="small" items={[
          { key: 'groups', label: `QQ 群（${groups.length}）`, children: <IdentityDirectory kind="group" entries={groups}
            onEdit={editAlias} canEdit={!!status?.appId && Array.isArray(status.groups)} /> },
          { key: 'users', label: `互动用户（${users.length}）`, children: <IdentityDirectory kind="user" entries={users} groupFor={groupFor}
            onEdit={editAlias} canEdit={!!status?.appId && Array.isArray(status.users)} /> },
        ]} />
      </Card>
      <Tabs className={styles.mainTabs} items={[
        {
          key: 'configuration', label: '连接与推送配置', children: <Card loading={loading} extra={<Button type="primary" icon={<SaveOutlined />} loading={saving} disabled={!loaded} onClick={save}>保存配置</Button>}>
            <Form form={form} layout="vertical" initialValues={defaults} disabled={!loaded || saving}>
              {needsGroupRemap && <Alert type="warning" showIcon title="旧群号已保留。连接后，在目标群发送 @机器人 /help，再用运行状态中的群 OpenID 替换旧群号。" style={{ marginBottom: 16 }} />}
              <Form.Item name="enabled" label="启用 QQ 机器人" valuePropName="checked"><Switch checkedChildren="已启用" unCheckedChildren="已停用" /></Form.Item>
              <Row gutter={24}>
                <Col xs={24} lg={16}>
                  <Form.Item name="appId" label="QQ 开放平台 AppID" rules={[
                    { required: enabled, message: '请输入 AppID' },
                    { validator: (_, value: string | undefined) => !value || /^[1-9][0-9]{0,31}$/.test(value.trim()) ? Promise.resolve() : Promise.reject(new Error('请输入 QQ 开放平台提供的数字 AppID')) },
                  ]}><Input maxLength={32} inputMode="numeric" autoComplete="off" /></Form.Item>
                </Col>
                <Col xs={24} lg={8}>
                  <Form.Item name="reconnectSeconds" label="断线重连间隔（秒）" rules={[{ required: true, message: '请输入重连间隔' }]}><InputNumber min={1} max={3600} precision={0} style={{ width: '100%' }} /></Form.Item>
                </Col>
              </Row>
              <Form.Item name="appSecret" label={<Space>QQ 开放平台 AppSecret <Tag color={appSecretConfigured ? 'green' : 'default'}>{appSecretConfigured ? '已配置' : '未配置'}</Tag></Space>} extra="首次配置或更换 AppID 时填写。AppID 相同且留空时保留已保存的 AppSecret。" rules={[
                { required: enabled && !appSecretConfigured, whitespace: true, message: '请输入 AppSecret' },
                { pattern: /^[^\r\n]*$/, message: 'AppSecret 不能包含换行' },
              ]}><Input.Password maxLength={512} autoComplete="new-password" /></Form.Item>
              <Row gutter={24}>
                <Col xs={24} lg={12}><Form.Item name="hydroBaseUrl" label="协会 Hydro OJ 地址" rules={[
                  { required: true, message: '请输入 Hydro OJ 地址' },
                  { validator: (_, value) => validateUrl(value, ['https:', 'http:']) ? Promise.resolve() : Promise.reject(new Error('请输入不含用户名、密码或片段的 http(s) 地址')) },
                ]}><Input placeholder="https://oj.example.com" maxLength={1024} /></Form.Item></Col>
                <Col xs={24} lg={12}><Form.Item name="hydroApiKey" label={<Space>Hydro API Key <Tag color={secretState.hydroApiKeyConfigured ? 'green' : 'default'}>{secretState.hydroApiKeyConfigured ? '已配置' : '未配置'}</Tag></Space>} extra="与 rating-system 插件中配置的 API Key 保持一致；留空保留，不回显。" rules={[{ validator: (_, value: string | undefined) => !value || (value.trim().length >= 32 && value.trim().length <= 256 && !/[\r\n]/.test(value)) ? Promise.resolve() : Promise.reject(new Error('API Key 应为 32–256 个字符且不含换行')) }]}><Input.Password placeholder="需要更新时填写" maxLength={256} autoComplete="new-password" /></Form.Item></Col>
              </Row>
              <Title level={5}>查询与回复</Title>
              <Form.Item name="queryGroups" label="允许查询的 QQ 群" extra="选择或输入群 OpenID。留空时，机器人已加入的群均可发起查询。" rules={groupRules(savedGroups.queryGroups)}><Select mode="tags" tokenSeparators={[',', '，', ' ']} placeholder="选择或输入群 OpenID" className={styles.groupPicker} showSearch={groupSearch} options={groupOptions} /></Form.Item>
              <Row gutter={24}>
                <Col xs={24} md={8}><Form.Item name="typingMillisPerChar" label="每字回复延迟（毫秒）" rules={[{ required: true, message: '请输入每字延迟' }]}><InputNumber min={0} max={1000} precision={0} style={{ width: '100%' }} /></Form.Item></Col>
                <Col xs={24} md={8}><Form.Item name="minReplyDelayMillis" label="最短回复延迟（毫秒）" rules={[{ required: true, message: '请输入最短延迟' }]}><InputNumber min={0} max={60000} precision={0} style={{ width: '100%' }} /></Form.Item></Col>
                <Col xs={24} md={8}><Form.Item name="maxReplyDelayMillis" label="最长回复延迟（毫秒）" dependencies={['minReplyDelayMillis']} rules={[
                  { required: true, message: '请输入最长延迟' },
                  ({ getFieldValue }) => ({ validator: (_, value) => value >= getFieldValue('minReplyDelayMillis') ? Promise.resolve() : Promise.reject(new Error('最长延迟不能小于最短延迟')) }),
                ]}><InputNumber min={0} max={60000} precision={0} style={{ width: '100%' }} /></Form.Item></Col>
              </Row>
              <Paragraph type="secondary">机器人按队列回复原消息。延迟根据回复文字数量计算，并受最短和最长延迟限制。</Paragraph>
              <Title level={5}>信息推送</Title>
              <Form.Item name="pushGroups" label="接收信息推送的 QQ 群" extra="选择或输入群 OpenID。推送和定时消息受 QQ 开放平台主动消息权限限制。" rules={groupRules(savedGroups.pushGroups)}><Select mode="tags" tokenSeparators={[',', '，', ' ']} placeholder="选择或输入群 OpenID" className={styles.groupPicker} showSearch={groupSearch} options={groupOptions} /></Form.Item>
              <Row gutter={24}>
                <Col xs={24} md={12}><Form.Item name="pushOffline" label="线下赛：报名开始前 1 天" valuePropName="checked"><Switch /></Form.Item></Col>
                <Col xs={24} md={12}><Form.Item name="pushTraining" label="培训：报名开始前 1 天" valuePropName="checked"><Switch /></Form.Item></Col>
                <Col xs={24} md={12}><Form.Item name="pushOnline" label="协会 OJ 线上赛：开始前 1 天和 3 小时" valuePropName="checked"><Switch /></Form.Item></Col>
                <Col xs={24} md={12}><Form.Item name="pushBoard" label="外榜：比赛开始前 10 分钟" valuePropName="checked"><Switch /></Form.Item></Col>
              </Row>
              <Alert type="info" showIcon title="线上赛自动推送仅包含协会 OJ System 系统的比赛；AtCoder、Codeforces、牛客仅通过查询指令展示。" />
            </Form>
          </Card>,
        },
        {
          key: 'governance', label: '群管理', destroyOnHidden: true,
          children: <QqBotGovernance key={status?.appId || ''} appId={status?.appId || null} groups={groups} users={users} />,
        },
        {
          key: 'tasks', label: `定时消息（${tasks.length}）`, children: <Card title="定时消息" extra={<Button type="primary" icon={<PlusOutlined />} disabled={!loaded} onClick={() => openTask()}>新增定时消息</Button>}>
            <Paragraph type="secondary">每天、每周以首次执行时间为基准循环；每隔 N 分钟从首次执行时间开始。一次任务发送后自动停用。时间均按北京时间执行。</Paragraph>
            <Table<QqBotTask> rowKey="id" dataSource={tasks} loading={loading} scroll={{ x: 1100 }} locale={{ emptyText: <Empty description="暂无定时消息" /> }} columns={[
              { title: '标题 / 目标群', key: 'title', width: 200, render: (_, task) => <Space orientation="vertical" size={0}><Text strong>{task.title}</Text><IdentityDetails kind="group" identity={groupFor(task.groupId)} />{!groupPattern.test(task.groupId) && <Tag color="warning">待更换群 OpenID</Tag>}</Space> },
              { title: '消息', key: 'content', width: 250, render: (_, task) => <Space orientation="vertical" size={0}><Text ellipsis style={{ maxWidth: 230 }}>{task.content || '（仅图片）'}</Text>{Boolean(task.images?.length) && <Tag>{task.images.length} 张图片</Tag>}</Space> },
              { title: '重复方式', key: 'recurrence', width: 140, render: (_, task) => task.recurrence === 'INTERVAL' ? `每隔 ${task.intervalMinutes} 分钟` : recurrenceOptions.find(option => option.value === task.recurrence)?.label || task.recurrence },
              { title: '下次执行 / 最近发送', key: 'dueAt', width: 200, render: (_, task) => <Space orientation="vertical" size={0}><Text>{formatTime(task.dueAt)}</Text><Text type="secondary">{formatTime(task.lastSentAt)}</Text>{task.lastError && <Text type="danger">{task.lastError}</Text>}</Space> },
              { title: '启用', key: 'enabled', width: 80, render: (_, task) => <Switch size="small" checked={task.enabled && groupPattern.test(task.groupId)} loading={changingTaskId === task.id} disabled={changingTaskId !== null || !groupPattern.test(task.groupId)} onChange={value => void changeTask(task, value)} /> },
              { title: '操作', key: 'actions', width: 150, render: (_, task) => <Space><Button type="link" size="small" disabled={changingTaskId !== null} onClick={() => openTask(task)}>编辑</Button><Popconfirm title="删除这条定时消息？" onConfirm={() => changeTask(task)} okText="删除" cancelText="取消"><Button type="link" size="small" danger disabled={changingTaskId !== null}>删除</Button></Popconfirm></Space> },
            ]} />
          </Card>,
        },
        {
          key: 'guide', label: '连接说明与指令', children: <Space orientation="vertical" size="large" style={{ width: '100%' }}>
            <Card title="连接步骤">
              <ol style={{ paddingLeft: 20, margin: 0, lineHeight: 2 }}>
                <li>在 QQ 开放平台打开机器人应用，获取 AppID 和 AppSecret。在「事件订阅与回调地址」中选择 WebSocket，按需订阅群聊 @ 机器人和单聊消息事件。</li>
                <li>在此页填写 AppID 和 AppSecret，保存并启用机器人，确认状态为“已连接”。</li>
                <li>在 QQ 开放平台录入本页指令，并将机器人添加到测试群。在群里发送 @机器人 /help 后，可从「运行状态」复制群 OpenID。私聊时直接发送 /help。</li>
                <li>在 Hydro 的 rating-system 插件中配置查询 API Key，并在此页填写相同的 Key 与协会 OJ 地址。</li>
                <li>按需配置查询群、推送群和推送类型。定时消息使用各自的目标群 OpenID 和执行时间。</li>
              </ol>
            </Card>
            <Card title="可用查询指令">
              <Table rowKey="command" pagination={false} size="small" dataSource={commands.map(([command, description]) => ({ command, description }))} columns={[
                { title: '指令', dataIndex: 'command', key: 'command', render: value => <Text code>{value}</Text> },
                { title: '功能', dataIndex: 'description', key: 'description' },
              ]} />
              <Paragraph type="secondary" style={{ marginTop: 16, marginBottom: 0 }}>用户名请填写协会官网账号。/Rating 使用官网外榜的赛事积分，/OJRating 通过官网绑定邮箱查询协会 OJ 积分，/tracker 展示已绑定平台的解题统计。</Paragraph>
            </Card>
          </Space>,
        },
      ]} />
      <FormScreen title={aliasTarget?.kind === 'user' ? '编辑用户备注' : '编辑群备注'} open={!!aliasTarget}
        onCancel={() => setAliasTarget(null)} onOk={saveAlias} confirmLoading={aliasSaving} closable={!aliasSaving}
        cancelButtonProps={{ disabled: aliasSaving }} okText="保存" destroyOnHidden>
        {aliasTarget && <Form form={aliasForm} layout="vertical" disabled={aliasSaving} onFinish={saveAlias}>
          <Form.Item label={aliasTarget.kind === 'group' ? 'QQ 群' : 'QQ 用户'}>
            <IdentityDetails kind={aliasTarget.kind} identity={aliasTarget.identity} sourceGroup={aliasTarget.identity.memberGroupId ? groupFor(aliasTarget.identity.memberGroupId) : undefined} />
          </Form.Item>
          <Form.Item name="alias" label={aliasTarget.kind === 'group' ? '备注群名' : '备注昵称'}
            extra="仅在本机器人后台显示。留空保存可清除备注。" rules={[{ validator: (_, value?: string) =>
              Array.from(value?.trim() || '').length <= 128 ? Promise.resolve() : Promise.reject(new Error('最多 128 个字符')) }]}>
            <Input allowClear autoComplete="off" />
          </Form.Item>
        </Form>}
      </FormScreen>
      <FormScreen title={editingTask ? '编辑定时消息' : '新增定时消息'} open={taskModalOpen} onCancel={() => setTaskModalOpen(false)} onOk={saveTask} confirmLoading={taskSaving} okText="保存" cancelText="取消" width={680} destroyOnHidden>
        <Form form={taskForm} layout="vertical" preserve={false} disabled={taskSaving}>
          <Form.Item name="title" label="任务标题" rules={[{ required: true, whitespace: true, message: '请输入任务标题' }]}><Input maxLength={100} /></Form.Item>
          <Form.Item name="groupId" label="目标群" extra={taskGroup ? identityName('group', groupFor(taskGroup)) : '可按群名、备注搜索，也可直接输入群 OpenID。'} rules={[{ required: true, message: '请输入目标群 OpenID' }, { pattern: groupPattern, message: '请填写 QQ 官方群 OpenID' }]}><AutoComplete options={groupOptions} showSearch={groupSearch} placeholder="选择或输入群 OpenID" />
          </Form.Item>
          <Form.Item name="content" label="消息文字" extra="文字与图片至少填写一项。消息按普通文本发送。"><Input.TextArea rows={4} maxLength={5000} showCount /></Form.Item>
          <Form.Item name="imageText" label="本站图片链接" extra="每行一个当前站点的公开 HTTPS 图片链接，最多 5 张、每张不超过 5MiB。请先在本站上传图片，并确保后端 PUBLIC_SITE_URL 与访问域名一致。" rules={[{
            validator: (_, value: string | undefined) => {
              const images = (value || '').split(/\r?\n/).map(item => item.trim()).filter(Boolean);
              if (images.length > 5) return Promise.reject(new Error('最多只能添加 5 张图片'));
              return images.every(item => {
                if (!validateUrl(item, ['https:'])) return false;
                const url = new URL(item);
                return url.hostname === window.location.hostname && (!url.port || url.port === '443');
              }) ? Promise.resolve() : Promise.reject(new Error('图片仅允许当前站点的公开 HTTPS 链接'));
            },
          }]}><Input.TextArea rows={3} placeholder="https://example.com/paa-logo.svg" /></Form.Item>
          <Row gutter={16}>
            <Col xs={24} sm={12}><Form.Item name="recurrence" label="重复方式" rules={[{ required: true }]}><Select options={recurrenceOptions} /></Form.Item></Col>
            <Col xs={24} sm={12}><Form.Item name="dueAt" label="首次执行时间（北京时间）" rules={[
              { required: true, message: '请选择首次执行时间' },
              { validator: (_, value: Dayjs | undefined) => !value || (editingTask && value.format('YYYY-MM-DDTHH:mm:ss') === editingTask.dueAt) || dayjs.tz(value.format('YYYY-MM-DDTHH:mm:ss'), SHANGHAI).isAfter(dayjs()) ? Promise.resolve() : Promise.reject(new Error('首次执行时间必须晚于当前北京时间')) },
            ]}><DatePicker showTime={{ format: 'HH:mm:ss' }} format="YYYY-MM-DD HH:mm:ss" style={{ width: '100%' }} /></Form.Item></Col>
          </Row>
          {recurrence === 'INTERVAL' && <Form.Item name="intervalMinutes" label="循环间隔（分钟）" rules={[{ required: true, message: '请输入循环间隔' }]}><InputNumber min={1} max={525600} precision={0} style={{ width: '100%' }} /></Form.Item>}
          {recurrence === 'WEEKLY' && <Paragraph type="secondary">每周在首次执行时间对应的星期和时刻发送。</Paragraph>}
          <Form.Item name="enabled" label="启用此任务" valuePropName="checked"><Switch /></Form.Item>
        </Form>
      </FormScreen>
    </Space>
  );
}
