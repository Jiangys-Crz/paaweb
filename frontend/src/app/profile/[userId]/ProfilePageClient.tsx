"use client";

import {
  Alert,
  Avatar,
  Button,
  Card,
  Empty,
  Skeleton,
  Tabs,
  Tag,
  Typography,
  Upload,
  message
} from 'antd';
import type { UploadProps } from 'antd';
import {
  BarChartOutlined,
  CalendarOutlined,
  CameraOutlined,
  EditOutlined,
  ExclamationCircleFilled,
  GlobalOutlined,
  QqOutlined,
  ReloadOutlined,
  TeamOutlined,
  TrophyOutlined,
  UserOutlined
} from '@ant-design/icons';
import axios from 'axios';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useEffect, useState } from 'react';
import SiteHeader from '../../components/SiteHeader';
import ProfileDataAnalysis from './ProfileDataAnalysis';
import TeamManager from './TeamManager';
import ProfileHonorWall, { type ProfileHonor } from './ProfileHonorWall';
import RatedName from '@/app/components/RatedName';
import { roleBadge } from '@/utils/ratingAppearance';
import { getRatingHistory } from '@/services/rating.service';
import type { RatingHistoryItem } from '@/types/rating';
import styles from './profile-accounts.module.css';

const { Title, Paragraph, Text } = Typography;

const platforms = [
  { field: 'newcoderId', name: '牛客', color: styles.nowcoder },
  { field: 'luoguId', name: '洛谷', color: styles.luogu },
  { field: 'codeforcesId', name: 'CodeForces', color: styles.codeforces },
  { field: 'atcoderId', name: 'AtCoder', color: styles.atcoder },
  { field: 'cwnuojId', name: '协会 OJ', color: styles.schoolOj },
] as const;

interface UserProfile {
  userId: string | number;
  userName?: string;
  realName?: string;
  role?: string;
  gender?: number;
  introduce?: string;
  eduBg?: string;
  universityName?: string;
  schoolName?: string;
  majorName?: string;
  avatarUrl?: string;
  backgroundUrl?: string;
  idPhotoUrl?: string;
  idPhotoFileId?: string | number;
  idPhotoUpdatedAt?: string;
  accountStatus?: string;
  newcoderId?: string;
  luoguId?: string;
  codeforcesId?: string;
  atcoderId?: string;
  cwnuojId?: string;
  rank?: number;
  rating?: number;
  ratedCount?: number;
  email?: string;
  phone?: string;
  qqNumber?: string;
  numberId?: string;
  avatarFileId?: string | number;
  universityId?: number;
  schoolId?: number;
  majorId?: number;
  gradeYear?: string;
  className?: string;
  isEnrolledStu?: number;
}

interface DashboardData {
  totalSolved?: number;
  last7DaysSolved?: number;
  last30DaysSolved?: number;
  lastYearSolved?: number;
  platformStats?: { name: string; count: number; color?: string }[];
}

interface ProfilePageClientProps {
  userId: string;
}

const roleMap: Record<string, string> = {
  student: '学生',
  stu_admin: '学生管理员',
  school_admin: '学校管理员',
  department: '部门',
  supper_admin: '超级管理员',
  super_admin: '超级管理员'
};

const eduMap: Record<string, string> = {
  pupil: '校外',
  junior: '校外',
  senior: '校外',
  undergraduate: '本科生',
  postgraduate: '研究生',
  department: '部门',
  'off-campus': '校外'
};

const ProfilePageClient = ({ userId }: ProfilePageClientProps) => {
  const [section, setSection] = useState('analysis');
  const router = useRouter();
  const [user, setUser] = useState<UserProfile | null>(null);
  const [honors, setHonors] = useState<ProfileHonor[]>([]);
  const [dashboard, setDashboard] = useState<DashboardData | null>(null);
  const [history, setHistory] = useState<RatingHistoryItem[]>([]);
  const [loading, setLoading] = useState(true);
  const [refreshingSchoolOj, setRefreshingSchoolOj] = useState(false);
  const [refreshKey, setRefreshKey] = useState(0);

  // Only the authenticated owner's response contains accountStatus.
  const isOwnProfile = Number(user?.userId) === Number(userId) && user?.accountStatus !== undefined;

  const boundAccounts = platforms.filter(platform => user?.[platform.field]);

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    const fetchProfile = async () => {
      setLoading(true);
      try {
        const [profileRes, honorRes, dashboardRes, historyRes] = await Promise.allSettled([
          axios.get<{ code: number; data?: UserProfile }>(`/api/user/profile/${userId}`, { signal }),
          axios.get<{ code: number; data?: ProfileHonor[] }>('/api/certificate/honor-wall', { params: { userId }, signal }),
          axios.get<{ code: number; data?: DashboardData }>('/api/tracker/dashboard', { params: { userId }, signal }),
          getRatingHistory(userId, signal)
        ]);

        if (signal.aborted) return;
        setUser(profileRes.status === 'fulfilled' ? profileRes.value.data.data || null : null);
        setHonors(honorRes.status === 'fulfilled' ? honorRes.value.data.data || [] : []);
        setDashboard(dashboardRes.status === 'fulfilled' ? dashboardRes.value.data.data || null : null);
        setHistory(historyRes.status === 'fulfilled' ? historyRes.value.data.data || [] : []);
      } finally {
        if (!signal.aborted) setLoading(false);
      }
    };

    void fetchProfile();
    return () => controller.abort();
  }, [userId, refreshKey]);

  const refreshSchoolOj = async () => {
    if (!isOwnProfile || refreshingSchoolOj) return;
    setRefreshingSchoolOj(true);
    try {
      const { data } = await axios.post<{ code: number; msg?: string; data?: { uid: string | null } }>('/api/user/school-oj-binding/refresh');
      if (data.code !== 200 || !data.data) {
        message.error(data.msg || '协会 OJ 绑定刷新失败');
        return;
      }
      const { uid } = data.data;
      setUser(current => current && String(current.userId) === userId ? { ...current, cwnuojId: uid ?? undefined } : current);
      if (uid) message.success(`协会 OJ 绑定已刷新，UID 为 ${uid}`);
      else message.info('未匹配到相同邮箱的账号，请先登录协会 OJ。');
    } catch {
      message.error('暂时无法刷新协会 OJ 绑定，请稍后重试');
    } finally {
      setRefreshingSchoolOj(false);
    }
  };

  const handleBgUpload: UploadProps['beforeUpload'] = file => {
    const upload = async () => {
      if (!user) return;
      const formData = new FormData();
      formData.append('file', file);
      formData.append('uploaderId', String(user.userId));
      try {
        message.loading({ content: '正在上传封面...', key: 'bg-upload', duration: 0 });
        const uploadRes = await axios.post<{ code: number; data?: string; msg?: string }>('/api/file/upload', formData);
        if (uploadRes.data.code !== 200 || !uploadRes.data.data) {
          message.error({ content: uploadRes.data.msg || '上传失败', key: 'bg-upload' });
          return;
        }
        const updateRes = await axios.post<{ code: number; msg?: string }>('/api/user/update-bg', {
          backgroundFileId: uploadRes.data.data
        });
        if (updateRes.data.code === 200) {
          message.success({ content: '封面已更新', key: 'bg-upload' });
          setRefreshKey(key => key + 1);
        } else {
          message.error({ content: updateRes.data.msg || '更新失败', key: 'bg-upload' });
        }
      } catch {
        message.error({ content: '网络错误，请稍后重试', key: 'bg-upload' });
      }
    };

    upload();
    return false;
  };

  return (
    <>
      <SiteHeader />
      <main className="profile-shell">
        <Skeleton loading={loading} active avatar paragraph={{ rows: 8 }}>
          {user ? (
            <>
              {isOwnProfile && !user.idPhotoFileId && (
                <Alert
                  className="profile-completion-alert"
                  type="warning"
                  showIcon={false}
                  message={(
                    <div className="profile-completion-content">
                      <ExclamationCircleFilled className="profile-completion-icon" />
                      <div className="profile-completion-title">身份信息待完善</div>
                      <div className="profile-completion-description">请在编辑资料的基本资料页面上传证件照，上传后方可报名比赛。</div>
                      <Button type="primary" size="small" className="bits-primary-button" onClick={() => router.push(`/profile/${userId}/edit?section=id-photo`)}>
                        去完善
                      </Button>
                    </div>
                  )}
                />
              )}

              <section className={styles.profileCard} aria-label="个人资料">
                <div className={`${styles.cover} ${user.backgroundUrl ? '' : styles.plainCover}`}
                  style={user.backgroundUrl ? { backgroundImage: `url(${user.backgroundUrl})` } : undefined}>
                  {isOwnProfile && (
                    <Upload showUploadList={false} beforeUpload={handleBgUpload}>
                      <Button className={styles.coverButton} icon={<CameraOutlined />}>更换封面</Button>
                    </Upload>
                  )}
                </div>

                <div className={styles.identityLayout}>
                  <Avatar className={styles.avatar} src={user.avatarUrl} icon={<UserOutlined />} />
                  <div className={styles.heading}>
                    <Title level={2}>
                      <RatedName name={user.userName || (isOwnProfile && user.realName) || '未命名用户'} userId={user.userId}
                        rating={user.rating} ratedCount={user.ratedCount} role={user.role} showLevel />
                    </Title>
                    {isOwnProfile && user.gender === 1 && <Tag color="blue">男</Tag>}
                    {isOwnProfile && user.gender === 2 && <Tag color="pink">女</Tag>}
                    {isOwnProfile && user.role && !roleBadge(user.role) && <Tag color="processing">{roleMap[user.role] || user.role}</Tag>}
                  </div>
                  <div className={styles.details}>
                    <Paragraph className={styles.bio}>
                      {isOwnProfile && <Text strong>{user.realName || '未实名'}</Text>}
                      <Text type="secondary">{user.introduce || '这个人很低调，暂时还没有留下简介。'}</Text>
                    </Paragraph>
                    {isOwnProfile && (
                      <>
                        <ul className={styles.affiliation} aria-label="学籍信息">
                          <li>{eduMap[user.eduBg || ''] || user.eduBg || '未填写学历'}</li>
                          <li>{user.universityName || '未知学校'}</li>
                          {user.schoolName && <li>{user.schoolName}</li>}
                          {user.majorName && <li>{user.majorName}</li>}
                        </ul>
                        <div className={styles.accounts}>
                          {user.qqNumber && (
                            <span className={styles.qq}>
                              <QqOutlined aria-hidden="true" className={styles.qqIcon} />
                              <span>QQ 号</span>
                              <bdi dir="ltr" className={styles.number}>{user.qqNumber}</bdi>
                            </span>
                          )}
                          <div role="group" aria-label="绑定的刷题平台" className={styles.platformGroup}>
                            <GlobalOutlined aria-hidden="true" className={styles.platformIcon} />
                            <div className={styles.platforms}>
                              {boundAccounts.length ? boundAccounts.map(platform => (
                                <span key={platform.field} className={`${styles.platform} ${platform.color}`}>{platform.name}{platform.field === 'cwnuojId' && ` · ${user.cwnuojId}`}</span>
                              )) : <Text type="secondary">暂未绑定平台</Text>}
                            </div>
                          </div>
                          <Button type="link" size="small" icon={<ReloadOutlined />} loading={refreshingSchoolOj} onClick={refreshSchoolOj}>
                            刷新协会 OJ 绑定
                          </Button>
                        </div>
                      </>
                    )}
                  </div>
                  <div className={styles.summary}>
                    <dl className={styles.metrics}>
                      <div><dt>全站排名</dt><dd>{user.rank ? `#${user.rank}` : '—'}</dd></div>
                      <div><dt>Rating 分</dt><dd>{user.rating ?? 0}</dd></div>
                    </dl>
                    {isOwnProfile && (
                      <Button className={styles.edit} icon={<EditOutlined />} onClick={() => router.push(`/profile/${userId}/edit`)}>
                        编辑资料
                      </Button>
                    )}
                  </div>
                </div>
              </section>

              {isOwnProfile && <nav className="profile-mobile-services" aria-label="个人服务">
                <Link href="/contest/signup"><CalendarOutlined aria-hidden="true" />比赛报名</Link>
                <Link href="/certificate"><TrophyOutlined aria-hidden="true" />我的证书</Link>
                <button type="button" onClick={() => { setSection('team'); document.getElementById('profile-sections')?.scrollIntoView({ block: 'start' }); }}><TeamOutlined aria-hidden="true" />我的队伍</button>
              </nav>}
              <section id="profile-sections" className="profile-tabs bits-card">
                <Tabs
                  activeKey={section} onChange={setSection}
                  items={[
                    {
                      key: 'analysis',
                      label: <span><BarChartOutlined /> 数据分析</span>,
                      children: <ProfileDataAnalysis loading={loading} dashboard={dashboard} ratingHistory={history} />
                    },
                    {
                      key: 'honors',
                      label: <span><TrophyOutlined /> 荣誉墙</span>,
                      children: <ProfileHonorWall honors={honors} />
                    },
                    {
                      key: 'team',
                      label: <span><TeamOutlined /> 团队</span>,
                      children: isOwnProfile
                        ? <TeamManager userId={Number(user.userId)} />
                        : <Empty description="团队管理信息仅本人可见" />
                    }
                  ]}
                />
              </section>
            </>
          ) : (
            <Card className="bits-card detail-card" variant="borderless">
              <div className="bits-empty">
                用户不存在或暂时无法访问
                <Button type="primary" className="bits-primary-button" onClick={() => router.push('/')}>返回首页</Button>
              </div>
            </Card>
          )}
        </Skeleton>
      </main>
    </>
  );
};

export default ProfilePageClient;
