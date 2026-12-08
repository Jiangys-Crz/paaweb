import axios from 'axios';

export interface QqBotConfig {
  enabled: boolean;
  appId: string | null;
  appSecret?: string | null;
  appSecretConfigured: boolean;
  hydroBaseUrl: string;
  hydroApiKey?: string | null;
  hydroApiKeyConfigured: boolean;
  reconnectSeconds: number;
  typingMillisPerChar: number;
  minReplyDelayMillis: number;
  maxReplyDelayMillis: number;
  queryGroups: string[];
  pushGroups: string[];
  pushOffline: boolean;
  pushOnline: boolean;
  pushTraining: boolean;
  pushBoard: boolean;
}

export type QqBotIdentityKind = 'group' | 'user';

export interface QqBotIdentity {
  openId: string;
  name: string | null;
  alias: string | null;
  memberNickname?: string | null;
  memberGroupId?: string | null;
}

export interface QqBotStatus {
  enabled: boolean;
  connected: boolean;
  connecting: boolean;
  appId?: string | null;
  observedGroups: string[];
  groups?: QqBotIdentity[];
  users?: QqBotIdentity[];
  lastConnectedAt?: string | null;
  lastError?: string | null;
  queueSize?: number;
  self?: { user_id?: number | string; nickname?: string } | null;
  scheduledTasks?: number;
}

export interface QqGroupPolicy {
  groupId: string;
  joinEnabled: boolean;
  joinPolicy: string;
  recallEnabled: boolean;
  allowedGroups: string[];
}

export type QqGovernanceOutcome = 'pending' | 'approved' | 'declined' | 'recalled' | 'manual' | 'kept' | 'failed';

export interface QqGovernanceRecord {
  id: number | string;
  groupId: string;
  userId?: string | null;
  username?: string | null;
  memberNickname?: string | null;
  kind: 'join' | 'advert';
  outcome: QqGovernanceOutcome;
  reason: string;
  createdAt: string;
}

export interface QqGroupCapability {
  groupId: string;
  role?: string | null;
  receiveMode?: string | null;
  checkedAt?: string | null;
}

export interface QqGovernanceConfig {
  capabilities?: QqGroupCapability[];
  memberCards?: { groupId: string; userId: string; memberNickname: string }[];
  appId: string | null;
  groups?: QqBotIdentity[];
  users?: QqBotIdentity[];
  policies: QqGroupPolicy[];
  records: QqGovernanceRecord[];
}

export type QqBotRecurrence = 'ONCE' | 'DAILY' | 'WEEKLY' | 'INTERVAL';

export interface QqBotTask {
  id: string;
  title: string;
  groupId: string;
  content: string;
  images: string[];
  dueAt: string;
  recurrence: QqBotRecurrence;
  intervalMinutes: number | null;
  enabled: boolean;
  lastSentAt?: string | null;
  lastError?: string | null;
}

export type QqBotTaskInput = Omit<QqBotTask, 'id' | 'lastSentAt' | 'lastError'>;

interface ApiResult<T> { code: number; data: T; msg?: string }
const prefix = '/api/admin/qq-bot';

async function unwrap<T>(result: Promise<{ data: ApiResult<T> }>): Promise<T> {
  const { data } = await result;
  if (data.code !== 200) throw new Error(data.msg || '机器人服务请求失败');
  return data.data;
}

export const getQqBotConfig = () => unwrap(axios.get<ApiResult<QqBotConfig>>(`${prefix}/config`));
export const updateQqBotConfig = (config: Omit<QqBotConfig, 'appSecretConfigured' | 'hydroApiKeyConfigured'>) =>
  unwrap(axios.put<ApiResult<string>>(`${prefix}/config`, config));
export const getQqBotStatus = () => unwrap(axios.get<ApiResult<QqBotStatus>>(`${prefix}/status`));
export const updateQqBotIdentityAlias = (kind: QqBotIdentityKind, openId: string, appId: string, alias: string) =>
  unwrap(axios.put<ApiResult<string>>(`${prefix}/identities/${kind}/${encodeURIComponent(openId)}`, { appId, alias }));
export const getQqGroupGovernance = () => unwrap(axios.get<ApiResult<QqGovernanceConfig>>(`${prefix}/governance`));
export const updateQqGroupPolicy = ({ groupId, ...policy }: QqGroupPolicy, appId: string) =>
  unwrap(axios.put<ApiResult<string>>(`${prefix}/governance/${encodeURIComponent(groupId)}`, { ...policy, appId }));
export const reconnectQqBot = () => unwrap(axios.post<ApiResult<string>>(`${prefix}/reconnect`));
export const getQqBotTasks = () => unwrap(axios.get<ApiResult<QqBotTask[]>>(`${prefix}/tasks`));
export const createQqBotTask = (task: QqBotTaskInput) =>
  unwrap(axios.post<ApiResult<QqBotTask>>(`${prefix}/tasks`, task));
export const updateQqBotTask = (id: string, task: QqBotTaskInput) =>
  unwrap(axios.put<ApiResult<QqBotTask>>(`${prefix}/tasks/${encodeURIComponent(id)}`, task));
export const deleteQqBotTask = (id: string) =>
  unwrap(axios.delete<ApiResult<unknown>>(`${prefix}/tasks/${encodeURIComponent(id)}`));
