import type { RankItem } from '@/types/leaderboard';

type NameRow = Pick<RankItem, 'name' | 'organization' | 'isStar' | 'isGirl'> & { englishName?: string };
export const DEFAULT_RESOLVER_NAME_TEMPLATE = '{org.name}: {team.name}';

export function decorateResolverTeamName(row: NameRow): string {
  return `${row.isStar ? '⭐ ' : ''}${row.isGirl ? '👧 ' : ''}${row.name}`;
}

/** Plain text tokens only: substitutions are not evaluated or parsed as markup. */
export function formatResolverName(row: NameRow, template = DEFAULT_RESOLVER_NAME_TEMPLATE): string {
  const values: Record<string, string> = {
    'org.name': row.organization || '',
    'org.formal_name': row.organization || '',
    'team.name': decorateResolverTeamName(row),
    'team.display_name': decorateResolverTeamName(row),
    'team.english_name': row.englishName || '',
  };
  const result = template.replace(/\{([^{}]+)\}/g, (token, key: string) => values[key] ?? token);
  return result.trim() || decorateResolverTeamName(row);
}

export function resolverProblemLabel(problemId: string, status?: { status: string; tryCount?: number; score?: number; time?: number }) {
  if (!status || status.status === 'NONE') return { attempted: false, label: problemId, attempts: 0, minutes: '' };
  const attempts = Math.max(0, status.tryCount || 0) + (status.status === 'PENDING' ? Math.max(0, status.score || 0) : 0);
  const minutes = `${Math.max(0, Math.floor(status.time || 0))}'`;
  return { attempted: true, label: `${attempts} ${minutes}`, attempts, minutes };
}
export type ResolverMedalConfig = { gold: number; silver: number; bronze: number; proportionalMedals?: boolean };
type ResolverStanding = Pick<RankItem, 'submitted'> & { resolved: number; cost: number };

export function resolverPenaltyMinutes(solved: readonly { time?: number; timeMillis?: number; tryCount?: number }[]) {
  return solved.reduce((total, problem) => {
    const solveMinute = Math.floor(problem.time ?? (problem.timeMillis ?? 0) / 60_000);
    const wrongAttempts = Math.max(0, (problem.tryCount ?? 1) - 1);
    return total + solveMinute + wrongAttempts * 20;
  }, 0);
}

export function compareResolverStandings(a: ResolverStanding, b: ResolverStanding) {
  return Number(!!b.submitted) - Number(!!a.submitted) || b.resolved - a.resolved || a.cost - b.cost;
}

export function allocateResolverMedals(rows: readonly (ResolverStanding & {
  itemId: number; rank?: number; isStar?: boolean;
})[], config: ResolverMedalConfig) {
  const names = ['Gold', 'Silver', 'Bronze'] as const;
  const quotas = [config.gold, config.silver, config.bronze].map(count => Math.max(0, Math.trunc(count || 0)));
  const medals = new Map<number, typeof names[number]>();
  let tier = 0;
  let previous: (typeof rows)[number] | undefined;
  for (const row of rows) {
    if (row.isStar || row.rank === -1 || (config.proportionalMedals && !row.submitted)) continue;
    if (!previous || previous.resolved !== row.resolved || previous.cost !== row.cost) {
      while (tier < quotas.length && quotas[tier] <= 0) tier++;
      if (tier === quotas.length) break;
    }
    if (quotas[tier] === 0 && !row.submitted) continue;
    medals.set(row.itemId, names[tier]);
    if (quotas[tier] > 0) quotas[tier]--;
    previous = row;
  }
  return medals;
}
