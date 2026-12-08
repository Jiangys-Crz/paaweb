import { useEffect, useState } from 'react';
import { Alert, Button, Checkbox, Form, Input, Popconfirm, Space, Tag, Upload, message } from 'antd';
import { AdminTable as Table } from '@/app/admin/AdminTable';
import FormScreen from '@/app/components/FormScreen';
import { DownloadOutlined, ImportOutlined, UploadOutlined } from '@ant-design/icons';
import axios from 'axios';
import ImportPreview, { type ImportPreviewData } from '../components/ImportPreview';
import { downloadExcelTemplate, readExcelRows, rowsToTsv } from '@/utils/excelImport';

interface Session {
    boardId: number;
    name: string;
    downloadOpen: boolean;
}

interface CredentialRow {
    owner: { personalSignupId: number | null; teamSignupId: number | null; teamDetailId: number | null };
    name: string | null;
    school: string | null;
    studentNumber: string | null;
    teamName: string | null;
    account: string | null;
    seat: string | null;
    passwordSet: boolean;
}

interface SessionDetail {
    downloadOpen: boolean;
    rules: string | null;
    inheritsRules: boolean;
    rows: CredentialRow[];
}

interface Props {
    eventId: number;
    eventName: string;
    isTeam: boolean;
    onClose: () => void;
}

async function resultData<T>(response: Promise<{ data: { code: number; msg?: string; data: T } }>): Promise<T> {
    const { data } = await response;
    if (data.code !== 200) throw new Error(data.msg || '操作失败');
    return data.data;
}

function reportError(error: unknown) {
    if (axios.isCancel(error)) return;
    message.error(error instanceof Error ? error.message : '操作失败');
}

function downloadStatus(open: boolean) {
    return <Tag color={open ? 'green' : 'default'}>{open ? '已开放' : '未开放'}</Tag>;
}

export default function AdmissionTicketManagerModal(props: Props) {
    const { eventId, eventName, onClose } = props;
    const [sessions, setSessions] = useState<Session[]>([]);
    const [activeSession, setActiveSession] = useState<Session | null>(null);
    const [loading, setLoading] = useState(true);
    const [loadFailed, setLoadFailed] = useState(false);
    const [reload, setReload] = useState(0);

    useEffect(() => {
        if (activeSession) return;
        const controller = new AbortController();
        setLoading(true);
        setLoadFailed(false);
        resultData<Session[]>(axios.get('/api/event/admin/admission-ticket-sessions', {
            params: { eventId }, signal: controller.signal,
        }))
            .then(setSessions)
            .catch(error => {
                if (controller.signal.aborted) return;
                setLoadFailed(true);
                reportError(error);
            })
            .finally(() => { if (!controller.signal.aborted) setLoading(false); });
        return () => controller.abort();
    }, [activeSession, eventId, reload]);

    return (
        <>
            <FormScreen title={`${eventName} · 管理参赛证明`} open onCancel={onClose}
                footer={<Button onClick={onClose}>关闭</Button>} width={780}>
                {loadFailed && <Alert type="error" showIcon message="场次加载失败"
                    action={<Button size="small" onClick={() => setReload(value => value + 1)}>重试</Button>} />}
                <Table<Session>
                    size="small"
                    rowKey="boardId"
                    loading={loading}
                    dataSource={loadFailed ? [] : sessions}
                    locale={{ emptyText: !loading && !loadFailed ? '暂无外榜场次，请先在赛事管理中添加外榜' : '暂无数据' }}
                    pagination={false}
                    columns={[
                        { title: '场次', dataIndex: 'name' },
                        { title: '下载状态', width: 110, render: (_, row) => downloadStatus(row.downloadOpen) },
                        { title: '操作', width: 76, render: (_, row) => (
                            <Button type="link" disabled={loading} onClick={() => setActiveSession(row)}>管理</Button>
                        ) },
                    ]}
                />
            </FormScreen>
            {activeSession && <SessionModal {...props} session={activeSession} onBack={() => setActiveSession(null)} />}
        </>
    );
}

interface CredentialInput {
    account: string;
    password?: string;
    seat: string;
}

function SessionModal({ eventId, isTeam, session, onBack }: Props & {
    session: Session;
    onBack: () => void;
}) {
    const { boardId, name } = session;
    const [detail, setDetail] = useState<SessionDetail>();
    const [loading, setLoading] = useState(true);
    const [reload, setReload] = useState(0);
    const [keyword, setKeyword] = useState('');
    const [toggling, setToggling] = useState(false);
    const [dialog, setDialog] = useState<'edit' | 'import' | 'rules' | null>(null);
    const [editing, setEditing] = useState<CredentialRow>();
    const [form] = Form.useForm<CredentialInput>();
    const [busy, setBusy] = useState(false);
    const [rules, setRules] = useState('');
    const [inherit, setInherit] = useState(false);
    const [sheet, setSheet] = useState<{ name: string; rows: string[][] }>();
    const [preview, setPreview] = useState<ImportPreviewData>();
    const [imported, setImported] = useState(false);
    const headers = isTeam
        ? ['队伍名称', '学校', '成员学号', '账号', '密码', '座位号']
        : ['学校', '学号', '账号', '密码', '座位号'];
    const refresh = () => setReload(value => value + 1);

    useEffect(() => {
        const controller = new AbortController();
        setLoading(true);
        resultData<SessionDetail>(axios.get('/api/event/admin/admission-ticket-credentials', {
            params: { eventId, boardId }, signal: controller.signal,
        }))
            .then(setDetail)
            .catch(error => {
                if (controller.signal.aborted) return;
                setDetail(undefined);
                reportError(error);
            })
            .finally(() => { if (!controller.signal.aborted) setLoading(false); });
        return () => controller.abort();
    }, [eventId, boardId, reload]);

    const closeDialog = () => {
        setDialog(null);
        setEditing(undefined);
        setSheet(undefined);
        setPreview(undefined);
        setImported(false);
    };

    const runAction = async (action: () => Promise<void>) => {
        setBusy(true);
        try { await action(); }
        catch (error) { reportError(error); }
        finally { setBusy(false); }
    };

    const toggleDownload = async () => {
        if (!detail) return;
        const open = !detail.downloadOpen;
        setToggling(true);
        try {
            message.success(await resultData<string>(axios.post('/api/event/admin/admission-ticket-open', {
                eventId, boardId, open,
            })));
            setDetail({ ...detail, downloadOpen: open });
        } catch (error) {
            reportError(error);
        } finally {
            setToggling(false);
        }
    };

    const saveCredential = (input: CredentialInput) => {
        if (!editing) return;
        void runAction(async () => {
            message.success(await resultData<string>(axios.post('/api/event/admin/admission-ticket-credential', {
                eventId, boardId, owner: editing.owner, ...input,
            })));
            closeDialog();
            refresh();
        });
    };

    const saveRules = () => runAction(async () => {
        message.success(await resultData<string>(axios.post('/api/event/admin/admission-ticket-rules', {
            eventId, boardId, rules, inherit,
        })));
        closeDialog();
        refresh();
    });

    const selectExcel = async (file: File) => {
        setSheet(undefined);
        setPreview(undefined);
        setImported(false);
        await runAction(async () => {
            const rows = await readExcelRows(file, headers);
            if (!rows.length) {
                message.warning('Excel 中没有待导入数据');
                return;
            }
            setSheet({ name: file.name, rows });
        });
        return Upload.LIST_IGNORE;
    };

    const importCredentials = () => runAction(async () => {
        if (!sheet) return;
        const confirming = Boolean(preview);
        const result = await resultData<ImportPreviewData>(axios.post('/api/event/admin/import-credentials', {
            eventId, boardId, content: rowsToTsv(sheet.rows), preview: !confirming,
        }));
        setPreview(result);
        if (confirming) {
            setSheet(undefined);
            setImported(true);
            refresh();
        }
    });

    const query = keyword.trim().toLowerCase();
    const rows = detail?.rows.filter(row => !query || [row.name, row.teamName, row.school, row.studentNumber, row.account, row.seat]
        .some(value => value?.toLowerCase().includes(query))) ?? [];

    return (
        <>
            <FormScreen title={`${name} · 参赛证明`} open onCancel={onBack}
                closable={!toggling && dialog === null} keyboard={!toggling && dialog === null} maskClosable={false}
                footer={<Button disabled={toggling || dialog !== null} onClick={onBack}>返回场次</Button>} width={960}>
                {!loading && !detail && <Alert type="error" showIcon message="参赛证明加载失败"
                    action={<Button size="small" onClick={refresh}>重试</Button>} />}
                {detail && <Space wrap style={{ marginBottom: 16 }}>
                    {downloadStatus(detail.downloadOpen)}
                    <Popconfirm title={detail.downloadOpen ? '关闭本场次的证明下载？' : '开放本场次的证明下载？'}
                        okText="确认" cancelText="取消"
                        onConfirm={toggleDownload}>
                        <Button disabled={loading} loading={toggling}>
                            {detail.downloadOpen ? '关闭下载' : '开放下载'}
                        </Button>
                    </Popconfirm>
                    <Button disabled={loading || toggling} onClick={() => {
                        setRules(detail.rules ?? '');
                        setInherit(detail.inheritsRules);
                        setDialog('rules');
                    }}>参赛选手须知</Button>
                    <Button type="primary" disabled={loading || toggling} icon={<ImportOutlined />}
                        onClick={() => setDialog('import')}>导入参赛证明</Button>
                    <Input allowClear aria-label="搜索参赛证明" placeholder="姓名、学号、账号、座位号"
                        value={keyword} onChange={event => setKeyword(event.target.value)} />
                </Space>}
                <Table<CredentialRow>
                    size="small"
                    rowKey={({ owner }) => [owner.personalSignupId, owner.teamSignupId, owner.teamDetailId].join('/')}
                    loading={loading}
                    dataSource={rows}
                    pagination={{ pageSize: 10, showSizeChanger: false }}
                    scroll={{ x: isTeam ? 860 : 700 }}
                    columns={[
                        ...(isTeam ? [{ title: '队伍', dataIndex: 'teamName', width: 160 }] : []),
                        { title: '选手', width: 100, render: (_, row) => row.name ?? '队伍共用' },
                        { title: '学校', dataIndex: 'school', width: 150 },
                        { title: '学号', dataIndex: 'studentNumber', width: 110 },
                        { title: '比赛账号', width: 130, render: (_, row) => row.account || '—' },
                        { title: '座位号', width: 90, render: (_, row) => row.seat || '—' },
                        { title: '密码', width: 78, render: (_, row) => row.passwordSet ? '已设置' : '未设置' },
                        { title: '操作', width: 72, fixed: 'right', render: (_, row) => (
                            <Button type="link" disabled={loading || toggling} onClick={() => {
                                setEditing(row);
                                setDialog('edit');
                            }}>编辑</Button>
                        ) },
                    ]}
                />
            </FormScreen>

            {editing && <FormScreen open={dialog === 'edit'} title={`编辑参赛证明 · ${editing.name ?? editing.teamName}`}
                onCancel={closeDialog} onOk={() => form.submit()} okText="保存" cancelText="取消"
                confirmLoading={busy} closable={!busy} keyboard={!busy} maskClosable={false} cancelButtonProps={{ disabled: busy }}>
                <Form form={form} preserve={false} clearOnDestroy onFinish={saveCredential} layout="vertical"
                    initialValues={{ account: editing.account ?? '', seat: editing.seat ?? '', password: '' }}>
                    <Form.Item label="比赛账号" name="account" rules={[{ required: true, whitespace: true }]}>
                        <Input maxLength={200} />
                    </Form.Item>
                    <Form.Item label={editing.passwordSet ? '新密码（留空保留）' : '比赛密码'} name="password"
                        rules={editing.passwordSet ? [] : [{ required: true, whitespace: true }]}>
                        <Input.Password maxLength={255} autoComplete="new-password" />
                    </Form.Item>
                    <Form.Item label="座位号" name="seat" rules={[{ required: true, whitespace: true }]}>
                        <Input maxLength={255} />
                    </Form.Item>
                </Form>
            </FormScreen>}

            <FormScreen open={dialog === 'rules'} title={`${name} · 参赛选手须知`}
                onCancel={closeDialog} onOk={saveRules} okText="保存" cancelText="取消"
                confirmLoading={busy} closable={!busy} keyboard={!busy} maskClosable={false} cancelButtonProps={{ disabled: busy }}>
                <Checkbox checked={inherit} onChange={event => setInherit(event.target.checked)}>
                    沿用赛事默认须知
                </Checkbox>
                <Input.TextArea aria-label="参赛选手须知" rows={8} value={rules} disabled={inherit}
                    placeholder="留空时使用系统默认须知" style={{ marginTop: 12 }}
                    onChange={event => setRules(event.target.value)} />
            </FormScreen>

            <FormScreen open={dialog === 'import'} title={`${name} · 导入参赛证明`} width={760}
                onCancel={closeDialog} onOk={imported ? closeDialog : importCredentials}
                okText={imported ? '完成' : preview ? '确认导入可用数据' : '上传并校验'} cancelText="取消"
                confirmLoading={busy} closable={!busy} keyboard={!busy} maskClosable={false}
                cancelButtonProps={{ disabled: busy }}
                okButtonProps={{ disabled: !imported && (!sheet || (preview !== undefined && !preview.success)) }}>
                <Alert type="info" showIcon message="重复导入会更新本场次已有的比赛账号、密码和座位号"
                    description={isTeam ? '队伍共用凭证请将学校与成员学号留空。个人凭证请填写学校全称和成员学号。'
                        : '请按模板填写实名认证所用的学校全称和学号。'}
                    style={{ marginBottom: 16 }} />
                <Space wrap>
                    <Button icon={<DownloadOutlined />} onClick={() => downloadExcelTemplate({
                        fileName: '参赛证明导入模板.xlsx',
                        headers,
                        examples: [isTeam ? ['示例队伍', '示例大学', '20230001', 'contest01', 'password', 'A01']
                            : ['示例大学', '20230001', 'contest01', 'password', 'A01']],
                    })}>下载 Excel 模板</Button>
                    <Upload accept=".xlsx,.xls" disabled={busy} showUploadList={false} beforeUpload={selectExcel}>
                        <Button disabled={busy} icon={<UploadOutlined />}>{sheet || imported ? '选择另一个 Excel' : '选择 Excel'}</Button>
                    </Upload>
                </Space>
                {sheet && <p>{sheet.name}（{sheet.rows.length} 条）</p>}
                {preview && !imported && <ImportPreview data={preview} />}
                {preview && imported && <>
                    <Alert style={{ marginTop: 16 }} type={preview.failure ? 'warning' : 'success'} showIcon
                        message={`导入完成，成功 ${preview.success ?? 0} 条，失败 ${preview.failure ?? 0} 条`} />
                    {Boolean(preview.failedList?.length) && <ul>
                        {preview.failedList?.map((entry, index) => (
                            <li key={index}>{typeof entry === 'string' ? entry : `${entry.content}：${entry.reason}`}</li>
                        ))}
                    </ul>}
                </>}
            </FormScreen>
        </>
    );
}
