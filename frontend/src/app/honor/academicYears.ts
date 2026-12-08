interface TaggedHonor { academicYear?: string; termName?: string; sortOrder?: number }
export interface SchoolTerm { termName: string }

// The calendar is optional; a rate-limited directory must not replace the honor gallery with the busy page.
export async function fetchHonorTerms(signal: AbortSignal): Promise<SchoolTerm[]> {
  const response = await fetch('/api/common/terms', { signal });
  if (!response.ok) return [];
  const result = await response.json();
  return result?.code === 200 && Array.isArray(result.data) ? result.data : [];
}

const schoolYear = /^(\d{4})\s*[-–—－]\s*(\d{4})(?:\s*学年)?(?:\s*(?:[-–—－]\s*([12])|第([一二12])学期))?$/;

export function honorYear(value: unknown): string {
  if (typeof value !== 'string') return '';
  const text = value.trim();
  const match = schoolYear.exec(text);
  return match ? `${match[1]}-${match[2]}` : text.replace(/学年$/, '').trim();
}

export function semester(value?: string): string {
  const match = typeof value === 'string' && schoolYear.exec(value.trim());
  if (!match || !(match[3] || match[4])) return '';
  const second = ['二', '2'].includes(match[3] || match[4]);
  return `${match[1]}-${match[2]}-${second ? 2 : 1}`;
}

export function itemSemester(item: TaggedHonor) {
  return semester(item.termName) || semester(item.academicYear);
}

export function itemYear(item: TaggedHonor) {
  return honorYear(itemSemester(item) || item.academicYear);
}

export function semesterLabel(term: string) {
  return `${honorYear(term)} 学年 · 第${term.endsWith('-1') ? '一' : '二'}学期`;
}

export function honorPeriodLabel(item: TaggedHonor) {
  const term = itemSemester(item);
  if (term) return semesterLabel(term);
  const year = itemYear(item);
  return year ? year + ' 学年' : '';
}

function periodOrder(item: TaggedHonor) {
  const term = itemSemester(item);
  const year = schoolYear.exec(term || itemYear(item));
  if (!year) return -1;
  return Number(year[1]) * 10 + (term ? Number(term.slice(-1)) : 0);
}

export function compareHonorPeriods(a: TaggedHonor, b: TaggedHonor) {
  return periodOrder(b) - periodOrder(a) || (a.sortOrder ?? 9999) - (b.sortOrder ?? 9999);
}

export function taggedHonorYears(honors: TaggedHonor[]): string[] {
  return Array.from(new Set(honors.map(itemYear).filter(Boolean))).sort().reverse();
}

export function availableHonorYears(terms: SchoolTerm[], honors: TaggedHonor[]): string[] {
  const years = new Set(taggedHonorYears(honors));
  for (const term of terms) {
    // Follow ExternalBoardSeason.fromTermName: term names identify the year and both semesters share one option.
    const match = typeof term?.termName === 'string' && /^([1-9]\d{3})-([1-9]\d{3})(?:-[12])?$/.exec(term.termName);
    if (match && Number(match[2]) === Number(match[1]) + 1) years.add(`${match[1]}-${match[2]}`);
  }
  return Array.from(years).sort().reverse();
}
