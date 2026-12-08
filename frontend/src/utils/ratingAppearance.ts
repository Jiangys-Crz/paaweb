// Mirrors the association OJ's rating-system/lib/rating.ts and ratingVisual().
export const ratingTiers = [
  { min: 0, level: 'Novice', color: '#808080' },
  { min: 1200, level: 'Trainee', color: '#008000' },
  { min: 1400, level: 'Practitioner', color: '#03a89e' },
  { min: 1600, level: 'Skilled', color: '#0000ff' },
  { min: 1900, level: 'Proficient', color: '#aa00aa' },
  { min: 2100, level: 'Elite', color: '#ff8c00' },
  { min: 2300, level: 'Core Elite', color: '#ff8c00' },
  { min: 2400, level: 'Apex', color: '#ff0000' },
  { min: 2600, level: 'Veteran', color: '#ff0000' },
  { min: 3000, level: 'Legend', color: '#ff0000' },
  { min: 4000, level: 'Supreme', color: '#000000' },
] as const;

const unrated = { min: 0, level: 'Unrated', color: '#000000' } as const;

export function ratingTier(rating: number, ratedCount: number) {
  if (ratedCount <= 0 || !Number.isFinite(rating)) return unrated;
  return ratingTiers.findLast(tier => rating >= tier.min) ?? unrated;
}

export function roleBadge(role?: string | null) {
  if (role === 'supper_admin' || role === 'super_admin') return 'SU';
  if (role === 'stu_admin' || role === 'school_admin' || role === 'admin') return 'MOD';
  return undefined;
}
