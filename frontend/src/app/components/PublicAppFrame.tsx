"use client";

import { useState, type ReactNode } from 'react';
import { usePathname } from 'next/navigation';
import { ConfigProvider } from 'antd';
import { DownOutlined } from '@ant-design/icons';
import { publicScreen, usesPublicNavigation } from './publicRoutes';
import { associationTheme } from './associationTheme';

export default function PublicAppFrame({ children, footer }: { children: ReactNode; footer: ReactNode }) {
  const path = usePathname();
  const [showFooter, setShowFooter] = useState(false);
  if (/^\/board\/[^/]+\/balloons\/?$/.test(path)) {
    return <ConfigProvider theme={associationTheme}><div className="app-content-layer public-balloon-workspace">{children}{footer}</div></ConfigProvider>;
  }
  if (!usesPublicNavigation(path)) return <div className="app-content-layer">{children}{footer}</div>;
  const navigation = <>
    <button type="button" className="public-footer-toggle" aria-expanded={showFooter} aria-controls="public-footer" onClick={() => setShowFooter(!showFooter)}>
      协会联系方式与友情链接 <DownOutlined aria-hidden="true" rotate={showFooter ? 180 : 0} />
    </button>
    <div id="public-footer" className={showFooter ? 'public-footer-expanded' : undefined}>{footer}</div>
  </>;
  return (
    <ConfigProvider theme={associationTheme}>
      {path === '/' ? <div className="app-content-layer public-home-frame">
        {children}
        <div className="site-public-app public-home-tail">{navigation}</div>
      </div> : <div className="app-content-layer site-public-app" data-area={publicScreen(path).section}>
        {children}
        {navigation}
      </div>}
    </ConfigProvider>
  );
}
