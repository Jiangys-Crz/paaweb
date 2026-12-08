'use client';

import { Button, Popconfirm, Tag } from 'antd';
import type { ReactNode } from 'react';

interface SignupProps {
  period: ReactNode;
  status: string;
  started: boolean;
  ended: boolean;
  full: boolean;
  loggedIn: boolean;
  loading?: boolean;
  onSignup: () => void;
  onLogin: () => void;
  onCancel: () => void;
}

export default function ActivitySignupAction({ period, status, started, ended, full, loggedIn, loading, onSignup, onLogin, onCancel }: SignupProps) {
  const signed = status === 'approved' || status === 'pending';
  const unavailable = ended ? '报名已结束' : !started ? '报名未开始' : full ? '名额已满' : '';
  return (
    <div className="activity-registration-line" id="signup-actions">
      <div className="activity-registration-state">
        {period}
        {signed && <Tag color={status === 'approved' ? 'green' : 'gold'}>{status === 'approved' ? '已报名' : '报名审核中'}</Tag>}
        {status === 'rejected' && <span>上次报名已被拒绝{!unavailable && '，可重新提交'}</span>}
      </div>
      {signed ? (ended ? <Button disabled>报名已结束</Button> :
        <Popconfirm title="确定取消报名？" onConfirm={onCancel}>
          <Button danger loading={loading}>取消报名</Button>
        </Popconfirm>) :
        <Button type="primary" className="bits-primary-button" loading={loading} disabled={!!unavailable} onClick={loggedIn ? onSignup : onLogin}>
          {unavailable || (loggedIn ? '立即报名' : '登录后报名')}
        </Button>}
    </div>
  );
}
