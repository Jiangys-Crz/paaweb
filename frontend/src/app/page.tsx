import ShowcaseClient from './ShowcaseClient';
import { loadShowcase, SHOWCASE_REVALIDATE_SECONDS } from './showcaseData';

export const dynamic = 'force-dynamic';

export default async function Page() {
    const baseUrl = process.env.API_URL || 'http://localhost:8080';
    const renderedAt = Date.now();
    const initial = await loadShowcase(async path => {
        const isProfileContent = path.startsWith('/intro/') || path.startsWith('/association-member/');
        const response = await fetch(`${baseUrl}${path}`, isProfileContent
            ? { next: { revalidate: SHOWCASE_REVALIDATE_SECONDS } }
            : { cache: 'no-store' });
        if (!response.ok) throw new Error(`Showcase request failed (${response.status})`);
        return response.json();
    });

    return <ShowcaseClient initial={initial} renderedAt={renderedAt} />;
}
