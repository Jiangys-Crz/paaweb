'use client';

import { useEffect, useState } from 'react';
import Link from 'next/link';
import { Alert, Spin } from 'antd';
import {
  AppstoreOutlined,
  ArrowRightOutlined,
  AuditOutlined,
  BarChartOutlined,
  FileTextOutlined,
  RobotOutlined,
  TeamOutlined,
  TrophyOutlined,
  UserOutlined,
} from '@ant-design/icons';
import axios from 'axios';
import dayjs from 'dayjs';
import { useAdminRoutes } from '@/app/admin/AdminWorkspace';
import { SITE_VERSION } from '@/app/utils/siteVersion';

interface DashboardStats {
  pendingUsers: number;
  ongoingEvents: number;
  pendingCerts: number;
  newNotices: number;
}

const metrics = [
  { key: 'pendingUsers', label: '待审核实名认证', unit: '人', href: '/admin/auth-audit', icon: UserOutlined, pending: true },
  { key: 'ongoingEvents', label: '已发布的赛事', unit: '场', href: '/admin/contest', icon: TrophyOutlined },
  { key: 'pendingCerts', label: '待审核证书申请', unit: '个', href: '/admin/certificate', icon: AuditOutlined, pending: true },
  { key: 'newNotices', label: '本月新增公告', unit: '条', href: '/admin/notice', icon: FileTextOutlined },
] as const;

const tools = [
  { label: '数据面板', href: '/admin/data-panel', icon: BarChartOutlined },
  { label: '公告管理', href: '/admin/notice', icon: FileTextOutlined },
  { label: '培训管理', href: '/admin/training', icon: AppstoreOutlined },
  { label: '赛事列表', href: '/admin/contest', icon: TrophyOutlined },
  { label: '用户列表', href: '/admin/users', icon: TeamOutlined },
  { label: 'QQ 机器人管理', href: '/admin/qq-bot', icon: RobotOutlined },
];

export default function AdminDashboard() {
  const routes = useAdminRoutes();
  const [stats, setStats] = useState<DashboardStats | null>(null);
  const [loading, setLoading] = useState(true);
  const [systemTime, setSystemTime] = useState(() => dayjs());

  useEffect(() => {
    const controller = new AbortController();
    void axios.get<{ code: number; data: DashboardStats }>('/api/admin/dashboard/stats', {
      signal: controller.signal,
    }).then(({ data }) => {
      if (data.code === 200) setStats(data.data);
    }).catch(() => {
      // Keep the workspace usable and report when counts cannot be loaded.
    }).finally(() => {
      if (!controller.signal.aborted) setLoading(false);
    });

    const timer = window.setInterval(() => setSystemTime(dayjs()), 1000);
    return () => {
      controller.abort();
      window.clearInterval(timer);
    };
  }, []);

  return (
    <div className="cwnu-admin-dashboard">
      <section aria-labelledby="admin-overview-title">
        <h2 id="admin-overview-title">业务概览</h2>
        {!loading && !stats && <Alert type="warning" showIcon title="暂时无法读取业务数据" />}
        <Spin spinning={loading}>
          <div className="cwnu-admin-summary">
            {metrics.map(metric => {
              const value = stats?.[metric.key];
              const allowed = routes.has(metric.href);
              const content = (
                <>
                  <span className="cwnu-admin-metric-icon" aria-hidden><metric.icon /></span>
                  <span className="cwnu-admin-metric-label">{metric.label}</span>
                  <strong data-pending={'pending' in metric && value && value > 0 ? '' : undefined}>
                    {value ?? '—'}{value !== undefined && <small>{metric.unit}</small>}
                  </strong>
                  {allowed && <ArrowRightOutlined className="cwnu-admin-metric-arrow" aria-hidden />}
                </>
              );
              return allowed
                ? <Link className="cwnu-admin-metric" key={metric.key} href={metric.href}>{content}</Link>
                : <div className="cwnu-admin-metric" key={metric.key}>{content}</div>;
            })}
          </div>
        </Spin>
      </section>
      <section className="cwnu-admin-dashboard-card" aria-labelledby="admin-tools-title">
        <h2 id="admin-tools-title">常用功能</h2>
        <div className="cwnu-admin-quicklinks">
          {tools.filter(tool => routes.has(tool.href)).map(tool => (
            <Link href={tool.href} key={tool.href}><tool.icon aria-hidden /><span>{tool.label}</span><ArrowRightOutlined aria-hidden /></Link>
          ))}
        </div>
      </section>
      <section className="cwnu-admin-dashboard-card" aria-labelledby="admin-status-title">
        <h2 id="admin-status-title">系统信息</h2>
        <dl className="cwnu-admin-status">
          <div><dt>系统版本</dt><dd>{SITE_VERSION}</dd></div>
          <div><dt>系统时间</dt><dd>{systemTime.format('YYYY-MM-DD HH:mm:ss')}</dd></div>
        </dl>
      </section>
    </div>
  );
}
