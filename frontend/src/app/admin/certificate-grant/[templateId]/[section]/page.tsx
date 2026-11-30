import { notFound } from 'next/navigation';
import CertificateGrantManager from '@/app/admin/_legacy/certificate/CertificateGrantManager';

export default async function CertificateTemplatePage({ params }: { params: Promise<{ templateId: string; section: string }> }) {
  const { templateId, section } = await params;
  if (!/^[1-9]\d{0,18}$/.test(templateId) || BigInt(templateId) > BigInt('9223372036854775807')) notFound();
  if (section !== 'edit' && section !== 'issue' && section !== 'records' && section !== 'identity-review') notFound();
  return <CertificateGrantManager section={section} templateId={templateId} />;
}
