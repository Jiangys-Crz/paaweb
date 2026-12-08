import axios from 'axios';
import type { AdminExternalBoardSummary, ExternalBoardConfig, ExternalBoardListPage, ExternalBoardSeasonOptions, ExternalBoardType, BoardVO, BoardStats, SubmissionVO } from '../types/leaderboard';

const API_PREFIX = '/api'; 
export const getLeaderboard = async (
    boardId: string | number,
    timePoint?: number, 
    scope?: string, 
    group?: string
) => {
  const params: Record<string, string | number> = {};
  if (timePoint) params.timePoint = timePoint;
  if (scope) params.scope = scope;
  if (group && group !== 'all') params.group = group;
  
  return axios.get<{ code: number; data: BoardVO }>(`${API_PREFIX}/leaderboard/${boardId}`, { params });
};

export const getBoardStats = async (boardId: string | number, timePoint?: number) => {
  const params = timePoint ? { timePoint } : {};
  return axios.get<{ code: number; data: BoardStats }>(`${API_PREFIX}/leaderboard/${boardId}/stats`, { params });
};

export const getBoardConfig = async (boardId: string | number) => {
  return axios.get<{ code: number; data: ExternalBoardConfig }>(`${API_PREFIX}/leaderboard/admin/config/${boardId}`);
};

export const updateBoardConfig = async (data: Partial<ExternalBoardConfig> & Pick<ExternalBoardConfig, 'boardId'>) => {
  return axios.post<{ code: number; msg: string }>(`${API_PREFIX}/leaderboard/admin/config/update`, data);
};

export const getBoardSubmissions = (boardId: string | number, params: Record<string, string | number | undefined>) => {
    return axios.get<{ code: number, data: { records: SubmissionVO[], total: number } }>(
        `/api/leaderboard/submissions/${boardId}`,
        { params }
    );
};

export const getSubmissionCode = (submissionId: string | number) => {
    return axios.get<{ code: number, msg?: string, data: { content: string, language: string } }>(
        `/api/leaderboard/submission/${submissionId}/code`
    );
};

export const listAdminBoards = () => axios.get<{ code: number; data: AdminExternalBoardSummary[] }>(
  `${API_PREFIX}/leaderboard/admin/boards`
);

export const listExternalBoardSeasons = (signal?: AbortSignal) =>
  axios.get<{ code: number; data: ExternalBoardSeasonOptions }>(`${API_PREFIX}/leaderboard/admin/seasons`, { signal });

export const listPublicBoardPage = (params: { season: string; keyword: string; page: number; pageSize: number }, signal?: AbortSignal) =>
  axios.get<{ code: number; data: ExternalBoardListPage }>(`${API_PREFIX}/leaderboard/list/page`, { params, signal });

type ExternalBoardCreateInput = {
  name: string;
  season: string;
  actualStartTime: string;
  actualEndTime: string;
  freezeTime?: string;
  practiceUrl?: string;
} & ({ eventId: number } | { eventId: null; type: ExternalBoardType; isTeam: 0 | 1 });

export const createBoard = (data: ExternalBoardCreateInput) => axios.post<{ code: number; data: ExternalBoardConfig; msg?: string }>(
  `${API_PREFIX}/leaderboard/admin/boards`, data
);

export const deleteBoard = (boardId: number) => axios.delete<{ code: number; msg?: string }>(
  `${API_PREFIX}/leaderboard/admin/boards/${boardId}`
);
