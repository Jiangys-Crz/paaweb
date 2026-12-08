/** Optional school OJ integration. This public value is embedded at build time. */
export function schoolOjBaseUrl(): string {
  const base = process.env.NEXT_PUBLIC_SCHOOL_OJ_URL?.trim();
  if (!base) return '';
  try {
    const url = new URL(base);
    if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password) return '';
    return url.href.replace(/\/$/, '');
  } catch {
    return '';
  }
}

export function schoolOjProblemUrl(problemId: string): string {
  const base = schoolOjBaseUrl();
  return base ? `${base}/p/${encodeURIComponent(problemId)}` : '';
}

export function isSchoolOjContest(href?: string): boolean {
  const base = schoolOjBaseUrl();
  return Boolean(base && href?.startsWith(`${base}/contest/`));
}
