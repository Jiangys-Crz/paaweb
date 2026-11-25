import type { Metadata } from 'next';
import { notFound } from 'next/navigation';
import ResolverPhotoCapture from './ResolverPhotoCapture';

export const metadata: Metadata = { title: '拍摄滚榜照' };

export default async function ResolverPhotoCapturePage({ params }: { params: Promise<{ boardId: string }> }) {
  const { boardId } = await params;
  if (!/^[1-9]\d{0,18}$/.test(boardId) || BigInt(boardId) > BigInt('9223372036854775807')) notFound();
  return <ResolverPhotoCapture key={boardId} boardId={boardId} />;
}
