"use client";

import React, { useState, useEffect, useMemo, useRef } from 'react';
import { Form, Input, Button, Upload, message, Card, Radio, Spin, DatePicker, type UploadFile, type UploadProps } from 'antd';
import FormScreen from '@/app/components/FormScreen';
import { MdEditor, type ExposeParam } from '@/app/components/content/SecureMarkdownEditor';
import { UploadOutlined, ArrowLeftOutlined, UserAddOutlined } from '@ant-design/icons';
import { PublisherInput, UserLookup } from '@/app/components/UserLookup';
import axios from 'axios';
import { userCardHtml, type UserSearchResult } from '@/types/user';
import { useNavigate, useParams } from '@/app/admin/_legacy/router';
import dayjs, { type Dayjs } from 'dayjs';
import attachmentStyles from '@/app/notice/attachments.module.css';

interface AdminUserInfo {
  userId?: number | string;
  realName?: string;
  userName?: string;
}

interface FileUploadResponse {
  code?: number;
  data?: number | string;
  msg?: string;
}

interface AttachmentFile {
  fileId: number | string;
  name: string;
}

interface NoticeDetailData {
  content?: string;
  createTime?: string;
  attachments?: AttachmentFile[];
  [key: string]: unknown;
}

interface ApiResponse<T> {
  code: number;
  data?: T;
  msg?: string;
}

interface NoticeFormValues {
  title: string;
  type: 'notice' | 'publicity' | 'news';
  publisherName: string;
  createTime?: Dayjs;
}

const NoticePublish: React.FC = () => {
  const [form] = Form.useForm();
  const navigate = useNavigate();
  const { id } = useParams();
  const [content, setContent] = useState('');
  const [fileList, setFileList] = useState<UploadFile<FileUploadResponse>[]>([]);
  const [loadedNotice, setLoadedNotice] = useState('');
  const [failedNotice, setFailedNotice] = useState('');
  const [loadAttempt, setLoadAttempt] = useState(0);
  const [loading, setLoading] = useState(false);
  
  const editorRef = useRef<ExposeParam>(null);
  const [isUserModalOpen, setIsUserModalOpen] = useState(false);

  const userStr = localStorage.getItem('user_info');
  const user = useMemo<AdminUserInfo | null>(() => {
    return userStr ? JSON.parse(userStr) : null;
  }, [userStr]);
  const defaultPublisherName = useMemo(() => {
    return user?.realName || user?.userName || '协会';
  }, [user]);

  useEffect(() => {
      if (!user || !user.userId) {
          message.warning('请先登录');
          navigate('/login');
          return;
      }

      if(id) {
          const controller = new AbortController();
          setLoadedNotice('');
          setFailedNotice('');
          axios.get<ApiResponse<NoticeDetailData>>(`/api/notice/detail/${id}`, {
              signal: controller.signal, params: { incrementView: false },
          }).then(res => {
              if (controller.signal.aborted) return;
              if (res.data.code === 200 && res.data.data) {
                  const data = res.data.data;
                  form.setFieldsValue({
                      ...data,
                      createTime: data.createTime ? dayjs(data.createTime) : dayjs()
                  });
                  setContent(data.content || '');
                  setFileList((data.attachments || []).map((f) => ({
                          uid: String(f.fileId),
                          name: f.name, 
                          status: 'done', 
                          url: `/api/file/download/${f.fileId}`,
                          response: { code: 200, data: f.fileId }
                  })));
                  setLoadedNotice(String(id));
              } else {
                  setFailedNotice(String(id));
              }
          }).catch(() => {
              if (!controller.signal.aborted) setFailedNotice(String(id));
          });
          return () => controller.abort();
      }
  }, [id, user, navigate, form, loadAttempt]);

  const onSelectUser = (targetUser: UserSearchResult) => {
      const tag = userCardHtml(targetUser);

      editorRef.current?.insert(() => {
          return {
              targetValue: tag,
              select: false,
              deviationStart: 0,
              deviationEnd: 0
          };
      });

      setIsUserModalOpen(false);
  };

  const handlePublish = async (values: NoticeFormValues) => {
      if (id && loadedNotice !== String(id)) return;
      if(!content) return message.error("请输入正文内容");
      if (fileList.some(file => file.status === 'uploading')) return message.warning('请等待附件上传完成再发布');
      if (fileList.some(file => file.status !== 'done' || !file.response?.data)) {
          return message.error('有附件上传失败，请移除或重新上传后再发布');
      }
      setLoading(true);
      
      const validFileIds = fileList
          .filter((f): f is UploadFile<FileUploadResponse> & { response: { data: number | string } } => f.status === 'done' && !!f.response?.data)
          .map(f => f.response.data);

      const payload = {
          infoId: id, 
          ...values,
          createTime: values.createTime ? dayjs(values.createTime).format('YYYY-MM-DD HH:mm:ss') : undefined,
          publisherName: values.publisherName?.trim(),
          content,
          attachmentIds: validFileIds
      };

      try {
          const res = await axios.post<ApiResponse<string>>('/api/notice/publish', payload);
          if(res.data.code === 200) {
              message.success(id ? '修改成功' : '发布成功');
              navigate('/admin/notice');
          } else {
              message.error(res.data.msg);
          }
      } catch {
          message.error("请求失败，请检查网络");
      } finally {
          setLoading(false);
      }
  };

  const uploadProps: UploadProps<FileUploadResponse> = {
      name: 'file',
      action: '/api/file/upload',
      data: { uploaderId: user?.userId },
      itemRender: (item, file) => file.status === 'done' && file.url ? (
          <div className={attachmentStyles.uploadRow}>
              {item}
              <a className={attachmentStyles.action} href={file.url} download={file.name} aria-label={`下载 ${file.name}`}>下载</a>
          </div>
      ) : item,
      beforeUpload: (file) => {
          const maxMiB = /\.(?:png|jpe?g|gif)$/i.test(file.name) ? 5 : /\.xlsx?$/i.test(file.name) ? 10 : 20;
          if (file.size > maxMiB * 1024 * 1024) {
              message.error(`${file.name} 超过附件大小上限（${maxMiB} MiB）`);
              return false;
          }
          return true;
      },
      onChange(info) {
          const newFileList = info.fileList.map(file => {
              if (!file.status) return { ...file, status: 'error' as const };
              if (file.status !== 'done') return file;
              if (file.response?.code !== 200 || !file.response.data) {
                  return { ...file, status: 'error' as const, error: new Error(file.response?.msg || '附件上传失败') };
              }
              return { ...file, url: `/api/file/download/${file.response.data}` };
          });
          if (info.file.status === 'done') {
              if (info.file.response?.code === 200 && info.file.response.data) {
                  message.success(`${info.file.name} 上传成功`);
              } else {
                  message.error(info.file.response?.msg || `${info.file.name} 上传失败`);
              }
          } else if (info.file.status === 'error') {
              message.error(`${info.file.name} 上传失败`);
          }
          setFileList(newFileList);
      }
  };

  if (id && loadedNotice !== String(id)) {
      return <Card title="编辑公告">
          {failedNotice === String(id)
              ? <div role="alert">公告加载失败。 <Button onClick={() => setLoadAttempt(value => value + 1)}>重新加载</Button></div>
              : <Spin aria-label="正在加载公告和附件" />}
      </Card>;
  }

  return (
    <div style={{ maxWidth: 1200, margin: '20px auto', padding: '0 20px' }}>
      <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/admin/notice')} style={{ marginBottom: 16 }}>返回列表</Button>
      <Card title={id ? "编辑公告" : "发布新公告"}>
          <Form form={form} layout="vertical" onFinish={handlePublish} initialValues={{ type: 'notice', publisherName: defaultPublisherName, createTime: dayjs() }}>
              <Form.Item name="title" label="公告标题" rules={[{ required: true }]}>
                  <Input placeholder="请输入标题" size="large" />
              </Form.Item>
              
              <Form.Item name="publisherName" label="发布人" rules={[{ required: true, message: '请输入发布人' }, { max: 100, message: '发布人不能超过100字' }]}>
                  <PublisherInput size="large" />
              </Form.Item>

              <Form.Item name="createTime" label="发布时间" rules={[{ required: true, message: '请选择发布时间' }]}>
                  <DatePicker showTime format="YYYY-MM-DD HH:mm:ss" style={{ width: '100%' }} size="large" />
              </Form.Item>

              <Form.Item label="公告类型" required style={{ marginBottom: 24 }}>
                  <div style={{ display: 'flex', alignItems: 'center', gap: '16px' }}>
                      <Form.Item name="type" noStyle rules={[{ required: true }]}>
                          <Radio.Group buttonStyle="solid">
                              <Radio.Button value="notice">通知</Radio.Button>
                              <Radio.Button value="publicity">公示</Radio.Button>
                              <Radio.Button value="news">新闻</Radio.Button>
                          </Radio.Group>
                      </Form.Item>
                      <Button icon={<UserAddOutlined />} onClick={() => setIsUserModalOpen(true)}>
                          插入用户名片
                      </Button>
                  </div>
              </Form.Item>

              <Form.Item label="正文内容" required>
                  <MdEditor 
                    ref={editorRef} 
                    modelValue={content} 
                    onChange={setContent} 
                    style={{ height: '500px' }} 
                  />
              </Form.Item>

              <Form.Item label="附件上传">
                  <Upload {...uploadProps} fileList={fileList}>
                      <Button icon={<UploadOutlined />}>点击上传附件</Button>
                  </Upload>
              </Form.Item>

              <Form.Item>
                  <Button type="primary" htmlType="submit" size="large" loading={loading} block>
                      {id ? "保存修改" : "立即发布"}
                  </Button>
              </Form.Item>
          </Form>

          <FormScreen title="插入用户名片" open={isUserModalOpen} onCancel={() => setIsUserModalOpen(false)} footer={null} destroyOnClose>
                <UserLookup onPick={onSelectUser} />
          </FormScreen>
      </Card>
    </div>
  );
};

export default NoticePublish;
