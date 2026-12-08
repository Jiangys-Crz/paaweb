import type { Metadata } from 'next';
import { notFound } from 'next/navigation';
import ExternalBoardConfig from '@/app/admin/_legacy/contest/ExternalBoardConfig';
import ExternalBoardManager, { ExternalBoardCreate } from '@/app/admin/_legacy/contest/ExternalBoardManager';
import { parseExternalBoardId, parseExternalBoardView } from '@/app/admin/_legacy/contest/externalBoardRoutes';
import BalloonAdmin from '@/app/admin/contest/boards/[boardId]/balloons/BalloonAdmin';
import ResolverPhotoCapture from '@/app/admin/contest/boards/[boardId]/resolver-photos/ResolverPhotoCapture';
import '@/app/board/[boardId]/balloons/balloons.css';

export const metadata: Metadata = { title: '外榜管理' };

export default async function Page({ params, searchParams }: {
  params: Promise<{ view?: string[] }>;
  searchParams: Promise<{ eventId?: string | string[] }>;
}) {
  const view = parseExternalBoardView((await params).view);
  if (!view) notFound();

  if (view.mode === 'list') return <ExternalBoardManager />;
  if (view.mode === 'create') {
    const { eventId } = await searchParams;
    return <ExternalBoardCreate initialEventId={typeof eventId === 'string' ? parseExternalBoardId(eventId) : null} />;
  }
  if (view.mode === 'balloons') return <BalloonAdmin key={view.boardId} boardId={view.boardId} />;
  if (view.mode === 'resolver-photos') return <ResolverPhotoCapture key={view.boardId} boardId={view.boardId} />;
  return <ExternalBoardConfig key={view.boardId + '/' + view.mode} boardId={view.boardId} mode={view.mode} />;
}
