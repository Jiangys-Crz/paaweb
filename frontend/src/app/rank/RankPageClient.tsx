'use client';

import Link from 'next/link';
import { useEffect, useState } from 'react';
import { Alert, Avatar, Empty, Pagination, Skeleton, Typography } from 'antd';
import { UserOutlined } from '@ant-design/icons';
import { getLeaderboard } from '@/services/rating.service';
import type { LeaderboardItem } from '@/types/rating';
import { readStoredUser } from '@/utils/auth';
import SiteHeader from '../components/SiteHeader';
import RatedName from '../components/RatedName';
import styles from './rating-ranking.module.css';

const pageSize = 50;

function RankingRow({ row, own = false }: { row: LeaderboardItem; own?: boolean }) {
  return <tr className={own ? styles.own : undefined}>
    <td className={styles.rank} aria-label={`第 ${row.rank} 名`}>{row.rank}</td>
    <td className={styles.user}>
      <Link href={`/profile/${row.userId}`} prefetch={false} className={styles.profile}>
        <Avatar size={24} src={row.avatar?.replace('/file/preview/', '/file/download/')} icon={<UserOutlined />} />
        <RatedName name={row.nickname || row.realName || '未命名用户'} realName={row.realName} rating={row.rating}
          ratedCount={row.ratedCount} role={row.role} showLevel />
      </Link>
    </td>
    <td className={styles.score} data-label="当前 Rating">{row.rating}</td>
    <td className={styles.score} data-label="最高 Rating">{row.maxRating}</td>
    <td className={styles.bio}>{row.bio || '—'}</td>
  </tr>;
}

export default function RankPageClient() {
  const [data, setData] = useState<LeaderboardItem[]>([]);
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);
  const [page, setPage] = useState(1);
  const currentUserId = readStoredUser()?.userId;
  const own = data.find(row => row.userId === Number(currentUserId));
  const visible = data.slice((page - 1) * pageSize, page * pageSize);
  useEffect(() => {
    const abort = new AbortController();
    getLeaderboard(abort.signal).then(({ data: result }) => {
      if (result.code !== 200) throw new Error();
      if (!abort.signal.aborted) setData(result.data);
    }).catch(() => {
      if (!abort.signal.aborted) setFailed(true);
    }).finally(() => {
      if (!abort.signal.aborted) setLoading(false);
    });
    return () => abort.abort();
  }, []);

  return <>
    <SiteHeader />
    <main className="content-page-shell">
      <section className="content-hero">
        <Typography.Title className="content-hero-title">Rating 排行榜</Typography.Title>
      </section>
      <section className={`bits-card ${styles.panel}`} aria-label="赛事 Rating 排行">
        <Skeleton loading={loading} active paragraph={{ rows: 8 }}>
          {failed ? <Alert type="error" showIcon title="排行榜加载失败，请刷新重试" />
            : !data.length ? <Empty description="暂无计分选手" /> : <>
              <table className={styles.table}>
                <thead><tr>
                  <th scope="col">排名</th><th scope="col">昵称（姓名）</th>
                  <th scope="col">当前 Rating</th><th scope="col">最高 Rating</th><th scope="col">个人简介</th>
                </tr></thead>
                <tbody>
                  {own && !visible.some(row => row.userId === own.userId) && <RankingRow row={own} own />}
                  {visible.map(row => <RankingRow key={row.userId} row={row} own={row.userId === own?.userId} />)}
                </tbody>
              </table>
              <Pagination className={styles.pages} current={page} pageSize={pageSize} total={data.length}
                onChange={setPage} hideOnSinglePage showSizeChanger={false} responsive />
            </>}
        </Skeleton>
      </section>
    </main>
  </>;
}
