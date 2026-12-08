import axios from 'axios';
import type { ExternalBoardType } from '@/types/leaderboard';

type Result<T> = { code: number; msg?: string; data: T };
const XLSX_MIME = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet';

export type ExternalRosterType = 'team' | 'individual';

export interface ExternalRosterSummary {
  type: ExternalRosterType;
  participantCount: number;
  memberCount: number;
}

export interface ExternalRosterMember {
  memberId: number;
  contestAccount: string;
  numberId: string;
  name: string;
  position: number;
}

export interface ExternalRosterParticipant {
  participantId: number;
  name: string;
  organization: string;
  advisor: string | null;
  participantType: string;
  ranked: boolean;
  members: ExternalRosterMember[];
}

export interface ExternalRosterImportResult {
  importedCount: number;
  memberCount: number;
  createdCount: number;
  updatedCount: number;
}

export interface ExternalAwardGroupConfig {
  name: string;
  gold: number;
  silver: number;
  bronze: number;
  proportionalMedals?: boolean;
  awards: {
    showMedals: boolean;
    showPodium: boolean;
    bestFemaleTeam: boolean;
    firstToSolve: boolean;
    solvedCount: boolean;
    customAwards: boolean;
  };
}

export interface ExternalAwardGroup extends ExternalAwardGroupConfig {
  id: number;
  participantCount: number;
}

export interface ExternalAwardGroupParticipant {
  participantId: number;
  members: { name: string | null; school: string; numberId: string }[];
  isRanking: boolean | null;
}

function boardPath(boardId: number) {
  return `/api/leaderboard/admin/${boardId}`;
}

function unwrap<T>({ data }: { data: Result<T> }): T {
  if (data.code !== 200) throw new Error(data.msg || '操作失败');
  return data.data;
}

function fileBody(file: File) {
  const body = new FormData();
  body.append('file', file);
  return body;
}

async function downloadTemplate(url: string, filename: string, params?: { type: ExternalRosterType }) {
  const { data } = await axios.get<Blob>(url, { params, responseType: 'blob' });
  const mediaType = data.type.split(';')[0];
  if (!data.size || (mediaType !== XLSX_MIME && mediaType !== 'application/octet-stream')) {
    throw new Error('未收到有效的 Excel 模板，请重试');
  }
  const objectUrl = URL.createObjectURL(data);
  const link = document.createElement('a');
  link.href = objectUrl;
  link.download = filename;
  document.body.appendChild(link);
  link.click();
  link.remove();
  window.setTimeout(() => URL.revokeObjectURL(objectUrl), 30_000);
}

export function getExternalBoardAdminError(error: unknown, fallback: string) {
  if (axios.isAxiosError(error)) {
    const data = error.response?.data;
    if (typeof data?.msg === 'string' && data.msg) return data.msg;
    if (typeof data?.message === 'string' && data.message) return data.message;
    return fallback;
  }
  return error instanceof Error && error.message ? error.message : fallback;
}

type BoardRatingRecalculation = {
  boardId: number;
  processed: boolean;
  message: string;
  userEntries: number;
  downstreamBoards: number;
};

export const recalculateBoardRating = (boardId: number) =>
  axios.post<Result<BoardRatingRecalculation>>(`/api/leaderboard/admin/boards/${boardId}/recalculate-rating`).then(unwrap);

export const getExternalRosterSummary = (boardId: number, signal?: AbortSignal) =>
  axios.get<Result<ExternalRosterSummary>>(`${boardPath(boardId)}/roster`, { signal }).then(unwrap);

export const listExternalRosterParticipants = (boardId: number, signal?: AbortSignal) =>
  axios.get<Result<ExternalRosterParticipant[]>>(`${boardPath(boardId)}/roster/participants`, { signal }).then(unwrap);

export const deleteExternalRosterParticipant = (boardId: number, participantId: number) =>
  axios.delete<Result<unknown>>(`${boardPath(boardId)}/roster/participants/${participantId}`).then(unwrap);

export const downloadExternalRosterTemplate = (boardId: number, type: ExternalRosterType, eventType: ExternalBoardType) =>
  downloadTemplate(`${boardPath(boardId)}/roster/template`, `${eventType}外榜${type === 'team' ? '团队' : '个人'}名单导入模板.xlsx`, { type });

export const importExternalRoster = (boardId: number, type: ExternalRosterType, file: File) =>
  axios.post<Result<ExternalRosterImportResult>>(`${boardPath(boardId)}/roster/import`, fileBody(file), { params: { type } }).then(unwrap);

export const listExternalAwardGroups = (boardId: number, signal?: AbortSignal) =>
  axios.get<Result<ExternalAwardGroup[]>>(`${boardPath(boardId)}/award-groups`, { signal }).then(unwrap);

export function saveExternalAwardGroup(boardId: number, config: ExternalAwardGroupConfig, groupId?: number) {
  const path = `${boardPath(boardId)}/award-groups`;
  const request = groupId === undefined
    ? axios.post<Result<ExternalAwardGroup>>(path, config)
    : axios.put<Result<ExternalAwardGroup>>(`${path}/${groupId}`, config);
  return request.then(unwrap);
}

export const deleteExternalAwardGroup = (boardId: number, groupId: number) =>
  axios.delete<Result<unknown>>(`${boardPath(boardId)}/award-groups/${groupId}`).then(unwrap);

export const downloadExternalAwardMembersTemplate = (boardId: number) =>
  downloadTemplate(`${boardPath(boardId)}/award-groups/template`, '评奖组成员导入模板.xlsx');

export const importExternalAwardMembers = (boardId: number, groupId: number, file: File) =>
  axios.post<Result<ExternalAwardGroup>>(`${boardPath(boardId)}/award-groups/${groupId}/members`, fileBody(file)).then(unwrap);

export const listEditableExternalAwardMembers = (boardId: number, groupId: number, signal?: AbortSignal) =>
  axios.get<Result<ExternalAwardGroupParticipant[]>>(`${boardPath(boardId)}/award-groups/${groupId}/members`, { signal }).then(unwrap);

export const editExternalAwardMembers = (boardId: number, groupId: number, changes: { add?: number[]; remove?: number[]; isRanking?: boolean }) =>
  axios.post<Result<ExternalAwardGroup>>(`${boardPath(boardId)}/award-groups/${groupId}/members`, changes).then(unwrap);
