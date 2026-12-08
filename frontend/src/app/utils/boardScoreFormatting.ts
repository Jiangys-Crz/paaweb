export function usesTwoDecimalScores(board?: { type: string; scorePrecision?: number | null } | null) {
  return board?.type === 'GPLT' || (board?.type === 'LANQIAO' && board.scorePrecision === 2);
}

export function formatTwoDecimalScore(score: number) {
  return score.toFixed(2);
}

export function formatTwoDecimalSubmissionScore(
  submission: { status: string; scoreDisplay?: string; score?: number | string | null },
  maximum?: number,
) {
  if (submission.status === 'PENDING') return '-';
  const display = submission.scoreDisplay?.trim();
  if (display) {
    const parts = display.match(/^([0-9]+(?:\.[0-9]+)?)\s*\/\s*([0-9]+(?:\.[0-9]+)?)$/);
    return parts ? `${formatTwoDecimalScore(Number(parts[1]))} / ${formatTwoDecimalScore(Number(parts[2]))}` : display;
  }

  const raw = submission.score;
  if (maximum == null || maximum <= 0 || raw == null || (typeof raw === 'string' && !raw.trim())) return '-';
  const percent = Number(raw);
  if (!Number.isFinite(percent)) return '-';
  return `${formatTwoDecimalScore(percent * maximum / 100)} / ${formatTwoDecimalScore(maximum)}`;
}
