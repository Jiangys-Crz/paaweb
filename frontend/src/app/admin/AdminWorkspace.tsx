"use client";

import RatedName from '@/app/components/RatedName';
import { createContext, isValidElement, useContext, useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react';
import Link from 'next/link';
import Image from 'next/image';
import { MenuOutlined, ArrowLeftOutlined, ArrowRightOutlined, DashboardOutlined, DownOutlined, EllipsisOutlined, HomeOutlined, LogoutOutlined, SearchOutlined, UserOutlined } from '@ant-design/icons';
import { Avatar, ConfigProvider, Drawer, Dropdown, Empty, Input, type MenuProps } from 'antd';
import { drawerSideForTrigger } from '@/utils/drawerPlacement';
import { useMarkdownCropScreen } from './useMarkdownCropScreen';
import { associationTheme } from '@/app/components/associationTheme';
import './admin-workspace.css';

type MenuEntry = NonNullable<NonNullable<MenuProps['items']>[number]>;
interface Entry {
  key: string;
  label: ReactNode;
  icon?: ReactNode;
  children?: Entry[];
}
interface WorkspaceProps {
  children: ReactNode;
  pathname: string;
  mobile: boolean;
  selectedRoute: string;
  title: string;
  section?: string;
  home: string;
  name: string;
  userId?: number;
  avatarUrl?: string;
  role: string;
  menuItems: readonly (MenuEntry | null)[];
  onLogout: () => void;
}

function menuEntries(items: readonly (MenuEntry | null)[]): Entry[] {
  return items.flatMap(item => {
    if (!item || !('key' in item) || item.key == null || !('label' in item)) return [];
    const children = 'children' in item && Array.isArray(item.children) ? menuEntries(item.children) : undefined;
    return [{
      key: String(item.key),
      label: isValidElement<{ children?: ReactNode }>(item.label) ? item.label.props.children : item.label,
      icon: 'icon' in item ? item.icon : undefined,
      children,
    }];
  });
}

const AdminRoutes = createContext<ReadonlySet<string>>(new Set());
const adminModal = { classNames: { wrapper: 'cwnu-admin-modal-wrap' } };

function useRouteArrival(pathname: string) {
  const content = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const panel = content.current;
    const motion = window.matchMedia('(prefers-reduced-motion: reduce)');
    if (!panel?.animate || motion.matches) return;

    const animation = panel.animate([{ opacity: 0.92 }, { opacity: 1 }], {
      duration: 220,
      easing: 'cubic-bezier(.2,.72,.26,1)',
    });
    const cancel = () => animation.cancel();
    motion.addEventListener('change', cancel);
    return () => {
      motion.removeEventListener('change', cancel);
      cancel();
    };
  }, [pathname]);

  return content;
}

export function AdminToolWorkspace({ pathname, children }: { pathname: string; children: ReactNode }) {
  const content = useRouteArrival(pathname);
  return (
    <ConfigProvider theme={associationTheme} modal={adminModal}>
      <div className="cwnu-admin-tool" ref={content}>{children}</div>
    </ConfigProvider>
  );
}

export function useAdminRoutes() {
  return useContext(AdminRoutes);
}

export function AdminWorkspace({ children, pathname, mobile, selectedRoute, title, section, home, name, userId, avatarUrl, role, menuItems, onLogout }: WorkspaceProps) {
  useMarkdownCropScreen();
  const [directoryOpen, setDirectoryOpen] = useState(false);
  const [sheetSide, setSheetSide] = useState<'left' | 'right'>('left');
  const [query, setQuery] = useState('');
  const [sidebarSections, setSidebarSections] = useState<Set<string>>(() => new Set());
  const [directorySections, setDirectorySections] = useState<Set<string>>(() => new Set());
  const sidebarTitle = useId();
  const content = useRouteArrival(pathname);
  const entries = useMemo(() => menuEntries(menuItems), [menuItems]);
  const routes = useMemo(() => new Set(entries.flatMap(entry => entry.children?.map(child => child.key) ?? [entry.key])), [entries]);
  const pageBack = pathname !== selectedRoute ? selectedRoute : selectedRoute !== home ? home : null;
  const toggleSection = (key: string, directory: boolean) => {
    const setSections = directory ? setDirectorySections : setSidebarSections;
    setSections(current => {
      const next = new Set(current);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  };
  const openDirectory = (trigger: HTMLButtonElement) => {
    setQuery('');
    setDirectorySections(new Set());
    setSheetSide(drawerSideForTrigger(trigger));
    setDirectoryOpen(true);
  };
  const search = query.trim().toLowerCase();
  const matchesText = (value: ReactNode) => typeof value === 'string' && value.toLowerCase().includes(search);
  const functionEntries = entries.flatMap(entry => {
    if (matchesText(entry.label)) return [entry];
    const matched = entry.children?.filter(child => matchesText(child.label));
    return matched?.length ? [{ ...entry, children: matched }] : [];
  });
  const displayLink = (entry: Entry, directory: boolean) => (
    <Link key={entry.key} href={entry.key} onClick={directory ? () => setDirectoryOpen(false) : undefined}
      aria-current={entry.key === selectedRoute ? 'page' : undefined} className="cwnu-admin-nav-link">
      {entry.icon && <span aria-hidden>{entry.icon}</span>}<span>{entry.label}</span>{directory && <ArrowRightOutlined aria-hidden />}
    </Link>
  );
  const accountMenu = (
    <Dropdown trigger={['click']} placement="topLeft" autoFocus
      menu={{ items: [
        { key: 'home', icon: <HomeOutlined />, label: <Link href="/">返回前台首页</Link> },
        { key: 'logout', danger: true, icon: <LogoutOutlined />, label: '退出登录', onClick: onLogout },
      ] }}>
      <button className="cwnu-admin-profile" type="button" aria-haspopup="menu" aria-label={`${name}，账号与退出`}>
        <Avatar className="cwnu-admin-avatar" icon={<UserOutlined aria-hidden />} src={avatarUrl} size={36} />
        <span className="cwnu-admin-profile-text"><strong><RatedName userId={userId} name={name} /></strong><small>{role}</small></span>
        <EllipsisOutlined className="cwnu-admin-profile-more" aria-hidden />
      </button>
    </Dropdown>
  );
  const renderGroup = (entry: Entry, directory: boolean) => {
    if (!entry.children?.length) return displayLink(entry, directory);
    const searching = directory && search.length > 0;
    const expanded = searching || (directory ? directorySections : sidebarSections).has(entry.key);
    const groupId = `${sidebarTitle}-${directory ? 'directory' : 'sidebar'}-${entry.key}`;
    return (
      <div key={entry.key} className="cwnu-admin-nav-group">
        {searching
          ? <h3><span aria-hidden>{entry.icon}</span>{entry.label}</h3>
          : <button type="button" aria-expanded={expanded} aria-controls={groupId} onClick={() => toggleSection(entry.key, directory)}><span aria-hidden>{entry.icon}</span>{entry.label}<DownOutlined className="cwnu-admin-nav-chevron" aria-hidden /></button>}
        <div id={groupId} className="cwnu-admin-nav-children" inert={!expanded}>
          <div>{entry.children.map(child => displayLink(child, directory))}</div>
        </div>
      </div>
    );
  };
  return (
    <ConfigProvider theme={associationTheme} modal={adminModal}>
      <div className="cwnu-admin">
        <aside className="cwnu-admin-sidebar">
          <Link className="cwnu-admin-brand" href={home}>
            <Image className="cwnu-admin-brand-mark" src="/paa-mark.svg" alt="" width={36} height={36} />
            <strong id={sidebarTitle}>协会管理后台</strong>
          </Link>
          <button className="cwnu-admin-search" type="button" aria-haspopup="dialog" aria-expanded={directoryOpen} onClick={event => openDirectory(event.currentTarget)}><SearchOutlined aria-hidden /> 查找功能</button>
          <nav className="cwnu-admin-sidebar-nav" aria-labelledby={sidebarTitle}>{entries.map(entry => renderGroup(entry, false))}</nav>
          {!mobile && accountMenu}
        </aside>
        <div className="cwnu-admin-workspace">
          <header className="cwnu-admin-topbar">
            <div className="cwnu-admin-topbar-leading">
              <button className="cwnu-admin-mobile-menu" type="button" aria-label="功能" aria-haspopup="dialog" aria-expanded={directoryOpen} onClick={event => openDirectory(event.currentTarget)}>
                <MenuOutlined aria-hidden />
              </button>
              {pageBack && <Link className="cwnu-admin-back" href={pageBack} aria-label="返回上一级"><ArrowLeftOutlined /></Link>}
              <div className="cwnu-admin-location">
                {section && <span>{section}</span>}
                <h1>{title}</h1>
              </div>
            </div>
          </header>
          <main className="cwnu-admin-content">
            <AdminRoutes.Provider value={routes}>
              <div className="cwnu-admin-panel" ref={content}>{children}</div>
            </AdminRoutes.Provider>
          </main>
          <Drawer
            title="全部功能"
            open={directoryOpen}
            onClose={() => setDirectoryOpen(false)}
            rootClassName="cwnu-admin-sheet cwnu-admin-functions-sheet"
            footer={mobile ? accountMenu : undefined}
            placement={sheetSide}
            size={mobile ? 'min(320px, calc(100vw - 40px))' : 392}
          >
            {mobile && <Link className="cwnu-admin-drawer-home" href={home} onClick={() => setDirectoryOpen(false)}>
              <DashboardOutlined aria-hidden /><span>工作台</span>
            </Link>}
            <Input aria-label="按名称查找功能" prefix={<SearchOutlined />} value={query} onChange={event => setQuery(event.target.value)} allowClear placeholder="按名称查找功能" />
            <nav className="cwnu-admin-directory" aria-label="可用功能">
              {functionEntries.length ? functionEntries.map(entry => renderGroup(entry, true)) : <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="没有匹配的功能" />}
            </nav>
          </Drawer>
        </div>
      </div>
    </ConfigProvider>
  );
}
