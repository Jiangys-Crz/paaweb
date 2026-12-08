import { Metadata } from 'next';
import RankPageClient from './RankPageClient';

export const metadata: Metadata = {
  title: 'Rating 排行榜',
};

export default function RankPage() {
  return <RankPageClient />;
}
