export type ExternalBoardType = 'XCPC' | 'GPLT' | 'LANQIAO';

export interface ExternalBoardConfig {
  configSection?: 'board' | 'resolver';
  boardId: number;
  name: string;
  season?: string | null;
  overallGroupName?: string;
  practiceUrl?: string | null;
  eventId: number | null;
  eventName?: string | null;
  type: ExternalBoardType;
  isTeam: number;
  isExternalOpen: boolean;
  isUnfrozen: boolean;
  actualStartTime: string | null;
  actualEndTime: string | null;
  freezeTime?: string | null;
  organizationDisplay?: 'school' | 'university';
  resolverEnabled?: boolean;
  resolverPasswordSet?: boolean;
  resolverPassword?: string;
  resolverSingleStep?: boolean;
  resolverSpeed?: number;
  resolverSettings?: {
    awards: { showMedals: boolean; showPodium?: boolean; championLabel?: string; runnerUpLabel?: string; secondRunnerUpLabel?: string; firstToSolve: boolean; solvedCount: boolean; bestFemaleTeam: boolean; bestFemaleLabel: string; goldLabel: string; silverLabel: string; bronzeLabel: string; customAwards: { citation: string; participantIds: number[]; displayMode: 'detail' | 'list' | 'photos' }[] };
    display: { rowsPerScreen: number; nameTemplate?: string; theme: 'dark' | 'light'; showOrganizationLogo: boolean; showTeamPhoto: boolean; showOrganization: boolean; showMembers: boolean; showMedalLists?: boolean };
  };
  medalConfig: {
    gold: number;
    silver: number;
    bronze: number;
    proportionalMedals?: boolean;
  };
  problems: BoardProblemConfig[];
}

export interface BoardProblemConfig {
  displayId: string; 
  color?: string | null;
  name: string;      
  score: number;
  timeLimit?: number;   
  memoryLimit?: number; 
}

export interface BoardVO {
    boardId: number;
    eventId: number | null;
    title: string;
    sessionName?: string;
    overallGroupName?: string;
    practiceUrl?: string | null;
    type: ExternalBoardType;
    status: 'PENDING' | 'RUNNING' | 'FROZEN' | 'ENDED';
    unfrozen?: boolean;
    isUnfrozen?: boolean;
    startTime: string;
    endTime: string;
    freezeTime?: string | null;
    isTeam?: number; 
    problems: {
        id: string;
        color?: string | null;
        name: string;
        score: number;
        timeLimit?: number;
        memoryLimit?: number;
        
        solved: number;
        accepted: number;
        submitted: number;
        attempted: number;
        firstSolved: number;
        lastSolved: number;

        avgScore?: number;
        maxScore?: number;
        minScore?: number;
    }[];
    rows: RankItem[];
    awardGroups?: BoardAwardGroup[];
}

export interface BoardAwardGroup {
  id: number;
  name: string;
  standings: { itemId: number; rank: number; medal?: RankItem['medal'] | null }[];
}

export interface BoardProblemInfo {
  id: string; 
  name: string;
  timeLimit?: number;   
  memoryLimit?: number; 
  score: number;
}

export interface MemberInfo {
  name: string;
  numberId: string;
}

export interface RankItem {
  submitted?: boolean;
  rank: number;
  itemId: number; 
  contestAccount?: string | null;
  teamContestAccount?: string | null;
  name: string;   
  members?: string;
  memberInfos?: MemberInfo[];
  avatar?: string;
  photo?: string;
  photoThumbnail?: string;
  hasTeamPhoto?: boolean;
  advisor?: string;
  coach?: string;
  englishName?: string;
  firstSolveIds?: string[];
  organization?: string;
  organizationLogo?: string;
  isStar?: boolean;      
  isGirl?: boolean;
  medal?: 'Gold' | 'Silver' | 'Bronze';

  group?: string;

  solved?: number;
  penalty?: number;

  totalScore?: number;

  problemStatus: Record<string, ProblemStatus>;
}

export interface ProblemStatus {
  status: 'AC' | 'WA' | 'PENDING' | 'NONE' | 'Scored';
  score?: number;
  maxScore?: number;
  time?: number;
  timeMillis?: number;
  tryCount?: number;  
  isFirstAc?: boolean;
}

export interface BoardStats {
  totalSubmissions: number;
  problemCount: number;
  participantCount: number;
  organizationCount: number;
  heatmapData: { time: string; count: number }[];
  problemStats: Record<string, { ac: number; wa: number }>;
  submissionChart: { problemId: string; acCount: number; waCount: number }[];
  problemPassChart: { problemId: string; passCount: number }[];
  teamPassChart: { solvedCount: number; teamCount: number }[];
}

export interface SubmissionVO {
    hasReaction?: boolean;
    submissionId: number; 
    displayId: string;   
    problemName: string;
    userName: string;
    teamName?: string;
    status: string;      
    score?: number;
    
    scoreDisplay?: string;
    
    time: number | string;
    memory: number | string;
    length?: number;
    language?: string;
    submitTime: string;
}
export interface ExternalBoardSummary {
  boardId: number;
  eventId: number | null;
  name: string;
  season?: string | null;
  eventName?: string | null;
  type: string;
  isTeam: number;
  signupCount: number;
  externalOpen: boolean;
  unfrozen: boolean;
  eventStart: string;
  eventEnd: string;
  actualStartTime?: string | null;
  actualEndTime?: string | null;
  freezeTime?: string | null;
}

export interface AdminExternalBoardSummary extends ExternalBoardSummary {
  ratingEnabled: boolean;
  ratingEnabledOverride: boolean | null;
}

export interface ExternalBoardListPage {
  boards: ExternalBoardSummary[];
  seasons: string[];
  season: string;
  resolvedSeason: string | null;
  page: number;
  pageSize: number;
  total: number;
}

export interface ExternalBoardSeasonOptions {
  seasons: string[];
  currentSeason: string;
}
