"use client";

import QqAvatarFields from '../components/QqAvatarFields';
import { Alert, Button, Card, Col, ConfigProvider, Divider, Form, Input, Radio, Result, Row, Select, Steps, Typography, Upload, message } from 'antd';
import { IdcardOutlined, LockOutlined, MailOutlined, MobileOutlined, SafetyCertificateOutlined, SolutionOutlined, UploadOutlined, UserOutlined } from '@ant-design/icons';
import axios from 'axios';
import ImgCrop from 'antd-img-crop';
import { md5 } from 'js-md5';
import { useEffect, useRef, useState } from 'react';
import { useRouter } from 'next/navigation';
import SiteHeader from '../components/SiteHeader';
import { describeValidationFailure } from './validationFeedback';
import { describeRequestError } from '../../utils/errorMessage';
import HumanVerification, { type PendingHumanVerification } from '../components/HumanVerification';
import { IDENTITY_PROOF_AI_NOTICE, IDENTITY_PROOF_GUIDANCE, useIdentityReview } from '@/hooks/useIdentityReview';
import { refreshAuth } from '@/utils/auth';

const { Title, Paragraph, Text } = Typography;

interface OptionRecord {
  universityId?: number;
  universityName?: string;
  schoolId?: number;
  schoolName?: string;
  majorId?: number;
  majorName?: string;
}

type RegisterValues = Record<string, string | number | undefined>;

// 注册表单里需要忽略前后空格的文本字段（密码走 md5，不在此列）
const TEXT_FIELDS = ['userAccount', 'userName', 'email', 'phone', 'qqNumber', 'realName', 'numberId', 'className', 'gradeYear', 'verifyCode'];

// 规则里没写 message 时（如 { required: true }）的兜底文案，保证提示里带字段名
const VALIDATE_MESSAGES = {
  required: '${label}不能为空',
  whitespace: '${label}不能只填空格',
  types: {
    email: '${label}格式不正确',
    number: '${label}必须是数字',
  },
  string: {
    len: '${label}长度必须为${len}个字符',
    min: '${label}至少${min}个字符',
    max: '${label}最多${max}个字符',
    range: '${label}长度需在${min}-${max}个字符之间',
  },
  pattern: { mismatch: '${label}格式不正确' },
};

const RegisterPage = () => {
  const router = useRouter();
  const [form] = Form.useForm();
  const [current, setCurrent] = useState(0);
  const [loading, setLoading] = useState(false);
  const [countdown, setCountdown] = useState(0);
  const [formData, setFormData] = useState<RegisterValues>({});
  const [draftAvatar, setDraftAvatar] = useState<File>();
  const [draftAvatarUrl, setDraftAvatarUrl] = useState('');
  const [avatarRetry, setAvatarRetry] = useState(false);
  const [avatarSaving, setAvatarSaving] = useState(false);
  const avatarUploadId = useRef<number | undefined>(undefined);
  const bindingAvatar = useRef(false);
  const avatarSource = Form.useWatch('avatarSource', form) || 'upload';
  useEffect(() => {
    if (!draftAvatar) { setDraftAvatarUrl(''); return; }
    const preview = URL.createObjectURL(draftAvatar);
    setDraftAvatarUrl(preview);
    return () => URL.revokeObjectURL(preview);
  }, [draftAvatar]);
  const [registeredUserId, setRegisteredUserId] = useState<number | null>(null);
  const [authLoading, setAuthLoading] = useState(false);
  const [universities, setUniversities] = useState<OptionRecord[]>([]);
  const [schools, setSchools] = useState<OptionRecord[]>([]);
  const [majors, setMajors] = useState<OptionRecord[]>([]);
  const [pendingVerification, setPendingVerification] = useState<PendingHumanVerification | null>(null);
  const [identityType, setIdentityType] = useState('');
  const { review, markSubmitted } = useIdentityReview(current === 2 && registeredUserId !== null);
  const canUploadProof = review?.status !== 'approved' && review?.status !== 'pending';

  useEffect(() => {
    document.title = "注册";
    axios.get('/api/user/register/config').then((res) => {
      if (res.data.code === 200 && res.data.data === false) {
        message.error('系统已关闭注册功能');
        router.push('/login');
      }
    });
    axios.get('/api/common/universities').then((res) => {
      if (res.data.code === 200) setUniversities(res.data.data || []);
    });
  }, [router]);

  useEffect(() => {
    if (countdown <= 0) return;
    const timer = window.setTimeout(() => setCountdown((value) => value - 1), 1000);
    return () => window.clearTimeout(timer);
  }, [countdown]);

  const handleUniChange = (value: number) => {
    setSchools([]);
    setMajors([]);
    form.setFieldsValue({ schoolId: null, majorId: null });
    axios.get(`/api/common/schools/${value}`).then((res) => {
      if (res.data.code === 200) setSchools(res.data.data || []);
    });
  };

  const handleSchoolChange = (value: number) => {
    setMajors([]);
    form.setFieldsValue({ majorId: null });
    axios.get(`/api/common/majors/${value}`).then((res) => {
      if (res.data.code === 200) setMajors(res.data.data || []);
    });
  };

  const handleSendCodeClick = async () => {
    try {
      const { email } = await form.validateFields(['email']);
      setPendingVerification({
        action: 'send-register-code', email: String(email).trim().toLowerCase(), type: 'register',
        onSent: () => {
          message.success('验证码已发送');
          setCountdown(60);
        },
      });
    } catch {
      message.error('请先输入有效的邮箱地址');
    }
  };

  // 校验/提交前先去掉文本字段的前后空格，避免“ 2024 ”这类输入被判成格式错误或原样入库
  const trimTextFieldValues = () => {
    const patch: Record<string, string> = {};
    TEXT_FIELDS.forEach((field) => {
      const value = form.getFieldValue(field);
      if (typeof value === 'string' && value !== value.trim()) {
        patch[field] = value.trim();
      }
    });
    if (Object.keys(patch).length > 0) {
      form.setFieldsValue(patch);
    }
  };

  /**
   * 表单校验不通过时，直接指出是哪个格子、错在哪里，并滚动到该字段。
   * 返回 true 表示已经提示过，调用方不要再回落到“请先完善当前步骤”。
   */
  const showValidationErrors = (error: unknown) => {
    const feedback = describeValidationFailure(error);
    if (!feedback) {
      return false;
    }
    message.error(feedback.message);
    if (feedback.field) {
      form.scrollToField(feedback.field, { behavior: 'smooth', block: 'center' });
    }
    return true;
  };

  const next = async () => {
    try {
      trimTextFieldValues();
      const fields = current === 0
        ? ['userAccount', 'password', 'confirmPassword', 'userName', 'email', 'phone', 'qqNumber', 'avatarSource']
        : ['eduBg', 'realName', 'numberId', 'gender', 'verifyCode'];
      const values = await form.validateFields(fields);
      if (values.email) values.email = values.email.toLowerCase();

      // 前端提示只是即时反馈，最终注册接口仍会再次校验并由数据库约束兜底。
      const availabilityPayload = current === 0
        ? {
            step: 0,
            userAccount: values.userAccount,
            email: values.email,
            phone: values.phone,
          }
        : {
            step: 1,
            numberId: values.numberId,
            universityId: form.getFieldValue('universityId'),
            majorId: form.getFieldValue('majorId'),
          };
      const availability = await axios.post('/api/user/register/validate-step', availabilityPayload);
      if (availability.data.code !== 200) {
        message.error(availability.data.msg || '当前信息已被使用');
        return;
      }

      setFormData((prev) => ({ ...prev, ...values }));
      setCurrent((value) => value + 1);
    } catch (error) {
      if (showValidationErrors(error)) return;
      message.warning(describeRequestError(error));
    }
  };

  const saveRegisteredAvatar = async (userId: number, file: File) => {
    if (bindingAvatar.current) return;
    bindingAvatar.current = true;
    setAvatarSaving(true);
    setAvatarRetry(false);
    try {
      const who = await axios.get('/api/user/me');
      if (who.data.code !== 200 || String(who.data.data?.userId) !== String(userId)) throw new Error('请使用刚注册的账号保存头像');
      if (!avatarUploadId.current) {
        const data = new FormData();
        data.append('file', file);
        const uploaded = await axios.post('/api/file/upload', data);
        if (uploaded.data.code !== 200 || !uploaded.data.data) throw new Error(uploaded.data.msg || '上传头像失败');
        avatarUploadId.current = Number(uploaded.data.data);
      }
      const saved = await axios.post('/api/user/update', { avatarFileId: avatarUploadId.current, avatarSource: 'upload' });
      if (saved.data.code !== 200) throw new Error(saved.data.msg || '保存头像失败');
      setDraftAvatar(undefined);
    } catch (error) {
      setAvatarRetry(true);
      message.warning(describeRequestError(error, '账号已注册，头像暂未保存'));
    } finally {
      bindingAvatar.current = false;
      setAvatarSaving(false);
      void refreshAuth();
    }
  };

  const submitRegister = async () => {
    try {
      trimTextFieldValues();
      const fields = ['eduBg', 'realName', 'numberId', 'gender', 'verifyCode', 'universityId', 'gradeYear'];
      if (['undergraduate', 'postgraduate'].includes(identityType)) fields.push('schoolId', 'majorId', 'className');
      const values = await form.validateFields(fields);
      const isCollegeStudent = ['undergraduate', 'postgraduate'].includes(String(values.eduBg));
      const finalData: RegisterValues = { ...formData, ...values };

      if (!isCollegeStudent) {
        const currentUni = universities.find((item) => item.universityId === values.universityId);
        if (currentUni) {
          const schoolRes = await axios.get(`/api/common/schools/${values.universityId}`);
          const matchedSchool = (schoolRes.data.data || []).find((item: OptionRecord) => item.schoolName === currentUni.universityName);
          if (matchedSchool) {
            finalData.schoolId = matchedSchool.schoolId;
            const majorRes = await axios.get(`/api/common/majors/${matchedSchool.schoolId}`);
            const matchedMajor = (majorRes.data.data || []).find((item: OptionRecord) => item.majorName === currentUni.universityName);
            if (matchedMajor) finalData.majorId = matchedMajor.majorId;
          }
        }
        if (!finalData.majorId) {
          message.error('系统未找到该学校关联的同名预设学院或专业，请联系管理员');
          return;
        }
      }

      delete finalData.confirmPassword;
      finalData.password = md5(String(finalData.password));
      if (finalData.email) finalData.email = String(finalData.email).toLowerCase();

      setLoading(true);
      const res = await axios.post('/api/user/register', finalData);
      if (res.data.code === 200) {
        message.success('注册成功');
        setRegisteredUserId(res.data.data.userId);
        setCurrent(2);
        if (draftAvatar && finalData.avatarSource !== 'qq') await saveRegisteredAvatar(Number(res.data.data.userId), draftAvatar);
        else void refreshAuth();
      } else {
        message.error(res.data.msg);
      }
    } catch (error) {
      if (!showValidationErrors(error)) {
        message.error(describeRequestError(error));
      }
    } finally {
      setLoading(false);
    }
  };

  const handleRegister = async () => {
    try {
      trimTextFieldValues();
      const fields = ['eduBg', 'realName', 'numberId', 'gender', 'verifyCode', 'universityId', 'gradeYear'];
      if (['undergraduate', 'postgraduate'].includes(identityType)) fields.push('schoolId', 'majorId', 'className');
      await form.validateFields(fields);
      const availability = await axios.post('/api/user/register/validate-step', {
        step: 1,
        numberId: form.getFieldValue('numberId'),
        universityId: form.getFieldValue('universityId'),
        majorId: form.getFieldValue('majorId'),
      });
      if (availability.data.code !== 200) {
        message.error(availability.data.msg || '该学校的学号已存在');
        return;
      }
      await submitRegister();
    } catch (error) {
      if (showValidationErrors(error)) return;
      message.error(describeRequestError(error));
    }
  };

  const uploadProps = {
    accept: 'image/png,image/jpeg',
    disabled: authLoading || !canUploadProof,
    beforeUpload: async (file: File) => {
      if (authLoading || !registeredUserId || !canUploadProof) return Upload.LIST_IGNORE;
      setAuthLoading(true);
      try {
        const data = new FormData();
        data.append('file', file);
        data.append('uploadType', 'student_card');
        const upload = await axios.post<{ code: number; data?: string | number; msg?: string }>('/api/file/upload', data, { timeout: 60000 });
        if (upload.data.code !== 200 || !upload.data.data) {
          message.error(upload.data.msg || '认证照片上传失败，请重新上传');
          return Upload.LIST_IGNORE;
        }
        const res = await axios.post<{ code: number; msg?: string }>('/api/user/submit-auth', null, {
          params: { fileId: upload.data.data },
          timeout: 15000
        });
        if (res.data.code === 200) {
          markSubmitted();
        } else {
          message.error(res.data.msg || '认证提交失败，请稍后重试');
        }
      } catch (error: unknown) {
        message.error(describeRequestError(error, '认证上传或提交失败，请稍后重试'));
      } finally {
        setAuthLoading(false);
      }
      return Upload.LIST_IGNORE;
    }
  };

  return (
    <main className="auth-page-shell register-shell auth-neu auth-neu--register">
      <SiteHeader />
      <HumanVerification pending={pendingVerification} onClose={() => setPendingVerification(null)} />

      <section className="register-layout">
        <div className="auth-copy-panel register-copy">
          <Title className="auth-page-title">创建你的算法档案</Title>
          <Paragraph>
            注册后可报名培训与校内赛事，绑定个人身份信息，沉淀属于你的算法成长记录。
          </Paragraph>
        </div>

        <Card className="register-card" extra={<Button type="link" onClick={() => router.push('/login')}>已有账号？去登录</Button>}>
          <div className="auth-card-heading">
            <Title level={2}>注册 程序设计算法协会</Title>
            <Text>三步完成账号创建与身份认证</Text>
          </div>

          <Steps
            current={current}
            className="register-steps"
            size="small"
            responsive={false}
            items={[
              { title: '账号信息', icon: <UserOutlined /> },
              { title: '身份验证', icon: <SolutionOutlined /> },
              { title: '认证审核', icon: <IdcardOutlined /> }
            ]}
          />

          <ConfigProvider select={{ classNames: { popup: { root: 'auth-neu-select-popup' } } }}>
          <Form form={form} layout="vertical" size="large" initialValues={{ gender: 1, avatarSource: 'upload' }} validateMessages={VALIDATE_MESSAGES}>
            <div className={current === 0 ? 'step-panel is-active' : 'step-panel'}>
              <Row gutter={16}>
                <Col xs={24} md={12}>
                  <Form.Item name="userAccount" label="用户名" rules={[{ required: true, message: '请输入用户名' }, { pattern: /^(?=.*[A-Za-z])[A-Za-z0-9]{3,20}$/, message: '3-20个英文字母或数字，且至少包含1个英文字母' }]}>
                    <Input prefix={<UserOutlined />} placeholder="3-20位，至少包含1个英文字母" maxLength={20} onPressEnter={next} />
                  </Form.Item>
                </Col>
                <Col xs={24} md={12}>
                  <Form.Item name="userName" label="昵称" rules={[{ required: true, message: '请输入昵称' }, { max: 50, message: '昵称最多50个字符' }]}>
                    <Input prefix={<UserOutlined />} placeholder="例如：算法小萌新" maxLength={50} onPressEnter={next} />
                  </Form.Item>
                </Col>
                <Col xs={24} md={12}>
                  <Form.Item name="password" label="密码" rules={[{ required: true, message: '请输入密码' }, { pattern: /^(?=.*[a-z])(?=.*[A-Z])(?=.*\d)[a-zA-Z\d._-]{8,16}$/, message: '8-16位，含大小写字母+数字' }]}>
                    <Input.Password prefix={<LockOutlined />} placeholder="大小写字母 + 数字" onPressEnter={next} />
                  </Form.Item>
                </Col>
                <Col xs={24} md={12}>
                  <Form.Item name="confirmPassword" label="确认密码" dependencies={['password']} rules={[{ required: true, message: '请再次输入密码' }, ({ getFieldValue }) => ({ validator(_, value) { return !value || getFieldValue('password') === value ? Promise.resolve() : Promise.reject(new Error('两次输入的密码不一致')); } })]}>
                    <Input.Password prefix={<LockOutlined />} placeholder="再次输入密码" onPressEnter={next} />
                  </Form.Item>
                </Col>
                <Col xs={24} md={12}>
                  <Form.Item name="email" label="邮箱" rules={[{ required: true, type: 'email', message: '请输入有效邮箱' }, { max: 100, message: '邮箱最多100个字符' }]}>
                    <Input prefix={<MailOutlined />} placeholder="用于接收验证码" maxLength={100} onPressEnter={next} />
                  </Form.Item>
                </Col>
                <Col xs={24} md={12}>
                  <Form.Item name="phone" label="手机号" rules={[{ required: true, pattern: /^1[3-9]\d{9}$/, message: '请输入有效手机号' }]}>
                    <Input prefix={<MobileOutlined />} placeholder="用于紧急联系" onPressEnter={next} />
                  </Form.Item>
                </Col>
                <QqAvatarFields />
                {avatarSource === 'upload' && <Col span={24}>
                  <Form.Item label="自定义头像（选填）">
                    {draftAvatarUrl && <img src={draftAvatarUrl} alt="待上传头像" width={48} height={48} style={{ borderRadius: '50%', objectFit: 'cover', marginRight: 12 }} />}
                    <ImgCrop aspect={1} modalTitle="裁剪头像">
                      <Upload showUploadList={false} accept="image/jpeg,image/png" beforeUpload={file => {
                        setDraftAvatar(file); avatarUploadId.current = undefined; return false;
                      }}>
                        <Button icon={<UploadOutlined />}>{draftAvatar ? '更换头像' : '选择头像'}</Button>
                      </Upload>
                    </ImgCrop>
                    {draftAvatar && <Button type="text" onClick={() => setDraftAvatar(undefined)}>移除</Button>}
                  </Form.Item>
                </Col>}
              </Row>
              <Button type="primary" className="auth-submit" block onClick={next}>下一步</Button>
            </div>

            <div className={current === 1 ? 'step-panel is-active' : 'step-panel'}>
              <Row gutter={16}>
                <Col xs={24} md={12}>
                  <Form.Item name="eduBg" label="身份类型" rules={[{ required: true, message: '请选择身份' }]}>
                    <Select placeholder="请选择身份" onChange={setIdentityType} options={[
                      { value: 'undergraduate', label: '本科生' },
                      { value: 'postgraduate', label: '研究生' },
                      { value: 'department', label: '部门' },
                      { value: 'off-campus', label: '校外' }
                    ]} />
                  </Form.Item>
                </Col>
                <Col xs={24} md={12}>
                  <Form.Item name="realName" label="真实姓名" rules={[{ required: true, message: '请输入真实姓名' }, { max: 50, message: '真实姓名最多50个字符' }]}>
                    <Input maxLength={50} onPressEnter={handleRegister} />
                  </Form.Item>
                </Col>
                <Col xs={24} md={12}>
                  <Form.Item name="numberId" label="学号/编号" rules={[{ required: true, message: '请输入学号或编号' }, { max: 50, message: '学号/编号最多50个字符' }]}>
                    <Input maxLength={50} onPressEnter={handleRegister} />
                  </Form.Item>
                </Col>
                <Col xs={24} md={12}>
                  <Form.Item name="gender" label="性别">
                    <Radio.Group optionType="button" buttonStyle="solid" options={[{ value: 1, label: '男' }, { value: 2, label: '女' }]} />
                  </Form.Item>
                </Col>
              </Row>

              <div className="register-subcard">
                {['undergraduate', 'postgraduate'].includes(identityType) ? (
                  <Row gutter={16}>
                    <Col xs={24} md={12}><Form.Item name="universityId" label="学校" rules={[{ required: true }]}><Select showSearch optionFilterProp="label" onChange={handleUniChange} options={universities.map((item) => ({ value: item.universityId, label: item.universityName }))} /></Form.Item></Col>
                    <Col xs={24} md={12}><Form.Item name="schoolId" label="学院" rules={[{ required: true }]}><Select onChange={handleSchoolChange} disabled={!schools.length} options={schools.map((item) => ({ value: item.schoolId, label: item.schoolName }))} /></Form.Item></Col>
                    <Col xs={24} md={12}><Form.Item name="majorId" label="专业" rules={[{ required: true }]}><Select disabled={!majors.length} options={majors.map((item) => ({ value: item.majorId, label: item.majorName }))} /></Form.Item></Col>
                    <Col xs={24} md={6}><Form.Item name="gradeYear" label="入学年份" rules={[{ required: true }, { pattern: /^\d{4}$/, message: '请输入4位年份' }]}><Input maxLength={4} onPressEnter={handleRegister} /></Form.Item></Col>
                    <Col xs={24} md={6}><Form.Item name="className" label="行政班级" rules={[{ required: true }, { pattern: /^\d+$/, message: '班级必须为纯数字' }, { max: 50, message: '班级最多50个字符' }]}><Input maxLength={50} onPressEnter={handleRegister} /></Form.Item></Col>
                  </Row>
                ) : (
                  <Row gutter={16}>
                    <Col xs={24} md={14}><Form.Item name="universityId" label="所属学校/单位" rules={[{ required: true }]}><Select showSearch optionFilterProp="label" onChange={handleUniChange} options={universities.map((item) => ({ value: item.universityId, label: item.universityName }))} /></Form.Item></Col>
                    <Col xs={24} md={10}><Form.Item name="gradeYear" label={identityType === 'department' ? '入职年份' : '入学年份'} rules={[{ required: true }, { pattern: /^\d{4}$/, message: '请输入4位年份' }]}><Input maxLength={4} onPressEnter={handleRegister} /></Form.Item></Col>
                  </Row>
                )}
              </div>

              <Divider titlePlacement="left">安全验证</Divider>
              <Form.Item label="邮箱验证码" htmlFor="verifyCode" required>
                <div className="auth-neu-code-row">
                  <Form.Item name="verifyCode" noStyle rules={[{ required: true, message: '请输入验证码' }]}>
                    <Input inputMode="numeric" prefix={<SafetyCertificateOutlined />} placeholder="6位验证码" onPressEnter={handleRegister} />
                  </Form.Item>
                  <Button className="auth-inline-button" onClick={handleSendCodeClick} disabled={Boolean(pendingVerification) || countdown > 0}>
                    {countdown > 0 ? `${countdown}s` : '获取验证码'}
                  </Button>
                </div>
              </Form.Item>
              <div className="register-actions">
                <Button onClick={() => setCurrent(0)}>上一步</Button>
                <Button type="primary" loading={loading} onClick={handleRegister}>立即注册</Button>
              </div>
            </div>

            <div className={current === 2 ? 'step-panel is-active' : 'step-panel'}>
              <Result
                status="success"
                title={review?.status === 'approved' ? '身份认证已通过' : '账号注册成功'}
                subTitle={canUploadProof && review?.status !== 'rejected' ? `${IDENTITY_PROOF_GUIDANCE}。` : undefined}
              />
              {avatarSaving && <Alert type="info" showIcon title="正在保存头像" />}
              {avatarRetry && registeredUserId && draftAvatar && <Alert type="warning" showIcon title="账号已注册，头像尚未保存" action={
                <Button onClick={() => void saveRegisteredAvatar(registeredUserId, draftAvatar)}>重试保存头像</Button>
              } />}
              {review?.status === 'pending' && <Alert type="info" showIcon title="认证材料审核中" />}
              {review?.status === 'rejected' && (
                <Alert type="error" showIcon title="身份认证未通过" description={review.reason || IDENTITY_PROOF_GUIDANCE} />
              )}
              {canUploadProof && (
                <>
                  <Paragraph type="secondary" style={{ textAlign: 'center', marginTop: 16 }}>{IDENTITY_PROOF_AI_NOTICE}</Paragraph>
                  <div className="upload-zone" aria-busy={authLoading}>
                    <Upload {...uploadProps} listType="picture-card" showUploadList={false} maxCount={1}>
                      <div><UploadOutlined /><div>{authLoading ? '正在提交…' : '上传认证材料'}</div></div>
                    </Upload>
                  </div>
                </>
              )}
              {review?.status === 'approved'
                ? <Button type="primary" onClick={() => router.push('/')}>前往首页</Button>
                : <Button type="link" disabled={authLoading} onClick={() => router.push(`/profile/${registeredUserId}`)}>
                  {review?.status === 'pending' ? '稍后查看结果' : '前往个人主页'}
                </Button>}
            </div>
          </Form>
          </ConfigProvider>
        </Card>
      </section>
    </main>
  );
};

export default RegisterPage;
