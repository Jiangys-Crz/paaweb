"use client";

import React, { useState, useEffect, useRef, useMemo } from 'react';
import {
  DashboardOutlined,
  TrophyOutlined,
  TeamOutlined,
  SafetyCertificateOutlined,
  HomeOutlined,
  UserOutlined,
  GlobalOutlined,
  SolutionOutlined,
  SettingOutlined,
  ApartmentOutlined,
  BankOutlined
} from '@ant-design/icons';
import type { MenuProps } from 'antd';
import { Button, Result } from 'antd';
import { Navigate, useLocation, useNavigate } from './_legacy/router';
import Link from 'next/link';
import { logout, readStoredUser, refreshAuth } from '@/utils/auth';
import { canManageQqBot } from '@/security/qqBotAccess';
import { AdminToolWorkspace, AdminWorkspace } from './AdminWorkspace';

type MenuItem = Required<MenuProps>['items'][number];

const ALLOWED_ROLES = ['supper_admin', 'super_admin', 'stu_admin', 'department', 'school_admin'];
const certificateWorkspaceLabels: Record<string, string> = {
  new: '新建证书模板',
  edit: '编辑证书模板',
  issue: '发放证书',
  records: '发放记录',
  'identity-review': '历史归属确认',
};

function workspaceTitle(pathname: string) {
  const certificate = pathname.match(/^\/admin\/certificate-grant\/(new|identity-review|[1-9]\d*\/(?:edit|issue|records|identity-review))\/?$/);
  if (certificate) return certificateWorkspaceLabels[certificate[1].split('/').pop()!];

  const boards = pathname.match(/^\/admin\/external-boards\/(new|[1-9]\d*\/(?:settings|resolver))\/?$/);
  if (!boards) return undefined;
  const [, action] = boards;
  return action === 'new' ? '新建外榜' : action.endsWith('/resolver') ? '滚榜设置' : '外榜配置';
}

/**
 * 后台准入判断。身份状态与角色都以服务端返回并缓存到本地的快照为准，
 * 该快照会在收到 auth-state-change 推送时被 refreshAuth 覆盖。
 */
const isRoleAllowed = (user: AdminUser | null | undefined) =>
  !!user && ALLOWED_ROLES.includes(user.role || '') && user.accountStatus === 'normal';

interface AdminUser {
  userId?: number;
  role?: string;
  userAccount?: string;
  accountStatus?: string;
  permissions?: string[];
  realName?: string;
  userName?: string;
  avatarUrl?: string;
}

function getItem(
  label: React.ReactNode,
  key: React.Key,
  icon?: React.ReactNode,
  children?: MenuItem[],
): MenuItem {
  const isRoute = typeof key === 'string' && key.startsWith('/');
  const finalLabel = isRoute ? (
    <Link href={key} style={{ color: 'inherit', textDecoration: 'none', display: 'block', width: '100%' }}>
      {label}
    </Link>
  ) : label;
  return { key, icon, children, label: finalLabel } as MenuItem;
}

const AdminLayoutClient = ({ children }: { children: React.ReactNode }) => {
  const [isMobile, setIsMobile] = useState(false);
  const navigate = useNavigate();
  const location = useLocation();
  const [user, setUser] = useState<AdminUser | null>(null);
  const [isAuthorized, setIsAuthorized] = useState<boolean | null>(null);
  const [countdown, setCountdown] = useState(3);
  const timerRef = useRef<ReturnType<typeof setInterval> | null>(null);

  useEffect(() => {
    const updateViewport = () => setIsMobile(window.innerWidth < 992);
    updateViewport();
    window.addEventListener('resize', updateViewport);

    const storedUser = readStoredUser() as AdminUser | null;
    if (!storedUser?.userId) {
      navigate('/login');
      return;
    }
    setUser(storedUser);
    setIsAuthorized(isRoleAllowed(storedUser));

    // 复用全局鉴权同步：与 ClientRuntime 的请求合并去重，并且带 X-Auth-Sync 头，
    // 即使被限流也不会把管理员重定向到 /busy。
    void refreshAuth().then((fresh) => {
      const current = (fresh ?? readStoredUser()) as AdminUser | null;
      if (!current) {
        navigate('/login');
        return;
      }
      setUser(current);
      setIsAuthorized(isRoleAllowed(current));
    });

    return () => {
      window.removeEventListener('resize', updateViewport);
    };
  }, [navigate]);

  // 权限被实时撤销（管理员改角色/权限，或身份状态变化）时也要走同一套倒计时，
  // 否则界面会停在"将在 3 秒后返回首页"却永远不返回。
  useEffect(() => {
    if (isAuthorized !== false) {
      if (timerRef.current) {
        clearInterval(timerRef.current);
        timerRef.current = null;
      }
      return;
    }

    setCountdown(3);
    timerRef.current = setInterval(() => {
      setCountdown(prev => {
        if (prev <= 1) {
          if (timerRef.current) clearInterval(timerRef.current);
          timerRef.current = null;
          navigate('/');
          return 0;
        }
        return prev - 1;
      });
    }, 1000);

    return () => {
      if (timerRef.current) {
        clearInterval(timerRef.current);
        timerRef.current = null;
      }
    };
  }, [isAuthorized, navigate]);

  useEffect(() => {
    const syncAuthorization = () => {
      const currentUser = readStoredUser() as AdminUser | null;
      setUser(currentUser);
      setIsAuthorized(currentUser ? isRoleAllowed(currentUser) : false);
    };

    window.addEventListener('auth-state-change', syncAuthorization);
    return () => window.removeEventListener('auth-state-change', syncAuthorization);
  }, []);

  const isSuperAdmin = user?.role === 'supper_admin' || user?.role === 'super_admin';
  const isSchoolAdmin = user?.role === 'school_admin';
  const isAdminUser = isSuperAdmin && user?.userAccount === 'admin';
  const permissions = useMemo(() => user?.permissions || [], [user?.permissions]);

  const hasPerm = useMemo(() => (key: string) => {
    if (isAdminUser) return true;
    return permissions.includes(key);
  }, [isAdminUser, permissions]);
  const canGrantCertificates = hasPerm('manage_cert_grant');
  const canManageCertificateReviews = isSuperAdmin && canGrantCertificates;

  const menuItems = useMemo(() => {
    if (isSchoolAdmin) {
      return [
        getItem('学校信息', '/admin/school/profile', <BankOutlined />),
        getItem('学院组织', '/admin/school/organization', <ApartmentOutlined />),
        getItem('学生管理', '/admin/school/students', <UserOutlined />),
        getItem('队伍管理', '/admin/school/teams', <TeamOutlined />),
        getItem('报名管理', '/admin/school/signups', <SolutionOutlined />),
        getItem('证书查询', '/admin/school/certificates', <SafetyCertificateOutlined />),
        getItem('返回前台', '/', <HomeOutlined />),
      ];
    }

    const items: MenuItem[] = [
      getItem('仪表盘', '/admin/dashboard', <DashboardOutlined />),
    ];

    if (hasPerm('manage_sys')) {
      items.push(getItem('内容展示', 'content-display', <GlobalOutlined />, [
        getItem('首页背景轮播图', '/admin/content/showcase-background'),
        getItem('协会荣誉墙设置', '/admin/content/honors'),
        getItem('协会简介', '/admin/content/association'),
        getItem('基本规则', '/admin/content/rules'),
        getItem('协会成员', '/admin/content/members'),
      ]));
    }

    const systemItems: MenuItem[] = [];
    if (hasPerm('manage_sys')) {
      systemItems.push(
        getItem('是否开放注册', '/admin/system/register'),
        getItem('邮箱发送设置', '/admin/system/email'),
      );
    }
    if (hasPerm('manage_api')) systemItems.push(getItem('接口管理', '/admin/app-key'));
    if (hasPerm('manage_sys')) systemItems.push(getItem('对象存储服务设置', '/admin/system/storage'));
    if (isAdminUser) systemItems.push(getItem('实名认证与证书 AI 审核', '/admin/system/identity-review'));
    if (canManageQqBot(user)) systemItems.push(getItem('QQ 机器人管理', '/admin/qq-bot'));
    if (systemItems.length > 0) items.push(getItem('系统配置', 'system-config', <SettingOutlined />, systemItems));

    const contentItems: MenuItem[] = [];
    if (hasPerm('manage_notice')) contentItems.push(getItem('公告管理', '/admin/notice'));
    if (hasPerm('manage_training')) contentItems.push(getItem('培训管理', '/admin/training'));
    if (hasPerm('manage_category')) contentItems.push(getItem('赛事类别管理', '/admin/contest/category'));
    if (hasPerm('manage_contest')) contentItems.push(getItem('赛事列表', '/admin/contest'), getItem('外榜管理', '/admin/external-boards'));
    if (isSuperAdmin) contentItems.push(getItem('批量邮件', '/admin/bulk-email'));
    if (contentItems.length > 0) items.push(getItem('内容发布', 'content-publish', <TrophyOutlined />, contentItems));

    const userSubItems: MenuItem[] = [
      getItem('数据面板', '/admin/data-panel'),
    ];
    if (hasPerm('manage_user')) {
      userSubItems.push(getItem('实名审核', '/admin/auth-audit'));
      userSubItems.push(getItem('用户列表', '/admin/users'));
    }
    if (hasPerm('manage_oj')) userSubItems.push(getItem('OJ账号', '/admin/oj-accounts'));
    if (hasPerm('manage_permission')) {
      userSubItems.push(getItem('管理员管理', '/admin/roles'));
      userSubItems.push(getItem('权限管理', '/admin/permissions'));
    }
    items.push(getItem('用户管理', 'user-management', <TeamOutlined />, userSubItems));

    const certSubItems: MenuItem[] = [];
    if (canManageCertificateReviews) {
      certSubItems.push(getItem('证书审核', '/admin/certificate'), getItem('证书统计', '/admin/certificate-stats'));
    }
    if (canGrantCertificates) certSubItems.push(getItem('证书发放', '/admin/certificate-grant'));
    if (canManageCertificateReviews) certSubItems.push(getItem('荣誉权重', '/admin/certificate/weights'));
    if (certSubItems.length > 0) items.push(getItem('证书管理', 'certificate-management', <SafetyCertificateOutlined />, certSubItems));

    const orgItems: MenuItem[] = [];
    if (hasPerm('manage_org')) orgItems.push(getItem('架构管理', '/admin/org'));
    if (isSuperAdmin) orgItems.push(getItem('组织信息管理', '/admin/org/info'));
    if (hasPerm('manage_term')) orgItems.push(getItem('学期设置', '/admin/term'));
    if (orgItems.length > 0) items.push(getItem('组织管理', 'organization-management', <ApartmentOutlined />, orgItems));

    items.push(getItem('返回前台', '/', <HomeOutlined />));
    return items;
  }, [canGrantCertificates, canManageCertificateReviews, hasPerm, isAdminUser, isSchoolAdmin, isSuperAdmin, user]);

  const handleLogout = () => {
    // 必须同时注销服务端会话：只清 localStorage 会让 HttpSession 继续有效，
    // 换账号登录时可能仍带着上一个账号的身份和权限。
    void logout().finally(() => navigate('/'));
  };

  const checkPagePermission = (path: string) => {
    if (path === '/admin/qq-bot' || path.startsWith('/admin/qq-bot/')) return canManageQqBot(user);
    if (path === '/admin/system/identity-review' || path.startsWith('/admin/system/identity-review/')) return isAdminUser;
    if (path === '/admin/school/certificates' || path.startsWith('/admin/school/certificates/')) return isSchoolAdmin;
    if (isSchoolAdmin) {
      if (path === '/admin' || path === '/admin/') return true;
      return path.startsWith('/admin/school/');
    }
    if (isAdminUser) return true;
    if (path === '/admin' || path === '/admin/') return true;
    if (path.startsWith('/admin/dashboard') || path.startsWith('/admin/data-panel')) return true;
    if (path.startsWith('/admin/auth-audit')) return hasPerm('manage_user');
    if (path === '/admin/certificate-grant' || path.startsWith('/admin/certificate-grant/')) return canGrantCertificates;
    if (path === '/admin/certificate' || path.startsWith('/admin/certificate/') || path === '/admin/certificate-stats' || path.startsWith('/admin/certificate-stats/')) {
      return canManageCertificateReviews;
    }
    if (path.startsWith('/admin/intro') || path.startsWith('/admin/content/') || path.startsWith('/admin/system/')) return hasPerm('manage_sys');
    if (path.startsWith('/admin/notice')) return hasPerm('manage_notice');
    if (path.startsWith('/admin/training')) return hasPerm('manage_training');
    if (path === '/admin/external-boards' || path.startsWith('/admin/external-boards/')) return hasPerm('manage_contest');
    if (path.startsWith('/admin/contest') && !path.includes('/category')) return hasPerm('manage_contest');
    if (path.includes('/admin/contest/category')) return hasPerm('manage_category');
    if (path.startsWith('/admin/users')) return hasPerm('manage_user');
    if (path.startsWith('/admin/oj-accounts')) return hasPerm('manage_oj');
    if (path.startsWith('/admin/app-key')) return hasPerm('manage_api');
    if (path.startsWith('/admin/bulk-email')) return isSuperAdmin;
    if (path.startsWith('/admin/org/info')) return isSuperAdmin;
    if (path.startsWith('/admin/org')) return hasPerm('manage_org');
    if (path.startsWith('/admin/term')) return hasPerm('manage_term');
    if (path.startsWith('/admin/permissions')) return hasPerm('manage_permission');
    if (path.startsWith('/admin/roles')) return hasPerm('manage_permission');
    return false;
  };

  if (isAuthorized === null) return null;

  if (!isAuthorized) {
    return (
      <Result
        status="403"
        title="403 Forbidden"
        subTitle={`您没有权限访问管理后台，将在 ${countdown} 秒后返回首页。`}
        extra={<Button type="primary" onClick={() => navigate('/')}>立即返回</Button>}
      />
    );
  }

  if (!checkPagePermission(location.pathname)) {
    if (isSchoolAdmin && (location.pathname === '/admin' || location.pathname === '/admin/' || location.pathname.startsWith('/admin/dashboard'))) {
      return <Navigate to="/admin/school/students" replace />;
    }
    if (location.pathname === '/admin' || location.pathname === '/admin/') {
      return <Navigate to="/admin/dashboard" replace />;
    }
    return (
      <Result
        status="403"
        title="403 Forbidden"
        subTitle="对不起，您没有权限访问此页面。"
        extra={<Button type="primary" onClick={() => navigate('/admin/dashboard')}>返回仪表盘</Button>}
      />
    );
  }

  if (/^\/admin\/(?:contest\/boards|external-boards)\/[1-9]\d*\/(?:balloons|resolver-photos)$/.test(location.pathname)) {
    return <AdminToolWorkspace pathname={location.pathname}>{children}</AdminToolWorkspace>;
  }

  const breadcrumbNameMap: Record<string, string> = {
    '/admin': '首页',
    '/admin/dashboard': '仪表盘',
    '/admin/data-panel': '数据面板',
    '/admin/intro': '内容展示',
    '/admin/content': '内容展示',
    '/admin/content/showcase-background': '首页背景轮播图',
    '/admin/content/honors': '协会荣誉墙设置',
    '/admin/content/association': '协会简介',
    '/admin/content/rules': '基本规则',
    '/admin/content/members': '协会成员',
    '/admin/system': '系统配置',
    '/admin/system/register': '是否开放注册',
    '/admin/system/email': '邮箱发送设置',
    '/admin/system/storage': '对象存储服务设置',
    '/admin/system/identity-review': '实名认证与证书 AI 审核',
    '/admin/qq-bot': 'QQ 机器人管理',
    '/admin/notice': '公告管理',
    '/admin/training': '培训发布',
    '/admin/contest': '赛事列表',
    '/admin/external-boards': '外榜管理',
    '/admin/contest/category': '赛事类别',
    '/admin/certificate': '证书审核',
    '/admin/certificate/weights': '荣誉权重',
    '/admin/certificate-grant': '证书发放',
    '/admin/certificate-stats': '证书统计',
    '/admin/users': '用户列表',
    '/admin/oj-accounts': 'OJ账号管理',
    '/admin/auth-audit': '实名认证',
    '/admin/org': '学院管理',
    '/admin/org/info': '组织信息管理',
    '/admin/term': '学期设置',
    '/admin/app-key': '接口授权管理',
    '/admin/bulk-email': '批量邮件',
    '/admin/permissions': '权限管理',
    '/admin/roles': '管理员管理',
    '/admin/school': '学校报名管理',
    '/admin/school/profile': '学校信息',
    '/admin/school/organization': '学院组织',
    '/admin/school/students': '学生管理',
    '/admin/school/teams': '队伍管理',
    '/admin/school/signups': '报名管理',
    '/admin/school/certificates': '证书查询',
    '/': '返回前台',
  };
  const getSelectedKeys = () => {
    const pathname = location.pathname;
    if (pathname.startsWith('/admin/data-panel')) return ['/admin/data-panel'];
    if (pathname.startsWith('/admin/notice/')) return ['/admin/notice'];
    if (pathname.startsWith('/admin/training/')) return ['/admin/training'];
    if (pathname.startsWith('/admin/school/signups')) return ['/admin/school/signups'];
    if (pathname.startsWith('/admin/school/teams')) return ['/admin/school/teams'];
    if (pathname.startsWith('/admin/school/students')) return ['/admin/school/students'];
    if (pathname.startsWith('/admin/school/profile')) return ['/admin/school/profile'];
    if (pathname.startsWith('/admin/school/organization')) return ['/admin/school/organization'];
    if (pathname.startsWith('/admin/contest/category')) return ['/admin/contest/category'];
    if (pathname.startsWith('/admin/contest/')) return ['/admin/contest'];
    if (pathname.startsWith('/admin/external-boards/')) return ['/admin/external-boards'];
    if (pathname.startsWith('/admin/certificate-grant/')) return ['/admin/certificate-grant'];
    if (pathname.startsWith('/admin/content/showcase-background')) return ['/admin/content/showcase-background'];
    if (pathname.startsWith('/admin/content/honors')) return ['/admin/content/honors'];
    if (pathname.startsWith('/admin/content/association')) return ['/admin/content/association'];
    if (pathname.startsWith('/admin/content/rules')) return ['/admin/content/rules'];
    if (pathname.startsWith('/admin/content/members')) return ['/admin/content/members'];
    return [pathname];
  };

  const [selectedRoute] = getSelectedKeys();
  const logicalSection = (() => {
    if (selectedRoute.startsWith('/admin/content/')) return '内容展示';
    if (selectedRoute.startsWith('/admin/system/') || selectedRoute === '/admin/app-key' || selectedRoute === '/admin/qq-bot') return '系统配置';
    if (['/admin/notice', '/admin/training', '/admin/contest/category', '/admin/contest', '/admin/external-boards', '/admin/bulk-email'].includes(selectedRoute)) return '内容发布';
    if (['/admin/data-panel', '/admin/auth-audit', '/admin/users', '/admin/oj-accounts', '/admin/roles', '/admin/permissions'].includes(selectedRoute)) return '用户管理';
    if (selectedRoute.startsWith('/admin/certificate')) return '证书管理';
    if (['/admin/org', '/admin/org/info', '/admin/term'].includes(selectedRoute)) return '组织管理';
    return null;
  })();
  const actionLabel = location.pathname.includes('/edit/') ? '编辑'
    : location.pathname.endsWith('/publish') ? '发布'
    : location.pathname.includes('/signups/') ? '报名管理'
    : null;
  const selectedLabel = breadcrumbNameMap[selectedRoute] || selectedRoute.split('/').pop();
  const title = workspaceTitle(location.pathname)
    ?? (actionLabel ? `${selectedLabel} · ${actionLabel}` : selectedRoute === '/admin/dashboard' ? '工作台' : selectedLabel)
    ?? '管理后台';
  return (
    <AdminWorkspace
      pathname={location.pathname}
      mobile={isMobile}
      selectedRoute={selectedRoute}
      title={title}
      section={logicalSection ?? undefined}
      home={isSchoolAdmin ? '/admin/school/students' : '/admin/dashboard'}
      userId={user?.userId}
      name={user?.realName || user?.userName || '管理员'}
      avatarUrl={user?.avatarUrl}
      role={isSuperAdmin ? '超级管理员' : isSchoolAdmin ? '学校管理员' : '管理员'}
      menuItems={menuItems}
      onLogout={handleLogout}
    >{children}</AdminWorkspace>
  );
};

export default AdminLayoutClient;
