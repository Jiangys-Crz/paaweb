'use client';

import { type CSSProperties, type ReactNode } from 'react';
import { ratingTier, roleBadge } from '@/utils/ratingAppearance';
import { useRatingBadge } from './useRatingBadge';
import styles from './rated-name.module.css';

interface Props {
  name: ReactNode;
  userId?: number | string;
  realName?: string | null;
  rating?: number | null;
  ratedCount?: number | null;
  role?: string | null;
  showLevel?: boolean;
}

const segmenter = typeof Intl.Segmenter === 'function' ? new Intl.Segmenter(undefined, { granularity: 'grapheme' }) : null;

function coloredInitial(value: ReactNode, firstColor?: string) {
  if (!firstColor) return value;
  if (typeof value !== 'string') {
    return <span className={styles.richInitial} style={{ '--first-color': firstColor } as CSSProperties}>{value}</span>;
  }
  const first = segmenter?.segment(value)[Symbol.iterator]().next().value?.segment ?? Array.from(value)[0] ?? '';
  return <><span style={{ color: firstColor }}>{first}</span>{value.slice(first.length)}</>;
}

export default function RatedName({ name, userId, realName, rating, ratedCount, role, showLevel = false }: Props) {
  const fetched = useRatingBadge(userId, rating == null || ratedCount == null || role === undefined);
  const score = rating ?? fetched?.rating;
  const count = ratedCount ?? fetched?.ratedCount ?? (score && score > 0 ? 1 : 0);
  const { level, color } = ratingTier(score ?? 0, count);
  const split = level === 'Veteran' || level === 'Legend' ? '#000000' : level === 'Supreme' ? '#ff0000' : undefined;
  const badge = roleBadge(role === undefined ? fetched?.role : role);
  const style: CSSProperties = { color: score != null ? color : undefined, fontWeight: count > 0 ? 700 : undefined };
  return (
    <span className={styles.identity}>
      <span className={styles.name} style={style}>{coloredInitial(name, split)}{realName && realName !== name && <>（{realName}）</>}</span>
      {showLevel && score != null && (
        <span className={styles.level} style={{ ...style, borderColor: color }} title={`${level} · Rating ${score}`}>{coloredInitial(level, split)}</span>
      )}
      {badge && <span className={badge === 'SU' ? styles.superAdmin : styles.moderator}
        aria-label={badge === 'SU' ? '超级管理员' : '管理员'} title={badge === 'SU' ? '超级管理员' : '管理员'}>{badge}</span>}
    </span>
  );
}
