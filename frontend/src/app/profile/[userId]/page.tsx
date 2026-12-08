import ProfilePageClient from './ProfilePageClient';
import { redirect } from 'next/navigation';
import { canonicalProfileUserId, profileEditorReturnPath } from './profileEditorPaths';

interface ProfilePageProps {
  params: Promise<{ userId: string }>;
  searchParams: Promise<{ edit?: string | string[]; returnTo?: string | string[] }>;
}

export default async function ProfilePage({ params, searchParams }: ProfilePageProps) {
  const { userId } = await params;
  const { edit, returnTo } = await searchParams;
  const canonicalId = edit === 'id-photo' ? canonicalProfileUserId(userId) : null;
  if (canonicalId) {
    const query = new URLSearchParams({ section: 'id-photo' });
    const destination = profileEditorReturnPath(canonicalId, returnTo);
    if (destination !== `/profile/${canonicalId}`) query.set('returnTo', destination);
    redirect(`/profile/${canonicalId}/edit?${query}`);
  }
  return <ProfilePageClient userId={userId} />;
}
