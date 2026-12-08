'use client';

import { useCallback, useEffect, useState } from 'react';
import { DownloadOutlined, PlusOutlined, UploadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Col, Divider, Form, Input, InputNumber, Popconfirm, Row, Space, Switch, Typography, Upload } from 'antd';
import { AdminTable as Table } from '@/app/admin/AdminTable';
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
import ExternalBoardAwardMembersPanel from './ExternalBoardAwardMembersPanel';

type GroupEditor = { type: 'config'; group?: ExternalAwardGroup } | { type: 'members' | 'editMembers'; group: ExternalAwardGroup };

const defaultAwards = { showMedals: true, showPodium: false, bestFemaleTeam: false, firstToSolve: false, solvedCount: false, customAwards: false };
const emptyGroup = { name: '', gold: 0, silver: 0, bronze: 0, proportionalMedals: false, awards: defaultAwards };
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
  const [editor, setEditor] = useState<GroupEditor>();
  const [file, setFile] = useState<File>();
  const [saving, setSaving] = useState(false);
  const [editorError, setEditorError] = useState('');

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

  function openEditor(nextEditor: GroupEditor) {
    setNotice(undefined);
    setEditorError('');
    setFile(undefined);
    setEditor(nextEditor);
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
    if (saving || editor?.type !== 'config') return;
    setSaving(true);
    setEditorError('');
    try {
      const group = await saveExternalAwardGroup(boardId, {
        ...config, name: config.name.trim(),
        gold: config.gold ?? editor.group?.gold ?? 0,
        silver: config.silver ?? editor.group?.silver ?? 0,
        bronze: config.bronze ?? editor.group?.bronze ?? 0,
      }, editor.group?.id);
      setGroups(current => editor.group ? current.map(item => item.id === group.id ? group : item) : [...current, group]);
      setNotice({ type: 'success', text: `已${editor.group ? '更新' : '创建'}「${group.name}」` });
      setEditor(undefined);
    } catch (error) {
      setEditorError(getExternalBoardAdminError(error, '保存评奖分组失败，请重试'));
    } finally {
      setSaving(false);
    }
  }

  async function importMembers() {
    if (saving || editor?.type !== 'members' || !file) return;
    setSaving(true);
    setEditorError('');
    try {
      const group = await importExternalAwardMembers(boardId, editor.group.id, file);
      setGroups(current => current.map(item => item.id === group.id ? group : item));
      setNotice({ type: 'success', text: `「${group.name}」名单已导入，共匹配 ${group.participantCount} 个参赛单位` });
      setEditor(undefined);
    } catch (error) {
      setEditorError(getExternalBoardAdminError(error, '导入成员失败，请检查 Excel 后重试'));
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
  if (editor?.type === 'editMembers') return <ExternalBoardAwardMembersPanel boardId={boardId} group={editor.group}
    onUpdated={group => setGroups(current => current.map(item => item.id === group.id ? group : item))}
    onClose={() => setEditor(undefined)} />;

  if (editor) return <Card size="small"
    title={editor.type === 'members' ? `导入「${editor.group.name}」成员` : editor.group ? '编辑评奖分组' : '新增评奖分组'}
    extra={<Space wrap>
      <Button disabled={saving} onClick={() => setEditor(undefined)}>返回评奖分组</Button>
      {editor.type === 'members'
        ? <Button type="primary" loading={saving} disabled={!file} onClick={() => { void importMembers(); }}>导入名单</Button>
        : <Button type="primary" loading={saving} htmlType="submit" form={formId}>保存</Button>}
    </Space>}>
      {editor.type === 'config' ? (
        <Form<ExternalAwardGroupConfig> id={formId} name={formId} layout="vertical"
          initialValues={{ ...emptyGroup, ...editor.group, awards: { ...defaultAwards, ...editor.group?.awards } }}
          onFinish={save} disabled={saving}>
          <Form.Item name="name" label="组别名称" rules={[{ required: true, whitespace: true, max: 100, message: '请输入 1–100 字的组别名称' }]}>
            <Input maxLength={100} placeholder="例如：联赛奖项、校内奖项" />
          </Form.Item>
          <Form.Item name="proportionalMedals" label="奖牌按比例实时计算" valuePropName="checked"
            extra="仅计入本组参与评奖且有提交的参赛单位。金奖取有效参赛数的 10% 向上取整，银奖和铜奖分别为金奖名额的 2 倍和 3 倍。">
            <Switch />
          </Form.Item>
          <Form.Item noStyle shouldUpdate={(before, after) => before.proportionalMedals !== after.proportionalMedals}>
            {({ getFieldValue }) => <Row gutter={12}>
            {medalFields.map(([key, label]) => <Col span={8} key={key}>
              <Form.Item name={key} label={`${label}固定名额`} rules={getFieldValue('proportionalMedals') ? []
                : [{ required: true, type: 'integer', min: 0, max: 100000, message: '请输入 0–100000 的整数' }]}>
                <InputNumber min={0} max={100000} precision={0} style={{ width: '100%' }} disabled={getFieldValue('proportionalMedals') || saving || undefined} />
              </Form.Item>
            </Col>)}
            </Row>}
          </Form.Item>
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
          <Alert type={editor.group.participantCount > 0 ? 'warning' : 'info'} showIcon
            title={editor.group.participantCount > 0 ? '导入成功后将替换此组原有名单，请上传完整名单' : '按学校和学号匹配参赛者'}
            description="模板填写学校、学号、姓名和是否参与组别评奖。学校与学号确定参赛者，姓名供核对。可填写系统报名或已导入此外榜的成员，团队赛中匹配到任一队员即纳入整支队伍。" />
          <Typography.Text type="secondary">
            模板中的“是否参与组别评奖”填写“是”或“否”，留空默认为“是”。每个评奖组独立设置参评资格，填写“否”的参赛单位仍在本组展示。
            学校须填写完整校名。
          </Typography.Text>
          <Upload accept=".xlsx" maxCount={1} fileList={file ? [{ uid: 'group-members', name: file.name }] : []}
            disabled={saving} beforeUpload={selected => {
              setFile(selected);
              setEditorError('');
              return false;
            }} onRemove={() => { setFile(undefined); setEditorError(''); }}>
            <Button icon={<UploadOutlined />}>选择已填写的模板</Button>
          </Upload>
        </Space>
      )}
      {editorError && <Alert style={{ marginTop: 12 }} type="error" showIcon
        title={<span style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{editorError}</span>} />}
  </Card>;

  return <Space orientation="vertical" size={8} style={{ display: 'flex' }}>
    <Typography.Text type="secondary">每组独立排名并设置金、银、铜牌名额。一个参赛者或队伍可参加多个组别评奖。</Typography.Text>
    <Space wrap>
      <Button icon={<PlusOutlined />} type="primary" disabled={busy || !!loadError} onClick={() => openEditor({ type: 'config' })}>新增评奖分组</Button>
      <Button icon={<DownloadOutlined />} loading={downloading} onClick={() => { void download(); }}>下载组别成员模板</Button>
    </Space>
    {loadError && <Alert type="error" showIcon title={loadError} action={<Button loading={loading} onClick={() => {
      setLoading(true);
      void loadGroups();
    }}>重试</Button>} />}
    {notice && <Alert type={notice.type} showIcon title={notice.text} />}
    <Table<ExternalAwardGroup> rowKey="id" size="small" dataSource={groups} loading={loading} scroll={{ x: 720 }}
      pagination={false} locale={{ emptyText: '暂无评奖分组' }} columns={[
        { title: '组别名称', dataIndex: 'name' },
        { title: '参赛单位', dataIndex: 'participantCount', width: 90 },
        { title: '名额方式', width: 100, render: (_, group) => group.proportionalMedals ? '按比例' : '固定' },
        ...medalFields.map(([key, label]) => ({
          title: label, dataIndex: key, width: 64,
          render: (count: number, group: ExternalAwardGroup) => group.proportionalMedals ? '—' : count,
        })),
        { title: '操作', width: 290, render: (_, group) => <Space wrap>
          <Button size="small" disabled={busy} onClick={() => openEditor({ type: 'config', group })}>编辑</Button>
          <Button size="small" disabled={busy} onClick={() => openEditor({ type: 'editMembers', group })}>编辑名单</Button>
          <Button size="small" disabled={busy} onClick={() => openEditor({ type: 'members', group })}>导入成员</Button>
          <Popconfirm title={`删除「${group.name}」？`} description="此组的奖项配置和成员名单将一并删除。"
            okText="删除" cancelText="取消" okButtonProps={{ danger: true }} disabled={busy} onConfirm={() => remove(group)}>
            <Button danger size="small" disabled={busy} loading={deleting === group.id}>删除</Button>
          </Popconfirm>
        </Space> },
      ]} />
  </Space>;
}
