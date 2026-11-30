"use client";

import { useEffect, useState } from 'react';
import { useRouter } from 'next/navigation';
import { ArrowLeftOutlined, SaveOutlined } from '@ant-design/icons';
import { Form, Switch, DatePicker, Table, Input, message, Divider, Space, Alert, Radio, Button, Card, Spin, Tabs, Typography } from 'antd';
import { getBoardConfig, updateBoardConfig } from '@/services/leaderboard.service';
import dayjs, { type Dayjs } from 'dayjs';
import ResolverSettingsPanel, { defaultResolverSettings } from './ResolverSettingsPanel';
import type { BoardProblemConfig, ExternalBoardConfig as BoardConfig } from '@/types/leaderboard';
import axios from 'axios';
import ReactionUpload from './ReactionUpload';
import ExternalBoardRosterPanel from './ExternalBoardRosterPanel';
import ExternalBoardAwardGroupsPanel from './ExternalBoardAwardGroupsPanel';
import { boundedTableStyles } from '@/utils/tableLayout';
import { externalBoardsPath, withContestKeyword } from './externalBoardRoutes';

interface Props {
    boardId: number;
    eventId: number;
    eventType?: string;
    mode: 'board' | 'resolver';
    keyword: string;
}

type BoardSettingsForm = Pick<BoardConfig, 'name' | 'isExternalOpen' | 'isUnfrozen'>
    & Pick<BoardConfig, 'overallGroupName' | 'organizationDisplay' | 'resolverEnabled' | 'resolverSingleStep' | 'resolverSpeed'
        | 'resolverSettings' | 'resolverPassword'>
    & Partial<BoardConfig['medalConfig']> & { actualStartTime?: Dayjs | null; actualEndTime?: Dayjs | null; freezeTime?: Dayjs | null };

export default function ExternalBoardConfig({ boardId, eventId, eventType = 'XCPC', mode, keyword }: Props) {
    const router = useRouter();
    const listPath = withContestKeyword(externalBoardsPath(eventId), keyword);
    const formId = `external-board-${boardId}-${mode}`;
    const title = mode === 'resolver' ? '滚榜设置' : '外榜配置';
    const [form] = Form.useForm<BoardSettingsForm>();
    const [tab, setTab] = useState('settings');
    const [loading, setLoading] = useState(true);
    const [problems, setProblems] = useState<BoardProblemConfig[]>([]);
    const [boardName, setBoardName] = useState('');
    const [saving, setSaving] = useState(false);
    const [reload, setReload] = useState(0);
    const [loadError, setLoadError] = useState('');
    const [resolverPasswordSet, setResolverPasswordSet] = useState(false);

    useEffect(() => {
        let active = true;
        getBoardConfig(boardId).then(res => {
            if (!active) return;
            if (res.data.code !== 200 || !res.data.data) throw new Error('配置加载失败，请重试');
            const data = res.data.data;
            if (data.eventId !== eventId || data.boardId !== boardId) throw new Error('该外榜不属于当前赛事');
            form.setFieldsValue({
                name: data.name,
                overallGroupName: data.overallGroupName || '',
                isExternalOpen: !!data.isExternalOpen,
                isUnfrozen: !!data.isUnfrozen,
                organizationDisplay: data.organizationDisplay || 'school',
                resolverEnabled: !!data.resolverEnabled,
                resolverSingleStep: data.resolverSingleStep !== false,
                resolverSpeed: data.resolverSpeed || 1,
                resolverSettings: data.resolverSettings ? {
                    ...defaultResolverSettings(), ...data.resolverSettings,
                    awards: { ...defaultResolverSettings().awards, ...data.resolverSettings.awards },
                    display: { ...defaultResolverSettings().display, ...data.resolverSettings.display, theme: 'dark' },
                } : defaultResolverSettings(),
                resolverPassword: undefined,
                actualStartTime: data.actualStartTime ? dayjs(data.actualStartTime) : null,
                actualEndTime: data.actualEndTime ? dayjs(data.actualEndTime) : null,
                freezeTime: data.freezeTime ? dayjs(data.freezeTime) : null,
                gold: data.medalConfig?.gold ?? 0,
                silver: data.medalConfig?.silver ?? 0,
                bronze: data.medalConfig?.bronze ?? 0,
            });
            setBoardName(data.name);
            setProblems(data.problems || []);
            setResolverPasswordSet(!!data.resolverPasswordSet);
            setLoadError('');
        }).catch((failure: unknown) => {
            if (active) setLoadError(failure instanceof Error && !axios.isAxiosError(failure) ? failure.message : '配置加载失败，请重试');
        }).finally(() => { if (active) setLoading(false); });
        return () => { active = false; };
    }, [boardId, eventId, reload, form]);

    const save = async (values: BoardSettingsForm) => {
        if (loading || saving || loadError) return;
        setSaving(true);
        try {
            const identity = { eventId, boardId, configSection: mode };
            const payload = mode === 'resolver' ? {
                ...identity,
                resolverEnabled: eventType === 'XCPC' && !!values.resolverEnabled,
                resolverSingleStep: values.resolverSingleStep !== false,
                resolverSpeed: values.resolverSpeed || 1,
                resolverSettings: values.resolverSettings,
                resolverPassword: values.resolverPassword || undefined,
                medalConfig: { gold: values.gold ?? 0, silver: values.silver ?? 0, bronze: values.bronze ?? 0 },
            } : {
                ...identity,
                name: values.name,
                overallGroupName: values.overallGroupName?.trim() || '',
                isExternalOpen: values.isExternalOpen,
                isUnfrozen: eventType === 'XCPC' ? values.isUnfrozen : true,
                organizationDisplay: values.organizationDisplay,
                actualStartTime: values.actualStartTime?.format('YYYY-MM-DD HH:mm:ss') || null,
                actualEndTime: values.actualEndTime?.format('YYYY-MM-DD HH:mm:ss') || null,
                freezeTime: eventType === 'XCPC' ? values.freezeTime?.format('YYYY-MM-DD HH:mm:ss') || null : null,
            };
            const res = await updateBoardConfig(payload);
            if (res.data.code === 200) {
                message.success(mode === 'resolver' ? '滚榜配置已保存' : '外榜配置已保存');
                router.push(listPath);
                return;
            }
            message.error(res.data.msg || '保存配置失败，请重试');
        } catch (e) {
            message.error(axios.isAxiosError(e) ? e.response?.data?.msg || e.response?.data?.message || '保存配置失败，请重试' : '保存配置失败，请重试');
        }
        setSaving(false);
    };

    const columns = [
        { title: '编号', dataIndex: 'displayId', width: 70 },
        { title: '题目名称', dataIndex: 'name' },
        { title: '分值', dataIndex: 'score', width: 80 },
        { title: '时间(ms)', dataIndex: 'timeLimit', width: 90 },
        { title: '空间(MB)', dataIndex: 'memoryLimit', width: 90 }
    ];

    const settings = (
        <Form id={formId} form={form} layout="vertical" onFinish={save} disabled={loading || saving || !!loadError} hidden={!!loadError}>
            {mode === 'board' ? <>
            <Form.Item name="name" label="外榜场次" rules={[{ required: true, whitespace: true, message: '请输入外榜场次' }, { max: 200 }]}>
                <Input maxLength={200} placeholder="例如：正式赛、热身赛或其他场次" />
            </Form.Item>
            <Form.Item name="overallGroupName" label="总榜组别名称" extra="用于外榜筛选和滚榜颁奖，留空显示为“总榜”。" rules={[{ max: 100 }]}>
                <Input maxLength={100} placeholder="总榜" />
            </Form.Item>
            <Form.Item name="organizationDisplay" label="榜单组织显示" extra="学院未设置 LOGO 时使用所属学校 LOGO。">
                <Radio.Group options={[{ label: '学院', value: 'school' }, { label: '学校', value: 'university' }]} optionType="button" />
            </Form.Item>
            <Space size="large" wrap style={{ marginBottom: 16 }}>
                <Form.Item name="isExternalOpen" label="开放外榜" valuePropName="checked" style={{marginBottom:0}}>
                    <Switch checkedChildren="开启" unCheckedChildren="关闭" />
                </Form.Item>
                {eventType === 'XCPC' && (
                    <Form.Item name="isUnfrozen" label="解除封榜" valuePropName="checked" style={{marginBottom:0}}>
                        <Switch checkedChildren="已解封" unCheckedChildren="封榜中" />
                    </Form.Item>
                )}
            </Space>

            <Divider titlePlacement="left">时间配置</Divider>
            <Space size={16} wrap>
                <Form.Item name="actualStartTime" label="实际开始时间">
                    <DatePicker showTime />
                </Form.Item>
                <Form.Item name="actualEndTime" label="实际结束时间">
                    <DatePicker showTime />
                </Form.Item>
                {eventType === 'XCPC' && (
                    <Form.Item name="freezeTime" label="封榜时间" tooltip="设置封榜开始时间，留空则默认结束前1小时">
                        <DatePicker showTime />
                    </Form.Item>
                )}
            </Space>

            </> : <>
                <Form.Item name="isUnfrozen" hidden valuePropName="checked"><Switch /></Form.Item>
                {!loading && !loadError && <ResolverSettingsPanel boardId={boardId} passwordSet={resolverPasswordSet} />}
            </>}
        </Form>
    );

    return (
        <Card title={<Typography.Title level={2} style={{ margin: 0, fontSize: 20, whiteSpace: 'normal', overflowWrap: 'anywhere' }}>
            {boardName ? `${title} · ${boardName}` : title}
        </Typography.Title>} extra={<Space wrap>
            <Button onClick={() => router.push(listPath)} icon={<ArrowLeftOutlined />} disabled={saving}>外榜管理</Button>
            {(mode === 'resolver' || tab === 'settings') && <Button type="primary" htmlType="submit" form={formId} icon={<SaveOutlined />} loading={saving} disabled={loading || !!loadError}>保存配置</Button>}
        </Space>}>
            {loadError && <Alert type="error" showIcon title={loadError} style={{ marginBottom: 16 }}
                action={<Button onClick={() => { setLoadError(''); setLoading(true); setReload(value => value + 1); }}>重试</Button>} />}
            <Spin spinning={loading} delay={150}>
                {mode === 'resolver' ? settings : (
                    <Tabs activeKey={tab} onChange={setTab} items={[
                        { key: 'settings', label: '基本设置', children: <>
                            {!loadError && <Alert type="info" showIcon title={`外榜 ID：${boardId}`} description={<div>推送题目：<code>/external/board/{boardId}/problems</code><br />推送提交：<code>/external/board/{boardId}/submissions</code></div>} style={{ marginBottom: 16 }} />}
                            {settings}
                            {!loading && !loadError && <Button href={`/admin/contest/boards/${boardId}/balloons`}>气球分发</Button>}
                        </> },
                        { key: 'roster', label: '外榜名单导入', disabled: loading || !!loadError, children: <ExternalBoardRosterPanel boardId={boardId} eventType={eventType} /> },
                        { key: 'award-groups', label: '评奖分组', disabled: loading || !!loadError, children: <ExternalBoardAwardGroupsPanel boardId={boardId} /> },
                        { key: 'reactions', label: 'Reaction 录像上传', disabled: loading || !!loadError, children: <ReactionUpload boardId={boardId} /> },
                        { key: 'problems', label: '题目信息', disabled: loading || !!loadError, children: (
                            <Table dataSource={problems} columns={columns} rowKey="displayId" pagination={false} size="small" styles={boundedTableStyles(340)} />
                        ) },
                    ]} />
                )}
            </Spin>
        </Card>
    );
}
