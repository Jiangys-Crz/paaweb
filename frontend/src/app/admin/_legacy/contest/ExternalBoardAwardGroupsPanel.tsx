'use client';

import { useCallback, useEffect, useState } from 'react';
import { DownloadOutlined, PlusOutlined, UploadOutlined } from '@ant-design/icons';
import { Alert, Button, Col, Divider, Form, Input, InputNumber, Modal, Popconfirm, Row, Space, Switch, Table, Typography, Upload } from 'antd';
import {
  deleteExternalAwardGroup,
  downloadExternalAwardMembersTemplate,
  getExternalBoardAdminError,
  importExternalAwardMembers,
  listExternalAwardGroups,
  saveExternalAwardGroup,
  type ExternalAwardGroup,
  type ExternalAwardGroupConfig,
} from '@/services/external-board-admin.service';

type GroupDialog = { type: 'config'; group?: ExternalAwardGroup } | { type: 'members'; group: ExternalAwardGroup };

const defaultAwards = { showMedals: true, showPodium: false, bestFemaleTeam: false, firstToSolve: false, solvedCount: false, customAwards: false };
const emptyGroup = { name: '', gold: 0, silver: 0, bronze: 0, awards: defaultAwards };
const medalFields = [['gold', '金牌'], ['silver', '银牌'], ['bronze', '铜牌']] as const;
const awardFields = [
  ['showMedals', '金银铜牌'],
  ['showPodium', '冠军、亚军、季军'],
  ['bestFemaleTeam', '最佳女队奖'],
  ['firstToSolve', '首解奖'],
  ['solvedCount', '解题数量奖'],
  ['customAwards', '自定义奖项'],
] as const;

export default function ExternalBoardAwardGroupsPanel({ boardId }: { boardId: number }) {
  const [groups, setGroups] = useState<ExternalAwardGroup[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [notice, setNotice] = useState<{ type: 'success' | 'error'; text: string }>();
  const [downloading, setDownloading] = useState(false);
  const [deleting, setDeleting] = useState<number>();
  const [dialog, setDialog] = useState<GroupDialog>();
  const [file, setFile] = useState<File>();
  const [saving, setSaving] = useState(false);
  const [dialogError, setDialogError] = useState('');

  const loadGroups = useCallback((signal?: AbortSignal) => listExternalAwardGroups(boardId, signal).then(result => {
    if (!signal?.aborted) {
      setGroups(result);
      setLoadError('');
    }
  }).catch(error => {
    if (!signal?.aborted) setLoadError(getExternalBoardAdminError(error, '评奖分组加载失败，请重试'));
  }).finally(() => {
    if (!signal?.aborted) setLoading(false);
  }), [boardId]);

  useEffect(() => {
    const request = new AbortController();
    void loadGroups(request.signal);
    return () => request.abort();
  }, [loadGroups]);

  function openDialog(nextDialog: GroupDialog) {
    setNotice(undefined);
    setDialogError('');
    setFile(undefined);
    setDialog(nextDialog);
  }

  async function download() {
    setNotice(undefined);
    setDownloading(true);
    try {
      await downloadExternalAwardMembersTemplate(boardId);
    } catch (error) {
      setNotice({ type: 'error', text: getExternalBoardAdminError(error, '下载成员模板失败，请重试') });
    } finally {
      setDownloading(false);
    }
  }

  async function save(config: ExternalAwardGroupConfig) {
    if (saving || dialog?.type !== 'config') return;
    setSaving(true);
    setDialogError('');
    try {
      const group = await saveExternalAwardGroup(boardId, { ...config, name: config.name.trim() }, dialog.group?.id);
      setGroups(current => dialog.group ? current.map(item => item.id === group.id ? group : item) : [...current, group]);
      setNotice({ type: 'success', text: `已${dialog.group ? '更新' : '创建'}「${group.name}」` });
      setDialog(undefined);
    } catch (error) {
      setDialogError(getExternalBoardAdminError(error, '保存评奖分组失败，请重试'));
    } finally {
      setSaving(false);
    }
  }

  async function importMembers() {
    if (saving || dialog?.type !== 'members' || !file) return;
    setSaving(true);
    setDialogError('');
    try {
      const group = await importExternalAwardMembers(boardId, dialog.group.id, file);
      setGroups(current => current.map(item => item.id === group.id ? group : item));
      setNotice({ type: 'success', text: `「${group.name}」名单已导入，共匹配 ${group.participantCount} 个参赛单位` });
      setDialog(undefined);
    } catch (error) {
      setDialogError(getExternalBoardAdminError(error, '导入成员失败，请检查 Excel 后重试'));
    } finally {
      setSaving(false);
    }
  }

  async function remove(group: ExternalAwardGroup) {
    setNotice(undefined);
    setDeleting(group.id);
    try {
      await deleteExternalAwardGroup(boardId, group.id);
      setGroups(current => current.filter(item => item.id !== group.id));
      setNotice({ type: 'success', text: `已删除「${group.name}」` });
    } catch (error) {
      setNotice({ type: 'error', text: getExternalBoardAdminError(error, '删除评奖分组失败，请重试') });
    } finally {
      setDeleting(undefined);
    }
  }

  const formId = `external-award-group-${boardId}`;
  const busy = loading || deleting !== undefined;
  return <Space orientation="vertical" size={8} style={{ display: 'flex' }}>
    <Typography.Text type="secondary">每组独立排名并设置金、银、铜牌名额。一个参赛者或队伍可参加多个组别评奖。</Typography.Text>
    <Space wrap>
      <Button icon={<PlusOutlined />} type="primary" disabled={busy || !!loadError} onClick={() => openDialog({ type: 'config' })}>新增评奖分组</Button>
      <Button icon={<DownloadOutlined />} loading={downloading} onClick={() => { void download(); }}>下载组别成员模板</Button>
    </Space>
    {loadError && <Alert type="error" showIcon title={loadError} action={<Button loading={loading} onClick={() => {
      setLoading(true);
      void loadGroups();
    }}>重试</Button>} />}
    {notice && <Alert type={notice.type} showIcon title={notice.text} />}
    <Table<ExternalAwardGroup> rowKey="id" size="small" dataSource={groups} loading={loading} scroll={{ x: 620 }}
      pagination={false} locale={{ emptyText: '暂无评奖分组' }} columns={[
        { title: '组别名称', dataIndex: 'name' },
        { title: '参赛单位', dataIndex: 'participantCount', width: 90 },
        ...medalFields.map(([key, label]) => ({ title: label, dataIndex: key, width: 64 })),
        { title: '操作', width: 250, render: (_, group) => <Space wrap>
          <Button size="small" disabled={busy} onClick={() => openDialog({ type: 'config', group })}>编辑</Button>
          <Button size="small" disabled={busy} onClick={() => openDialog({ type: 'members', group })}>导入成员</Button>
          <Popconfirm title={`删除「${group.name}」？`} description="此组的奖项配置和成员名单将一并删除。"
            okText="删除" cancelText="取消" okButtonProps={{ danger: true }} disabled={busy} onConfirm={() => remove(group)}>
            <Button danger size="small" disabled={busy} loading={deleting === group.id}>删除</Button>
          </Popconfirm>
        </Space> },
      ]} />

    {dialog && <Modal open
      title={dialog.type === 'members' ? `导入「${dialog.group.name}」成员` : dialog.group ? '编辑评奖分组' : '新增评奖分组'}
      onCancel={() => { if (!saving) setDialog(undefined); }}
      closable={!saving} maskClosable={false} confirmLoading={saving} cancelButtonProps={{ disabled: saving }}
      okText={dialog.type === 'members' ? '导入名单' : '保存'} cancelText="取消"
      onOk={dialog.type === 'members' ? importMembers : undefined}
      okButtonProps={dialog.type === 'members' ? { disabled: !file } : { htmlType: 'submit', form: formId }}>
      {dialog.type === 'config' ? (
        <Form<ExternalAwardGroupConfig> id={formId} name={formId} layout="vertical"
          initialValues={{ ...emptyGroup, ...dialog.group, awards: { ...defaultAwards, ...dialog.group?.awards } }}
          onFinish={save} disabled={saving}>
          <Form.Item name="name" label="组别名称" rules={[{ required: true, whitespace: true, max: 100, message: '请输入 1–100 字的组别名称' }]}>
            <Input maxLength={100} placeholder="例如：联赛奖项、校内奖项" />
          </Form.Item>
          <Row gutter={12}>
            {medalFields.map(([key, label]) => <Col span={8} key={key}>
              <Form.Item name={key} label={`${label}名额`} rules={[{ required: true, type: 'integer', min: 0, max: 100000, message: '请输入 0–100000 的整数' }]}>
                <InputNumber min={0} max={100000} precision={0} style={{ width: '100%' }} />
              </Form.Item>
            </Col>)}
          </Row>
          <Divider titlePlacement="left">奖项类型</Divider>
          <Row gutter={12}>
            {awardFields.map(([key, label]) => <Col span={12} key={key}>
              <Form.Item name={['awards', key]} label={label} valuePropName="checked"
                tooltip={key === 'customAwards' ? '展示滚榜配置中的自定义奖项，仅显示本组内的获奖者。' : undefined}>
                <Switch />
              </Form.Item>
            </Col>)}
          </Row>
        </Form>
      ) : (
        <Space orientation="vertical" size={12} style={{ display: 'flex' }}>
          <Alert type={dialog.group.participantCount > 0 ? 'warning' : 'info'} showIcon
            title={dialog.group.participantCount > 0 ? '导入成功后将替换此组原有名单，请上传完整名单' : '按学校和学号匹配参赛者'}
            description="模板填写学校、学号、姓名和是否参与组别评奖。学校与学号确定参赛者，姓名供核对。可填写系统报名或已导入此外榜的成员，团队赛中匹配到任一队员即纳入整支队伍。" />
          <Typography.Text type="secondary">
            模板中的“是否参与组别评奖”填写“是”或“否”，留空默认为“是”。每个评奖组独立设置参评资格，填写“否”的参赛单位仍在本组展示。
            学校须填写完整校名。
          </Typography.Text>
          <Upload accept=".xlsx" maxCount={1} fileList={file ? [{ uid: 'group-members', name: file.name }] : []}
            disabled={saving} beforeUpload={selected => {
              setFile(selected);
              setDialogError('');
              return false;
            }} onRemove={() => { setFile(undefined); setDialogError(''); }}>
            <Button icon={<UploadOutlined />}>选择已填写的模板</Button>
          </Upload>
        </Space>
      )}
      {dialogError && <Alert style={{ marginTop: 12 }} type="error" showIcon
        title={<span style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{dialogError}</span>} />}
    </Modal>}
  </Space>;
}
