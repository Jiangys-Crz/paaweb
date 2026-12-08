export type ExternalBoardView = { mode: 'list' } | { mode: 'create' } | { mode: 'board' | 'resolver'; boardId: number }
  | { mode: 'balloons'; boardId: string } | { mode: 'resolver-photos'; boardId: string };

export const externalBoardsPath = '/admin/external-boards';

export const externalBoardPath = (boardId: number | string, section: 'settings' | 'resolver' | 'balloons' | 'resolver-photos') =>
  `${externalBoardsPath}/${boardId}/${section}`;

export function parseExternalBoardId(value: string) {
  const id = Number(value);
  return /^[1-9]\d*$/.test(value) && Number.isSafeInteger(id) ? id : null;
}

export function parseExternalBoardView(view: string[] = []): ExternalBoardView | null {
  if (view.length === 0) return { mode: 'list' };
  if (view.length === 1 && view[0] === 'new') return { mode: 'create' };
  if (view.length !== 2) return null;
  if (view[1] === 'balloons' || view[1] === 'resolver-photos') {
    if (!/^[1-9]\d{0,18}$/.test(view[0]) || BigInt(view[0]) > BigInt('9223372036854775807')) return null;
    return { mode: view[1], boardId: view[0] };
  }
  const boardId = parseExternalBoardId(view[0]);
  if (boardId === null) return null;
  if (view[1] === 'settings') return { mode: 'board', boardId };
  if (view[1] === 'resolver') return { mode: 'resolver', boardId };
  return null;
}
