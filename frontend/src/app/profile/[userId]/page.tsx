import ProfilePageClient from './ProfilePageClient';

interface ProfilePageProps {
  params: Promise<{ userId: string }>;
  searchParams: Promise<{ edit?: string | string[] }>;
}

export default async function ProfilePage({ params, searchParams }: ProfilePageProps) {
  const { userId } = await params;
  const { edit } = await searchParams;
  return <ProfilePageClient userId={userId} openIdPhotoEditor={edit === 'id-photo'} />;
}
