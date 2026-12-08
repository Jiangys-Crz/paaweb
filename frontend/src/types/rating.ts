export interface LeaderboardItem {
  rank: number;
  userId: number;
  nickname: string;
  realName?: string | null;
  avatar?: string | null;
  bio?: string | null;
  role?: string | null;
  rating: number;
  maxRating: number;
  ratedCount: number;
}

export interface RatingHistoryItem {
  boardId: number;
  contestName: string;
  date: string;
  rank: number | null;
  participants?: number | null;
  oldRating: number;
  newRating: number;
}
