import type { EventItem, TrainingItem } from './ShowcaseClient';

function publicTime(value: string): number {
    if (typeof value !== 'string' || value.length === 0) return Number.NaN;
    const iso = value.replace(' ', 'T');
    return Date.parse(/(?:Z|[+-]\d{2}:\d{2})$/i.test(iso) ? iso : `${iso}+08:00`);
}

export function getTrainingStatus(item: TrainingItem, now = Date.now()) {
    if (now < publicTime(item.signupStart)) return { text: '报名未开始', color: 'orange', order: 2 };
    if (now < publicTime(item.signupEnd)) return { text: '报名进行中', color: 'green', order: 1 };
    if (now < publicTime(item.trainStart)) return { text: '报名已结束', color: 'blue', order: 3 };
    if (now < publicTime(item.trainEnd)) return { text: '培训进行中', color: 'red', order: 4 };
    return { text: '已结束', color: 'default', order: 5 };
}

export function getEventStatus(item: EventItem, now = Date.now()) {
    if (now < publicTime(item.signupStart)) return { text: '报名未开始', color: 'orange', status: 'pending', order: 2 };
    if (now < publicTime(item.signupEnd)) return { text: '报名进行中', color: 'green', status: 'registering', order: 1 };
    if (now < publicTime(item.eventStart)) return { text: '等待开赛', color: 'blue', status: 'waiting', order: 3 };
    if (now < publicTime(item.eventEnd)) return { text: '正在比赛中', color: 'red', status: 'ongoing', order: 4 };
    return { text: '已结束', color: 'default', status: 'ended', order: 5 };
}

function compareSignupStart(a: string, b: string): number {
    const aTime = publicTime(a);
    const bTime = publicTime(b);
    if (!Number.isFinite(aTime)) return Number.isFinite(bTime) ? 1 : 0;
    if (!Number.isFinite(bTime)) return -1;
    return bTime - aTime;
}

export function orderTrainings<T extends TrainingItem>(items: T[], now = Date.now()) {
    return items.slice().sort((a, b) => getTrainingStatus(a, now).order - getTrainingStatus(b, now).order
        || compareSignupStart(a.signupStart, b.signupStart)
        || b.trainId - a.trainId);
}

export function orderEvents<T extends EventItem>(items: T[], now = Date.now()) {
    return items.slice().sort((a, b) => getEventStatus(a, now).order - getEventStatus(b, now).order
        || compareSignupStart(a.signupStart, b.signupStart)
        || b.eventId - a.eventId);
}
