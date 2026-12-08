"use client";

import { schoolOjBaseUrl } from '@/utils/schoolOj';
import RatedName from '@/app/components/RatedName';
import QqAvatarFields from '../../../components/QqAvatarFields';
import {
  Alert,
  Avatar,
  Button,
  Col,
  Divider,
  Form,
  Input,
  Modal,
  Row,
  Segmented,
  Select,
  Tabs,
  Upload,
  message
} from 'antd';
import ImgCrop from 'antd-img-crop';
import {
  CameraOutlined,
  CheckCircleFilled,
  ExclamationCircleOutlined,
  GlobalOutlined,
  IdcardOutlined,
  InfoCircleOutlined,
  LockOutlined,
  MailOutlined,
  ReloadOutlined,
  SafetyCertificateOutlined,
  UploadOutlined,
  UserOutlined
} from '@ant-design/icons';
import axios from 'axios';
import HumanVerification, {type PendingHumanVerification} from '../../../components/HumanVerification';
import PasskeySettings from './PasskeySettings';
import { md5 } from 'js-md5';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useEffect, useRef, useState } from 'react';
import { readStoredUser, refreshAuth } from '@/utils/auth';
import { describeRequestError } from '@/utils/errorMessage';
import { IDENTITY_PROOF_AI_NOTICE, IDENTITY_PROOF_GUIDANCE, useIdentityReview } from '@/hooks/useIdentityReview';
import SiteHeader from '../../../components/SiteHeader';
import '../../../components/form-screen.css';

export interface ProfileEditorUser {
  userId: string | number;
  userName?: string;
  userAccount?: string;
  realName?: string;
  numberId?: string;
  gender?: number;
  email?: string;
  phone?: string;
  avatarUrl?: string;
  qqNumber?: string;
  avatarSource?: string;
  avatarFileId?: string | number;
  idPhotoUrl?: string;
  idPhotoFileId?: string | number;
  idPhotoUpdatedAt?: string;
  accountStatus?: string;
  eduBg?: string;
  universityId?: number;
  schoolId?: number;
  majorId?: number;
  gradeYear?: string;
  className?: string;
  isEnrolledStu?: number;
  introduce?: string;
  newcoderId?: string;
  luoguId?: string;
  codeforcesId?: string;
  atcoderId?: string;
  cwnuojId?: string;
  role?: string;
}

interface DictionaryItem {
  universityId?: number;
  universityName?: string;
  schoolId?: number;
  schoolName?: string;
  majorId?: number;
  majorName?: string;
}

interface ProfileEditorProps {
  focusIdPhoto: boolean;
  returnTo: string;
  userData: ProfileEditorUser;
}

type SecurityMode = 'password' | 'email' | 'account' | 'passkey';
type EmailIdentityMethod = 'password' | 'email';
const judgePlatforms = [
  {
    field: 'codeforcesId', label: 'Codeforces', href: 'https://codeforces.com/',
    hint: '打开自己的个人主页，填写网址中 /profile/ 后的用户名（Handle）。', example: 'tourist',
  },
  {
    field: 'atcoderId', label: 'AtCoder', href: 'https://atcoder.jp/',
    hint: '打开 My Profile，填写网址中 /users/ 后的用户名。', example: 'tourist',
  },
  {
    field: 'newcoderId', label: '牛客竞赛', href: 'https://ac.nowcoder.com/',
    hint: '打开竞赛个人主页，填写网址中 /acm/contest/profile/ 后的数字 UID。', example: '123456789',
  },
  {
    field: 'luoguId', label: '洛谷', href: 'https://www.luogu.com.cn/',
    hint: '请准确填写洛谷用户名（可以包含中文），或填写个人空间网址中 /user/ 后的数字 UID。绑定后会保存该账号的数字 UID。', example: '算法同学 或 123456',
  },
] as const;
const schoolOjUrl = schoolOjBaseUrl();
const judgeFields = judgePlatforms.map(platform => platform.field);
const verificationFields = ['bindingVerifyCode', 'accountVerifyCode', 'passwordVerifyCode', 'oldVerifyCode', 'oldPassword', 'newEmailVerifyCode'];

const ProfileEditor = ({ focusIdPhoto, returnTo, userData }: ProfileEditorProps) => {
  const router = useRouter();
  const [humanCheck, setHumanCheck] = useState<PendingHumanVerification | null>(null);
  const [form] = Form.useForm();
  const [dialogs, dialogContext] = Modal.useModal();
  const [loading, setLoading] = useState(false);
  const submitting = useRef(false);
  const [activeTab, setActiveTab] = useState('profile');
  const [schoolOjUid, setSchoolOjUid] = useState(userData.cwnuojId ?? '');
  const [refreshingSchoolOj, setRefreshingSchoolOj] = useState(false);
  const [securityMode, setSecurityMode] = useState<SecurityMode>('password');
  const [emailIdentityMethod, setEmailIdentityMethod] = useState<EmailIdentityMethod>('password');
  const source = Form.useWatch('avatarSource', form) ?? userData.avatarSource ?? 'upload';
  const draftQq = Form.useWatch('qqNumber', form) ?? userData.qqNumber;
  const savedQqAvatar = userData.avatarSource === 'qq' && draftQq === userData.qqNumber ? userData.avatarUrl : undefined;
  const [avatarUrl, setAvatarUrl] = useState(userData.avatarFileId ? `/api/file/image/${userData.avatarFileId}` : undefined);
  const [avatarFileId, setAvatarFileId] = useState<string | number | undefined>(userData.avatarFileId);
  const [avatarUploading, setAvatarUploading] = useState(false);
  const idPhotoSection = useRef<HTMLElement>(null);
  const didFocusPhoto = useRef(false);
  const hasIdPhoto = !!(userData.idPhotoFileId || userData.idPhotoUrl);
  const [idPhotoUploading, setIdPhotoUploading] = useState(false);
  const [authFileId, setAuthFileId] = useState<string | number | null>(null);
  const [authFileReady, setAuthFileReady] = useState(false);
  const [authUploading, setAuthUploading] = useState(false);
  const [authLoading, setAuthLoading] = useState(false);
  const [revokeLoading, setRevokeLoading] = useState(false);
  const [countdownOld, setCountdownOld] = useState(0);
  const [countdownNew, setCountdownNew] = useState(0);
  const [universities, setUniversities] = useState<DictionaryItem[]>([]);
  const [schools, setSchools] = useState<DictionaryItem[]>([]);
  const [majors, setMajors] = useState<DictionaryItem[]>([]);
  const [eduBg, setEduBg] = useState(userData.eduBg || '');
  const { review, markSubmitted } = useIdentityReview(true);
  const busy = loading || avatarUploading || idPhotoUploading || authUploading || authLoading || revokeLoading;

  useEffect(() => {
    const controller = new AbortController();
    const options = { signal: controller.signal };
    const getList = (path: string, update: (values: DictionaryItem[]) => void) => {
      void axios.get<{ code: number; data?: DictionaryItem[] }>(path, options).then(res => {
        if (!controller.signal.aborted && res.data.code === 200) update(res.data.data || []);
      }).catch((error: unknown) => {
        if (!controller.signal.aborted) message.error(describeRequestError(error, '学校和专业选项加载失败，请刷新重试'));
      });
    };
    getList('/api/common/universities', setUniversities);
    if (userData.universityId) getList(`/api/common/schools/${userData.universityId}`, setSchools);
    if (userData.schoolId) getList(`/api/common/majors/${userData.schoolId}`, setMajors);
    return () => controller.abort();
  }, [userData.universityId, userData.schoolId]);

  useEffect(() => {
    if (!focusIdPhoto || activeTab !== 'profile' || didFocusPhoto.current) return;
    const frame = window.requestAnimationFrame(() => {
      const section = idPhotoSection.current;
      if (section) {
        didFocusPhoto.current = true;
        section.focus({ preventScroll: true });
        section.scrollIntoView({ block: 'start' });
      }
    });
    return () => window.cancelAnimationFrame(frame);
  }, [activeTab, focusIdPhoto]);

  useEffect(() => {
    const leaveStaleEditor = () => {
      const current = readStoredUser();
      if (String(current?.userId) !== String(userData.userId)) router.refresh();
    };
    window.addEventListener('auth-state-change', leaveStaleEditor);
    window.addEventListener('storage', leaveStaleEditor);
    return () => {
      window.removeEventListener('auth-state-change', leaveStaleEditor);
      window.removeEventListener('storage', leaveStaleEditor);
    };
  }, [router, userData.userId]);

  const finishEditing = async () => {
    await refreshAuth();
    router.replace(returnTo);
  };

  useEffect(() => {
    if (countdownOld <= 0) return;
    const timer = window.setTimeout(() => setCountdownOld(value => value - 1), 1000);
    return () => window.clearTimeout(timer);
  }, [countdownOld]);

  useEffect(() => {
    if (countdownNew <= 0) return;
    const timer = window.setTimeout(() => setCountdownNew(value => value - 1), 1000);
    return () => window.clearTimeout(timer);
  }, [countdownNew]);

  const isVerified = userData.accountStatus === 'normal' || review?.status === 'approved';
  const isUnderReview = review ? review.status === 'pending' : userData.accountStatus === 'pending';
  const isIdentityLocked = isVerified || isUnderReview || userData.accountStatus === 'banned';
  const canSubmitAuth = !isIdentityLocked && ['restricted', 'register', 'pending'].includes(userData.accountStatus || '');
  const isCollegeStudent = ['undergraduate', 'postgraduate'].includes(eduBg);
  const allManualAccountsBound = judgeFields.every(field => Boolean(userData[field]));

  const refreshSchoolOj = async () => {
    if (refreshingSchoolOj) return;
    setRefreshingSchoolOj(true);
    try {
      const { data } = await axios.post<{ code: number; msg?: string; data?: { uid: string | null } }>('/api/user/school-oj-binding/refresh');
      if (data.code !== 200 || !data.data) {
        message.error(data.msg || '协会 OJ 绑定刷新失败');
        return;
      }
      const { uid } = data.data;
      setSchoolOjUid(uid ?? '');
      if (uid) message.success(`协会 OJ 绑定已刷新，UID 为 ${uid}`);
      else message.info('未匹配到相同邮箱的账号，请先登录协会 OJ。');
    } catch {
      message.error('暂时无法刷新协会 OJ 绑定，请稍后重试');
    } finally {
      setRefreshingSchoolOj(false);
    }
  };

  const handleUniChange = async (value: number) => {
    setSchools([]);
    setMajors([]);
    form.setFieldsValue({ schoolId: null, majorId: null });
    try {
      const res = await axios.get<{ code: number; data?: DictionaryItem[] }>(`/api/common/schools/${value}`);
      if (res.data.code === 200 && form.getFieldValue('universityId') === value) setSchools(res.data.data || []);
    } catch (error: unknown) {
      message.error(describeRequestError(error, '学院列表加载失败，请重新选择学校'));
    }
  };

  const handleSchoolChange = async (value: number) => {
    setMajors([]);
    form.setFieldsValue({ majorId: null });
    try {
      const res = await axios.get<{ code: number; data?: DictionaryItem[] }>(`/api/common/majors/${value}`);
      if (res.data.code === 200 && form.getFieldValue('schoolId') === value) setMajors(res.data.data || []);
    } catch (error: unknown) {
      message.error(describeRequestError(error, '专业列表加载失败，请重新选择学院'));
    }
  };

  const handleSendCode = async (target: 'current' | 'new') => {
    const email = target === 'current' ? userData.email : form.getFieldValue('newEmail');
    if (!email) {
      message.error(target === 'current' ? '当前账号未绑定邮箱' : '请先填写新邮箱');
      return;
    }
    if (target === 'new' && email === userData.email) {
      message.error('新邮箱不能与旧邮箱相同');
      return;
    }

    const type = target === 'new' ? 'change-email-new'
      : activeTab === 'binding' ? 'binding'
      : securityMode === 'email' ? 'change-email-current'
      : securityMode === 'password' ? 'change-password' : 'update';
    try {
      if (target === 'new') await form.validateFields(['newEmail']);
      setHumanCheck({
        action: 'send-security-code', email, type,
        onSent: () => {
          message.success(`验证码已发送至 ${email}`);
          if (target === 'current') setCountdownOld(60);
          else setCountdownNew(60);
        },
      });
    } catch {
      message.error('验证码发送失败，请检查邮箱或稍后重试');
    }
  };

  const handleUploadAvatar = async (file: File) => {
    setAvatarUploading(true);
    try {
      const formData = new FormData();
      formData.append('file', file);
      formData.append('uploaderId', String(userData.userId));
      const res = await axios.post<{ code: number; data?: string | number; msg?: string }>('/api/file/upload', formData);
      if (res.data.code === 200 && res.data.data) {
        setAvatarFileId(res.data.data);
        form.setFieldValue('avatarSource', 'upload');
        const reader = new FileReader();
        reader.onload = event => setAvatarUrl(String(event.target?.result || ''));
        reader.readAsDataURL(file);
        message.success('头像上传成功，请保存资料');
      } else {
        message.error(res.data.msg || '头像上传失败');
      }
    } catch (error: unknown) {
      message.error(describeRequestError(error, '头像上传失败，请稍后重试'));
    } finally {
      setAvatarUploading(false);
    }
  };

  const handleUploadAuth = async (file: File) => {
    setAuthUploading(true);
    setAuthFileId(null);
    setAuthFileReady(false);
    try {
      const formData = new FormData();
      formData.append('file', file);
      formData.append('uploadType', 'student_card');
      const res = await axios.post<{ code: number; data?: string | number; msg?: string }>('/api/file/upload', formData, { timeout: 60000 });
      if (res.data.code === 200 && res.data.data) {
        setAuthFileId(res.data.data);
        setAuthFileReady(true);
        message.success('文件上传成功，请提交认证申请');
      } else {
        message.error(res.data.msg || '文件上传失败，请重新上传');
      }
    } catch (error: unknown) {
      message.error(describeRequestError(error, '认证照片上传失败，请稍后重试'));
    } finally {
      setAuthUploading(false);
    }
    return false;
  };

  const handleUploadIdPhoto = async (file: File) => {
    dialogs.confirm({
      rootClassName: 'profile-editor-tool-dialog',
      title: '确认上传证件照？',
      content: '该照片将用于比赛报名和参赛证明。请确认照片清晰、比例正确且为本人证件照。',
      okText: '确认上传',
      cancelText: '再检查一下',
      onOk: async () => {
        setIdPhotoUploading(true);
        try {
          const formData = new FormData();
          formData.append('file', file);
          formData.append('uploaderId', String(userData.userId));
          formData.append('uploadType', 'id_photo');
          const uploadRes = await axios.post<{ code: number; data?: string | number; msg?: string }>('/api/file/upload', formData);
          if (uploadRes.data.code !== 200 || !uploadRes.data.data) {
            message.error(uploadRes.data.msg || '证件照上传失败');
            return;
          }
          const bindRes = await axios.post<{ code: number; msg?: string }>('/api/user/id-photo', null, {
            params: { fileId: uploadRes.data.data }
          });
          if (bindRes.data.code === 200) {
            message.success('证件照已上传');
            await finishEditing();
          } else {
            message.error(bindRes.data.msg || '证件照保存失败');
          }
        } catch (error: unknown) {
          const serverMessage = axios.isAxiosError<{ msg?: string }>(error) ? error.response?.data?.msg : undefined;
          message.error(serverMessage || '证件照上传或保存失败，请稍后重试');
        } finally {
          setIdPhotoUploading(false);
        }
      }
    });
    return false;
  };

  const submitAuth = async () => {
    if (authUploading || authLoading) return;
    if (!authFileId) {
      message.warning(IDENTITY_PROOF_GUIDANCE);
      return;
    }
    const hasUnsavedIdentity = ['realName', 'numberId'].some(field => {
      const savedValue = field === 'realName' ? userData.realName : userData.numberId;
      return String(form.getFieldValue(field) ?? '').trim() !== (savedValue ?? '').trim();
    });
    if (hasUnsavedIdentity) {
      message.warning('请先保存修改后的姓名和学号，再提交认证申请');
      return;
    }
    setAuthLoading(true);
    try {
      const res = await axios.post<{ code: number; msg?: string }>('/api/user/submit-auth', null, {
        params: { fileId: authFileId },
        timeout: 15000
      });
      if (res.data.code === 200) {
        setAuthFileId(null);
        setAuthFileReady(false);
        markSubmitted();
      } else {
        message.error(res.data.msg || '提交失败');
      }
    } catch (error: unknown) {
      message.error(describeRequestError(error, '认证提交失败，请稍后重试'));
    } finally {
      setAuthLoading(false);
    }
  };

  const revokeAuth = () => {
    dialogs.confirm({
      rootClassName: 'profile-editor-tool-dialog',
      title: '确认撤销身份认证？',
      icon: <ExclamationCircleOutlined />,
      content: '仅待审核期间可以撤销当前申请。撤销后你可以重新上传认证材料并再次提交审核；审核通过后身份信息不可更改，如需更正请联系协会负责人。',
      okText: '确认撤销申请',
      okType: 'danger',
      cancelText: '暂不撤销',
      onOk: async () => {
        setRevokeLoading(true);
        try {
          const res = await axios.post<{ code: number; msg?: string }>('/api/user/revoke-auth');
          if (res.data.code === 200) {
            message.success('认证申请已撤销，请重新上传认证材料');
            // 撤销后账号状态回到 restricted，立即刷新当前会话资料。
            await finishEditing();
          } else {
            message.error(res.data.msg || '撤销失败');
          }
        } catch {
          message.error('撤销失败，请稍后重试');
        } finally {
          setRevokeLoading(false);
        }
      }
    });
  };

  const resolveMajorForNonStudent = async (universityId: number) => {
    const university = universities.find(item => item.universityId === universityId);
    if (!university?.universityName) return undefined;
    const schoolRes = await axios.get<{ code: number; data?: DictionaryItem[] }>(`/api/common/schools/${universityId}`);
    const school = (schoolRes.data.data || []).find(item => item.schoolName === university.universityName);
    if (!school?.schoolId) return undefined;
    const majorRes = await axios.get<{ code: number; data?: DictionaryItem[] }>(`/api/common/majors/${school.schoolId}`);
    return (majorRes.data.data || []).find(item => item.majorName === university.universityName)?.majorId;
  };

  const handleSubmit = async () => {
    if ((activeTab === 'security' && securityMode === 'passkey') || submitting.current || busy || (activeTab === 'binding' && allManualAccountsBound)) return;
    submitting.current = true;
    setLoading(true);
    try {
      const fields = activeTab === 'security'
        ? securityMode === 'email' ? ['newEmail', 'newEmailVerifyCode', emailIdentityMethod === 'password' ? 'oldPassword' : 'oldVerifyCode']
          : securityMode === 'password' ? ['password', 'confirmPassword', 'passwordVerifyCode'] : ['userAccount', 'accountVerifyCode']
        : activeTab === 'binding' ? [...judgeFields, 'bindingVerifyCode']
        : ['userName', 'introduce', 'qqNumber', 'avatarSource', 'realName', 'numberId', 'gender', 'phone', 'gradeYear', 'className', 'isEnrolledStu', 'eduBg', 'majorId', 'universityId', 'schoolId'];
      const values = await form.validateFields(fields);
      const payload: Record<string, unknown> = { userId: userData.userId };

      if (activeTab === 'profile') {
        payload.userName = values.userName;
        payload.introduce = values.introduce;
        payload.avatarFileId = avatarFileId;
        payload.qqNumber = values.qqNumber?.trim() || '';
        payload.avatarSource = values.avatarSource || 'upload';
        if (!isIdentityLocked) {
          Object.assign(payload, {
            realName: values.realName,
            numberId: values.numberId,
            gender: values.gender,
            phone: values.phone,
            gradeYear: values.gradeYear,
            className: values.className,
            isEnrolledStu: values.isEnrolledStu,
            eduBg: values.eduBg,
          });
          payload.majorId = isCollegeStudent ? values.majorId : await resolveMajorForNonStudent(values.universityId);
          if (!payload.majorId) {
            message.error('系统未找到该学校关联的默认配置，请联系管理员');
            return;
          }
        }
      }

      if (activeTab === 'binding') {
        const bindings = judgeFields.filter(field => !userData[field] && String(values[field] ?? '').trim());
        if (bindings.length === 0) {
          message.warning('请填写要绑定的 OJ 账号');
          return;
        }
        for (const field of bindings) payload[field] = String(values[field]).trim();
        payload.verifyCode = values.bindingVerifyCode;
      }

      if (activeTab === 'security') {
        if (securityMode === 'account') {
          payload.userAccount = values.userAccount;
          payload.verifyCode = values.accountVerifyCode;
        } else if (securityMode === 'password') {
          payload.password = md5(String(values.password));
          payload.verifyCode = values.passwordVerifyCode;
        } else {
          payload.email = values.newEmail;
          if (emailIdentityMethod === 'password') payload.oldPassword = md5(String(values.oldPassword));
          else payload.oldVerifyCode = values.oldVerifyCode;
          payload.newEmailVerifyCode = values.newEmailVerifyCode;
        }
      }

      const res = await axios.post<{ code: number; msg?: string }>('/api/user/update', payload);
      if (res.data.code !== 200) {
        message.error(res.data.msg || '保存失败');
        return;
      }
      message.success('保存成功');
      await finishEditing();
    } catch (error: unknown) {
      const fieldError = (error as { errorFields?: { name: (string | number)[] }[] } | null)?.errorFields?.[0];
      if (fieldError) {
        form.scrollToField(fieldError.name, { focus: true, block: 'center' });
        return;
      }
      message.error(describeRequestError(error, '保存失败，请稍后重试'));
    } finally {
      submitting.current = false;
      setLoading(false);
    }
  };

  const renderCodeInput = (placeholder: string, target: 'current' | 'new') => (
    <Input
      className="bits-input"
      placeholder={placeholder}
      inputMode="numeric"
      autoComplete="one-time-code"
      maxLength={6}
      prefix={<MailOutlined />}
      suffix={
        <Button
          type="link"
          size="small"
          onClick={() => handleSendCode(target)}
          disabled={target === 'current' ? countdownOld > 0 : countdownNew > 0}
          style={{ padding: '0 4px', fontWeight: 600 }}
        >
          {target === 'current' ? (countdownOld > 0 ? `${countdownOld}s` : '获取验证码') : (countdownNew > 0 ? `${countdownNew}s` : '获取验证码')}
        </Button>
      }
    />
  );

  return (
    <>
      <SiteHeader />
      {dialogContext}
      <HumanVerification pending={humanCheck} onClose={() => setHumanCheck(null)} />
      <main className="profile-editor">
        <header className="profile-editor-heading">
          <h1>编辑个人资料</h1>
          <Link href={returnTo} replace>{returnTo.startsWith('/contest/') ? '返回赛事报名' : '返回个人主页'}</Link>
        </header>
        <Form className="profile-editor-card" form={form} initialValues={{ ...userData, avatarSource: userData.avatarSource || 'upload' }} layout="vertical"
          onSubmitCapture={event => {
            event.preventDefault();
            event.stopPropagation();
            void handleSubmit();
          }}>
        <Tabs
          activeKey={activeTab}
          onChange={value => { setActiveTab(value); form.resetFields(verificationFields); }}
          items={[
            {
              key: 'profile',
              label: <span><UserOutlined /> 基本资料</span>,
              children: (
                <div className="edit-profile-panel">
                  <div className="avatar-edit-zone">
                    <ImgCrop rotationSlider aspect={1} quality={0.8} modalTitle="编辑头像" modalOk="确定" modalCancel="取消"
                      modalClassName="form-screen-photo-crop" modalWidth="100%">
                      <Upload showUploadList={false} accept="image/png,image/jpeg" disabled={busy}
                        beforeUpload={file => { void handleUploadAvatar(file); return false; }}>
                        <button className="avatar-edit-button" type="button" aria-label="更换头像" disabled={busy}>
                          <Avatar size={108} src={source === 'qq' ? savedQqAvatar : avatarUrl} icon={<UserOutlined />} />
                          <span><CameraOutlined /></span>
                        </button>
                      </Upload>
                    </ImgCrop>
                    <strong><RatedName name={userData.userName || '未命名用户'} userId={userData.userId} /></strong>
                    {source === 'qq' && !savedQqAvatar && <span>保存后同步 QQ 头像</span>}
                  </div>

                  <Divider>基本资料</Divider>
                  <Row gutter={18}>
                    <Col xs={24} md={12}><Form.Item label="用户昵称" name="userName" rules={[{ required: true }]}><Input className="bits-input" maxLength={20} showCount /></Form.Item></Col>
                    <Col xs={24} md={12}><Form.Item label="个人简介" name="introduce"><Input.TextArea className="bits-input" maxLength={80} showCount autoSize /></Form.Item></Col>
                    <QqAvatarFields />
                  </Row>

                  <Divider>证件照</Divider>
                  <section id="id-photo" ref={idPhotoSection} tabIndex={-1} aria-label="证件照" className="id-photo-edit-panel">
                    <Alert
                      type={hasIdPhoto ? 'success' : 'warning'}
                      showIcon
                      message={hasIdPhoto ? '证件照已上传，如需更换可重新上传。' : '请上传 3:4 证件照，报名和参赛证明将使用此照片。'}
                    />
                    <ImgCrop rotationSlider aspect={3 / 4} quality={0.92} modalTitle="裁剪证件照" modalOk="确定" modalCancel="取消"
                      modalClassName="form-screen-photo-crop" modalWidth="100%">
                      <Upload showUploadList={false} beforeUpload={handleUploadIdPhoto} disabled={busy} accept="image/png,image/jpeg">
                        <Button className="bits-ghost-button" icon={<IdcardOutlined />} loading={idPhotoUploading}>
                          {hasIdPhoto ? '更换证件照' : '上传证件照'}
                        </Button>
                      </Upload>
                    </ImgCrop>
                  </section>

                  <Divider>
                    身份认证信息
                    {isVerified && <span className="status-ok"><CheckCircleFilled /> 已认证</span>}
                    {isUnderReview && <span className="status-info"><InfoCircleOutlined /> 审核中</span>}
                    {canSubmitAuth && <span className="status-warn"><ExclamationCircleOutlined /> 未认证</span>}
                  </Divider>

                  {canSubmitAuth && (
                    <Alert
                      type={review?.status === 'rejected' ? 'error' : 'warning'}
                      showIcon
                      title={review?.status === 'rejected' ? '身份认证未通过' : '请上传认证材料'}
                      description={review?.reason || IDENTITY_PROOF_GUIDANCE}
                      style={{ marginBottom: 16 }}
                    />
                  )}
                  {isUnderReview && (
                    <Alert
                      type="info"
                      showIcon
                      message="身份认证审核中"
                      description="审核期间可撤销申请并重新上传认证材料；审核通过后身份信息不可更改，如需更正请联系协会负责人。"
                      action={<Button danger loading={revokeLoading} onClick={revokeAuth}>撤销申请</Button>}
                      style={{ marginBottom: 16 }}
                    />
                  )}
                  {isVerified && (
                    <Alert
                      type="success"
                      showIcon
                      message="身份认证已通过"
                      description="身份信息已锁定，不可撤销认证或自行修改。如需更正身份资料或认证材料，请联系协会负责人。"
                      style={{ marginBottom: 16 }}
                    />
                  )}
                  <Row gutter={18}>
                    <Col xs={24} md={8}><Form.Item label="真实姓名" name="realName" rules={[{ required: !isIdentityLocked }]}><Input className="bits-input" disabled={isIdentityLocked} /></Form.Item></Col>
                    <Col xs={24} md={8}><Form.Item label="身份类型" name="eduBg" rules={[{ required: !isIdentityLocked }]}><Select className="bits-select" disabled={isIdentityLocked} onChange={setEduBg} options={[{ value: 'undergraduate', label: '本科生' }, { value: 'postgraduate', label: '研究生' }, { value: 'department', label: '部门' }, { value: 'off-campus', label: '校外' }]} /></Form.Item></Col>
                    <Col xs={24} md={8}><Form.Item label="学号/编号" name="numberId" rules={[{ required: !isIdentityLocked }]}><Input className="bits-input" disabled={isIdentityLocked} /></Form.Item></Col>
                    <Col xs={24} md={8}><Form.Item label="性别" name="gender" rules={[{ required: !isIdentityLocked }]}><Select className="bits-select" disabled={isIdentityLocked} options={[{ value: 1, label: '男' }, { value: 2, label: '女' }]} /></Form.Item></Col>
                    <Col xs={24} md={8}><Form.Item label="年级" name="gradeYear" rules={[{ required: !isIdentityLocked }, { pattern: /^\d{4}$/, message: '格式如：2024' }]}><Input className="bits-input" disabled={isIdentityLocked} /></Form.Item></Col>
                    <Col xs={24} md={8}><Form.Item label="手机号" name="phone"><Input className="bits-input" disabled={isIdentityLocked} /></Form.Item></Col>
                    {isCollegeStudent ? (
                      <>
                        <Col xs={24} md={8}><Form.Item label="学校" name="universityId" rules={[{ required: !isIdentityLocked }]}><Select className="bits-select" disabled={isIdentityLocked} showSearch optionFilterProp="label" onChange={handleUniChange} options={universities.map(item => ({ value: item.universityId, label: item.universityName }))} /></Form.Item></Col>
                        <Col xs={24} md={8}><Form.Item label="学院" name="schoolId" rules={[{ required: !isIdentityLocked }]}><Select className="bits-select" disabled={isIdentityLocked || !schools.length} showSearch optionFilterProp="label" onChange={handleSchoolChange} options={schools.map(item => ({ value: item.schoolId, label: item.schoolName }))} /></Form.Item></Col>
                        <Col xs={24} md={8}><Form.Item label="专业" name="majorId" rules={[{ required: !isIdentityLocked }]}><Select className="bits-select" disabled={isIdentityLocked || !majors.length} showSearch optionFilterProp="label" options={majors.map(item => ({ value: item.majorId, label: item.majorName }))} /></Form.Item></Col>
                        <Col xs={24} md={8}><Form.Item label="行政班级" name="className" rules={[{ required: !isIdentityLocked }, { pattern: /^\d+$/, message: '班级必须为纯数字' }]}><Input className="bits-input" disabled={isIdentityLocked} /></Form.Item></Col>
                      </>
                    ) : (
                      <Col xs={24} md={16}><Form.Item label="所属学校/单位" name="universityId" rules={[{ required: !isIdentityLocked }]}><Select className="bits-select" disabled={isIdentityLocked} showSearch optionFilterProp="label" options={universities.map(item => ({ value: item.universityId, label: item.universityName }))} /></Form.Item></Col>
                    )}
                    <Col xs={24} md={8}><Form.Item label="是否示例大学在校生" name="isEnrolledStu"><Select className="bits-select" disabled={isIdentityLocked} options={[{ value: 1, label: '是（在读）' }, { value: 0, label: '否（毕业/其他学校）' }]} /></Form.Item></Col>
                  </Row>
                  {canSubmitAuth && (
                    <div className="auth-upload-panel">
                      <span style={{ flexBasis: '100%' }}>{IDENTITY_PROOF_AI_NOTICE}</span>
                      <strong><IdcardOutlined /> 身份认证申请</strong>
                      <Upload beforeUpload={handleUploadAuth} showUploadList={false} maxCount={1} disabled={authUploading || authLoading} accept="image/png,image/jpeg">
                        <Button className="bits-ghost-button" icon={<UploadOutlined />} loading={authUploading} disabled={authLoading}>上传认证照片</Button>
                      </Upload>
                      <Button type="primary" className="bits-primary-button" onClick={submitAuth} loading={authLoading} disabled={!authFileId || authUploading}>提交认证申请</Button>
                      {authFileReady && <span className="status-ok"><CheckCircleFilled /> 认证照片已上传</span>}
                    </div>
                  )}
                </div>
              )
            },
            {
              key: 'binding',
              label: <span><GlobalOutlined /> 账号绑定</span>,
              children: (
                <div className="edit-narrow-panel">
                  {allManualAccountsBound ? <Alert type="success" showIcon message="需手动填写的平台账号已全部绑定。" /> : <Alert type="warning" showIcon message="只需填写本人的用户名或数字 UID。绑定后无法自行修改，请先核对。" />}
                  {judgePlatforms.map(({ field, label, href, hint, example }) => (
                    <Form.Item
                      key={field}
                      label={label}
                      name={field}
                      extra={
                        <>
                          {hint}{' '}
                          {href && <a href={href} target="_blank" rel="noopener noreferrer">前往{label} ↗</a>}
                        </>
                      }
                    >
                      <Input
                        className="bits-input"
                        placeholder={`例如 ${example}`}
                        autoCapitalize="none"
                        spellCheck={false}
                        inputMode={field === 'newcoderId' ? 'numeric' : 'text'}
                        disabled={Boolean(userData[field])}
                        prefix={<GlobalOutlined />}
                      />
                    </Form.Item>
                  ))}
                  <Form.Item
                    label="协会 OJ"
                    extra={<>
                      系统每小时按官网邮箱匹配一次。{' '}
                      {schoolOjUrl && <a href={`${schoolOjUrl}/login`} target="_blank" rel="noopener noreferrer">登录协会 OJ ↗</a>}
                      <Button type="link" size="small" htmlType="button" icon={<ReloadOutlined />}
                        loading={refreshingSchoolOj} onClick={refreshSchoolOj}>
                        刷新协会 OJ 绑定
                      </Button>
                    </>}
                  >
                    <Input
                      aria-label="协会 OJ UID"
                      className="bits-input"
                      disabled
                      value={schoolOjUid}
                      placeholder="登录协会 OJ 后自动绑定"
                      prefix={<GlobalOutlined />}
                    />
                  </Form.Item>
                  {!allManualAccountsBound && <Form.Item label="邮箱验证码" name="bindingVerifyCode" rules={[{ required: true }]}>{renderCodeInput(`验证码将发送至 ${userData.email || ''}`, 'current')}</Form.Item>}
                </div>
              )
            },
            {
              key: 'security',
              label: <span><SafetyCertificateOutlined /> 安全中心</span>,
              children: (
                <div className="edit-narrow-panel">
                  <Segmented
                    block
                    size="large"
                    className="security-methods"
                    value={securityMode}
                    onChange={value => { setSecurityMode(value as SecurityMode); form.resetFields(verificationFields); }}
                    options={[{ label: '修改用户名', value: 'account', icon: <UserOutlined /> }, { label: '修改密码', value: 'password', icon: <LockOutlined /> }, { label: '更换邮箱', value: 'email', icon: <MailOutlined /> }, { label: '通行密钥', value: 'passkey' }]}
                  />
                  {securityMode === 'passkey' ? <PasskeySettings /> : securityMode === 'account' ? (
                    <>
                      <Alert type="info" message={`当前用户名：${userData.userAccount || '未设置'}`} description="修改用户名需要通过当前绑定邮箱验证码验证。" />
                      <Form.Item label="新用户名" name="userAccount" rules={[{ required: true }, { pattern: /^(?=.*[A-Za-z])[A-Za-z0-9]{3,20}$/, message: '3-20个英文字母或数字，且至少包含1个英文字母' }]}><Input className="bits-input" prefix={<UserOutlined />} maxLength={20} /></Form.Item>
                      <Form.Item label="邮箱验证码" name="accountVerifyCode" rules={[{ required: true }]}>{renderCodeInput(`验证码将发送至 ${userData.email || ''}`, 'current')}</Form.Item>
                    </>
                  ) : securityMode === 'password' ? (
                    <>
                      <Alert type="info" message="修改密码需要验证当前绑定邮箱" />
                      <Form.Item label="新密码" name="password" rules={[{ required: true }, { min: 6 }]}><Input.Password className="bits-input" /></Form.Item>
                      <Form.Item label="确认密码" name="confirmPassword" dependencies={['password']} rules={[{ required: true }, ({ getFieldValue }) => ({ validator(_, value) { return !value || getFieldValue('password') === value ? Promise.resolve() : Promise.reject(new Error('两次输入的密码不一致')); } })]}><Input.Password className="bits-input" /></Form.Item>
                      <Form.Item label="改密码专用验证码" name="passwordVerifyCode" rules={[{ required: true }]}>{renderCodeInput(`验证码将发送至 ${userData.email || ''}`, 'current')}</Form.Item>
                    </>
                  ) : (
                    <>
                      <Alert type="info" message={`当前绑定邮箱：${userData.email || '未绑定'}`} description="先验证当前密码或旧邮箱，再验证新邮箱。" />
                      <Segmented block value={emailIdentityMethod} onChange={value => { setEmailIdentityMethod(value as EmailIdentityMethod); form.resetFields(['oldPassword', 'oldVerifyCode']); }} options={[{ label: '验证当前密码', value: 'password' }, { label: '验证旧邮箱', value: 'email' }]} />
                      {emailIdentityMethod === 'password' ? (
                        <Form.Item label="当前密码" name="oldPassword" rules={[{ required: true }]}><Input.Password className="bits-input" autoComplete="current-password" /></Form.Item>
                      ) : (
                        <Form.Item label="旧邮箱验证码" name="oldVerifyCode" rules={[{ required: true }]}>{renderCodeInput('旧邮箱验证码', 'current')}</Form.Item>
                      )}
                      <Form.Item label="新邮箱" name="newEmail" rules={[{ required: true }, { type: 'email' }]}><Input className="bits-input" prefix={<MailOutlined />} /></Form.Item>
                      <Form.Item label="新邮箱验证码" name="newEmailVerifyCode" rules={[{ required: true }]}>{renderCodeInput('新邮箱验证码', 'new')}</Form.Item>
                    </>
                  )}
                </div>
              )
            }
          ]}
        />
          <div className="profile-editor-actions">
            <Button className="bits-ghost-button" disabled={busy} onClick={() => router.replace(returnTo)}>取消</Button>
            {!(activeTab === 'binding' && allManualAccountsBound) && !(activeTab === 'security' && securityMode === 'passkey') && (
              <Button type="primary" className="bits-primary-button" htmlType="submit" loading={loading} disabled={busy && !loading}>保存</Button>
            )}
          </div>
        </Form>
      </main>
    </>
  );
};

export default ProfileEditor;
