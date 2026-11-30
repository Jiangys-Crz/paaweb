"use client";

import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert, Button, Card, Col, DatePicker, Form, Input, InputNumber, List, Popconfirm,
  Row, Select, Space, Spin, Statistic, Switch, Table, Tag, Upload, message,
} from 'antd';
import {
  ArrowLeftOutlined, DeleteOutlined, DownloadOutlined, EditOutlined, FileExcelOutlined,
  FilePdfOutlined, PlusOutlined, ReloadOutlined, SearchOutlined, UnorderedListOutlined, UsergroupAddOutlined,
} from '@ant-design/icons';
import axios from 'axios';
import dayjs from 'dayjs';
import { useRouter } from 'next/navigation';
import CertificateTemplateDesigner, { CertificateTextBlock, defaultQrCodeBlock, defaultTemplateBlocks } from './CertificateTemplateDesigner';
import ImportValidationPreview, { ImportPreviewData } from '../components/ImportPreview';
import { downloadExcelTemplate, readExcelRows, rowsToTsv } from '@/utils/excelImport';
import { readStoredUser } from '@/utils/auth';

const grantRoot = '/admin/certificate-grant';
const grantApi = '/api/certificate/grant';

type TemplateSection = 'edit' | 'issue' | 'records' | 'identity-review';

type CertificateTemplate = {
  certificateTypeId: number | string;
  typeName: string;
  typeId: number;
  levelScope?: string;
  term: number;
  time?: string;
  urlId?: number | null;
  fontSize?: number;
  isTeam?: number;
  templateSchema?: string;
  ratingEnabled?: boolean;
};

type ListPage = { records: CertificateTemplate[]; total: number };
type ListFilters = { termId?: number; keyword: string; current: number; pageSize: number };

type CertificateTerm = { termId: number; termName: string };
type CertificateLevel = {
  levelId: number; levelType: string; rankType?: string; name?: string; baseRating?: number;
};

type IssuedRecord = {
  certificateDownloadId: number;
  certificateNo?: string;
  teamName?: string;
  customName?: string;
  realName?: string;
  userAccount?: string;
  levelScope?: string;
  awardName?: string;
  issueDate?: string;
  status?: string;
  createTime?: string;
};

type ApiResult<T> = { code: number; msg?: string; data: T };

type TemplateFields = {
  typeName: string; level: number; term: number; time: dayjs.Dayjs; fontSize?: number;
  isTeam: number; ratingEnabled: boolean;
};

function getErrorMessage(error: unknown, fallback: string) {
  if (axios.isAxiosError<ApiResult<unknown>>(error)) return error.response?.data?.msg || fallback;
  return error instanceof Error ? error.message : fallback;
}

function templatePath(templateId: number | string, section: TemplateSection) {
  return `${grantRoot}/${templateId}/${section}`;
}

const listFiltersKey = 'certificate-grant-list-filters';
const defaultListFilters: ListFilters = { keyword: '', current: 1, pageSize: 10 };

function readListFilters(): ListFilters {
  if (typeof window === 'undefined') return defaultListFilters;
  try {
    const stored = JSON.parse(sessionStorage.getItem(listFiltersKey) || '{}') as Partial<ListFilters>;
    return {
      termId: typeof stored.termId === 'number' ? stored.termId : undefined,
      keyword: typeof stored.keyword === 'string' ? stored.keyword : '',
      current: typeof stored.current === 'number' && Number.isSafeInteger(stored.current) && stored.current > 0 ? stored.current : 1,
      pageSize: typeof stored.pageSize === 'number' && [10, 20, 50, 100].includes(stored.pageSize) ? stored.pageSize : 10,
    };
  } catch {
    return defaultListFilters;
  }
}

type ImportPreview = {
  valid: boolean;
  certificateCount: number;
  recipientCount: number;
  rows: Array<{
    rowNumber: number;
    teamName?: string;
    awardName: string;
    awardNameEn?: string;
    customFields?: Record<string, string>;
    certificateNo: string;
    members: Array<{ name: string; studentId: string; school?: string }>;
  }>;
  errors: Array<{ rowNumber: number; columnName: string; message: string }>;
};

type LevelScopeOption = {
  label: string;
  value: number;
  levelType: string;
};

type IdentityReviewRow = {
  recordKey: string;
  userAccount?: string;
  realName?: string;
  schoolName?: string;
  userId?: number;
  context?: string;
};

type IdentityConfirmation = {
  recordKey: string;
  userId: number;
  school: string;
  numberId: string;
  realName: string;
};

const displayLevelScope = (levelScope?: string) => {
  if (!levelScope) return '-';
  if (levelScope.includes('校') && !levelScope.includes('市')) return '校（市）级';
  if (levelScope.includes('院')) return '院级';
  return levelScope;
};

const displayIssueStatus = (status?: string) => {
  if (status === 'revoked') return <Tag color="red">已撤回</Tag>;
  if (status === 'active') return <Tag color="green">有效</Tag>;
  return <Tag>旧版</Tag>;
};


function CertificateWorkspace({ title, backHref, backLabel = '返回模板列表', actions, children }: {
  title: string; backHref?: string; backLabel?: string; actions?: React.ReactNode; children: React.ReactNode;
}) {
  const router = useRouter();
  return (
    <Card>
      <header style={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', justifyContent: 'space-between', gap: 12, marginBottom: 20 }}>
        <h2 style={{ fontSize: 18, margin: 0, overflowWrap: 'anywhere' }}>{title}</h2>
        <Space wrap>
          {actions}
          {backHref && <Button icon={<ArrowLeftOutlined />} onClick={() => router.push(backHref)}>{backLabel}</Button>}
        </Space>
      </header>
      {children}
    </Card>
  );
}

function useCertificateOptions() {
  const [state, setState] = useState<{ terms: CertificateTerm[]; levels: CertificateLevel[] }>();
  const [error, setError] = useState('');
  const [request, setRequest] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    const options = { signal: controller.signal };
    void (async () => {
      try {
        const [termRes, levelRes] = await Promise.all([
          axios.get<ApiResult<CertificateTerm[]>>('/api/certificate/terms', options),
          axios.get<ApiResult<CertificateLevel[]>>('/api/certificate/levels', options),
        ]);
        if (termRes.data.code !== 200 || levelRes.data.code !== 200) throw new Error('学期或等级大类加载失败');
        setState({ terms: termRes.data.data || [], levels: levelRes.data.data || [] });
      } catch (error) {
        if (!controller.signal.aborted) setError(getErrorMessage(error, '学期或等级大类加载失败'));
      }
    })();
    return () => controller.abort();
  }, [request]);

  const { levelOptions, levelTypeById } = useMemo(() => {
    const representatives = new Map<string, CertificateLevel>();
    const levelTypeById: Record<number, string> = {};
    for (const level of state?.levels ?? []) {
      if (!level.levelType) continue;
      levelTypeById[level.levelId] = level.levelType;
      const current = representatives.get(level.levelType);
      const currentIsOther = (current?.rankType || current?.name || '').includes('其他');
      const candidateIsOther = (level.rankType || level.name || '').includes('其他');
      const currentScore = current?.baseRating ?? Number.MAX_SAFE_INTEGER;
      const candidateScore = level.baseRating ?? Number.MAX_SAFE_INTEGER;
      if (!current || (candidateIsOther && !currentIsOther) || (candidateIsOther === currentIsOther && candidateScore < currentScore)) {
        representatives.set(level.levelType, level);
      }
    }
    const levelOptions: LevelScopeOption[] = Array.from(representatives.values(), level => ({
      label: displayLevelScope(level.levelType), value: level.levelId, levelType: level.levelType,
    }));
    return { levelOptions, levelTypeById };
  }, [state]);

  return {
    terms: state?.terms ?? [],
    levelOptions,
    levelTypeById,
    loading: !state && !error,
    error,
    retry: () => { setError(''); setRequest(count => count + 1); },
  };
}

function WorkspaceError({ description, onRetry }: { description: string; onRetry?: () => void }) {
  return (
    <Alert
      type="error" showIcon title={description}
      action={onRetry && <Button size="small" onClick={onRetry}>重试</Button>}
    />
  );
}

function TemplateList() {
  const router = useRouter();
  const { terms, levelOptions, levelTypeById, error: optionsError, retry } = useCertificateOptions();
  const [list, setList] = useState<ListPage>({ records: [], total: 0 });
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [filters, setFilters] = useState(readListFilters);
  const [request, setRequest] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    void (async () => {
      setLoading(true);
      setError('');
      try {
        const res = await axios.get<ApiResult<ListPage>>(`${grantApi}/template/list`, {
          params: { current: filters.current, size: filters.pageSize, termId: filters.termId, keyword: filters.keyword },
          signal: controller.signal,
        });
        if (res.data.code !== 200) throw new Error(res.data.msg || '证书模板加载失败');
        setList(res.data.data);
      } catch (error) {
        if (!controller.signal.aborted) setError(getErrorMessage(error, '证书模板加载失败'));
      } finally {
        if (!controller.signal.aborted) setLoading(false);
      }
    })();
    return () => controller.abort();
  }, [filters, request]);

  const changeFilters = (patch: Partial<ListFilters>) => {
    const next = { ...filters, ...patch };
    setFilters(next);
    try { sessionStorage.setItem(listFiltersKey, JSON.stringify(next)); } catch { /* Browser storage may be unavailable. */ }
  };

  const columns = [
    { title: 'ID', dataIndex: 'certificateTypeId', width: 64 },
    { title: '证书名称', dataIndex: 'typeName', width: 210 },
    { title: '等级大类', render: (_: unknown, record: CertificateTemplate) => (
      <Tag color="blue">{displayLevelScope(record.levelScope || levelOptions.find(item => item.value === record.typeId)?.levelType || levelTypeById[record.typeId])}</Tag>
    ) },
    { title: '类型', dataIndex: 'isTeam', width: 90, render: (value: number) => value === 1 ? <Tag color="purple">团队</Tag> : <Tag color="green">个人</Tag> },
    { title: 'Rating积分', dataIndex: 'ratingEnabled', width: 110, render: (value: boolean) => value === false ? <Tag>不参与</Tag> : <Tag color="gold">参与</Tag> },
    { title: '所属学期', dataIndex: 'term', render: (termId: number) => terms.find(item => item.termId === termId)?.termName || termId },
    { title: '落款日期', dataIndex: 'time', render: (value?: string) => value ? dayjs(value).format('YYYY-MM-DD') : '-' },
    { title: '模板版本', dataIndex: 'templateSchema', render: (value?: string) => value ? <Tag color="cyan">占位符模板</Tag> : <Tag>旧版表单域</Tag> },
    { title: '操作', width: 270, render: (_: unknown, record: CertificateTemplate) => (
      <Space size="small">
        <Button type="primary" ghost size="small" icon={<UsergroupAddOutlined />} onClick={() => router.push(templatePath(record.certificateTypeId, 'issue'))}>发放</Button>
        <Button size="small" icon={<UnorderedListOutlined />} onClick={() => router.push(templatePath(record.certificateTypeId, 'records'))}>名单</Button>
        <Button size="small" icon={<EditOutlined />} onClick={() => router.push(templatePath(record.certificateTypeId, 'edit'))}>编辑</Button>
      </Space>
    ) },
  ];

  return (
    <CertificateWorkspace title="证书发放管理" actions={(
      <Space wrap>
        <Button onClick={() => router.push(`${grantRoot}/identity-review`)}>历史归属确认</Button>
        <Button type="primary" icon={<PlusOutlined />} onClick={() => router.push(`${grantRoot}/new`)}>新建模板</Button>
      </Space>
    )}>
      <Space orientation="vertical" size="middle" style={{ width: '100%' }}>
        <Space wrap>
          <Select placeholder="筛选学期" style={{ width: 150 }} allowClear value={filters.termId} onChange={termId => changeFilters({ termId, current: 1 })} options={terms.map(item => ({ label: item.termName, value: item.termId }))} />
          <Input.Search placeholder="搜索证书名称" allowClear defaultValue={filters.keyword} onSearch={keyword => changeFilters({ keyword: keyword.trim(), current: 1 })} style={{ width: 210 }} />
        </Space>
        {optionsError && <WorkspaceError description={optionsError} onRetry={retry} />}
        {error && <WorkspaceError description={error} onRetry={() => setRequest(count => count + 1)} />}
        <Table
          dataSource={list.records} columns={columns} rowKey="certificateTypeId" loading={loading} scroll={{ x: 1100 }}
          pagination={{
            current: filters.current,
            pageSize: filters.pageSize,
            total: list.total,
            showSizeChanger: true,
            onChange: (current, pageSize) => changeFilters({ current, pageSize }),
          }}
        />
      </Space>
    </CertificateWorkspace>
  );
}

function TemplateEditor({ record }: { record?: CertificateTemplate }) {
  const options = useCertificateOptions();
  const isEditMode = Boolean(record);
  const title = isEditMode ? '编辑证书模板' : '新建证书模板';
  if (options.loading || options.error) {
    return (
      <CertificateWorkspace title={title} backHref={grantRoot}>
        {options.error ? <WorkspaceError description={options.error} onRetry={options.retry} /> : <Spin />}
      </CertificateWorkspace>
    );
  }
  return <TemplateEditorForm record={record} options={options} title={title} />;
}

function readInitialTemplate(record?: CertificateTemplate) {
  let version = 3;
  let blocks: CertificateTextBlock[] = [];
  let qrCode = defaultQrCodeBlock();
  if (record?.templateSchema) {
    try {
      const schema = JSON.parse(record.templateSchema) as {
        version?: number; blocks?: CertificateTextBlock[]; qrCode?: Partial<typeof qrCode>;
      };
      version = schema.version === 3 ? 3 : 2;
      blocks = (schema.blocks || []).map(block => ({ ...block, bold: block.bold === true, underline: block.underline === true }));
      qrCode = { ...qrCode, ...schema.qrCode };
    } catch {
      blocks = [];
    }
  }
  if (blocks.length === 0 && !qrCode.enabled) blocks = defaultTemplateBlocks(record?.isTeam === 1);
  return { version, blocks, qrCode };
}

function TemplateEditorForm({ record, options: { terms, levelOptions, levelTypeById }, title }: {
  record?: CertificateTemplate; options: ReturnType<typeof useCertificateOptions>; title: string;
}) {
  const router = useRouter();
  const [initialTemplate] = useState(() => readInitialTemplate(record));
  const [templateFileId, setTemplateFileId] = useState(record?.urlId || null);
  const [templateBlocks, setTemplateBlocks] = useState(initialTemplate.blocks);
  const initialTemplateBlocks = useRef(initialTemplate.blocks);
  const [templateQrCode, setTemplateQrCode] = useState(initialTemplate.qrCode);
  const [templateSaving, setTemplateSaving] = useState(false);
  const [templatePreviewing, setTemplatePreviewing] = useState(false);
  const [form] = Form.useForm<TemplateFields>();
  const [user] = useState(readStoredUser);
  const isEditMode = Boolean(record);
  const watchedIsTeam = Form.useWatch('isTeam', form) === 1;
  const watchedIssueDate = Form.useWatch('time', form);
  const previewIssueDate = (watchedIssueDate || dayjs()).format('YYYY-MM-DD');
  const scope = record?.levelScope || (record && levelTypeById[record.typeId]);
  const initialValues = {
    typeName: record?.typeName,
    level: levelOptions.find(item => item.levelType === scope)?.value ?? record?.typeId,
    term: record?.term,
    time: record?.time ? dayjs(record.time) : undefined,
    fontSize: record?.fontSize || 24,
    isTeam: record?.isTeam || 0,
    ratingEnabled: record?.ratingEnabled !== false,
  };

  const onCertificateKindChange = (value: number) => {
    if (record || templateBlocks !== initialTemplateBlocks.current) return;
    const next = defaultTemplateBlocks(value === 1);
    initialTemplateBlocks.current = next;
    setTemplateBlocks(next);
  };

  const templateSchemaPayload = () => JSON.stringify({ version: initialTemplate.version, blocks: templateBlocks, qrCode: templateQrCode });

  const saveTemplate = async (values: TemplateFields) => {
    if (!templateFileId) return message.error('请先上传 PDF 模板文件');
    if (templateBlocks.length === 0 && !templateQrCode.enabled) return message.error('请至少添加一个文字块或二维码');
    setTemplateSaving(true);
    try {
      const selectedLevel = levelOptions.find(item => item.value === values.level);
      const payload = {
        certificateTypeId: record?.certificateTypeId,
        typeName: values.typeName,
        typeId: values.level,
        levelScope: selectedLevel?.levelType,
        term: values.term,
        time: values.time.format('YYYY-MM-DD'),
        fontSize: Number(values.fontSize || initialValues.fontSize),
        isTeam: values.isTeam,
        ratingEnabled: values.ratingEnabled !== false,
        updateUserId: user?.userId,
        urlId: templateFileId,
        templateSchema: templateSchemaPayload(),
      };
      const res = await axios.post<ApiResult<unknown>>(`${grantApi}/template/${isEditMode ? 'update' : 'add'}`, payload);
      if (res.data.code !== 200) throw new Error(res.data.msg || '模板保存失败');
      message.success(isEditMode ? '模板已更新' : '模板已创建');
      router.push(grantRoot);
    } catch (error) {
      message.error(getErrorMessage(error, '模板保存失败，请稍后重试'));
    } finally {
      setTemplateSaving(false);
    }
  };

  const downloadExamplePdf = async () => {
    if (!templateFileId) return message.warning('请先上传 PDF 模板');
    setTemplatePreviewing(true);
    try {
      const res = await axios.post<Blob>(`${grantApi}/template/preview`, {
        fileId: templateFileId, templateSchema: templateSchemaPayload(), isTeam: watchedIsTeam ? 1 : 0, issueDate: previewIssueDate,
      }, { responseType: 'blob' });
      const url = URL.createObjectURL(res.data);
      const link = document.createElement('a');
      link.href = url;
      link.download = '证书模板示例.pdf';
      link.click();
      window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
    } catch (error) {
      const response = axios.isAxiosError(error) ? error.response?.data : undefined;
      message.error((response instanceof Blob ? await response.text() : '') || '预览生成失败');
    } finally {
      setTemplatePreviewing(false);
    }
  };

  return (
    <CertificateWorkspace title={title} backHref={grantRoot}>
        <Form form={form} layout="vertical" initialValues={initialValues} onFinish={saveTemplate}>
          <Row gutter={16}>
            <Col xs={24} sm={12} lg={8}><Form.Item name="typeName" label="证书名称" rules={[{ required: true, message: '请输入证书名称' }]}><Input /></Form.Item></Col>
            <Col xs={24} sm={12} lg={6}><Form.Item name="level" label="等级大类" rules={[{ required: true, message: '请选择等级大类' }]}><Select options={levelOptions.map(item => ({ label: item.label, value: item.value }))} placeholder="选择国家级/省级/校（市）级/院级" /></Form.Item></Col>
            <Col xs={24} sm={12} lg={5}><Form.Item name="term" label="所属学期" rules={[{ required: true, message: '请选择学期' }]}><Select options={terms.map(item => ({ label: item.termName, value: item.termId }))} /></Form.Item></Col>
            <Col xs={24} sm={12} lg={5}><Form.Item name="time" label="落款日期" rules={[{ required: true, message: '请选择日期' }]}><DatePicker style={{ width: '100%' }} /></Form.Item></Col>
          </Row>
          <Row gutter={16} align="middle">
            <Col xs={24} sm={12} lg={6}>
              <Form.Item name="isTeam" label="证书类型" rules={[{ required: true }]}>
                <Select onChange={onCertificateKindChange} options={[{ label: '个人证书', value: 0 }, { label: '团队证书', value: 1 }]} />
              </Form.Item>
            </Col>
            <Col xs={24} sm={12} lg={8}>
              <Form.Item label={isEditMode ? '更换 PDF 底图（可选）' : 'PDF 底图'} required={!isEditMode}>
                <Upload
                  action="/api/file/upload"
                  accept=".pdf"
                  maxCount={1}
                  withCredentials
                  data={{ uploaderId: user?.userId, uploadType: 'certificate_template' }}
                  onChange={({ file }) => {
                    if (file.status === 'done') {
                      const response = file.response;
                      if (response?.code === 200) setTemplateFileId(Number(response.data));
                      else message.error(response?.msg || 'PDF 上传失败');
                    } else if (file.status === 'error') {
                      message.error(file.response?.msg || 'PDF 上传失败');
                    }
                  }}
                >
                  <Button icon={<FilePdfOutlined />}>{templateFileId ? '重新上传 PDF' : '上传 PDF 模板'}</Button>
                </Upload>
                <div style={{ color: '#8c8c8c', fontSize: 12, marginTop: 6 }}>证书模板 PDF 必须且只能包含 1 页。</div>
              </Form.Item>
            </Col>
            <Col xs={24} sm={12} lg={4}>
              <Form.Item
                name="ratingEnabled"
                label="参与 Rating 积分"
                valuePropName="checked"
                tooltip="关闭后，该模板下已发放和后续发放的证书均不计入 Rating。"
              >
                <Switch checkedChildren="参与" unCheckedChildren="不参与" />
              </Form.Item>
            </Col>
            <Col xs={24} sm={12} lg={6} style={{ textAlign: 'right' }}>
              <Space wrap>
                <Button icon={<DownloadOutlined />} loading={templatePreviewing} onClick={downloadExamplePdf}>下载示例 PDF</Button>
                <Button type="primary" htmlType="submit" loading={templateSaving}>保存模板</Button>
              </Space>
            </Col>
          </Row>
          <CertificateTemplateDesigner
            fileId={templateFileId}
            blocks={templateBlocks}
            onChange={setTemplateBlocks}
            qrCode={templateQrCode}
            onQrCodeChange={setTemplateQrCode}
            isTeam={watchedIsTeam}
            issueDate={previewIssueDate}
            schemaVersion={initialTemplate.version}
          />
        </Form>
    </CertificateWorkspace>
  );
}

function CertificateIssuance({ template }: { template: CertificateTemplate }) {
  const router = useRouter();
  const [importFile, setImportFile] = useState<File | null>(null);
  const [importPreview, setImportPreview] = useState<ImportPreview | null>(null);
  const [importLoading, setImportLoading] = useState(false);
  const [issueLoading, setIssueLoading] = useState(false);
  const [legacyImportRows, setLegacyImportRows] = useState<string[][]>([]);
  const [legacyImportPreview, setLegacyImportPreview] = useState<ImportPreviewData | null>(null);
  const [success, setSuccess] = useState<string | null>(null);

  const finishIssuance = (summary?: string) => {
    setImportFile(null);
    setImportPreview(null);
    setLegacyImportRows([]);
    setLegacyImportPreview(null);
    setSuccess(summary || '证书发放完成');
  };

  const previewImport = async (file: File) => {
    setImportFile(file);
    setImportPreview(null);
    setImportLoading(true);
    try {
      const data = new FormData();
      data.append('typeId', String(template.certificateTypeId));
      data.append('file', file);
      const res = await axios.post<ApiResult<ImportPreview>>(`${grantApi}/import/preview`, data);
      if (res.data.code !== 200) throw new Error(res.data.msg || 'Excel 预检失败');
      setImportPreview(res.data.data);
      if (res.data.data.valid) message.success('Excel 预检通过，请核对后确认签发');
    } catch (error) {
      message.error(getErrorMessage(error, 'Excel 预检失败'));
    } finally {
      setImportLoading(false);
    }
  };

  const issueImport = async () => {
    if (!importFile || !importPreview?.valid || issueLoading) return;
    setIssueLoading(true);
    try {
      const data = new FormData();
      data.append('typeId', String(template.certificateTypeId));
      data.append('file', importFile);
      const res = await axios.post<ApiResult<{ message?: string }>>(`${grantApi}/import/distribute`, data);
      if (res.data.code !== 200) throw new Error(res.data.msg || '证书签发失败');
      finishIssuance(res.data.data.message);
    } catch (error) {
      message.error(getErrorMessage(error, '证书签发失败'));
    } finally {
      setIssueLoading(false);
    }
  };

  const grantLegacyTemplate = async () => {
    if (!legacyImportRows.length) return message.warning('请先上传填写好的 Excel 文件');
    if (issueLoading) return;
    setIssueLoading(true);
    try {
      const confirming = Boolean(legacyImportPreview);
      const res = await axios.post<ApiResult<ImportPreviewData | { message?: string } | string>>(`${grantApi}/distribute`, {
        typeId: template.certificateTypeId, studentIds: rowsToTsv(legacyImportRows), preview: !confirming,
      });
      if (res.data.code !== 200) throw new Error(res.data.msg || '发放失败');
      if (!confirming) {
        setLegacyImportPreview(res.data.data as ImportPreviewData);
        return;
      }
      const result = res.data.data;
      finishIssuance(typeof result === 'string' ? result : 'message' in result ? result.message : undefined);
    } catch (error) {
      message.error(getErrorMessage(error, '发放失败'));
    } finally {
      setIssueLoading(false);
    }
  };

  const legacyHeaders = template.isTeam === 1
    ? Array.from({ length: 10 }, (_, index) => [`队员${index + 1}姓名`, `队员${index + 1}学号`, `队员${index + 1}学校`]).flat()
    : ['姓名', '学号', '学校'];

  const selectLegacyImportFile = async (file: File) => {
    try {
      const rows = await readExcelRows(file, legacyHeaders);
      if (!rows.length) {
        message.warning('Excel 中没有待导入数据');
        return false;
      }
      setLegacyImportRows(rows);
      setLegacyImportPreview(null);
      message.success(`已读取 ${rows.length} 条数据，请上传校验`);
    } catch (error) {
      message.error(getErrorMessage(error, 'Excel 读取失败'));
    }
    return false;
  };

  const importColumns = [
    { title: 'Excel行', dataIndex: 'rowNumber', width: 80 },
    { title: '队伍名称', dataIndex: 'teamName', render: (value: string) => value || '-' },
    { title: '获奖人', dataIndex: 'members', render: (members: ImportPreview['rows'][number]['members']) => members.map(item => `${item.name}（${item.studentId}${item.school ? `·${item.school}` : ''}）`).join('、') },
    { title: '奖项中文名', dataIndex: 'awardName' },
    { title: '奖项英文名', dataIndex: 'awardNameEn', render: (value?: string) => value || '—' },
    { title: '编号', dataIndex: 'certificateNo' },
  ];


  return (
    <CertificateWorkspace
      title={`批量发放：${template.typeName}`} backHref={grantRoot}
      actions={<Button icon={<UnorderedListOutlined />} onClick={() => router.push(templatePath(template.certificateTypeId, 'records'))}>查看发放名单</Button>}
    >
      {success ? (
        <Alert title="证书签发完成" description={success} type="success" showIcon
          action={<Button size="small" onClick={() => setSuccess(null)}>继续发放</Button>} />
      ) : (
        <>
        {template.templateSchema ? (
          <>
            <Alert
              type="info"
              showIcon
              title="一行对应一张证书；团队人数可在 1–10 人之间变化"
              description={(
                <>
                  <div>个人必填姓名、学号、学校。团队必填队伍名称和至少一组队员姓名、学号、学校。</div>
                  <div>两种表格都必填奖项中文名和编号，奖项英文名可留空。旧表头「奖项」仍可用。模板里有 &lt;zdy&gt; 时，可增加表头为 zdy 的一列，缺列或空单元格会填空。</div>
                  <div>编号按文本读取并全库唯一。同一个人或队伍的同一奖项只能签发一次。未匹配到账号的获奖人可正常签发，注册后自动关联。</div>
                </>
              )}
              style={{ marginBottom: 16 }}
            />
            <Space wrap style={{ marginBottom: 16 }}>
              <Button icon={<DownloadOutlined />} href={`${grantApi}/import/template/personal`}>下载个人模板</Button>
              <Button icon={<DownloadOutlined />} href={`${grantApi}/import/template/team`}>下载团队模板</Button>
            </Space>
            <Upload.Dragger
              accept=".xlsx,.xls"
              maxCount={1}
              beforeUpload={(file) => { previewImport(file); return false; }}
              onRemove={() => { setImportFile(null); setImportPreview(null); }}
              disabled={importLoading || issueLoading}
            >
              <p className="ant-upload-drag-icon"><FileExcelOutlined /></p>
              <p className="ant-upload-text">点击或拖入 Excel 发放名单</p>
              <p className="ant-upload-hint">建议直接使用对应模板填写；奖项和编号会写入每张证书的签发记录</p>
            </Upload.Dragger>

            {importLoading && <Alert type="info" showIcon title="正在预检工作簿……" style={{ marginTop: 16 }} />}
            {importPreview && (
              <div style={{ marginTop: 18 }}>
                <Row gutter={16} style={{ marginBottom: 16 }}>
                  <Col xs={12} md={6}><Statistic title="证书数量" value={importPreview.certificateCount} /></Col>
                  <Col xs={12} md={6}><Statistic title="获奖人数" value={importPreview.recipientCount} /></Col>
                  <Col xs={24} md={12}>
                    <Alert type={importPreview.valid ? 'success' : 'error'} showIcon title={importPreview.valid ? '预检通过，可以签发' : `发现 ${importPreview.errors.length} 个问题，尚未写入数据库`} />
                  </Col>
                </Row>
                {importPreview.errors.length > 0 && (
                  <List
                    size="small"
                    bordered
                    header="需要修正的问题"
                    dataSource={importPreview.errors}
                    renderItem={item => <List.Item><Tag color="red">第 {item.rowNumber} 行</Tag><b>{item.columnName}</b>：{item.message}</List.Item>}
                    style={{ maxHeight: 220, overflowY: 'auto', marginBottom: 16 }}
                  />
                )}
                {importPreview.rows.length > 0 && (
                  <Table
                    size="small"
                    rowKey="rowNumber"
                    columns={importColumns}
                    dataSource={importPreview.rows}
                    pagination={{ pageSize: 8 }}
                    scroll={{ x: 950 }}
                    expandable={importPreview.rows.some(row => Object.keys(row.customFields || {}).length > 0) ? {
                      rowExpandable: row => Object.keys(row.customFields || {}).length > 0,
                      expandedRowRender: row => (
                        <dl style={{ display: 'grid', gridTemplateColumns: 'minmax(120px, 25%) 1fr', gap: '4px 12px', margin: 0, overflowWrap: 'anywhere' }}>
                          {Object.entries(row.customFields || {}).map(([header, value]) => (
                            <React.Fragment key={header}><dt>{header}</dt><dd style={{ margin: 0 }}>{value}</dd></React.Fragment>
                          ))}
                        </dl>
                      ),
                    } : undefined}
                  />
                )}
                <Popconfirm
                  title={`确认签发 ${importPreview.certificateCount} 张证书吗？`}
                  description="签发后编号立即进入真伪查询库。"
                  disabled={!importPreview.valid}
                  onConfirm={issueImport}
                >
                  <Button type="primary" size="large" block disabled={!importPreview.valid} loading={issueLoading}>确认签发并写入验真库</Button>
                </Popconfirm>
              </div>
            )}
          </>
        ) : (
          <>
            <Alert type="warning" showIcon title="这是旧版 PDF 表单域模板" description="旧模板可以继续按原方式发放和下载，但不会生成可查验编号。建议先编辑模板并配置占位符，再使用 Excel 发放。" style={{ marginBottom: 16 }} />
            <Space wrap>
              <Button icon={<DownloadOutlined />} onClick={() => downloadExcelTemplate({
                fileName: template.isTeam === 1 ? '旧版团队证书发放模板.xlsx' : '旧版个人证书发放模板.xlsx',
                headers: legacyHeaders,
                examples: template.isTeam === 1
                  ? [["张三", "20240001", "示例大学", "李四", "20240002", "示例理工大学"]]
                  : [["张三", "20240001", "示例大学"]],
              })}>下载 Excel 模板</Button>
              <Upload accept=".xlsx,.xls" maxCount={1} beforeUpload={(file) => selectLegacyImportFile(file as File)} onRemove={() => { setLegacyImportRows([]); setLegacyImportPreview(null); }}>
                <Button icon={<FileExcelOutlined />}>选择填写好的 Excel</Button>
              </Upload>
            </Space>
            {legacyImportRows.length > 0 && <div style={{ marginTop: 8, color: '#666' }}>已读取 {legacyImportRows.length} 条数据</div>}
            {legacyImportPreview && <ImportValidationPreview data={legacyImportPreview} />}
            <Button type="primary" block size="large" loading={issueLoading} onClick={grantLegacyTemplate} style={{ marginTop: 16 }}>{legacyImportPreview ? '确认发放可用数据' : '上传并校验'}</Button>
          </>
        )}
        </>
      )}
    </CertificateWorkspace>
  );
}

function CertificateRecords({ template }: { template: CertificateTemplate }) {
  const router = useRouter();
  const [issuedList, setIssuedList] = useState<IssuedRecord[]>([]);
  const [issuedLoading, setIssuedLoading] = useState(true);
  const [error, setError] = useState('');
  const [request, setRequest] = useState(0);
  const [listSearchText, setListSearchText] = useState('');
  const [selectedGrantIds, setSelectedGrantIds] = useState<React.Key[]>([]);

  const refresh = () => setRequest(count => count + 1);
  useEffect(() => {
    const controller = new AbortController();
    void (async () => {
      setIssuedLoading(true);
      setError('');
      try {
        const res = await axios.get<ApiResult<IssuedRecord[]>>(`${grantApi}/record/list`, {
          params: { typeId: template.certificateTypeId }, signal: controller.signal,
        });
        if (res.data.code !== 200) throw new Error(res.data.msg || '发放名单加载失败');
        setIssuedList(res.data.data || []);
      } catch (error) {
        if (!controller.signal.aborted) setError(getErrorMessage(error, '发放名单加载失败'));
      } finally {
        if (!controller.signal.aborted) setIssuedLoading(false);
      }
    })();
    return () => controller.abort();
  }, [template.certificateTypeId, request]);

  const revoke = async (grantId: number) => {
    try {
      const res = await axios.post<ApiResult<string>>(`${grantApi}/revoke/${grantId}`);
      if (res.data.code !== 200) throw new Error(res.data.msg || '撤回失败');
      message.success(res.data.data || '撤回成功');
      setSelectedGrantIds(ids => ids.filter(id => id !== grantId));
      refresh();
    } catch (error) {
      message.error(getErrorMessage(error, '撤回失败'));
    }
  };

  const batchRevoke = async () => {
    try {
      const res = await axios.post<ApiResult<string>>(`${grantApi}/revoke/batch`, selectedGrantIds);
      if (res.data.code !== 200) throw new Error(res.data.msg || '批量撤回失败');
      message.success(res.data.data || '批量撤回成功');
      setSelectedGrantIds([]);
      refresh();
    } catch (error) {
      message.error(getErrorMessage(error, '批量撤回失败'));
    }
  };

  const filteredIssuedList = useMemo(() => {
    const keyword = listSearchText.trim();
    if (!keyword) return issuedList;
    return issuedList.filter(item => [item.userAccount, item.realName, item.customName, item.certificateNo, item.levelScope, item.status]
      .some(value => String(value || '').includes(keyword)));
  }, [issuedList, listSearchText]);

  const issuedColumns = [
    { title: '证书编号', dataIndex: 'certificateNo', width: 180, render: (value: string) => value || <Tag>旧证书无编号</Tag> },
    { title: '队伍/姓名', dataIndex: 'teamName', render: (value: string, record: IssuedRecord) => value || record.customName || record.realName },
    { title: '获奖人学号', dataIndex: 'userAccount', ellipsis: true },
    { title: '等级大类', dataIndex: 'levelScope', render: (value: string) => value ? <Tag color="blue">{displayLevelScope(value)}</Tag> : '-' },
    { title: '奖项', dataIndex: 'awardName', render: (value: string) => value || '-' },
    { title: '落款日期', dataIndex: 'issueDate', render: (value: string) => value || '-' },
    { title: '状态', dataIndex: 'status', render: displayIssueStatus },
    { title: '发放时间', dataIndex: 'createTime', render: (value: string) => value ? dayjs(value).format('YYYY-MM-DD HH:mm') : '-' },
    {
      title: '操作', width: 90, render: (_: unknown, record: IssuedRecord) => (
        record.status === 'revoked' ? <Tag>不可操作</Tag> : (
          <Popconfirm title="撤回后该编号会显示为无效，确定继续吗？" onConfirm={() => revoke(record.certificateDownloadId)}>
            <Button danger size="small" icon={<DeleteOutlined />}>撤回</Button>
          </Popconfirm>
        )
      ),
    },
  ];



  return (
    <CertificateWorkspace
      title={`发放名单：${template.typeName}`} backHref={grantRoot}
      actions={<Button icon={<UsergroupAddOutlined />} onClick={() => router.push(templatePath(template.certificateTypeId, 'issue'))}>批量发放</Button>}
    >
        <Space wrap style={{ marginBottom: 16, width: '100%', justifyContent: 'space-between' }}>
          <Input placeholder="搜索编号、姓名或学号" prefix={<SearchOutlined />} value={listSearchText} onChange={event => setListSearchText(event.target.value)} allowClear style={{ width: 260 }} />
          <Space wrap>
            {selectedGrantIds.length > 0 && <Popconfirm title={`确定撤回选中的 ${selectedGrantIds.length} 张证书吗？`} onConfirm={batchRevoke}><Button danger icon={<DeleteOutlined />}>批量撤回</Button></Popconfirm>}
            <Button onClick={() => router.push(templatePath(template.certificateTypeId, 'identity-review'))}>历史归属确认</Button>
            <Button icon={<ReloadOutlined />} onClick={refresh}>刷新</Button>
          </Space>
        </Space>
        {error && <WorkspaceError description={error} onRetry={refresh} />}
        <Table
          dataSource={filteredIssuedList}
          columns={issuedColumns}
          rowKey="certificateDownloadId"
          loading={issuedLoading}
          size="small"
          scroll={{ x: 1100 }}
          rowSelection={{
            selectedRowKeys: selectedGrantIds,
            onChange: setSelectedGrantIds,
            getCheckboxProps: (record: IssuedRecord) => ({ disabled: record.status === 'revoked' }),
          }}
        />
    </CertificateWorkspace>
  );
}

function CertificateIdentityReview({ template }: { template?: CertificateTemplate }) {
  const [identityRows, setIdentityRows] = useState<IdentityReviewRow[]>([]);
  const [identityLoading, setIdentityLoading] = useState(true);
  const [identitySaving, setIdentitySaving] = useState(false);
  const [error, setError] = useState('');
  const [request, setRequest] = useState(0);
  const [identityForm] = Form.useForm<IdentityConfirmation>();
  const identityReviewTypeId = template?.certificateTypeId;

  const refresh = () => setRequest(count => count + 1);
  useEffect(() => {
    const controller = new AbortController();
    void (async () => {
      setIdentityLoading(true);
      setError('');
      try {
        const res = await axios.get<ApiResult<IdentityReviewRow[]>>(`${grantApi}/identity-review/list`, {
          params: { typeId: identityReviewTypeId }, signal: controller.signal,
        });
        if (res.data.code !== 200) throw new Error(res.data.msg || '待确认记录加载失败');
        setIdentityRows(res.data.data || []);
      } catch (error) {
        if (!controller.signal.aborted) setError(getErrorMessage(error, '待确认记录加载失败'));
      } finally {
        if (!controller.signal.aborted) setIdentityLoading(false);
      }
    })();
    return () => controller.abort();
  }, [identityReviewTypeId, request]);

  const confirmIdentity = async (values: IdentityConfirmation) => {
    if (identitySaving || identityLoading) return;
    setIdentitySaving(true);
    try {
      const res = await axios.post<ApiResult<string>>(`${grantApi}/identity-review/confirm`, values);
      if (res.data.code !== 200) throw new Error(res.data.msg || '证书归属确认失败');
      message.success('证书归属已确认');
      setIdentityRows(rows => rows.filter(row => row.recordKey !== values.recordKey));
      identityForm.resetFields();
      refresh();
    } catch (error) {
      message.error(getErrorMessage(error, '确认请求失败，请刷新列表核实'));
    } finally {
      setIdentitySaving(false);
    }
  };


  return (
    <CertificateWorkspace
      title="历史证书及申请材料归属确认"
      backHref={template ? templatePath(template.certificateTypeId, 'records') : grantRoot}
      backLabel={template ? '返回发放名单' : '返回模板列表'}
    >
      {identityLoading && <Spin />}
      {error && <WorkspaceError description={error} onRetry={refresh} />}
        <Alert type="warning" showIcon description={`包含${identityReviewTypeId === undefined ? '全部' : '当前模板的'}官方证书和所有已审核通过的证书申请材料。请先核对原始获奖名单及实名材料；缺失学校或身份不匹配的记录不会自动进入个人证书、荣誉墙和评分。确认操作会记录审计。`} style={{ marginBottom: 16 }} />
        {!identityLoading && !error && identityRows.length === 0 && <Alert type="info" description="当前没有需要确认归属的记录。" style={{ marginBottom: 16 }} />}
        <Form form={identityForm} layout="vertical" disabled={identitySaving || identityLoading} onFinish={confirmIdentity}>
          <Form.Item name="recordKey" label="待确认的获奖记录" rules={[{ required: true, message: '请选择待确认记录' }]}>
            <Select options={identityRows.map(row => ({ value: row.recordKey, label: `${row.context || row.recordKey} · ${row.realName || '缺少姓名'} · ${row.userAccount || '缺少学号'} · ${row.schoolName || '缺少学校'}` }))} onChange={recordKey => {
              const row = identityRows.find(item => item.recordKey === recordKey);
              identityForm.setFieldsValue({ userId: undefined, school: row?.schoolName || '', numberId: row?.userAccount || '', realName: row?.realName || '' });
            }} />
          </Form.Item>
          <Form.Item name="userId" label="已实名审核通过的用户编号" rules={[{ required: true }]}><InputNumber min={1} precision={0} style={{ width: '100%' }} /></Form.Item>
          <Form.Item name="school" label="学校完整名称" rules={[{ required: true, whitespace: true }]}><Input /></Form.Item>
          <Form.Item name="numberId" label="学号" rules={[{ required: true, whitespace: true }]}><Input /></Form.Item>
          <Form.Item name="realName" label="实名姓名" rules={[{ required: true, whitespace: true }]}><Input /></Form.Item>
          <Button type="primary" htmlType="submit" loading={identitySaving} disabled={!identityRows.length}>已核实材料，确认归属</Button>
        </Form>
    </CertificateWorkspace>
  );
}

function TemplateRoute({ templateId, section }: { templateId: string; section: TemplateSection }) {
  const [template, setTemplate] = useState<CertificateTemplate>();
  const [error, setError] = useState('');
  const [request, setRequest] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    void (async () => {
      try {
        const res = await axios.get<ApiResult<ListPage>>(`${grantApi}/template/list`, {
          params: { current: 1, size: 1, certificateTypeId: templateId }, signal: controller.signal,
        });
        if (res.data.code !== 200) throw new Error(res.data.msg || '证书模板加载失败');
        const record = res.data.data.records.find(item => String(item.certificateTypeId) === templateId);
        if (!record) throw new Error('证书模板不存在');
        setTemplate(record);
      } catch (error) {
        if (!controller.signal.aborted) setError(getErrorMessage(error, '证书模板加载失败'));
      }
    })();
    return () => controller.abort();
  }, [request, templateId]);

  if (!template) {
    return (
      <CertificateWorkspace title="证书模板" backHref={grantRoot}>
        {error ? <WorkspaceError description={error} onRetry={() => { setError(''); setRequest(count => count + 1); }} /> : <Spin />}
      </CertificateWorkspace>
    );
  }
  if (section === 'edit') return <TemplateEditor record={template} />;
  if (section === 'issue') return <CertificateIssuance template={template} />;
  if (section === 'records') return <CertificateRecords template={template} />;
  return <CertificateIdentityReview template={template} />;
}

type CertificatePageProps = { mode?: 'list' | 'create' | 'identity-review' } | { templateId: string; section: TemplateSection };

export default function CertificateGrantManager(props: CertificatePageProps) {
  if ('templateId' in props) return <TemplateRoute key={`${props.templateId}:${props.section}`} {...props} />;
  if (props.mode === 'create') return <TemplateEditor />;
  if (props.mode === 'identity-review') return <CertificateIdentityReview />;
  return <TemplateList />;
}
