import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { notFound } from 'next/navigation';
import BalloonTaskIdentity from '@/app/components/BalloonTaskIdentity';
import type { BalloonRunnerSnapshot } from '@/types/balloon';
import { BalloonAction, BalloonLogin, BalloonRefresh } from './BalloonRunnerControls';
import './balloons.css';

export const metadata: Metadata = {
  title: '气球分发',
  robots: { index: false, follow: false },
};

export default async function BalloonRunnerPage({ params }: { params: Promise<{ boardId: string }> }) {
  const { boardId } = await params;
  if (!/^[1-9]\d{0,18}$/.test(boardId) || BigInt(boardId) > BigInt('9223372036854775807')) notFound();

  const cookieName = `board_balloon_${boardId}`;
  const token = (await cookies()).get(cookieName)?.value;
  const path = `/board/${boardId}/balloons`;
  const base = `/api${path}`;
  let response: Response | undefined;
  try {
    response = await fetch(`${process.env.API_URL || 'http://localhost:8080'}${path}`, {
      cache: 'no-store',
      headers: token && /^[A-Za-z0-9_-]{43}$/.test(token) ? { Cookie: `${cookieName}=${token}` } : undefined,
      signal: AbortSignal.timeout(5000),
    });
  } catch {
    // The refresh control retries a transient backend outage.
  }
  if (response?.status === 404) notFound();
  if (response?.status === 401) return <main className="balloon-page balloon-page-login"><BalloonLogin base={base} /></main>;

  const payload = response?.ok ? await response.json().catch(() => null) : null;
  const snapshot = (payload?.code === 200 ? payload.data : null) as BalloonRunnerSnapshot | null;
  if (!snapshot) return <main className="balloon-page balloon-page-login">
    <section className="balloon-panel balloon-login">
      <h1>气球分发</h1>
      <p role="alert">暂时无法加载任务，请重试。</p>
      <BalloonRefresh />
    </section>
  </main>;

  const assigned = snapshot.tasks.filter(task => task.status === 'ASSIGNED');
  const completed = snapshot.tasks.filter(task => task.status === 'COMPLETED').slice(0, 10);

  return <main className="balloon-page balloon-runner">
    <header className="balloon-header">
      <div><h1>气球分发</h1><p>{snapshot.name} · {snapshot.runner.displayName}</p></div>
      <div className="balloon-toolbar">
        <BalloonRefresh />
        <BalloonAction path={base + '/logout'} label="退出" />
      </div>
    </header>
    <section>
      <h2>我的配送任务 <span className="balloon-count">{assigned.length}</span></h2>
      {assigned.length === 0 ? <p className="balloon-empty balloon-panel">暂无配送任务，等待管理员分派。</p> :
        <div className="balloon-card-grid">{assigned.map(task => <article className="balloon-panel balloon-task balloon-task-active" key={task.submissionId}>
          <BalloonTaskIdentity task={task} />
          <BalloonAction path={`${base}/${task.submissionId}/complete`} label="确认送达" primary />
        </article>)}</div>}
    </section>
    {completed.length > 0 && <section>
      <h2>最近已送达</h2>
      <div className="balloon-card-grid">{completed.map(task => <article className="balloon-panel balloon-task" key={task.submissionId}>
        <BalloonTaskIdentity task={task} />
      </article>)}</div>
    </section>}
  </main>;
}
