export type BalloonRunner = { id: number; username: string; displayName: string };
export type BalloonProblem = { id: string; name: string; color: string | null; sourceColor: string | null; customColor: string | null };
export type BalloonOrganization = { value: string; label: string };
export type BalloonTask = {
  submissionId: number;
  problemId: string;
  participant: string;
  recipientName: string | null;
  organization?: string | null;
  organizationKey?: string | null;
  seatNumber: string | null;
  color: string | null;
  runnerId: number | null;
  runnerName: string;
  status: 'PENDING' | 'ASSIGNED' | 'COMPLETED';
};

export type BalloonAdminSnapshot = {
  name: string;
  organizationDisplay?: 'school' | 'university';
  organizations?: BalloonOrganization[];
  runners: BalloonRunner[];
  problems: BalloonProblem[];
  tasks: BalloonTask[];
};

export type BalloonRunnerSnapshot = {
  name: string;
  runner: BalloonRunner;
  tasks: BalloonTask[];
};
