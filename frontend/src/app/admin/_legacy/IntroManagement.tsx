"use client";

import React, { useState, useEffect, useCallback, useRef } from 'react';
import { AutoComplete, Card, Button, message, Modal, Select, Spin, Avatar, Input, Upload, List, Typography, Tooltip, Switch, Form, Table, Tag, Popconfirm, InputNumber, Space } from 'antd';
import type { UploadProps } from 'antd'; 

import { MdEditor, type ExposeParam } from '@/app/components/content/SecureMarkdownEditor';
import { SaveOutlined, UserAddOutlined, PlusOutlined, DeleteOutlined, UploadOutlined, PictureOutlined, EditOutlined, ArrowUpOutlined, ArrowDownOutlined, DownloadOutlined } from '@ant-design/icons';
import axios from 'axios';
import { userCardHtml, userSearchLabel } from '@/types/user';
import ImportPreview, { ImportPreviewData } from './components/ImportPreview';
import { downloadExcelTemplate, readExcelRows, rowsToTsv } from '@/utils/excelImport';
import { describeRequestError } from '@/utils/errorMessage';

const MEMBER_IMPORT_HEADERS = ['部门', '职位', '姓名', '学校', '学号'];
const MEMBER_SORT_HEADER = '排序号';
const DEFAULT_MEMBER_TERM = '2025-2026学年';
const MIN_MEMBER_SORT = -2147483648;
const MAX_MEMBER_SORT = 2147483647;
const getNameOptions = (names: string[]) =>
    Array.from(new Set(names.map(name => name.trim()).filter(Boolean))).map(value => ({ value }));

const filterNameOption = (input: string, option?: { value?: string }) =>
    (option?.value ?? '').toLowerCase().includes(input.trim().toLowerCase());

interface MemberRecord {
    memberId: number;
    term: string;
    department: string;
    position: string;
    userId?: number;
    realName?: string;
    schoolName?: string;
    numberId?: string;
    avatarFileId?: number;
    avatarUrl?: string;
    introduction?: string;
    sortOrder: number;
}

const { Text } = Typography;

const debounce = <F extends (...args: any[]) => void>(func: F, wait: number) => {
    let timeout: ReturnType<typeof setTimeout> | null = null;
    return (...args: Parameters<F>) => {
        if (timeout) clearTimeout(timeout);
        timeout = setTimeout(() => func(...args), wait);
    };
};

interface ImageItem {
    uid: string;
    imageUrl: string;
    linkUrl?: string;
    title?: string;
    theme?: 'light' | 'dark';
    academicYear?: string;
    sortOrder?: number;
}

interface EditorImageUploadResponse {
    code: number;
    data?: number | string;
    msg?: string;
}

type IntroCategory = 'showcase_bg' | 'honors' | 'association' | 'rules' | 'association_member' | 'system_config';

const categoryTitles: Record<IntroCategory, string> = {
    showcase_bg: '首页背景轮播图',
    honors: '协会荣誉墙设置',
    association: '协会简介',
    rules: '基本规则',
    association_member: '协会成员',
    system_config: '是否开放注册',
};

const IntroManagement: React.FC<{ initialCategory?: IntroCategory }> = ({ initialCategory = 'showcase_bg' }) => {
    const category = initialCategory;
    const [content, setContent] = useState('');
    const [imageItems, setImageItems] = useState<ImageItem[]>([]); 
    const [systemConfig, setSystemConfig] = useState({ allow_register: true }); 
    const [loading, setLoading] = useState(false);
    
    const editorRef = useRef<ExposeParam>(null);
    const [isUserModalOpen, setIsUserModalOpen] = useState(false);
    const [fetching, setFetching] = useState(false);
    const [userOptions, setUserOptions] = useState<any[]>([]);
    const user = typeof window === 'undefined' ? {} : JSON.parse(localStorage.getItem('user_info') || '{}');
    const isListMode = ['honors', 'showcase_bg'].includes(category);
    const isConfigMode = category === 'system_config'; 
    
    // States for Association Member Mode
    const isMemberMode = category === 'association_member';
    const [memberTerms, setMemberTerms] = useState<string[]>([]);
    const [selectedMemberTerm, setSelectedMemberTerm] = useState(DEFAULT_MEMBER_TERM);
    const [memberList, setMemberList] = useState<MemberRecord[]>([]);
    const [selectedDeptFilter, setSelectedDeptFilter] = useState<string>();
    const memberListRequest = useRef(0);
    const [isMemberModalOpen, setIsMemberModalOpen] = useState(false);
    const [savingMember, setSavingMember] = useState(false);
    const [editingMember, setEditingMember] = useState<MemberRecord | null>(null);
    const [memberForm] = Form.useForm();
    const formTerm: string = Form.useWatch('term', memberForm)?.trim() ?? '';
    const formDepartment: string = Form.useWatch('department', memberForm)?.trim() ?? '';
    const [otherTermMembers, setOtherTermMembers] = useState<{ term: string; members: MemberRecord[] }>();
    const [memberAvatarFileId, setMemberAvatarFileId] = useState<number | null>(null);
    const [memberAvatarUrl, setMemberAvatarUrl] = useState<string>('');
    const [isBatchImportModalOpen, setIsBatchImportModalOpen] = useState(false);
    const [batchImporting, setBatchImporting] = useState(false);
    const [batchImportForm] = Form.useForm();
    const [batchImportRows, setBatchImportRows] = useState<string[][]>([]);
    const [batchImportPreview, setBatchImportPreview] = useState<ImportPreviewData | null>(null);

    const fetchMemberTermsAndList = useCallback(async (targetTerm?: string) => {
        const requestId = ++memberListRequest.current;
        setLoading(true);
        try {
            const termsRes = await axios.get('/api/association-member/terms');
            if (requestId !== memberListRequest.current) return;
            if (termsRes.data.code !== 200) {
                message.error(termsRes.data.msg || '加载成员学年失败');
                return;
            }

            const terms: string[] = [...(termsRes.data.data || [])].sort((a, b) => b.localeCompare(a));
            const term = targetTerm && terms.includes(targetTerm) ? targetTerm : terms[0] || DEFAULT_MEMBER_TERM;
            const listRes = await axios.get('/api/association-member/list', { params: { term } });
            if (requestId !== memberListRequest.current) return;
            if (listRes.data.code !== 200) {
                message.error(listRes.data.msg || '加载成员列表失败');
                return;
            }
            setMemberTerms(terms.length ? terms : [term]);
            setSelectedMemberTerm(term);
            setMemberList(listRes.data.data || []);
        } catch (error) {
            if (requestId === memberListRequest.current) message.error(describeRequestError(error, '加载成员列表失败'));
        } finally {
            if (requestId === memberListRequest.current) setLoading(false);
        }
    }, []);

    useEffect(() => {
        if (!isMemberModalOpen || !memberTerms.includes(formTerm) || formTerm === selectedMemberTerm) return;
        const abort = new AbortController();
        axios.get('/api/association-member/list', { params: { term: formTerm }, signal: abort.signal })
            .then(res => {
                if (!abort.signal.aborted && res.data.code === 200) {
                    setOtherTermMembers({ term: formTerm, members: res.data.data || [] });
                }
            })
            .catch(() => {});
        return () => abort.abort();
    }, [formTerm, isMemberModalOpen, memberTerms, selectedMemberTerm]);

    useEffect(() => {
        setContent('');
        setImageItems([]);
        setSystemConfig({ allow_register: true });
        
        if (isMemberMode) {
            fetchMemberTermsAndList();
        } else {
            axios.get(`/api/intro/${category}`).then(res => {
                if (res.data.code === 200 && res.data.data) {
                    const rawContent = res.data.data.content || '';
                    
                    if (isListMode) {
                        try {
                            const parsed = JSON.parse(rawContent);
                            if (Array.isArray(parsed)) setImageItems(parsed);
                        } catch (e) { setImageItems([]); }
                        } else if (isConfigMode) {
                        try {
                            const parsed = JSON.parse(rawContent);
                            if (parsed && typeof parsed === 'object') setSystemConfig(parsed);
                        } catch (e) { setSystemConfig({ allow_register: true }); }
                    } else {
                        setContent(rawContent);
                    }
                } else if (isConfigMode) {
                    setSystemConfig({ allow_register: true });
                }
            });
        }
    }, [category, isListMode, isConfigMode, isMemberMode, fetchMemberTermsAndList]);

    const debounceSearch = useCallback(
        debounce(async (value: string) => {
            if (!value) return;
            setFetching(true);
            try {
                const res = await axios.get(`/api/user/search?keyword=${value}`);
                if (res.data.code === 200) {
                    setUserOptions(res.data.data);
                }
            } finally {
                setFetching(false);
            }
        }, 500),
        []
    );

    const handleSave = async () => {
        setLoading(true);
        let finalContent = content;
        if (isListMode) {
            finalContent = JSON.stringify(imageItems);
        } else if (isConfigMode) {
            finalContent = JSON.stringify(systemConfig);
        }

        try {
            const res = await axios.post('/api/intro/update', {
                category,
                content: finalContent,
                operatorId: user.userId
            });
            if (res.data.code === 200) message.success('保存成功');
            else message.error(res.data.msg || '保存失败');
        } catch (e) {
            message.error('请求异常');
        } finally {
            setLoading(false);
        }
    };

    const addImageItem = () => {
        setImageItems([...imageItems, { uid: Date.now().toString(), imageUrl: '', linkUrl: '', title: '', academicYear: undefined, sortOrder: 0 }]);
    };

    const removeImageItem = (index: number) => {
        const newItems = [...imageItems];
        newItems.splice(index, 1);
        setImageItems(newItems);
    };

    const updateImageItem = (index: number, field: keyof ImageItem, value: string) => {
        const newItems = [...imageItems];
        newItems[index] = { ...newItems[index], [field]: value };
        setImageItems(newItems);
    };

    const uploadEditorImages = async (files: File[], callback: (urls: string[]) => void) => {
        const results = await Promise.allSettled(files.map(async (file) => {
            if (!/\.(png|jpe?g|gif)$/i.test(file.name)) {
                throw new Error('仅支持 PNG、JPG、JPEG、GIF 图片');
            }
            if (file.size > 5 * 1024 * 1024) {
                throw new Error('图片大小不能超过 5MiB');
            }
            const body = new FormData();
            body.append('file', file);
            const response = await axios.post<EditorImageUploadResponse>('/api/file/upload', body, {
                withCredentials: true,
            });
            if (response.data.code !== 200) {
                throw new Error(response.data.msg || '图片上传失败');
            }
            const fileId = response.data.data;
            if ((typeof fileId === 'number' && !Number.isSafeInteger(fileId))
                || !/^[1-9]\d*$/.test(String(fileId ?? ''))) {
                throw new Error('服务器未返回有效的图片编号，请重试');
            }
            return `/api/file/image/${fileId}`;
        }));

        const urls: string[] = [];
        const failures: string[] = [];
        results.forEach((result, index) => {
            if (result.status === 'fulfilled') urls.push(result.value);
            else failures.push(`${files[index].name}：${describeRequestError(result.reason,
                result.reason instanceof Error ? result.reason.message : '图片上传失败')}`);
        });
        // Always release the editor's upload state and insert each successful image,
        // even when another file in the same batch failed.
        callback(urls);
        if (failures.length) message.error(failures.join('；'));
    };

    const getUploadProps = (index: number): UploadProps => ({
        name: 'file',
        action: '/api/file/upload',
        data: { uploaderId: user?.userId },
        showUploadList: false,
        beforeUpload: (file) => {
            const isLt50M = file.size / 1024 / 1024 < 50;
            if (!isLt50M) {
                message.error('图片大小不能超过 5MB!');
                return Upload.LIST_IGNORE;
            }
            return true;
        },
        onChange: (info) => {
            if (info.file.status === 'done') {
                if (info.file.response && info.file.response.code === 200) {
                    const fileId = info.file.response.data;
                    const imgUrl = `/api/file/image/${fileId}`;
                    updateImageItem(index, 'imageUrl', imgUrl);
                    message.success('图片上传成功');
                } else {
                    message.error('服务器返回错误');
                }
            } else if (info.file.status === 'error') {
                message.error('上传失败');
            }
        }
    });

    const onSelectUser = (userId: string) => {
        const userSelected = userOptions.find(u => String(u.userId) === userId);
        if (userSelected) {
            const tag = userCardHtml(userSelected);
            editorRef.current?.insert(() => ({ targetValue: tag, select: false, deviationStart: 0, deviationEnd: 0 }));
            setIsUserModalOpen(false);
            setUserOptions([]);
        }
    };

    // Association Member Action Handlers
    const handleDeleteMember = async (memberId: number) => {
        try {
            const res = await axios.post(`/api/association-member/delete/${memberId}`);
            if (res.data.code === 200) {
                message.success('删除成功');
                fetchMemberTermsAndList(selectedMemberTerm);
            } else {
                message.error(res.data.msg || '删除失败');
            }
        } catch (e) {
            message.error('删除请求异常');
        }
    };

    const filterDepartments = getNameOptions(memberList.map(member => member.department));
    const currentDeptFilter = (filterDepartments.find(option => option.value === selectedDeptFilter)
        ?? filterDepartments[0])?.value;
    const filteredMemberList = memberList.filter(member => member.department === currentDeptFilter);
    const departmentMembers = formTerm === selectedMemberTerm ? memberList :
        otherTermMembers?.term === formTerm ? otherTermMembers.members : [];
    const departmentOptions = getNameOptions(departmentMembers.map(member => member.department));
    const positionOptions = getNameOptions(departmentMembers
        .filter(member => member.department === formDepartment)
        .map(member => member.position));
    const termOptions = getNameOptions([...memberTerms, selectedMemberTerm]);
    const memberTermRules = [
        { required: true, whitespace: true, message: '请输入学年' },
        {
            validator: (_: unknown, value?: string) => {
                const term = value?.trim();
                return !term || memberTerms.includes(term) || term.endsWith('学年')
                    ? Promise.resolve()
                    : Promise.reject(new Error('学年格式如 2026-2027学年'));
            }
        },
    ];

    const openAddMemberModal = () => {
        setEditingMember(null);
        setMemberAvatarFileId(null);
        setMemberAvatarUrl('');
        memberForm.resetFields();
        memberForm.setFieldsValue({
            term: selectedMemberTerm,
            department: currentDeptFilter,
            sortOrder: 0
        });
        setIsMemberModalOpen(true);
    };

    const openEditMemberModal = (record: MemberRecord) => {
        setEditingMember(record);
        setMemberAvatarFileId(record.avatarFileId || null);
        setMemberAvatarUrl(record.avatarUrl || '');

        memberForm.resetFields();
        memberForm.setFieldsValue({
            term: record.term,
            department: record.department,
            position: record.position,
            userId: record.userId ? String(record.userId) : undefined,
            realName: record.realName || '',
            introduction: record.introduction || '',
            sortOrder: record.sortOrder ?? 0
        });

        setIsMemberModalOpen(true);
    };

    const getMemberAvatarUploadProps = () => ({
        name: 'file',
        action: '/api/file/upload',
        data: { uploaderId: user?.userId },
        showUploadList: false,
        beforeUpload: (file: any) => {
            const isLt5M = file.size / 1024 / 1024 < 5;
            if (!isLt5M) {
                message.error('图片大小不能超过 5MB!');
                return Upload.LIST_IGNORE;
            }
            return true;
        },
        onChange: (info: any) => {
            if (info.file.status === 'done') {
                if (info.file.response && info.file.response.code === 200) {
                    const fileId = info.file.response.data;
                    setMemberAvatarFileId(fileId);
                    setMemberAvatarUrl(`/api/file/image/${fileId}`);
                    message.success('图片上传成功');
                } else {
                    message.error('服务器返回错误');
                }
            } else if (info.file.status === 'error') {
                message.error('上传失败');
            }
        }
    });
    const handleSwap = async (id1: number, id2: number) => {
        setLoading(true);
        try {
            const res = await axios.post(`/api/association-member/swap/${id1}/${id2}`);
            if (res.data.code === 200) {
                message.success('移动成功');
                await fetchMemberTermsAndList(selectedMemberTerm);
            } else {
                message.error(res.data.msg || '移动失败');
            }
        } catch (error) {
            message.error(describeRequestError(error, '移动排序请求异常'));
        } finally {
            setLoading(false);
        }
    };

    const handleSaveMember = async () => {
        try {
            const values = await memberForm.validateFields();
            const term = values.term.trim();
            const department = values.department.trim();
            const data = {
                memberId: editingMember?.memberId,
                term,
                department,
                position: values.position.trim(),
                userId: values.userId || null,
                realName: values.realName || '',
                schoolName: editingMember?.schoolName || null,
                numberId: editingMember?.numberId || null,
                avatarFileId: memberAvatarFileId || null,
                introduction: values.introduction || '',
                sortOrder: values.sortOrder
            };

            setSavingMember(true);
            const action = editingMember ? 'update' : 'add';
            const res = await axios.post(`/api/association-member/${action}`, data);
            if (res.data.code === 200) {
                message.success(editingMember ? '修改成功' : '添加成功');
                setIsMemberModalOpen(false);
                setSelectedDeptFilter(department);
                fetchMemberTermsAndList(term);
            } else {
                message.error(res.data.msg || '保存成员失败');
            }
        } catch (error) {
            if (axios.isAxiosError(error)) message.error(describeRequestError(error, '保存成员失败'));
        } finally {
            setSavingMember(false);
        }
    };

    const openBatchImportModal = () => {
        batchImportForm.setFieldsValue({ term: selectedMemberTerm });
        setBatchImportRows([]);
        setBatchImportPreview(null);
        setIsBatchImportModalOpen(true);
    };

    const handleBatchImportMembers = async () => {
        try {
            const values = await batchImportForm.validateFields();
            const term = values.term.trim();
            if (!batchImportRows.length) {
                message.warning('请先上传填写好的 Excel 文件');
                return;
            }
            setBatchImporting(true);
            const confirming = Boolean(batchImportPreview);
            const res = await axios.post('/api/association-member/batch-import', {
                term,
                content: rowsToTsv(batchImportRows),
                preview: !confirming,
            });
            if (res.data.code === 200) {
                const data = res.data.data || {};
                if (!confirming) {
                    setBatchImportPreview(data);
                    return;
                }
                message.success(`导入完成：新增 ${data.imported || 0} 人，更新 ${data.updated || 0} 人，无账号 ${data.noAccount || 0} 人`);
                if (Array.isArray(data.errors) && data.errors.length > 0) {
                    Modal.warning({
                        title: '部分行未导入',
                        content: (
                            <div style={{ maxHeight: 260, overflow: 'auto', whiteSpace: 'pre-wrap' }}>
                                {data.errors.join('\n')}
                            </div>
                        )
                    });
                }
                setIsBatchImportModalOpen(false);
                setSelectedDeptFilter(undefined);
                fetchMemberTermsAndList(term);
            } else {
                message.error(res.data.msg || '批量导入失败');
            }
        } catch (error) {
            if (axios.isAxiosError(error)) message.error(describeRequestError(error, '批量导入失败'));
        } finally {
            setBatchImporting(false);
        }
    };

    const selectMemberImportFile = async (file: File) => {
        setBatchImportRows([]);
        setBatchImportPreview(null);
        try {
            const rows = await readExcelRows(file, MEMBER_IMPORT_HEADERS, undefined, MEMBER_SORT_HEADER);
            if (!rows.length) {
                message.warning('Excel 中没有待导入数据');
                return false;
            }
            setBatchImportRows(rows);
            message.success(`已读取 ${rows.length} 条数据，请上传校验`);
        } catch (error) {
            message.error(error instanceof Error ? error.message : 'Excel 读取失败');
        }
        return false;
    };

    const closeBatchImport = () => {
        setIsBatchImportModalOpen(false);
        setBatchImportRows([]);
        setBatchImportPreview(null);
    };

    return (
        <Card
            className="admin-sticky-save-card"
            title={categoryTitles[category]}
            extra={
                !isMemberMode && (
                    <Button type="primary" icon={<SaveOutlined />} onClick={handleSave} loading={loading}>
                        发布修改
                    </Button>
                )
            }
        >
            <div style={{ marginBottom: 20, display: 'flex', justifyContent: 'flex-end', flexWrap: 'wrap', gap: 10 }}>
                {!isListMode && !isConfigMode && !isMemberMode && (
                    <Button icon={<UserAddOutlined />} onClick={() => setIsUserModalOpen(true)}>添加用户名片</Button>
                )}

                {isMemberMode && (
                    <Space>
                        <Button icon={<UploadOutlined />} onClick={openBatchImportModal}>
                            批量导入
                        </Button>
                        <Button type="primary" icon={<PlusOutlined />} onClick={openAddMemberModal} disabled={loading}>
                            添加成员
                        </Button>
                    </Space>
                )}
            </div>

            {isMemberMode ? (
                <div>
                    <div style={{ marginBottom: 16, display: 'flex', alignItems: 'center', gap: 24, flexWrap: 'wrap' }}>
                        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                            <span>当前查看学年：</span>
                            <Select
                                value={selectedMemberTerm}
                                onChange={fetchMemberTermsAndList}
                                style={{ width: 160 }}
                                options={memberTerms.map(t => ({ label: t, value: t }))}
                                disabled={loading}
                            />
                        </div>
                        
                        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                            <span>部门筛选：</span>
                            <Select
                                value={currentDeptFilter}
                                onChange={setSelectedDeptFilter}
                                style={{ minWidth: 160 }}
                                options={filterDepartments}
                                placeholder="该学年暂无部门"
                                disabled={loading || filterDepartments.length === 0}
                            />
                        </div>
                    </div>
                    
                    <Table 
                        dataSource={filteredMemberList}
                        rowKey="memberId"
                        loading={loading}
                        pagination={false}
                        columns={[
                            {
                                title: '头像',
                                dataIndex: 'avatarUrl',
                                key: 'avatarUrl',
                                width: 80,
                                render: (text) => (
                                    <Avatar src={text || '/avatar-default.svg'} />
                                )
                            },
                            {
                                title: '姓名',
                                dataIndex: 'realName',
                                key: 'realName',
                                render: (text, record) => (
                                    <Space>
                                        <span>{text}</span>
                                        {record.userId && <Tag color="blue">站内用户</Tag>}
                                    </Space>
                                )
                            },
                            {
                                title: '部门',
                                dataIndex: 'department',
                                key: 'department',
                            },
                            {
                                title: '学校',
                                dataIndex: 'schoolName',
                                key: 'schoolName',
                                render: (text) => text || '-'
                            },
                            {
                                title: '学号',
                                dataIndex: 'numberId',
                                key: 'numberId',
                                render: (text) => text || '-'
                            },
                            {
                                title: '职位',
                                dataIndex: 'position',
                                key: 'position',
                                render: (text) => <Tag color="geekblue">{text}</Tag>
                            },
                            {
                                title: '个人简介 / 个性签名',
                                dataIndex: 'introduction',
                                key: 'introduction',
                                render: (text) => text || <span style={{color: '#ccc', fontStyle: 'italic'}}>暂无</span>
                            },
                            {
                                title: '排序号',
                                key: 'sort',
                                width: 136,
                                render: (_, record, idx) => {
                                    const isFirst = idx === 0;
                                    const isLast = idx === filteredMemberList.length - 1;
                                    return (
                                        <Space>
                                            <span>{record.sortOrder ?? 0}</span>
                                            <Button 
                                                aria-label="上移"
                                                icon={<ArrowUpOutlined />}
                                                disabled={isFirst || loading}
                                                onClick={() => handleSwap(record.memberId, filteredMemberList[idx - 1].memberId)}
                                                size="small"
                                            />
                                            <Button 
                                                aria-label="下移"
                                                icon={<ArrowDownOutlined />}
                                                disabled={isLast || loading}
                                                onClick={() => handleSwap(record.memberId, filteredMemberList[idx + 1].memberId)}
                                                size="small"
                                            />
                                        </Space>
                                    );
                                }
                            },
                            {
                                title: '操作',
                                key: 'action',
                                width: 150,
                                render: (_, record) => (
                                    <Space size="middle">
                                        <Button type="link" icon={<EditOutlined />} onClick={() => openEditMemberModal(record)}>编辑</Button>
                                        <Popconfirm
                                            title="确定要删除该成员吗？"
                                            onConfirm={() => handleDeleteMember(record.memberId)}
                                            okText="确定"
                                            cancelText="取消"
                                        >
                                            <Button type="link" danger icon={<DeleteOutlined />}>删除</Button>
                                        </Popconfirm>
                                    </Space>
                                )
                            }
                        ]}
                    />

                    {/* Member Add/Edit Modal */}
                    <Modal
                        title={editingMember ? '修改干部成员' : '添加干部成员'}
                        open={isMemberModalOpen}
                        onOk={handleSaveMember}
                        onCancel={() => { if (!savingMember) setIsMemberModalOpen(false); }}
                        confirmLoading={savingMember}
                        width={600}
                        forceRender
                    >
                        <Form form={memberForm} layout="vertical">
                            <Form.Item label="学年届别" name="term" rules={memberTermRules}>
                                <AutoComplete
                                    options={termOptions}
                                    showSearch={{ filterOption: filterNameOption }}
                                    placeholder="选择学年，或输入如 2026-2027学年"
                                    allowClear
                                />
                            </Form.Item>

                            <Form.Item
                                label="所属部门"
                                name="department"
                                rules={[{ required: true, whitespace: true, message: '请输入部门名称' }]}
                                extra="同一学年内，同名部门自动归为一组。"
                            >
                                <AutoComplete
                                    options={departmentOptions}
                                    showSearch={{ filterOption: filterNameOption }}
                                    placeholder="选择已有部门，或输入新部门名称"
                                    allowClear
                                />
                            </Form.Item>

                            <Form.Item
                                label="担任职位"
                                name="position"
                                rules={[{ required: true, whitespace: true, message: '请输入职位名称' }]}
                            >
                                <AutoComplete
                                    options={positionOptions}
                                    showSearch={{ filterOption: filterNameOption }}
                                    placeholder="选择已有职位，或输入新职位名称"
                                    allowClear
                                />
                            </Form.Item>

                            <Form.Item
                                label="排序号"
                                name="sortOrder"
                                extra="同一部门内，数字越小越靠前。"
                                rules={[
                                    { required: true, message: '请输入排序号' },
                                    { type: 'integer', min: MIN_MEMBER_SORT, max: MAX_MEMBER_SORT, message: '请输入有效的整数排序号' }
                                ]}
                            >
                                <InputNumber min={MIN_MEMBER_SORT} max={MAX_MEMBER_SORT} step={1} style={{ width: '100%' }} />
                            </Form.Item>

                            <Form.Item label="绑定站内已注册用户（可选）" name="userId">
                                <Select
                                    showSearch
                                    placeholder="输入昵称动态检索并绑定站内账号..."
                                    filterOption={false}
                                    onSearch={debounceSearch}
                                    allowClear
                                    notFoundContent={fetching ? <Spin size="small" /> : null}
                                >
                                    {userOptions.map(u => (
                                        <Select.Option key={u.userId} value={String(u.userId)}>
                                            <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
                                                <Avatar size="small" src={u.avatarUrl} />
                                                <span>{userSearchLabel(u)}</span>
                                            </div>
                                        </Select.Option>
                                    ))}
                                </Select>
                            </Form.Item>

                            <div style={{ background: '#f5f5f5', padding: 16, borderRadius: 6, marginBottom: 16 }}>
                                <div style={{ fontWeight: 500, marginBottom: 12, fontSize: 13, color: '#595959' }}>
                                    填写以下覆盖信息（若上面绑定了站内用户且以下字段留空，则默认使用站内用户资料）：
                                </div>
                                <Form.Item label="姓名 / 覆盖姓名" name="realName">
                                    <Input placeholder="输入成员姓名" />
                                </Form.Item>

                                <Form.Item label="个性签名 / 覆盖签名" name="introduction">
                                    <Input.TextArea placeholder="输入个人简介或个性签名" rows={2} />
                                </Form.Item>

                                <Form.Item label="头像 / 覆盖头像">
                                    <Space size="middle" align="center">
                                        <Avatar 
                                            size={64} 
                                            src={memberAvatarUrl || '/avatar-default.svg'} 
                                            style={{ border: '1px solid #d9d9d9' }}
                                        />
                                        <Upload {...getMemberAvatarUploadProps()}>
                                            <Button icon={<UploadOutlined />}>上传新头像</Button>
                                        </Upload>
                                        {memberAvatarUrl && (
                                            <Button danger type="text" size="small" onClick={() => { setMemberAvatarFileId(null); setMemberAvatarUrl(''); }}>
                                                清除上传头像
                                            </Button>
                                        )}
                                    </Space>
                                </Form.Item>
                            </div>
                        </Form>
                    </Modal>

                    <Modal
                        title="批量导入协会干部"
                        open={isBatchImportModalOpen}
                        onOk={handleBatchImportMembers}
                        onCancel={() => { if (!batchImporting) closeBatchImport(); }}
                        okText={batchImportPreview ? '确认导入可用数据' : '上传并校验'}
                        confirmLoading={batchImporting}
                        width={760}
                        forceRender
                    >
                        <Form form={batchImportForm} layout="vertical" onValuesChange={() => setBatchImportPreview(null)}>
                            <Form.Item label="导入学年" name="term" rules={memberTermRules}>
                                <AutoComplete
                                    options={termOptions}
                                    showSearch={{ filterOption: filterNameOption }}
                                    placeholder="选择学年，或输入如 2026-2027学年"
                                    disabled={batchImporting}
                                    allowClear
                                />
                            </Form.Item>
                            <Form.Item label="导入文件" extra="前 5 列依次填写部门、职位、姓名、学校、学号，第 6 列可选填整数排序号。留空时，原成员保留排序，新成员排在本部门末尾。学校须填写实名认证所用的大学全称。">
                                <Space wrap>
                                    <Button icon={<DownloadOutlined />} onClick={() => downloadExcelTemplate({
                                        fileName: '协会干部导入模板.xlsx',
                                        headers: [...MEMBER_IMPORT_HEADERS, MEMBER_SORT_HEADER],
                                        examples: [['技术部', '副部长', '示例同学', '示例大学', '20260001', 10]],
                                    })}>下载 Excel 模板</Button>
                                    <Upload accept=".xlsx,.xls" maxCount={1} beforeUpload={selectMemberImportFile} disabled={batchImporting} onRemove={() => { setBatchImportRows([]); setBatchImportPreview(null); }}>
                                        <Button icon={<UploadOutlined />}>选择填写好的 Excel</Button>
                                    </Upload>
                                </Space>
                            </Form.Item>
                            {batchImportRows.length > 0 && <div style={{ color: '#666' }}>已读取 {batchImportRows.length} 条数据</div>}
                            {batchImportPreview && <ImportPreview data={batchImportPreview} />}
                        </Form>
                    </Modal>
                </div>
            ) : isConfigMode ? (
                <div style={{ maxWidth: 600, margin: '40px auto' }}>
                    <Form layout="horizontal" labelCol={{ span: 8 }} wrapperCol={{ span: 16 }}>
                        <Form.Item label="开放用户注册" tooltip="关闭后，登录页将隐藏注册入口，且禁止新用户注册">
                            <Switch 
                                checked={systemConfig.allow_register} 
                                onChange={checked => setSystemConfig({ ...systemConfig, allow_register: checked })} 
                                checkedChildren="开启" 
                                unCheckedChildren="关闭" 
                            />
                        </Form.Item>
                        <div style={{ color: '#999', textAlign: 'center', marginTop: 20 }}>
                            <Text type="secondary">更多系统配置项开发中...</Text>
                        </div>
                    </Form>
                </div>
            ) : isListMode ? (
                <div style={{ maxWidth: 800, margin: '0 auto' }}>
                    <div style={{ marginBottom: 16, color: '#666' }}>
                        <Text type="secondary">
                            {category === 'showcase_bg'
                                ? '提示：请上传首屏背景比赛/外出合照图片。多张图片将在首屏自动淡入淡出轮播展示。'
                                : '提示：请上传获奖证书或奖杯照片。图片将以网格形式展示，标题将显示在图片下方。'
                            }
                        </Text>
                    </div>
                    
                    <List
                        dataSource={imageItems}
                        rowKey="uid"
                        renderItem={(item, index) => (
                            <List.Item>
                                <Card style={{ width: '100%', background: '#f9f9f9' }} bodyStyle={{ padding: 16 }}>
                                    <div style={{ display: 'flex', gap: 20, alignItems: 'flex-start' }}>
                                        <div style={{ width: 240, flexShrink: 0 }}>
                                            <div style={{ height: 120, background: '#eee', borderRadius: 4, overflow: 'hidden', display: 'flex', alignItems: 'center', justifyContent: 'center', marginBottom: 8, border: '1px solid #d9d9d9' }}>
                                                {item.imageUrl ? (
                                                    <img src={item.imageUrl} alt="preview" style={{ width: '100%', height: '100%', objectFit: 'cover' }} />
                                                ) : (
                                                    <PictureOutlined style={{ fontSize: 32, color: '#ccc' }} />
                                                )}
                                            </div>
                                            <Upload {...getUploadProps(index)}>
                                                <Button icon={<UploadOutlined />} block>上传图片</Button>
                                            </Upload>
                                        </div>

                                        <div style={{ flex: 1, display: 'flex', flexDirection: 'column', gap: 12 }}>
                                            <Input 
                                                prefix={<PictureOutlined style={{color:'#bfbfbf'}}/>}
                                                placeholder="图片地址 (上传后自动生成)" 
                                                value={item.imageUrl} 
                                                onChange={e => updateImageItem(index, 'imageUrl', e.target.value)} 
                                            />
                                            <Input 
                                                placeholder={category === 'showcase_bg' ? "标题/备注 (仅用于后台区分)" : "荣誉名称 (将显示在图片下方)"}
                                                value={item.title} 
                                                onChange={e => updateImageItem(index, 'title', e.target.value)} 
                                            />
                                            {category === 'honors' && (
                                                <div style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' }}>
                                                    <Select
                                                        allowClear
                                                        placeholder="绑定学年 (可选，如 2025-2026)"
                                                        value={item.academicYear ?? undefined}
                                                        onChange={(val: string | undefined) => {
                                                            const newItems = [...imageItems];
                                                            newItems[index] = { ...newItems[index], academicYear: val };
                                                            setImageItems(newItems);
                                                        }}
                                                        style={{ flex: 1, minWidth: 200 }}
                                                        options={[
                                                            { value: '2025-2026', label: '2025-2026学年' },
                                                            { value: '2024-2025', label: '2024-2025学年' },
                                                            { value: '2023-2024', label: '2023-2024学年' },
                                                            { value: '2022-2023', label: '2022-2023学年' },
                                                            { value: '2021-2022', label: '2021-2022学年' },
                                                        ]}
                                                    />
                                                    <InputNumber
                                                        min={0}
                                                        placeholder="排序权重"
                                                        value={item.sortOrder ?? 0}
                                                        onChange={(val) => {
                                                            const newItems = [...imageItems];
                                                            newItems[index] = { ...newItems[index], sortOrder: val ?? 0 };
                                                            setImageItems(newItems);
                                                        }}
                                                        style={{ width: 110 }}
                                                        addonBefore="排序"
                                                    />
                                                </div>
                                            )}
                                            {category === 'showcase_bg' && (
                                                <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                                                    <span style={{ fontSize: 13, color: '#595959', flexShrink: 0 }}>前台文字与图标颜色：</span>
                                                    <Select
                                                        value={item.theme || 'dark'}
                                                        onChange={val => updateImageItem(index, 'theme', val)}
                                                        style={{ width: '100%' }}
                                                        options={[
                                                            { label: '白色文字/图标（适合深色/彩色背景）', value: 'dark' },
                                                            { label: '黑色文字/图标（适合纯白/浅色背景）', value: 'light' }
                                                        ]}
                                                    />
                                                </div>
                                            )}
                                        </div>

                                        <div style={{ display: 'flex', flexDirection: 'column', justifyContent: 'center', height: '100%' }}>
                                            <Tooltip title="删除该项">
                                                <Button danger type="text" icon={<DeleteOutlined />} onClick={() => removeImageItem(index)} />
                                            </Tooltip>
                                        </div>
                                    </div>
                                </Card>
                            </List.Item>
                        )}
                    />
                    
                    <Button type="dashed" block style={{ height: 50, marginTop: 16 }} onClick={addImageItem} icon={<PlusOutlined />}>
                        {category === 'showcase_bg' ? '添加轮播项' : '添加荣誉项'}
                    </Button>
                </div>
            ) : (
                <MdEditor ref={editorRef} modelValue={content} onChange={setContent} onUploadImg={uploadEditorImages} style={{ height: 'calc(100vh - 320px)' }} />
            )}

            <Modal title="动态搜索用户" open={isUserModalOpen} onCancel={() => setIsUserModalOpen(false)} footer={null} destroyOnClose>
                <Select
                    showSearch
                    placeholder="输入昵称动态检索..."
                    filterOption={false}
                    onSearch={debounceSearch}
                    onChange={onSelectUser}
                    notFoundContent={fetching ? <Spin size="small" /> : null}
                    style={{ width: '100%' }}
                >
                    {userOptions.map(u => (
                        <Select.Option key={u.userId} value={String(u.userId)}>
                            <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
                                <Avatar size="small" src={u.avatarUrl} />
                                <span>{userSearchLabel(u)}</span>
                            </div>
                        </Select.Option>
                    ))}
                </Select>
            </Modal>
        </Card>
    );
};

export default IntroManagement;
