import type { ReactNode } from 'react';
import Link from 'next/link';
import dayjs from 'dayjs';
import { RightOutlined } from '@ant-design/icons';

interface ActivityProps {
  href: string;
  name: string;
  start: string;
  deadline: string;
  status: string;
  open: boolean;
  detail: ReactNode;
  count: number;
  limit: number;
}

export default function MobileActivityCard({ href, name, start, deadline, status, open, detail, count, limit }: ActivityProps) {
  return <Link href={href} className="public-activity-row">
    <time dateTime={start} className="public-date-tile">
      <small>{dayjs(start).format('M月')}</small><strong>{dayjs(start).format('DD')}</strong>
    </time>
    <div className="public-activity-copy">
      <div><span className={open ? 'activity-state is-open' : 'activity-state'}>{status}</span><span>{detail}</span></div>
      <h3>{name}</h3>
      <p>报名截止 {dayjs(deadline).format('YYYY-MM-DD HH:mm')}</p>
      <p>已报名 {count || 0} 人{limit > 0 && ' / ' + limit + ' 人'}</p>
    </div><RightOutlined />
  </Link>;
}
