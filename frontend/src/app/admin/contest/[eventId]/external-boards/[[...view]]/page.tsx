import { notFound, redirect } from 'next/navigation';
import { externalBoardPath, externalBoardsPath, parseExternalBoardId, parseExternalBoardView } from '@/app/admin/_legacy/contest/externalBoardRoutes';

export default async function Page({ params }: { params: Promise<{ eventId: string; view?: string[] }> }) {
  const { eventId: segment, view: viewSegments } = await params;
  const eventId = parseExternalBoardId(segment);
  const view = parseExternalBoardView(viewSegments);
  if (eventId === null || view === null) notFound();

  if (view.mode === 'list') redirect(externalBoardsPath);
  if (view.mode === 'create') redirect(externalBoardsPath + '/new?eventId=' + eventId);
  if (view.mode === 'board') redirect(externalBoardPath(view.boardId, 'settings'));
  if (view.mode === 'resolver') redirect(externalBoardPath(view.boardId, 'resolver'));
  notFound();
}
