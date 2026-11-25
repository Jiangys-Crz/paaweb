"use client";

import { Alert, Button, Card, Form, Input, Switch, message } from 'antd';
import { SaveOutlined } from '@ant-design/icons';
import axios from 'axios';
import { useCallback, useEffect, useState } from 'react';
import { describeRequestError } from '@/utils/errorMessage';

interface IdentityReviewSettings {
  enabled: boolean;
  endpoint: string | null;
  model: string | null;
  hasApiKey: boolean;
}

type SettingsFields = { enabled: boolean; endpoint: string; model: string; apiKey?: string };
type SettingsResponse<T> = { code: number; msg?: string; data?: T };

const settingsUrl = '/api/admin/system-config/identity-review';

async function readSettings(signal?: AbortSignal) {
  try {
    const { data } = await axios.get<SettingsResponse<IdentityReviewSettings>>(settingsUrl, { signal });
    if (signal?.aborted) return;
    if (data.code === 200 && data.data) return data.data;
    message.error(data.msg || '读取配置失败');
  } catch (error) {
    if (!signal?.aborted) message.error(describeRequestError(error, '读取配置失败'));
  }
}

export default function IdentityReviewSettingsPage() {
  const [form] = Form.useForm<SettingsFields>();
  const [settings, setSettings] = useState<IdentityReviewSettings>();
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const enabled = Form.useWatch('enabled', form);
  const endpoint = Form.useWatch('endpoint', form) || '';
  const endpointChanged = Boolean(settings && endpoint.trim() !== (settings.endpoint ?? ''));
  const canReuseKey = Boolean(settings?.hasApiKey && !endpointChanged);

  const applySettings = useCallback((saved: IdentityReviewSettings | undefined) => {
    setSettings(saved);
    if (!saved) return;
    form.setFieldsValue({
      enabled: saved.enabled,
      endpoint: saved.endpoint ?? '',
      model: saved.model ?? '',
      apiKey: '',
    });
  }, [form]);

  useEffect(() => {
    const request = new AbortController();
    void readSettings(request.signal).then(saved => {
      if (request.signal.aborted) return;
      applySettings(saved);
      setLoading(false);
    });
    return () => request.abort();
  }, [applySettings]);

  const save = async (values: SettingsFields) => {
    if (!settings || saving) return;
    setSaving(true);
    const fields = {
      enabled: values.enabled,
      endpoint: values.endpoint.trim(),
      model: values.model.trim(),
      apiKey: values.apiKey?.trim() || undefined,
    };
    try {
      const { data } = await axios.put<SettingsResponse<string>>(settingsUrl, fields);
      if (data.code === 200) {
        form.setFieldValue('apiKey', '');
        setSettings(undefined);
        message.success(data.data || '配置已保存并生效');
        applySettings(await readSettings());
      } else {
        message.error(data.msg || '配置保存失败');
      }
    } catch (error) {
      message.error(describeRequestError(error, '配置保存失败'));
    } finally {
      setSaving(false);
    }
  };

  return (
    <Card
      className="admin-sticky-save-card"
      title="实名认证 AI 审核"
      loading={loading}
      extra={<Button type="primary" icon={<SaveOutlined />} disabled={!settings} loading={saving} onClick={() => form.submit()}>保存配置</Button>}
    >
      <Alert
        showIcon
        type="info"
        title="启用后，学生提交的认证图片会发送至此 API 核对姓名和学号。调用失败时每隔 2 分钟重试，最多 5 次。"
        style={{ marginBottom: 24 }}
      />
      <Form form={form} layout="vertical" initialValues={{ enabled: false, endpoint: '', model: '' }} onFinish={save} disabled={!settings || saving}>
        <Form.Item name="enabled" label="启用 AI 审核" valuePropName="checked">
          <Switch checkedChildren="已启用" unCheckedChildren="未启用" />
        </Form.Item>
        <Form.Item
          name="endpoint"
          label="API 地址"
          extra="请输入 OpenAI 兼容的 Chat Completions 完整地址。"
          rules={[{ required: enabled, whitespace: true, message: '请输入 API 地址' }]}
        >
          <Input placeholder="https://api.example.com/v1/chat/completions" autoComplete="off" />
        </Form.Item>
        <Form.Item name="model" label="视觉模型" extra="模型需支持图片输入和 JSON 对象输出。" rules={[{ required: enabled, whitespace: true, message: '请输入模型名称' }]}>
          <Input autoComplete="off" />
        </Form.Item>
        <Form.Item
          name="apiKey"
          label="API Key"
          extra={canReuseKey ? '已配置。留空可继续使用当前密钥。' : endpointChanged && settings?.hasApiKey ? '更改 API 地址后，原密钥将被清除。' : undefined}
          rules={[{ required: enabled && !canReuseKey, whitespace: true, message: '请输入此 API 地址的密钥' }]}
        >
          <Input.Password autoComplete="new-password" />
        </Form.Item>
      </Form>
    </Card>
  );
}
