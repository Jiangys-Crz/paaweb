interface DatedNotice {
  infoId: number | string;
  createTime?: string;
}

export function noticeListPath(type: string, keyword?: string) {
  const params = new URLSearchParams({ type, current: '1', size: '10' });
  if (keyword) params.set('keyword', keyword);
  return `/notice/list?${params}`;
}

export function compareNoticesNewestFirst(a: DatedNotice, b: DatedNotice) {
  // The public API formats every publication time as yyyy-MM-dd HH:mm:ss in Beijing time.
  return (b.createTime ?? '').localeCompare(a.createTime ?? '') || Number(b.infoId) - Number(a.infoId);
}
