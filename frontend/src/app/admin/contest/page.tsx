import EventManager from '@/app/admin/_legacy/contest/EventManager';

export default async function Page({ searchParams }: { searchParams: Promise<{ keyword?: string | string[] }> }) {
  const { keyword } = await searchParams;
  const initialKeyword = typeof keyword === 'string' ? keyword : '';
  return <EventManager key={initialKeyword} initialKeyword={initialKeyword} />;
}
