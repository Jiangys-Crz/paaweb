'use client';

import { useCallback, useEffect, useState } from 'react';
import { Alert, Button, Card, Checkbox, Input, Popconfirm, Select, Space } from 'antd';
import { AdminTable as Table } from '@/app/admin/AdminTable';
import {
  editExternalAwardMembers,
  getExternalBoardAdminError,
  listEditableExternalAwardMembers,
  type ExternalAwardGroup,
  type ExternalAwardGroupParticipant,
} from '@/services/external-board-admin.service';

function participantName(row: ExternalAwardGroupParticipant) {
  return row.members.map(member => member.name).filter(Boolean).join('、') || `参赛编号 ${row.participantId}`;
}

function participantSchools(row: ExternalAwardGroupParticipant) {
  return [...new Set(row.members.map(member => member.school).filter(Boolean))].join('、');
}

function participantNumbers(row: ExternalAwardGroupParticipant) {
  return row.members.map(member => member.numberId).filter(Boolean).join('、');
}

function participantLabel(row: ExternalAwardGroupParticipant) {
  return [participantName(row), participantSchools(row), participantNumbers(row)].filter(Boolean).join(' · ');
}

export default function ExternalBoardAwardMembersPanel({ boardId, group, onUpdated, onClose }: {
  boardId: number;
  group: ExternalAwardGroup;
  onUpdated: (group: ExternalAwardGroup) => void;
  onClose: () => void;
}) {
  const groupId = group.id;
  const [participants, setParticipants] = useState<ExternalAwardGroupParticipant[]>([]);
  const [selected, setSelected] = useState<number[]>([]);
  const [isRanking, setIsRanking] = useState(true);
  const [query, setQuery] = useState('');
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [loadError, setLoadError] = useState('');
  const [saveError, setSaveError] = useState('');

  const load = useCallback((signal?: AbortSignal) => listEditableExternalAwardMembers(boardId, groupId, signal)
    .then(result => {
      if (!signal?.aborted) {
        setParticipants(result);
        setLoadError('');
      }
    }).catch(error => {
      if (!signal?.aborted) setLoadError(getExternalBoardAdminError(error, '加载组别名单失败'));
    }).finally(() => {
      if (!signal?.aborted) setLoading(false);
    }), [boardId, groupId]);

  useEffect(() => {
    const request = new AbortController();
    void load(request.signal);
    return () => request.abort();
  }, [load]);

  async function update(changes: { add?: number[]; remove?: number[] }) {
    if (loading || saving || loadError) return;
    setSaving(true);
    setSaveError('');
    try {
      const saved = await editExternalAwardMembers(boardId, groupId, { ...changes, isRanking });
      onUpdated(saved);
      if (changes.add) setSelected([]);
      await load();
    } catch (error) {
      setSaveError(getExternalBoardAdminError(error, '更新组别名单失败'));
    } finally {
      setSaving(false);
    }
  }

  const blocked = loading || saving || !!loadError;
  const keyword = query.trim().toLocaleLowerCase();
  const members = participants.filter(row => row.isRanking != null && participantLabel(row).toLocaleLowerCase().includes(keyword));
  const options = participants.filter(row => row.isRanking == null)
    .map(row => ({ value: row.participantId, label: participantLabel(row) }));

  return <Card size="small" title={`编辑「${group.name}」名单`}
    extra={<Button onClick={onClose} disabled={saving}>返回评奖分组</Button>}>
    <Space orientation="vertical" size={12} style={{ display: 'flex' }}>
      {loadError && <Alert type="error" showIcon title={loadError} action={<Button onClick={() => {
        setLoading(true);
        setLoadError('');
        void load();
      }}>重试</Button>} />}
      {saveError && <Alert type="error" showIcon title={saveError} />}
      <Select mode="multiple" aria-label="添加参赛单位" placeholder="按姓名、学校或学号搜索参赛单位" style={{ width: '100%' }}
        options={options} value={selected} onChange={setSelected} disabled={blocked} maxTagCount="responsive"
        showSearch={{ optionFilterProp: 'label' }} />
      <Space wrap>
        <Button type="primary" disabled={blocked || !selected.length} onClick={() => { void update({ add: selected }); }}>添加到组别</Button>
        <Checkbox checked={isRanking} disabled={blocked} onChange={event => setIsRanking(event.target.checked)}>新添加成员参与评奖</Checkbox>
      </Space>
      <Input allowClear aria-label="搜索组内成员" placeholder="搜索组内姓名、学校或学号" value={query} onChange={event => setQuery(event.target.value)} />
      <Table<ExternalAwardGroupParticipant> rowKey="participantId" size="small" dataSource={members} loading={loading || saving}
        pagination={{ pageSize: 10, showSizeChanger: false }} scroll={{ x: 590 }} locale={{ emptyText: '暂无匹配成员' }} columns={[
          { title: '成员姓名', render: (_, row) => participantName(row) },
          { title: '学校', render: (_, row) => participantSchools(row) },
          { title: '学号', render: (_, row) => participantNumbers(row) },
          { title: '参与评奖', width: 100, render: (_, row) => row.isRanking ? '是' : '否' },
          { title: '操作', width: 88, render: (_, row) => <Popconfirm title={`从组内移除「${participantName(row)}」？`}
            okText="移除" cancelText="取消" okButtonProps={{ danger: true }} disabled={blocked}
            onConfirm={() => update({ remove: [row.participantId] })}>
            <Button danger size="small" disabled={blocked}>移除</Button>
          </Popconfirm> },
        ]} />
    </Space>
  </Card>;
}
