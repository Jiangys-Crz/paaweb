"use client";

import React, { useEffect, useState } from 'react';
import { Card, Button, Checkbox, Grid, List, Tag, Space, Input, message, Statistic, Breadcrumb, Row, Col, Alert, Select, Radio, Popconfirm, Upload } from 'antd';
import FormScreen from '@/app/components/FormScreen';
import { AdminTable as Table } from '@/app/admin/AdminTable';
import { ArrowLeftOutlined, ReloadOutlined, SearchOutlined, FileExcelOutlined, UploadOutlined, CheckCircleOutlined, StopOutlined, DownloadOutlined } from '@ant-design/icons';
import { useParams, useNavigate } from '@/app/admin/_legacy/router';
import axios from 'axios';
import dayjs from 'dayjs';
import ImportPreview, { ImportPreviewData } from '../components/ImportPreview';
import AdmissionTicketManagerModal from './AdmissionTicketManagerModal';
import { downloadExcelTemplate, readExcelRows, rowsToTsv } from '@/utils/excelImport';

const { TextArea } = Input;
const { Option } = Select;
interface SignupRecord {
    signupId: number;
    numberId?: string;
    realName?: string;
    teamName?: string;
    schoolName?: string;
}

const EventSignupManager: React.FC = () => {
    const { eventId } = useParams();
    const navigate = useNavigate();
    const compact = Grid.useBreakpoint().md === false;
    
    const [list, setList] = useState<any[]>([]);
    const [loading, setLoading] = useState(false);
    const [eventInfo, setEventInfo] = useState<any>({});
    const [pagination, setPagination] = useState({ current: 1, pageSize: 10, total: 0 });
    const [keyword, setKeyword] = useState(''); 
    const [statusFilter, setStatusFilter] = useState('all'); 
    const [teamTypeFilter, setTeamTypeFilter] = useState('all');
    const [selectedRowKeys, setSelectedRowKeys] = useState<React.Key[]>([]);
    const [viewType, setViewType] = useState('summary'); 
    const [isImportOpen, setIsImportOpen] = useState(false);
    const [importRows, setImportRows] = useState<string[][]>([]);
    const [importPreview, setImportPreview] = useState<ImportPreviewData | null>(null);
    const [isTicketManagerOpen, setIsTicketManagerOpen] = useState(false);

    const [rejectReason, setRejectReason] = useState('');
    const [isRejectModalOpen, setIsRejectModalOpen] = useState(false);
    const [rejectTarget, setRejectTarget] = useState<{ids: any[]} | null>(null);

    useEffect(() => { if(eventId) fetchEventInfo(); }, [eventId]);

    // 监听筛选条件变化，自动刷新
    useEffect(() => { 
        if (eventInfo.eventId) fetchSignups(1, pagination.pageSize); 
    }, [eventInfo.eventId, viewType, statusFilter, teamTypeFilter]);

    // 监听搜索关键词，防抖刷新
    useEffect(() => {
        if (!eventInfo.eventId) return;
        const timer = setTimeout(() => {
            fetchSignups(1, pagination.pageSize);
        }, 500);
        return () => clearTimeout(timer);
    }, [keyword]);

    const fetchEventInfo = async () => {
        try {
            const res = await axios.get(`/api/event/detail/${eventId}`);
            if (res.data.code === 200) setEventInfo(res.data.data);
        } catch (e) { message.error('获取赛事信息失败'); }
    };

    const fetchSignups = async (current: number, size: number) => {
        setLoading(true);
        try {
            const res = await axios.get(`/api/event/admin/signups`, {
                params: { eventId, current, size, keyword, status: statusFilter, teamType: teamTypeFilter, viewType }
            });
            if (res.data.code === 200) {
                setList(res.data.data.records);
                setPagination({
                    current: res.data.data.current,
                    pageSize: res.data.data.size,
                    total: res.data.data.total
                });
                setSelectedRowKeys([]);
            }
        } finally { setLoading(false); }
    };

    const rowKey = (record: SignupRecord) =>
        viewType === 'detail' && record.numberId ? `${record.signupId}_${record.numberId}` : record.signupId;

    const handleBatchUpdate = async (status: string, ids?: any[]) => {
        const targetIds = ids || [...new Set(list.filter(record => selectedRowKeys.includes(rowKey(record))).map(record => record.signupId))];
        if (targetIds.length === 0) return message.warning('请先选择记录');

        if (status === 'rejected') {
            setRejectTarget({ ids: targetIds });
            setRejectReason('');
            setIsRejectModalOpen(true);
            return;
        }

        try {
            const res = await axios.post('/api/event/admin/batch-update-status', { eventId, signupIds: targetIds, status });
            if (res.data.code !== 200) return message.error(res.data.msg || '操作失败');
            message.success('操作成功');
            fetchSignups(pagination.current, pagination.pageSize);
            fetchEventInfo();
            if(!ids) setSelectedRowKeys([]);
        } catch (e) { message.error('操作失败'); }
    };

    const handleConfirmReject = async () => {
        if (!rejectTarget) return;
        try {
            const res = await axios.post('/api/event/admin/batch-update-status', {
                eventId, 
                signupIds: rejectTarget.ids, 
                status: 'rejected',
                reason: rejectReason
            });
            if (res.data.code !== 200) return message.error(res.data.msg || '操作失败');
            message.success('操作成功');
            fetchSignups(pagination.current, pagination.pageSize);
            fetchEventInfo();
            setSelectedRowKeys([]);
            setIsRejectModalOpen(false);
        } catch (e) { message.error('操作失败'); }
    };

    const [importLoading, setImportLoading] = useState(false);
    const handleImport = async () => {
        if(!importRows.length) return message.warning('请先上传填写好的 Excel 文件');
        setImportLoading(true);
        try {
            const confirming = Boolean(importPreview);
            const res = await axios.post('/api/event/admin/batch-import', { eventId, content: rowsToTsv(importRows), preview: !confirming });
            if(res.data.code === 200) {
                if (!confirming) {
                    setImportPreview(res.data.data);
                    return;
                }
                message.success(`成功:${res.data.data.success}, 失败:${res.data.data.failure}`);
                setIsImportOpen(false);
                setImportRows([]);
                setImportPreview(null);
                fetchSignups(1, 10);
            } else { message.error(res.data.msg); }
        } catch (e) { message.error('导入请求失败'); } finally { setImportLoading(false); }
    };

    const signupGroups = eventInfo.type === 'GPLT'
        ? ['星芒初绽', '长风破浪', '凌霄问鼎']
        : eventInfo.type === 'LANQIAO'
            ? ['C/C++程序设计', 'Python程序设计', 'Java软件开发']
            : ['正式参赛', '女生队伍', '打星参赛'];
    const signupHeaders = eventInfo.isTeam === 1
        ? ['队伍名称', '队伍类型', '是否参与排名', '指导老师']
        : ['学校', '学号', '姓名', '参赛组别', '是否参与排名', '指导老师'];
    const signupTemplateHeaders = signupHeaders.map(header =>
        header === '队伍类型' || header === '参赛组别'
            ? `${header}（${signupGroups.join('、')}）`
            : header === '是否参与排名' ? '是否参与排名（是/否）' : header);
    const selectExcel = async (file: File) => {
        try {
            const rows = await readExcelRows(file, signupHeaders, signupTemplateHeaders);
            if (!rows.length) {
                message.warning('Excel 中没有待导入数据');
                return false;
            }
            setImportRows(rows);
            setImportPreview(null);
            message.success(`已读取 ${rows.length} 条数据，请上传校验`);
        } catch (error) {
            message.error(error instanceof Error ? error.message : 'Excel 读取失败');
        }
        return false;
    };

    const closeSignupImport = () => { setIsImportOpen(false); setImportRows([]); setImportPreview(null); };

    const [exportLoading, setExportLoading] = useState(false);
    const handleExport = () => {
        setExportLoading(true);
        axios({
            url: `/api/event/admin/export?eventId=${eventId}&viewType=${viewType}&keyword=${keyword || ''}&status=${statusFilter === 'all' ? '' : statusFilter}&teamType=${teamTypeFilter === 'all' ? '' : teamTypeFilter}`,
            method: 'GET',
            responseType: 'blob',
        }).then((response) => {
            const url = window.URL.createObjectURL(new Blob([response.data]));
            const link = document.createElement('a');
            link.href = url;
            link.setAttribute('download', `${eventInfo.name}_${viewType}_名单.xlsx`);
            document.body.appendChild(link);
            link.click();
            document.body.removeChild(link);
            message.success('导出成功');
        }).catch(() => message.error('导出失败')).finally(() => setExportLoading(false));
    };

    const columns: any[] = [
        { title: '学院', dataIndex: 'schoolName', width: 140, fixed: 'left' },
    ];

    if (eventInfo.isTeam === 1) {
        columns.push({ title: '队伍名称', dataIndex: 'teamName', width: 150, fixed: 'left' });
        
        columns.push({
            title: '队伍类型',
            dataIndex: 'teamType',
            width: 120,
            render: (t: string) => {
                // XCPC团队赛若为空默认为正式队伍
                let type = t;
                if (!type && !['LANQIAO', 'GPLT'].includes(eventInfo.type)) {
                    type = 'official';
                }

                if(type === 'star') return <Tag color="orange">打星队伍</Tag>;
                if(type === 'official') return <Tag color="blue">正式队伍</Tag>;
                if(type === 'girl') return <Tag color="magenta">女生队伍</Tag>;
                if (['星芒初绽', '长风破浪', '凌霄问鼎'].includes(type)) {
                    return <Tag color="purple">{type}</Tag>;
                }
                return <Tag>{type || '-'}</Tag>;
            }
        });

        if (viewType === 'detail') {
            columns.push(
                { title: '姓名', dataIndex: 'realName', width: 100 },
                { title: '性别', dataIndex: 'gender', width: 60 },
                { title: '学号', dataIndex: 'numberId', width: 120 },
                { title: '专业', dataIndex: 'majorName', width: 140 },
                { title: '年级', dataIndex: 'gradeYear', width: 80 }, // 🔴 新增
                { title: '班级', dataIndex: 'className', width: 120 }
            );
        } else {
            columns.push(
                { title: '队伍成员', dataIndex: 'membersContent', render: (t:string) => <div style={{whiteSpace:'pre-wrap', fontSize: 12}}>{t}</div>, width: 200 }
            );
        }
    } else {
        columns.push(
            { title: '姓名', dataIndex: 'realName', width: 100, fixed: 'left' },
            { title: '性别', dataIndex: 'gender', width: 60 },
            { title: '学号', dataIndex: 'numberId', width: 120 },
            { title: '专业', dataIndex: 'majorName', width: 140 },
            { title: '年级', dataIndex: 'gradeYear', width: 80 }, // 🔴 新增
            { title: '班级', dataIndex: 'className', width: 120 }
        );
        
        columns.push({
            title: '参赛组别',
            dataIndex: 'teamType',
            width: 130,
            render: (t: string) => {
                // XCPC个人赛若为空默认为正式参赛
                let type = t;
                if (!type && !['LANQIAO', 'GPLT'].includes(eventInfo.type)) {
                    type = 'official';
                }
                
                if (!type) return <span style={{color:'#ccc'}}>-</span>;
                if(type === 'star') return <Tag color="orange">打星参赛</Tag>;
                if(type === 'official') return <Tag color="blue">正式参赛</Tag>;
                if(type === 'girl') return <Tag color="magenta">女生队伍</Tag>;
                if (['C/C++程序设计', 'Python程序设计', 'Java软件开发'].includes(type)) {
                    return <Tag color="geekblue">{type}</Tag>;
                }
                return <Tag>{type}</Tag>;
            }
        });
    }

    columns.push(
        { title: '指导老师', dataIndex: 'advisor', width: 100 },
        { 
            title: '参与排名', 
            dataIndex: 'isRanking', 
            width: 90, 
            render: (v: number) => v === 0 ? <Tag>否</Tag> : <Tag color="green">是</Tag> 
        },
        { title: '报名时间', dataIndex: 'signupTime', render: (t:string) => dayjs(t).format('MM-DD HH:mm'), width: 120 },
        { 
            title: '状态', 
            dataIndex: 'status', 
            width: 90,
            fixed: 'right',
            render: (s:string) => {
                const map:any = { approved: {c:'green',t:'已报名'}, rejected: {c:'red',t:'已拒绝'}, pending: {c:'gold',t:'待审核'}, cancelled: {c:'default',t:'已取消'} };
                return <Tag color={map[s]?.c}>{map[s]?.t}</Tag>;
            } 
        },
        {
            title: '操作',
            key: 'action',
            fixed: 'right',
            width: 140,
            render: (_: any, record: any) => (
                <Space size="small">
                    {record.status !== 'approved' && (
                        <Popconfirm title="通过？" onConfirm={() => handleBatchUpdate('approved', [record.signupId])}>
                            <Button type="link" size="small" icon={<CheckCircleOutlined />} style={{color: '#52c41a'}}>通过</Button>
                        </Popconfirm>
                    )}
                    {record.status !== 'rejected' && (
                        <Button type="link" size="small" danger icon={<StopOutlined />} onClick={() => handleBatchUpdate('rejected', [record.signupId])}>拒绝</Button>
                    )}
                </Space>
            )
        }
    );

    const paginationProps = {
        ...pagination,
        showSizeChanger: true,
        showQuickJumper: !compact,
        showTotal: (total: number) => `共 ${total} 条`,
        onChange: (page: number, size: number) => fetchSignups(page, size),
    };
    const renderCell = (column: typeof columns[number], record: typeof list[number]) => {
        const value = record[column.dataIndex];
        return column.render ? column.render(value, record) : value ?? '—';
    };
    const identityKey = eventInfo.isTeam === 1 && viewType !== 'detail' ? 'teamName' : 'realName';
    const mobileStatus = columns.find(column => column.dataIndex === 'status');
    const mobileActions = columns.find(column => column.key === 'action');
    const mobileFields = columns.filter(column => column.dataIndex && ![identityKey, 'status', 'schoolName'].includes(column.dataIndex));

    return (
        <div>
            <Breadcrumb items={[{ title: '后台' }, { title: '赛事管理', href: '/admin/contest' }, { title: '报名名单' }]} style={{ marginBottom: 16 }} />
            <Card>
                <div style={{ marginBottom: 16, display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 12 }}>
                    <Space>
                        <Button icon={<ArrowLeftOutlined />} onClick={() => navigate('/admin/contest')}>返回</Button>
                        <h3 style={{margin:0}}>{eventInfo.name}</h3>
                    </Space>
                    <Space wrap>
                        <Button onClick={() => {fetchEventInfo(); fetchSignups(1,10)}} icon={<ReloadOutlined />}>刷新</Button>
                        
                        <Button disabled={!eventInfo.eventId} onClick={() => setIsTicketManagerOpen(true)}>管理参赛证明</Button>
                        <Button icon={<FileExcelOutlined />} onClick={handleExport} loading={exportLoading}>导出Excel</Button>
                        <Button icon={<UploadOutlined />} onClick={() => setIsImportOpen(true)}>批量报名</Button>
                    </Space>
                </div>
                
                <Row gutter={16} style={{marginBottom: 16, background: 'var(--neu-surface, #f0f0f3)', padding: '12px', border: '1px solid var(--neu-shade, #c9cbd4)', borderRadius: 6}}>
                    <Col span={8}><Statistic title="最大名额" value={eventInfo.maxSignup} suffix={eventInfo.isTeam?"队":"人"} /></Col>
                    <Col span={8}><Statistic title="已报名" value={eventInfo.signupCount} valueStyle={{ color: '#3f8600' }} suffix={eventInfo.isTeam?"队":"人"} /></Col>
                    <Col span={8}><Statistic title="剩余名额" value={Math.max(0, (eventInfo.maxSignup||0) - (eventInfo.signupCount||0))} /></Col>
                </Row>

                <div style={{ marginBottom: 16, display:'flex', justifyContent:'space-between', alignItems:'center' }}>
                    <Space>
                        <Select value={statusFilter} onChange={val => setStatusFilter(val)} style={{width: 120}}>
                            <Option value="all">全部状态</Option>
                            <Option value="approved">已报名</Option>
                            <Option value="pending">待审核</Option>
                            <Option value="rejected">已拒绝</Option>
                            <Option value="cancelled">已取消</Option>
                        </Select>
                        <Select value={teamTypeFilter} onChange={val => setTeamTypeFilter(val)} style={{width: 140}}>
                            <Option value="all">全部组别</Option>
                            {eventInfo.type === 'GPLT' ? (
                                <>
                                    <Option value="星芒初绽">星芒初绽</Option>
                                    <Option value="长风破浪">长风破浪</Option>
                                    <Option value="凌霄问鼎">凌霄问鼎</Option>
                                </>
                            ) : eventInfo.type === 'LANQIAO' ? (
                                <>
                                    <Option value="C/C++程序设计">C/C++</Option>
                                    <Option value="Python程序设计">Python</Option>
                                    <Option value="Java软件开发">Java</Option>
                                </>
                            ) : (
                                <>
                                    <Option value="official">正式参赛</Option>
                                    <Option value="girl">女生队伍</Option>
                                    <Option value="star">打星参赛</Option>
                                </>
                            )}
                        </Select>
                        <Input placeholder="搜索姓名/学号/队名" value={keyword} onChange={e=>setKeyword(e.target.value)} style={{width: 200}} />
                        <Button type="primary" onClick={()=>{}} icon={<SearchOutlined />}>搜索</Button>
                    </Space>

                    <Space>
                        {eventInfo.isTeam === 1 && (
                            <Radio.Group value={viewType} onChange={e => setViewType(e.target.value)} buttonStyle="solid">
                                <Radio.Button value="summary">按队伍</Radio.Button>
                                <Radio.Button value="detail">按成员</Radio.Button>
                            </Radio.Group>
                        )}
                        <Button type="primary" ghost disabled={selectedRowKeys.length === 0} onClick={() => handleBatchUpdate('approved')}>批量通过</Button>
                        
                        <Button danger disabled={selectedRowKeys.length === 0} onClick={() => handleBatchUpdate('rejected')}>批量拒绝</Button>
                    </Space>
                </div>

                {compact ? <>
                    <Checkbox className="admin-signup-select-all" disabled={!list.length}
                        checked={!!list.length && list.every(record => selectedRowKeys.includes(rowKey(record)))}
                        indeterminate={selectedRowKeys.length > 0 && selectedRowKeys.length < list.length}
                        onChange={event => setSelectedRowKeys(event.target.checked ? list.map(rowKey) : [])}>
                        全选当前页
                    </Checkbox>
                    <List className="admin-signup-records" loading={loading} dataSource={list} rowKey={rowKey}
                        pagination={{ ...paginationProps, simple: true, showSizeChanger: false }}
                        renderItem={record => {
                            const key = rowKey(record);
                            const label = record[identityKey] || record.teamName || '报名记录';
                            return <List.Item>
                                <div className="admin-signup-summary">
                                    <Checkbox aria-label={`选择${label}`} checked={selectedRowKeys.includes(key)}
                                        onChange={event => setSelectedRowKeys(keys => event.target.checked ? [...new Set([...keys, key])] : keys.filter(item => item !== key))} />
                                    <strong>{label}</strong>
                                    {renderCell(mobileStatus, record)}
                                </div>
                                {record.schoolName && <p>{record.schoolName}</p>}
                                <details>
                                    <summary>报名资料</summary>
                                    <dl>{mobileFields.map(column => <div key={column.dataIndex}>
                                        <dt>{column.title}</dt><dd>{renderCell(column, record) || '—'}</dd>
                                    </div>)}</dl>
                                </details>
                                <div className="admin-signup-actions">{renderCell(mobileActions, record)}</div>
                            </List.Item>;
                        }} />
                </> : <Table
                    rowKey={rowKey}
                    columns={columns}
                    dataSource={list}
                    loading={loading}
                    pagination={paginationProps}
                    rowSelection={{ selectedRowKeys, onChange: setSelectedRowKeys }}
                    scroll={{ x: 1600 }}
                />}
            </Card>

            <FormScreen title="批量导入报名" open={isImportOpen} onCancel={closeSignupImport} onOk={handleImport} okText={importPreview ? '确认导入可用数据' : '上传并校验'} confirmLoading={importLoading} width={760}>
                <Alert 
                    message="导入格式说明"
                    description={
                        <div style={{fontSize: 12}}>
                            <p><strong>个人赛：</strong>学校 &emsp; 学号 &emsp; 姓名 &emsp; [参赛组别] &emsp; [是否参与排名(是/否)] &emsp; [指导老师]</p>
                            <p><strong>团队赛：</strong>队伍名称 &emsp; [队伍类型] &emsp; [是否参与排名(是/否)] &emsp; [指导老师]</p>
                            <p><strong>当前赛制组别：</strong>{signupGroups.join('、')}。{['GPLT', 'LANQIAO'].includes(eventInfo.type) ? '组别必填。' : '留空默认正式参赛；正式参赛的全女生队伍（或女生个人）自动归为女生队伍。'}</p>
                            <p style={{color: '#999'}}>* 个人赛学校请填写实名认证中的学校（大学）全称；团队赛需保证队伍已存在。请下载对应赛事模板填写后上传。</p>
                        </div>
                    }
                    type="info" 
                    showIcon 
                    style={{marginBottom:10}} 
                />
                <Space wrap>
                    <Button icon={<DownloadOutlined />} onClick={() => downloadExcelTemplate({
                        fileName: eventInfo.isTeam === 1 ? '团队赛报名导入模板.xlsx' : '个人赛报名导入模板.xlsx',
                        headers: signupTemplateHeaders,
                        examples: eventInfo.isTeam === 1 ? [['示例队伍', signupGroups[0], '是', '李老师']] : [['示例大学', '20230001', '张三', signupGroups[0], '是', '王老师']],
                    })}>下载 Excel 模板</Button>
                    <Upload accept=".xlsx,.xls" maxCount={1} beforeUpload={(file) => selectExcel(file as File)} onRemove={() => { setImportRows([]); setImportPreview(null); }}>
                        <Button icon={<UploadOutlined />}>选择填写好的 Excel</Button>
                    </Upload>
                </Space>
                {importRows.length > 0 && <div style={{ marginTop: 8, color: '#666' }}>已读取 {importRows.length} 条数据</div>}
                {importPreview && <ImportPreview data={importPreview} />}
            </FormScreen>

            {isTicketManagerOpen && (
                <AdmissionTicketManagerModal
                    eventId={eventInfo.eventId}
                    eventName={eventInfo.name}
                    isTeam={eventInfo.isTeam === 1}
                    onClose={() => setIsTicketManagerOpen(false)}
                />
            )}

            <FormScreen
                title="拒绝报名"
                open={isRejectModalOpen}
                onCancel={() => setIsRejectModalOpen(false)}
                onOk={handleConfirmReject}
                okText="确认拒绝"
                okType="danger"
            >
                <div style={{ marginBottom: 12, color: '#666' }}>
                    将拒绝 {rejectTarget?.ids?.length || 0} 个报名记录。
                    请填写拒绝原因，系统将通过邮件通知用户。
                </div>
                <TextArea
                    rows={4}
                    value={rejectReason}
                    onChange={e => setRejectReason(e.target.value)}
                    placeholder="请输入拒绝原因（必填）"
                />
            </FormScreen>
        </div>
    );
};
export default EventSignupManager;
