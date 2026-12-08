"use client";

import { usePathname } from 'next/navigation';
import AuthNav from './AuthNav';
import { publicScreen, usesPublicNavigation } from './publicRoutes';
import Link from 'next/link';
import { Button, Drawer, Dropdown } from 'antd';
import type { MenuProps } from 'antd';
import {
  BankOutlined, BarChartOutlined, BellOutlined, BookOutlined, CalendarOutlined, CheckCircleOutlined,
  DownOutlined, FileTextOutlined, FlagOutlined, FundOutlined, HomeOutlined, IdcardOutlined, LeftOutlined,
  MenuOutlined, ReadOutlined, SafetyCertificateOutlined, SearchOutlined, SettingOutlined, SolutionOutlined,
  SoundOutlined, TeamOutlined, TrophyOutlined, UserOutlined,
} from '@ant-design/icons';
import { useEffect, useState } from 'react';
import { readStoredUser } from '@/utils/auth';
import { drawerSideForTrigger } from '@/utils/drawerPlacement';

interface SiteHeaderProps {
  transparent?: boolean;
  onBrandClick?: () => void;
}

const SiteHeader = ({ transparent = false, onBrandClick }: SiteHeaderProps) => {
  const pathname = usePathname();
  const screen = publicScreen(pathname);
  const publicPage = usesPublicNavigation(pathname);
  const [isAdmin, setIsAdmin] = useState(false);
  const [isAuthenticated, setIsAuthenticated] = useState(false);
  const [profileUserId, setProfileUserId] = useState<number | null>(null);
  const [mobileOpen, setMobileOpen] = useState(false);
  const [menuSide, setMenuSide] = useState<'left' | 'right'>('right');

  useEffect(() => {
    const checkAdmin = () => {
      const u = readStoredUser();
      const allowedRoles = ['supper_admin', 'super_admin', 'stu_admin', 'department', 'school_admin'];
      setIsAuthenticated(!!u);
      const userId = Number(u?.userId);
      setProfileUserId(Number.isFinite(userId) && userId > 0 ? userId : null);
      setIsAdmin(!!(u && allowedRoles.includes(u.role || '')));
    };
    checkAdmin();
    window.addEventListener('storage', checkAdmin);
    window.addEventListener('auth-state-change', checkAdmin);
    return () => {
      window.removeEventListener('storage', checkAdmin);
      window.removeEventListener('auth-state-change', checkAdmin);
    };
  }, []);

  const handleBrandClick = (e: React.MouseEvent) => {
    if (onBrandClick) {
      e.preventDefault();
      onBrandClick();
    }
  };

  const getLinkStyle = (path: string): React.CSSProperties => {
    let isActive = false;
    if (path === '/') {
      isActive = pathname === '/';
    } else {
      isActive = pathname === path || pathname.startsWith(path + '/');
    }

    if (transparent) {
      return {
        color: isActive ? '#ffffff' : 'rgba(255, 255, 255, 0.72)',
        fontWeight: isActive ? 700 : 500
      };
    } else {
      return {
        color: isActive ? '#1677ff' : '#486174',
        fontWeight: isActive ? 700 : 500
      };
    }
  };

  const getParentLinkStyle = (isActive: boolean): React.CSSProperties => {
    if (transparent) {
      return {
        color: isActive ? '#ffffff' : 'rgba(255, 255, 255, 0.72)',
        fontWeight: isActive ? 700 : 500,
        display: 'inline-flex',
        alignItems: 'center',
        gap: '4px'
      };
    } else {
      return {
        color: isActive ? '#1677ff' : '#486174',
        fontWeight: isActive ? 700 : 500,
        display: 'inline-flex',
        alignItems: 'center',
        gap: '4px'
      };
    }
  };

  const noticeItems: MenuProps['items'] = [
    {
      key: 'notice',
      label: <Link href="/notice" style={{ display: 'block', padding: '4px 8px' }}>通知</Link>,
    },
    {
      key: 'news',
      label: <Link href="/news" style={{ display: 'block', padding: '4px 8px' }}>新闻</Link>,
    },
    {
      key: 'publicity',
      label: <Link href="/publicity" style={{ display: 'block', padding: '4px 8px' }}>公示</Link>,
    },
  ];

  const contestItems: MenuProps['items'] = [
    {
      key: 'intro',
      label: <Link href="/contest/intro" style={{ display: 'block', padding: '4px 8px' }}>比赛介绍</Link>,
    },
    {
      key: 'rule',
      label: <Link href="/contest/rule" style={{ display: 'block', padding: '4px 8px' }}>比赛规则</Link>,
    },
    {
      key: 'signup',
      label: <Link href="/contest/signup" style={{ display: 'block', padding: '4px 8px' }}>比赛报名</Link>,
    },
    {
      key: 'board',
      label: <Link href="/contest/board" style={{ display: 'block', padding: '4px 8px' }}>比赛榜单</Link>,
    },
  ];

  const isNoticeActive = pathname.startsWith('/notice') || pathname.startsWith('/news') || pathname.startsWith('/publicity');
  const isContestActive = pathname.startsWith('/contest');

  const GroupTrigger = publicPage ? 'button' : 'span';
  const currentLink = (href: string) => publicPage && (pathname === href || (href !== '/' && pathname.startsWith(href + '/'))) ? 'page' as const : undefined;
  const closeMobile = () => setMobileOpen(false);

  const mobileLinks = [
    { href: '/', label: '首页' },
    ...(isAuthenticated && profileUserId
      ? [{ href: `/profile/${profileUserId}`, label: '个人主页' }]
      : []),
    { href: '/intro', label: '简介' },
    { href: '/member', label: '成员' },
    { href: '/notice', label: '通知' },
    { href: '/news', label: '新闻' },
    { href: '/publicity', label: '公示' },
    { href: '/contest/intro', label: '比赛介绍' },
    { href: '/contest/rule', label: '比赛规则' },
    { href: '/contest/signup', label: '比赛报名' },
    { href: '/contest/board', label: '比赛榜单' },
    { href: '/training', label: '培训' },
    { href: '/certificate', label: '证书' },
    { href: '/honor', label: '荣誉墙' },
    { href: '/tracker', label: 'CP Tracker' },
    { href: '/rank', label: '排名' },
    ...(isAdmin ? [{ href: '/admin', label: '控制面板' }] : []),
  ];

  const phoneSections = [
    { label: '赛事与学习', links: [
      { href: '/', label: '首页', Icon: HomeOutlined },
      { href: '/contest/board', label: '外榜', Icon: FundOutlined },
      { href: '/contest/signup', label: '比赛报名', Icon: CalendarOutlined },
      { href: '/training', label: '日常培训', Icon: BookOutlined },
      { href: '/rank', label: '积分排名', Icon: BarChartOutlined },
      { href: '/tracker', label: 'CP Tracker', Icon: SolutionOutlined },
    ] },
    { label: '资讯', links: [
      { href: '/news', label: '新闻', Icon: ReadOutlined },
      { href: '/notice', label: '通知', Icon: BellOutlined },
      { href: '/publicity', label: '公示', Icon: SoundOutlined },
      { href: '/search', label: '全站搜索', Icon: SearchOutlined },
    ] },
    { label: '账户', links: [
      isAuthenticated && profileUserId
        ? { href: `/profile/${profileUserId}`, label: '个人主页', Icon: UserOutlined }
        : { href: '/login', label: '登录', Icon: UserOutlined },
      { href: '/certificate', label: '证书中心', Icon: IdcardOutlined },
      { href: '/certificate/verify', label: '证书核验', Icon: SafetyCertificateOutlined },
      ...(!isAuthenticated ? [
        { href: '/register', label: '注册账号', Icon: IdcardOutlined },
        { href: '/activation', label: '账号激活', Icon: CheckCircleOutlined },
      ] : []),
      ...(isAdmin ? [{ href: '/admin', label: '管理后台', Icon: SettingOutlined }] : []),
    ] },
    { label: '协会', links: [
      { href: '/intro', label: '协会简介', Icon: BankOutlined },
      { href: '/member', label: '协会成员', Icon: TeamOutlined },
      { href: '/honor', label: '荣誉墙', Icon: TrophyOutlined },
      { href: '/contest/intro', label: '比赛介绍', Icon: FlagOutlined },
      { href: '/contest/rule', label: '比赛规则', Icon: FileTextOutlined },
    ] },
  ];
  const phoneLinkActive = (href: string) => currentLink(href)
    && !(href === '/certificate' && pathname.startsWith('/certificate/verify'));

  return (
    <header className={`site-header auth-page-header ${transparent ? 'transparent-header' : ''}`}>
      {publicPage && pathname !== '/' && <div className="public-top-title">
        <Link href={screen.parent} aria-label="返回上一级"><LeftOutlined /></Link><span>{screen.title}</span>
      </div>}
      <Link href="/" className="site-brand" onClick={handleBrandClick}>
        <img src="/paa-logo.svg" alt="PAA" onError={(event) => { event.currentTarget.style.display = 'none'; }} />
      </Link>
      <div className="site-header-right">
        <nav className="site-nav-links">
          <Link href="/" aria-current={currentLink('/')} style={getLinkStyle('/')}>首页</Link>
          <Link href="/intro" aria-current={currentLink('/intro')} style={getLinkStyle('/intro')}>简介</Link>
          <Link href="/member" aria-current={currentLink('/member')} style={getLinkStyle('/member')}>成员</Link>
          
          <Dropdown menu={{ items: noticeItems }} trigger={publicPage ? ['hover', 'click'] : ['hover']}>
            <GroupTrigger type={publicPage ? 'button' : undefined} aria-haspopup={publicPage ? 'menu' : undefined} data-current={publicPage && isNoticeActive || undefined} className="site-nav-dropdown-trigger" style={getParentLinkStyle(isNoticeActive)}>
              公告 <DownOutlined style={{ fontSize: '10px' }} />
            </GroupTrigger>
          </Dropdown>

          <Dropdown menu={{ items: contestItems }} trigger={publicPage ? ['hover', 'click'] : ['hover']}>
            <GroupTrigger type={publicPage ? 'button' : undefined} aria-haspopup={publicPage ? 'menu' : undefined} data-current={publicPage && isContestActive || undefined} className="site-nav-dropdown-trigger" style={getParentLinkStyle(isContestActive)}>
              赛事 <DownOutlined style={{ fontSize: '10px' }} />
            </GroupTrigger>
          </Dropdown>

          <Link href="/training" aria-current={currentLink('/training')} style={getLinkStyle('/training')}>培训</Link>
          <Link href="/certificate" aria-current={currentLink('/certificate')} style={getLinkStyle('/certificate')}>证书</Link>
          <Link href="/honor" aria-current={currentLink('/honor')} style={getLinkStyle('/honor')}>荣誉墙</Link>
          <Link href="/tracker" aria-current={currentLink('/tracker')} style={getLinkStyle('/tracker')}>CP Tracker</Link>
          <Link href="/rank" aria-current={currentLink('/rank')} style={getLinkStyle('/rank')}>排名</Link>
          {isAdmin && <Link href="/admin" aria-current={currentLink('/admin')} style={getLinkStyle('/admin')}>控制面板</Link>}
        </nav>
        <AuthNav />
        <Button
          className="site-mobile-menu-button header-icon-button"
          type="text"
          icon={<MenuOutlined />}
          aria-label="打开导航"
          aria-haspopup={publicPage ? 'dialog' : undefined}
          aria-expanded={publicPage ? mobileOpen : undefined}
          onClick={event => {
            if (publicPage) setMenuSide(drawerSideForTrigger(event.currentTarget));
            setMobileOpen(true);
          }}
        />
      </div>
      <Drawer
        className="site-mobile-drawer"
        rootClassName={publicPage ? 'association-navigation-drawer' : undefined}
        title={<img src="/paa-logo.svg" alt="PAA" style={{ display: 'block', width: 180, maxWidth: '100%', height: 'auto' }} />}
        placement={publicPage ? menuSide : 'right'}
        size="min(86vw, 320px)"
        open={mobileOpen}
        onClose={closeMobile}
      >
        {publicPage ? <nav className="association-navigation" aria-label="手机主导航">
          {phoneSections.map(group => <section key={group.label} aria-label={group.label}>
            <h3>{group.label}</h3>
            {group.links.map(({ href, label, Icon }) => (
              <Link key={href} href={href} aria-current={phoneLinkActive(href) ? 'page' : undefined} onClick={closeMobile}>
                <Icon aria-hidden="true" />{label}
              </Link>
            ))}
          </section>)}
        </nav> : <nav className="site-mobile-nav">
          {mobileLinks.map((item) => (
            <Link key={item.href} href={item.href} onClick={closeMobile} className={pathname === item.href || (item.href !== '/' && pathname.startsWith(item.href)) ? 'is-active' : ''}>
              {item.label}
            </Link>
          ))}
        </nav>}
        {!publicPage && !isAuthenticated && (
          <div className="site-mobile-account-actions">
            <Link href="/login" onClick={closeMobile}>登录</Link>
            <Link href="/register" onClick={closeMobile}>注册账号</Link>
          </div>
        )}
      </Drawer>
    </header>
  );
};

export default SiteHeader;
