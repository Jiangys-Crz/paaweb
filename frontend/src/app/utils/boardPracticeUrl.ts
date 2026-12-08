export const BOARD_PRACTICE_URL_MAX_LENGTH = 2048;

export function boardPracticeHref(value?: string | null): string | null {
    if (typeof value !== 'string') return null;
    const trimmed = value.trim();
    if (trimmed.length > BOARD_PRACTICE_URL_MAX_LENGTH || !/^https?:\/\/[^/?#]/i.test(trimmed)
        || /[\s\\]|%(?![0-9a-f]{2})/i.test(trimmed)) {
        return null;
    }

    try {
        const url = new URL(trimmed);
        return url.hostname && !url.username && !url.password && url.href.length <= BOARD_PRACTICE_URL_MAX_LENGTH
            ? url.href
            : null;
    } catch {
        return null;
    }
}
