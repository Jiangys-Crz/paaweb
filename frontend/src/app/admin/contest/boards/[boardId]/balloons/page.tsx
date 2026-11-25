import { notFound } from 'next/navigation';
import BalloonAdmin from './BalloonAdmin';
import '@/app/board/[boardId]/balloons/balloons.css';

export default async function BalloonAdminPage({ params }: { params: Promise<{ boardId: string }> }) {
  const { boardId } = await params;
  if (!/^[1-9]\d{0,18}$/.test(boardId) || BigInt(boardId) > BigInt('9223372036854775807')) notFound();
  return <BalloonAdmin key={boardId} boardId={boardId} />;
}
