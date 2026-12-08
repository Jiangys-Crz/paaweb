import axios from 'axios';
import type { LeaderboardItem, RatingHistoryItem } from '@/types/rating';

export function getLeaderboard(signal?: AbortSignal) {
  return axios.get<{ code: number; data: LeaderboardItem[] }>('/api/rating/leaderboard', { signal });
}

export function getRatingHistory(userId: string | number, signal?: AbortSignal) {
  return axios.get<{ code: number; data: RatingHistoryItem[] }>('/api/rating/history', { params: { userId }, signal });
}
