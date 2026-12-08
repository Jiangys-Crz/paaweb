'use client';

import { useCallback, useEffect, useState } from 'react';
import { DownloadOutlined, UploadOutlined } from '@ant-design/icons';
import { Alert, Button, Input, Popconfirm, Space, Spin, Tag, Typography, Upload } from 'antd';
import { AdminTable as Table } from '@/app/admin/AdminTable';
import type { ExternalBoardType } from '@/types/leaderboard';
import {
  deleteExternalRosterParticipant,
  downloadExternalRosterTemplate,
  getExternalBoardAdminError,
  getExternalRosterSummary,
  importExternalRoster,
  listExternalRosterParticipants,
  type ExternalRosterParticipant,
  type ExternalRosterSummary,
} from '@/services/external-board-admin.service';

const participantTypeLabels: Record<string, string> = { official: '正式队', girl: '女队', star: '打星队' };
const participantTypeHelp: Record<ExternalBoardType, string> = {
  XCPC: '参赛组别填写正式队、女队或打星队。',
  GPLT: '参赛组别填写星芒初绽、长风破浪或凌霄问鼎。',
  LANQIAO: '参赛组别填写 C/C++程序设计、Python程序设计或 Java软件开发。',
};

export default function ExternalBoardRosterPanel({ boardId, eventType }: { boardId: number; eventType: ExternalBoardType }) {
  const [summary, setSummary] = useState<ExternalRosterSummary>();
  const [participants, setParticipants] = useState<ExternalRosterParticipant[]>([]);
  const [keyword, setKeyword] = useState('');
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [uploading, setUploading] = useState(false);
  const [downloading, setDownloading] = useState(false);
  const [deleting, setDeleting] = useState<number>();
  const [notice, setNotice] = useState<{ type: 'success' | 'error'; text: string }>();

  const loadRoster = useCallback((signal?: AbortSignal) => Promise.all([
    getExternalRosterSummary(boardId, signal),
    listExternalRosterParticipants(boardId, signal),
  ]).then(([nextSummary, nextParticipants]) => {
    if (!signal?.aborted) {
      setSummary(nextSummary);
      setParticipants(nextParticipants);
      setLoadError('');
    }
  }).catch(error => {
    if (!signal?.aborted) setLoadError(getExternalBoardAdminError(error, '外榜名单加载失败，请重试'));
  }).finally(() => {
    if (!signal?.aborted) setLoading(false);
  }), [boardId]);

  useEffect(() => {
    const request = new AbortController();
    void loadRoster(request.signal);
    return () => request.abort();
  }, [loadRoster]);

  function reload() {
    setLoading(true);
    void loadRoster();
  }

  if (!summary) return loadError ? (
    <Alert type="error" showIcon title={loadError} action={<Button loading={loading} onClick={reload}>重试</Button>} />
  ) : <Spin aria-label="正在加载外榜名单" />;

  const { type, participantCount, memberCount } = summary;
  const isTeam = type === 'team';
  const typeLabel = isTeam ? '团队' : '个人';

  async function download() {
    setNotice(undefined);
    setDownloading(true);
    try {
      await downloadExternalRosterTemplate(boardId, type, eventType);
    } catch (error) {
      setNotice({ type: 'error', text: getExternalBoardAdminError(error, '下载模板失败，请重试') });
    } finally {
      setDownloading(false);
    }
  }

  async function upload(file: File) {
    setNotice(undefined);
    setUploading(true);
    try {
      const result = await importExternalRoster(boardId, type, file);
      const imported = isTeam ? `${result.importedCount} 支队伍（${result.memberCount} 人）` : `${result.importedCount} 人`;
      setNotice({ type: 'success', text: `已导入 ${imported}，新增 ${result.createdCount}、更新 ${result.updatedCount} 个参赛单位` });
      await loadRoster();
    } catch (error) {
      setNotice({ type: 'error', text: getExternalBoardAdminError(error, '导入失败，请检查 Excel 后重试') });
    } finally {
      setUploading(false);
    }
  }

  async function remove(participant: ExternalRosterParticipant) {
    setNotice(undefined);
    setDeleting(participant.participantId);
    try {
      await deleteExternalRosterParticipant(boardId, participant.participantId);
      setNotice({ type: 'success', text: `已删除「${participant.name}」` });
      await loadRoster();
    } catch (error) {
      setNotice({ type: 'error', text: getExternalBoardAdminError(error, '删除名单失败，请重试') });
    } finally {
      setDeleting(undefined);
    }
  }

  const busy = loading || uploading || deleting !== undefined;
  const search = keyword.trim().toLocaleLowerCase();
  const visibleParticipants = participants.filter(participant => [
    participant.name,
    participant.organization,
    participant.advisor,
    ...participant.members.flatMap(member => [member.name, member.numberId, member.contestAccount]),
  ].some(value => (value || '').toLocaleLowerCase().includes(search)));

  return <Space orientation="vertical" size={8} style={{ display: 'flex' }}>
    <Typography.Text>
      {isTeam ? `已导入 ${participantCount} 支队伍，共 ${memberCount} 人` : `已导入 ${participantCount} 人`}
    </Typography.Text>
    <Typography.Text type="secondary">
      学校与学号相同的成员会更新为本次导入的信息，新成员追加。{isTeam && '每名队员填一行，同队填写相同的队名、学校、指导老师、参赛组别和是否参与排名。'}{isTeam && eventType === 'GPLT' && '每名队员须填写不同的竞赛账号。'}学校填写完整校名，指导老师可留空。
    </Typography.Text>
    <Typography.Text type="secondary">
      模板中的“是否参与排名”填写“是”或“否”；“指导老师”可填写一位或多位老师姓名，同一队伍须保持一致。{participantTypeHelp[eventType]}
    </Typography.Text>
    <Space wrap>
      <Button icon={<DownloadOutlined />} loading={downloading} disabled={busy} onClick={() => { void download(); }}>
        下载{eventType}{typeLabel}模板
      </Button>
      <Upload accept=".xlsx" maxCount={1} showUploadList={false} disabled={busy || downloading} beforeUpload={file => {
        void upload(file);
        return Upload.LIST_IGNORE;
      }}>
        <Button icon={<UploadOutlined />} loading={uploading} disabled={loading || downloading || deleting !== undefined}>上传{typeLabel}名单</Button>
      </Upload>
    </Space>
    {loadError && <Alert type="warning" showIcon title={loadError} action={<Button loading={loading} onClick={reload}>重试</Button>} />}
    {notice && <Alert type={notice.type} showIcon title={<span style={{ whiteSpace: 'pre-wrap' }}>{notice.text}</span>} />}
    <Input.Search allowClear value={keyword} placeholder="搜索姓名、学号、队名、学校、指导老师或竞赛账号"
      onChange={event => setKeyword(event.target.value)} />
    <Table<ExternalRosterParticipant> rowKey="participantId" size="small" dataSource={visibleParticipants} loading={loading}
      scroll={{ x: 1020 }} pagination={{ pageSize: 10, showSizeChanger: true }} locale={{ emptyText: '暂无导入名单' }} columns={[
        { title: isTeam ? '队名' : '姓名', dataIndex: 'name', width: 140 },
        { title: '学校', dataIndex: 'organization', width: 150 },
        { title: '指导老师', dataIndex: 'advisor', width: 120, render: value => value || '—' },
        { title: '参赛组别', dataIndex: 'participantType', width: 120, render: value => participantTypeLabels[value] || value || '—' },
        { title: '是否参与排名', dataIndex: 'ranked', width: 120, render: ranked => <Tag color={ranked ? 'green' : undefined}>{ranked ? '是' : '否'}</Tag> },
        { title: isTeam ? '队员信息' : '参赛信息', render: (_, participant) => <Space orientation="vertical" size={2}>
          {participant.members.map(member => <div key={member.memberId}>
            {member.name}（{member.numberId}）<Typography.Text type="secondary"> · {member.contestAccount}</Typography.Text>
          </div>)}
        </Space> },
        { title: '操作', width: 75, fixed: 'right', render: (_, participant) => <Popconfirm title={`删除「${participant.name}」？`}
          description={`将删除${isTeam ? '这支队伍及其导入成员' : '这名导入的参赛者'}，以及此外榜中的相关成绩、照片和评奖组成员关系。`}
          okText="删除" cancelText="取消" okButtonProps={{ danger: true }} disabled={busy} onConfirm={() => remove(participant)}>
          <Button danger size="small" disabled={busy} loading={deleting === participant.participantId}>删除</Button>
        </Popconfirm> },
      ]} />
  </Space>;
}
