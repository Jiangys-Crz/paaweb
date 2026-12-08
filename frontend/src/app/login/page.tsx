"use client";

import { Button, Card, Divider, Form, Input, Radio, Space, Typography, message } from 'antd';
import { LoginOutlined, MailOutlined, SafetyCertificateOutlined, UserAddOutlined, UserOutlined, LockOutlined } from '@ant-design/icons';
import axios from 'axios';
import { md5 } from 'js-md5';
import { useEffect, useState } from 'react';
import { useRouter } from 'next/navigation';
import SiteHeader from '../components/SiteHeader';
import HumanVerification, { type PendingHumanVerification } from '../components/HumanVerification';
import { persistAuth, type StoredUserInfo } from '@/utils/auth';
import { passkeyError, signInWithPasskey } from '@/utils/passkeys';

const { Title, Text, Paragraph } = Typography;

type LoginType = 'password' | 'email' | 'passkey';

const LoginPage = () => {
  const router = useRouter();
  const [form] = Form.useForm();
  const [loading, setLoading] = useState(false);
  const [countdown, setCountdown] = useState(0);
  const [loginType, setLoginType] = useState<LoginType>('password');
  const [allowRegister, setAllowRegister] = useState(true);
  const [pendingVerification, setPendingVerification] = useState<PendingHumanVerification | null>(null);

  useEffect(() => {
    document.title = "登录";
    axios.get('/api/user/register/config').then((res) => {
      if (res.data.code === 200) setAllowRegister(res.data.data);
    });
  }, []);

  useEffect(() => {
    if (countdown <= 0) return;
    const timer = window.setTimeout(() => setCountdown((value) => value - 1), 1000);
    return () => window.clearTimeout(timer);
  }, [countdown]);

  function finishLogin(user: StoredUserInfo) {
    persistAuth(user);
    message.success('登录成功');
    const returnTo = new URLSearchParams(window.location.search).get('returnTo');
    const destination = returnTo && /^\/(?:contest\/signup|training)\/[0-9]+#signup-actions$/.test(returnTo) ? returnTo : '/';
    router.push(user.accountStatus === 'pending_activation' ? '/activation' : destination);
  }

  const handleLoginClick = async () => {
    if (loading) return;
    if (loginType === 'passkey') {
      setLoading(true);
      try { finishLogin(await signInWithPasskey()); }
      catch (problem) { message.error(passkeyError(problem)); }
      finally { setLoading(false); }
      return;
    }
    try {
      const fields = loginType === 'password' ? ['username', 'password'] : ['email', 'code'];
      const values = await form.validateFields(fields);
      await submitLogin(loginType, values);
    } catch {
      message.warning('请检查输入项是否完整');
    }
  };

  const handleSendCodeClick = async () => {
    try {
      const { email } = await form.validateFields(['email']);
      setPendingVerification({
        action: 'send-login-code', email: email.trim().toLowerCase(), type: 'login',
        onSent: () => {
          message.success('验证码已发送');
          setCountdown(60);
        },
      });
    } catch {
      message.warning('请输入有效邮箱');
    }
  };

  const submitLogin = async (type: LoginType, values: Record<string, string>) => {
    setLoading(true);
    try {
      const res = type === 'password'
        ? await axios.post('/api/user/login', {
          userName: values.username.includes('@') ? values.username.toLowerCase() : values.username,
          password: md5(values.password)
        })
        : await axios.post('/api/user/login-by-code', {
          userName: values.email.toLowerCase(),
          password: values.code
        });

      if (res.data.code === 200) {
        finishLogin(res.data.data);
      } else {
        message.error(res.data.msg || '登录失败');
      }
    } catch {
      message.error('请求服务器失败');
    } finally {
      setLoading(false);
    }
  };

  return (
    <main className="auth-page-shell auth-neu auth-neu--login">
      <SiteHeader />
      <HumanVerification pending={pendingVerification} onClose={() => setPendingVerification(null)} />

      <section className="auth-hero-grid">
        <div className="auth-copy-panel">
          <Title level={1} className="auth-page-title">欢迎回来</Title>
          <Paragraph>
            继续查看协会要闻、培训安排、赛事报名与个人算法成长轨迹。
          </Paragraph>
        </div>

        <Card className="auth-card">
          <div className="auth-card-heading">
            <Title level={2}>登录账号</Title>
            <Text>选择适合你的登录方式</Text>
          </div>

          <Radio.Group
            className="login-methods"
            name="login-method"
            aria-label="登录方式"
            value={loginType}
            onChange={event => setLoginType(event.target.value as LoginType)}
            optionType="button"
            options={[
              { value: 'password', label: '账号密码' },
              { value: 'email', label: '邮箱验证码' },
              { value: 'passkey', label: '通行密钥' }
            ]}
          />

          <Form form={form} size="large" layout="vertical">
            <div key={loginType} className="auth-neu-form-transition">
              {loginType === 'passkey' ? (
                <Paragraph>使用已绑定的设备或安全密钥验证身份。</Paragraph>
              ) : loginType === 'password' ? (
              <>
                <Form.Item name="username" label="账号" rules={[{ required: true, message: '请输入账号' }]}>
                  <Input prefix={<UserOutlined />} placeholder="账号 / 邮箱" onPressEnter={handleLoginClick} />
                </Form.Item>
                <Form.Item name="password" label="密码" rules={[{ required: true, message: '请输入密码' }]}>
                  <Input.Password prefix={<LockOutlined />} placeholder="请输入密码" onPressEnter={handleLoginClick} />
                </Form.Item>
              </>
            ) : (
              <>
                <Form.Item name="email" label="邮箱" rules={[{ required: true, type: 'email', message: '请输入有效邮箱' }]}>
                  <Input prefix={<MailOutlined />} placeholder="请输入注册邮箱" onPressEnter={handleLoginClick} />
                </Form.Item>
                  <Form.Item required label="验证码" htmlFor="code">
                  <div className="auth-neu-code-row">
                    <Form.Item name="code" noStyle rules={[{ required: true, message: '请输入验证码' }]}>
                      <Input inputMode="numeric" prefix={<SafetyCertificateOutlined />} placeholder="6位验证码" onPressEnter={handleLoginClick} />
                    </Form.Item>
                    <Button className="auth-inline-button" onClick={handleSendCodeClick} disabled={Boolean(pendingVerification) || countdown > 0}>
                      {countdown > 0 ? `${countdown}s` : '获取验证码'}
                    </Button>
                  </div>
                </Form.Item>
              </>
              )}
            </div>

            <Button type="primary" className="auth-submit" block loading={loading} icon={<LoginOutlined />} onClick={handleLoginClick}>
              {loginType === 'passkey' ? '使用通行密钥登录' : loginType === 'password' ? '登录' : '验证并登录'}
            </Button>

            {allowRegister && (
              <div className="auth-switch-line">
                <Space split={<Divider type="vertical" />}>
                  <Text type="secondary">还没有账号？</Text>
                  <Button type="link" icon={<UserAddOutlined />} onClick={() => router.push('/register')}>立即注册</Button>
                </Space>
              </div>
            )}

            <div className="auth-switch-line auth-activate-line">
              <Button type="link" size="small" icon={<SafetyCertificateOutlined />} onClick={() => router.push('/activation')}>
                已有账号，请激活
              </Button>
            </div>
          </Form>
        </Card>
      </section>
    </main>
  );
};

export default LoginPage;
