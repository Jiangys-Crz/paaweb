import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import Link from 'next/link';
import { notFound } from 'next/navigation';
import SiteHeader from '../../../components/SiteHeader';
import { canonicalProfileUserId, profileEditorReturnPath } from '../profileEditorPaths';
import ProfileEditor, { type ProfileEditorUser } from './ProfileEditor';
import './profile-editor.css';

export const metadata: Metadata = {
  title: '编辑个人资料',
  robots: { index: false, follow: false },
};

type EditPageProps = {
  params: Promise<{ userId: string }>;
  searchParams: Promise<{ section?: string | string[]; returnTo?: string | string[] }>;
};

function EditAccessMessage({ title, link, action }: { title: string; link: string; action: string }) {
  return (
    <>
      <SiteHeader />
      <main className="profile-editor">
        <section className="profile-editor-card profile-editor-access">
          <h1>{title}</h1>
          <Link className="bits-primary-button profile-editor-access-link" href={link}>{action}</Link>
        </section>
      </main>
    </>
  );
}

export default async function EditProfilePage({ params, searchParams }: EditPageProps) {
  const userId = canonicalProfileUserId((await params).userId);
  if (!userId) notFound();
  const { section, returnTo } = await searchParams;
  const session = (await cookies()).get('JSESSIONID');
  if (!session) return <EditAccessMessage title="登录后可以编辑个人资料" link="/login" action="去登录" />;

  let user: ProfileEditorUser | null;
  try {
    const base = process.env.API_URL || 'http://localhost:8080';
    const response = await fetch(`${base}/user/me`, {
      cache: 'no-store', redirect: 'error', signal: AbortSignal.timeout(8_000),
      headers: { Cookie: `JSESSIONID=${encodeURIComponent(session.value)}`, 'X-Auth-Sync': '1' },
    });
    if (!response.ok) throw new Error('Profile access check failed');
    const payload = await response.json() as { code: number; data?: ProfileEditorUser | null };
    if (payload.code !== 200) throw new Error('Profile access check failed');
    user = payload.data ?? null;
  } catch {
    return <EditAccessMessage title="暂时无法加载个人资料" link={`/profile/${userId}/edit`} action="重试" />;
  }

  if (!user) return <EditAccessMessage title="登录后可以编辑个人资料" link="/login" action="去登录" />;
  if (String(user.userId) !== userId || user.accountStatus === 'banned') {
    return <EditAccessMessage title="无法编辑此个人资料" link={`/profile/${userId}`} action="查看个人主页" />;
  }

  return <ProfileEditor userData={user} focusIdPhoto={section === 'id-photo'} returnTo={profileEditorReturnPath(userId, returnTo)} />;
}
