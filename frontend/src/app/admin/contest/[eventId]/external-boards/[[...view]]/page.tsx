import type { Metadata } from 'next';
import { notFound } from 'next/navigation';
import ExternalBoardWorkspace from '@/app/admin/_legacy/contest/ExternalBoardWorkspace';
import { parseExternalBoardId, parseExternalBoardView } from '@/app/admin/_legacy/contest/externalBoardRoutes';

export const metadata: Metadata = { title: '外榜管理' };

export default async function Page({ params, searchParams }: {
  params: Promise<{ eventId: string; view?: string[] }>;
  searchParams: Promise<{ keyword?: string | string[] }>;
}) {
  const { eventId: eventSegment, view: viewSegments } = await params;
  const { keyword } = await searchParams;
  const eventId = parseExternalBoardId(eventSegment);
  const view = parseExternalBoardView(viewSegments);
  if (eventId === null || view === null) notFound();
  return <ExternalBoardWorkspace key={`${eventId}/${viewSegments?.join('/') ?? ''}`} eventId={eventId} view={view}
    keyword={typeof keyword === 'string' ? keyword : ''} />;
}
