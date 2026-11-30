export type ExternalBoardView = { mode: 'list' } | { mode: 'create' } | { mode: 'board' | 'resolver'; boardId: number };

export function withContestKeyword(path: string, keyword: string) {
  return keyword ? `${path}?${new URLSearchParams({ keyword })}` : path;
}

export function externalBoardsPath(eventId: number) {
  return `/admin/contest/${eventId}/external-boards`;
}

export function externalBoardSettingsPath(eventId: number, boardId: number, mode: 'board' | 'resolver') {
  const section = mode === 'resolver' ? 'resolver' : 'settings';
  return `${externalBoardsPath(eventId)}/${boardId}/${section}`;
}

export function parseExternalBoardId(value: string) {
  const id = Number(value);
  return /^[1-9]\d*$/.test(value) && Number.isSafeInteger(id) ? id : null;
}

export function parseExternalBoardView(view: string[] = []): ExternalBoardView | null {
  if (view.length === 0) return { mode: 'list' };
  if (view.length === 1 && view[0] === 'new') return { mode: 'create' };
  if (view.length !== 2) return null;
  const boardId = parseExternalBoardId(view[0]);
  if (boardId === null) return null;
  if (view[1] === 'settings') return { mode: 'board', boardId };
  if (view[1] === 'resolver') return { mode: 'resolver', boardId };
  return null;
}
