import { isSchoolOjContest } from '@/utils/schoolOj';
import type { CadreMember, CarouselItem, EventItem, HonorItem, NoticeItem, TrainingItem, UnifiedContest } from './ShowcaseClient';

import { orderEvents, orderTrainings } from './activitySchedule';
export { getEventStatus, getTrainingStatus } from './activitySchedule';

import { compareHonorPeriods } from './honor/academicYears';
import { compareNoticesNewestFirst, noticeListPath } from './notice/noticeFeed';

export const SHOWCASE_REVALIDATE_SECONDS = 60;

type FetchShowcase = (path: string) => Promise<unknown>;
type ApiRecord = Record<string, unknown>;

const record = (value: unknown): ApiRecord | null => (
    value !== null && typeof value === 'object' && !Array.isArray(value) ? value as ApiRecord : null
);

const records = <T>(data: unknown): T[] | null => (
    Array.isArray(data) ? data.filter(item => record(item) !== null) as T[] : null
);

async function dataOf(fetchApi: FetchShowcase, path: string) {
    try {
        const response = record(await fetchApi(path));
        return response?.code === 200 ? response.data : undefined;
    } catch {
        return undefined;
    }
}

function readIntro<T>(data: unknown): T[] | null {
    if (data === null) return [];
    const content = record(data)?.content;
    if (typeof content !== 'string') return null;
    try {
        return records<T>(JSON.parse(content));
    } catch {
        return null;
    }
}

function platformFor(url: string, name: string): string {
    if (isSchoolOjContest(url)) return '学校 OJ';
    if (name && name !== 'Unknown') return name;
    const host = url.toLowerCase();
    if (host.includes('codeforces')) return 'Codeforces';
    if (host.includes('atcoder')) return 'AtCoder';
    if (host.includes('nowcoder')) return 'Nowcoder';
    if (host.includes('luogu')) return 'Luogu';
    if (host.includes('leetcode')) return 'LeetCode';
    return 'Other';
}

function trackerCards(items: ApiRecord[]): UnifiedContest[] {
    return items.slice(0, 4).map(item => {
        const url = String(item.link || item.url || '#');
        return {
            id: Number(item.id || item.upcomingContestsId || 0),
            name: String(item.contestName || item.contestsName || '未命名比赛'),
            startTime: String(item.startTime || item.contestsStarttime || ''),
            url,
            platform: platformFor(url, String(item.ojName || '')),
        };
    });
}

export async function loadShowcase(fetchApi: FetchShowcase, shouldFetch = (_section: ShowcaseSection) => true) {
    const now = Date.now();
    const load = async <T>(section: ShowcaseSection, path: string, parse: (data: unknown) => T | null) => (
        shouldFetch(section) ? parse(await dataOf(fetchApi, path)) : null
    );
    const loadNotices = (section: 'notices' | 'news' | 'publicity', type: string) => (
        load(section, noticeListPath(type), data =>
            records<NoticeItem>(record(data)?.records)?.sort(compareNoticesNewestFirst).slice(0, 5) ?? null)
    );
    const loadCadres = async () => {
        if (!shouldFetch('cadres')) return null;
        const data = await dataOf(fetchApi, '/association-member/terms');
        if (!Array.isArray(data)) return null;
        const terms = data.filter((term): term is string => typeof term === 'string');
        const latest = terms.sort((a, b) => b.localeCompare(a))[0];
        return latest ? records<CadreMember>(await dataOf(fetchApi, `/association-member/list?term=${encodeURIComponent(latest)}`)) : [];
    };

    const [backgrounds, honors, notices, news, publicity, trainings, events, tracker, cadres] = await Promise.all([
        load('backgrounds', '/intro/showcase_bg', readIntro<CarouselItem>),
        load('honors', '/intro/honors', data => {
            const items = readIntro<HonorItem>(data);
            return items?.sort(compareHonorPeriods) ?? null;
        }),
        loadNotices('notices', 'notice'),
        loadNotices('news', 'news'),
        loadNotices('publicity', 'publicity'),
        load('trainings', '/training/list', data => {
            const items = records<TrainingItem>(data);
            return items ? orderTrainings(items, now).slice(0, 4) : null;
        }),
        load('events', '/event/list', data => {
            const items = records<EventItem>(data);
            return items ? orderEvents(items, now).slice(0, 4) : null;
        }),
        load('tracker', '/tracker/upcoming/list', data => {
            const items = records<ApiRecord>(data);
            return items ? trackerCards(items) : null;
        }),
        loadCadres(),
    ]);
    return { backgrounds, honors, notices, news, publicity, trainings, events, tracker, cadres };
}

type ShowcaseSection = 'backgrounds' | 'honors' | 'notices' | 'news' | 'publicity' | 'trainings' | 'events' | 'tracker' | 'cadres';
export type ShowcaseData = Awaited<ReturnType<typeof loadShowcase>>;
