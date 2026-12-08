'use client';

import { useEffect, useState } from 'react';
import axios from 'axios';
import { Alert, Button, Form, Space, Spin, Switch, Typography } from 'antd';
import { UserIdsSelect } from '@/app/components/UserLookup';
import { userSearchLabel, type UserSearchResult } from '@/types/user';
import { getExternalBoardAdminError } from '@/services/external-board-admin.service';

type StaffUser = UserSearchResult & { role: 'setter' | 'tester' };
type Settings = { staff: StaffUser[]; ratingEnabled: boolean | null; defaultEnabled: boolean };
type Reply = { code: number; data: Settings; msg?: string };

export default function ExternalBoardRatingPanel({ boardId }: { boardId: number }) {
    const [data, setData] = useState<Settings>();
    const [setters, setSetters] = useState<number[]>([]);
    const [testers, setTesters] = useState<number[]>([]);
    const [override, setOverride] = useState<boolean | null>(null);
    const [saving, setSaving] = useState(false);
    const [error, setError] = useState('');
    const [saved, setSaved] = useState(false);
    const [revision, setRevision] = useState(0);
    const path = `/api/leaderboard/admin/boards/${boardId}/rating-staff`;

    function show(settings: Settings) {
        setData(settings);
        setOverride(settings.ratingEnabled);
        setSetters(settings.staff.filter(person => person.role === 'setter').map(person => person.userId));
        setTesters(settings.staff.filter(person => person.role === 'tester').map(person => person.userId));
    }

    useEffect(() => {
        const controller = new AbortController();
        setData(undefined);
        setError('');
        setSaved(false);
        axios.get<Reply>(path, { signal: controller.signal }).then(({ data: response }) => {
            if (controller.signal.aborted) return;
            if (response.code !== 200 || !response.data) throw new Error(response.msg || 'Rating 设置加载失败');
            show(response.data);
        }).catch(failure => {
            if (!controller.signal.aborted) setError(getExternalBoardAdminError(failure, 'Rating 设置加载失败'));
        });
        return () => controller.abort();
    }, [path, revision]);

    async function save() {
        if (saving || !data) return;
        setSaving(true);
        setError('');
        setSaved(false);
        try {
            const { data: response } = await axios.put<Reply>(path, { setterIds: setters, testerIds: testers, ratingEnabled: override });
            if (response.code !== 200 || !response.data) throw new Error(response.msg || '保存失败');
            show(response.data);
            setSaved(true);
        } catch (failure) {
            setError(getExternalBoardAdminError(failure, 'Rating 设置保存失败'));
        } finally {
            setSaving(false);
        }
    }

    if (!data) return error
        ? <Alert type="error" showIcon title={error} action={<Button onClick={() => setRevision(value => value + 1)}>重试</Button>} />
        : <Spin />;
    const labels = data.staff.map(person => ({ value: person.userId, label: userSearchLabel(person) }));
    return <Form layout="vertical" disabled={saving} onFinish={save}>
        <Form.Item label="计入赛事 Rating">
            <Space wrap>
                <Switch aria-label="计入赛事 Rating" checked={override ?? data.defaultEnabled} onChange={value => { setSaved(false); setOverride(value); }} />
                <Typography.Text type="secondary">{override == null ? '自动' : '手动'} · {(override ?? data.defaultEnabled) ? '计入' : '不计入'}</Typography.Text>
                {override != null && <Button size="small" type="link" onClick={() => { setSaved(false); setOverride(null); }}>恢复自动判断</Button>}
            </Space>
        </Form.Item>
        <Form.Item label="出题人" htmlFor="board-rating-setters">
            <UserIdsSelect id="board-rating-setters" value={setters} initialOptions={labels} onChange={ids => { setSaved(false); setSetters(ids); }} />
        </Form.Item>
        <Form.Item label="验题人" htmlFor="board-rating-testers" extra="出题人和验题人按第一名结算，同一人每场只结算一次。">
            <UserIdsSelect id="board-rating-testers" value={testers} initialOptions={labels} onChange={ids => { setSaved(false); setTesters(ids); }} />
        </Form.Item>
        {error && <Alert type="error" showIcon title={error} style={{ marginBottom: 12 }} />}
        {saved && <Alert type="success" showIcon title="Rating 设置已保存" style={{ marginBottom: 12 }} />}
        <Button type="primary" htmlType="submit" loading={saving}>保存 Rating 设置</Button>
    </Form>;
}
