"use client";

import RatedName from '@/app/components/RatedName';
import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Alert, Button, Card, Checkbox, Input, message, Modal, Select, Space, Spin, Tabs, Tag, Typography } from 'antd';
import FormScreen from '@/app/components/FormScreen';
import { AdminTable as Table } from '@/app/admin/AdminTable';
import { DeleteOutlined, SearchOutlined } from '@ant-design/icons';
import axios from 'axios';

const { Text } = Typography;

interface UserItem {
    userId: number;
    userName: string;
    realName: string;
    numberId: string;
    role: string;
    userAccount: string;
}

interface MemberItem {
    memberId: number;
    term: string;
    department: string;
    userId?: number;
}

type GroupItem = {
    department: string;
    users: UserItem[];
};

type DepartmentPermissions = {
    department: string;
    memberCount: number;
    permissions: string[];
};

type DepartmentDirectory = {
    term: string | null;
    departments: DepartmentPermissions[];
};

type UserPermissions = {
    directPermissions: string[];
    inheritedPermissions: string[];
    departments: string[];
};

type PermissionTarget =
    | { kind: 'user'; user: UserItem }
    | { kind: 'department'; term: string; department: string };

const roleLabel: Record<string, string> = {
    supper_admin: '超级管理员',
    super_admin: '超级管理员',
    stu_admin: '非超级管理员',
    school_admin: '学校管理员',
    department: '部门',
};

const departmentOrder = ['理事团', '办公室', '宣传部', '组织部', '技术部', '监察部'];

const normalPerms = [
    { label: '公告管理', value: 'manage_notice' },
    { label: '培训管理', value: 'manage_training' },
    { label: '赛事列表', value: 'manage_contest' },
    { label: '赛事类别管理', value: 'manage_category' },
    { label: '用户列表', value: 'manage_user' },
    { label: '修改用户邮箱（需用户列表权限）', value: 'manage_user_email' },
    { label: '修改用户角色（需用户列表权限）', value: 'manage_user_role' },
    { label: '审核与修改用户状态（需用户列表权限）', value: 'manage_user_status' },
    { label: 'OJ账号', value: 'manage_oj' },
    { label: '证书发放', value: 'manage_cert_grant' },
];

const superPerms = [
    { label: '内容展示与系统配置', value: 'manage_sys' },
    { label: '接口管理', value: 'manage_api' },
    { label: '架构管理', value: 'manage_org' },
    { label: '学期设置', value: 'manage_term' },
];

const permissionLabels = new Map([...normalPerms, ...superPerms].map(({ value, label }) => [value, label]));

function compareDepartments(a: string, b: string) {
    const aOrder = departmentOrder.indexOf(a);
    const bOrder = departmentOrder.indexOf(b);
    const order = (aOrder === -1 ? departmentOrder.length : aOrder) - (bOrder === -1 ? departmentOrder.length : bOrder);
    return order || a.localeCompare(b);
}

function PermissionTags({ permissions, emptyText }: { permissions: string[]; emptyText: string }) {
    if (!permissions.length) return <Text type="secondary">{emptyText}</Text>;
    return (
        <Space size={[0, 6]} wrap>
            {permissions.map(permission => (
                <Tag key={permission} color="blue">{permissionLabels.get(permission) ?? permission}</Tag>
            ))}
        </Space>
    );
}

const PermissionManager: React.FC<{ mode?: 'roles' | 'permissions' }> = ({ mode = 'permissions' }) => {
    const [loading, setLoading] = useState(true);
    const [data, setData] = useState<UserItem[]>([]);
    const [latestMembers, setLatestMembers] = useState<MemberItem[]>([]);
    const [latestTerm, setLatestTerm] = useState('');
    const [keyword, setKeyword] = useState('');
    const [selectedRowKeys, setSelectedRowKeys] = useState<React.Key[]>([]);

    const [directory, setDirectory] = useState<DepartmentDirectory>({ term: null, departments: [] });
    const [departmentLoading, setDepartmentLoading] = useState(mode === 'permissions');
    const [departmentError, setDepartmentError] = useState('');
    const [permissionTarget, setPermissionTarget] = useState<PermissionTarget | null>(null);
    const [userPermissions, setUserPermissions] = useState<UserPermissions | null>(null);
    const [permissionLoading, setPermissionLoading] = useState(false);
    const [permissionError, setPermissionError] = useState('');
    const [selectedPerms, setSelectedPerms] = useState<string[]>([]);
    const [saveLoading, setSaveLoading] = useState(false);
    const [roleSavingId, setRoleSavingId] = useState<number | null>(null);
    const permissionRequest = useRef<AbortController | null>(null);

    const fetchAll = useCallback(async (searchKeyword: string, signal?: AbortSignal) => {
        try {
            const [userRes, termRes] = await Promise.all([
                axios.get('/api/admin/user/list', {
                    params: { current: 1, size: 1000, keyword: searchKeyword, identityOnly: true, roleFilter: 'admins', accountStatus: 'normal' },
                    signal,
                }),
                axios.get('/api/association-member/terms', { signal }),
            ]);
            if (signal?.aborted) return;

            if (userRes.data.code === 200) {
                const users: UserItem[] = userRes.data.data.records || [];
                setData(mode === 'permissions' ? users.filter(user => user.role !== 'school_admin') : users);
            }

            const terms = termRes.data.code === 200 && Array.isArray(termRes.data.data)
                ? [...termRes.data.data].sort((a: string, b: string) => b.localeCompare(a))
                : [];
            const term = terms[0] || '';
            setLatestTerm(term);
            if (term) {
                const memberRes = await axios.get('/api/association-member/list', { params: { term }, signal });
                if (!signal?.aborted) setLatestMembers(memberRes.data.code === 200 ? (memberRes.data.data || []) : []);
            } else {
                setLatestMembers([]);
            }
        } catch {
            if (!signal?.aborted) message.error('获取列表失败');
        } finally {
            if (!signal?.aborted) setLoading(false);
        }
    }, [mode]);

    const fetchDepartments = useCallback(async (signal?: AbortSignal) => {
        try {
            const { data: result } = await axios.get('/api/admin/permission/departments', { signal });
            if (signal?.aborted) return;
            if (result.code !== 200) throw new Error(result.msg || '获取部门权限失败');
            setDirectory(result.data);
        } catch (error) {
            if (!signal?.aborted) {
                setDepartmentError(error instanceof Error && !axios.isAxiosError(error) ? error.message : '获取部门权限失败');
            }
        } finally {
            if (!signal?.aborted) setDepartmentLoading(false);
        }
    }, []);

    useEffect(() => {
        const controller = new AbortController();
        queueMicrotask(() => {
            if (controller.signal.aborted) return;
            void fetchAll('', controller.signal);
            if (mode === 'permissions') void fetchDepartments(controller.signal);
        });
        return () => {
            controller.abort();
            permissionRequest.current?.abort();
        };
    }, [fetchAll, fetchDepartments, mode]);

    const refreshUsers = async () => {
        setLoading(true);
        await fetchAll(keyword);
    };

    const refreshDepartments = async () => {
        setDepartmentLoading(true);
        setDepartmentError('');
        await fetchDepartments();
    };

    const visibleData = useMemo(() => {
        const q = keyword.trim().toLowerCase();
        if (!q) return data;
        return data.filter(user => (
            (user.realName || '').toLowerCase().includes(q) ||
            (user.numberId || '').toLowerCase().includes(q)
        ));
    }, [data, keyword]);

    const groupedData = useMemo<GroupItem[]>(() => {
        const userById = new Map(visibleData.map(user => [Number(user.userId), user]));
        const usedUserIds = new Set<number>();
        const grouped = new Map<string, UserItem[]>();

        latestMembers.forEach(member => {
            if (!member.userId) return;
            const user = userById.get(Number(member.userId));
            if (!user) return;
            usedUserIds.add(Number(user.userId));
            const department = member.department || '其他';
            const users = grouped.get(department) ?? [];
            if (!users.some(item => item.userId === user.userId)) grouped.set(department, [...users, user]);
        });

        const groups = Array.from(grouped.entries())
            .map(([department, users]) => ({ department, users }))
            .sort((a, b) => compareDepartments(a.department, b.department));

        const otherAdmins = visibleData.filter(user => !usedUserIds.has(Number(user.userId)));
        if (otherAdmins.length > 0) {
            groups.push({ department: '其他管理员', users: otherAdmins });
        }

        return groups;
    }, [latestMembers, visibleData]);

    const handleEditPerms = async (user: UserItem) => {
        permissionRequest.current?.abort();
        const controller = new AbortController();
        permissionRequest.current = controller;
        setPermissionTarget({ kind: 'user', user });
        setUserPermissions(null);
        setSelectedPerms([]);
        setPermissionError('');
        setPermissionLoading(true);

        try {
            const { data: result } = await axios.get(`/api/admin/permission/details/${user.userId}`, { signal: controller.signal });
            if (controller.signal.aborted) return;
            if (result.code !== 200) throw new Error(result.msg || '获取个人权限失败');
            const permissions: UserPermissions = result.data;
            setUserPermissions(permissions);
            setSelectedPerms(permissions.directPermissions);
        } catch (error) {
            if (!controller.signal.aborted) {
                setPermissionError(error instanceof Error && !axios.isAxiosError(error) ? error.message : '获取个人权限失败');
            }
        } finally {
            if (!controller.signal.aborted) setPermissionLoading(false);
        }
    };

    const handleEditDepartment = (record: DepartmentPermissions) => {
        if (!directory.term || departmentLoading || departmentError) return;
        permissionRequest.current?.abort();
        setPermissionTarget({ kind: 'department', term: directory.term, department: record.department });
        setUserPermissions(null);
        setPermissionLoading(false);
        setPermissionError('');
        setSelectedPerms(record.permissions);
    };

    const closePermissionEditor = () => {
        permissionRequest.current?.abort();
        setPermissionTarget(null);
    };

    const handleSave = async () => {
        if (!permissionTarget || saveLoading || permissionLoading || permissionError) return;
        const isDepartment = permissionTarget.kind === 'department';
        const payload = permissionTarget.kind === 'department'
            ? { term: permissionTarget.term, department: permissionTarget.department, permissions: selectedPerms }
            : { userId: permissionTarget.user.userId, permissions: selectedPerms };
        setSaveLoading(true);
        try {
            const res = await axios.post(isDepartment ? '/api/admin/permission/department/set' : '/api/admin/permission/set', payload);
            if (res.data.code === 200) {
                message.success(isDepartment ? '部门权限已更新' : '个人额外权限已更新');
                closePermissionEditor();
                if (isDepartment) await refreshDepartments();
            } else {
                message.error(res.data.msg || '保存权限失败');
            }
        } catch {
            message.error('保存权限失败');
        } finally {
            setSaveLoading(false);
        }
    };

    const handleRoleChange = async (user: UserItem, role: string) => {
        setRoleSavingId(user.userId);
        try {
            const res = await axios.post('/api/admin/permission/set-role', {
                userId: user.userId,
                role
            });
            if (res.data.code === 200) {
                message.success('管理员级别已更新');
                await refreshUsers();
            } else {
                message.error(res.data.msg || '修改失败');
            }
        } catch {
            message.error('修改失败');
        } finally {
            setRoleSavingId(null);
        }
    };

    const confirmCancelAdmins = (users: UserItem[]) => {
        if (users.length === 0) {
            message.warning('请选择需要取消管理员权限的人员');
            return;
        }
        Modal.confirm({
            title: '确认取消管理员权限？',
            width: 560,
            icon: <DeleteOutlined style={{ color: '#ff4d4f' }} />,
            content: (
                <div>
                    <Alert
                        type="warning"
                        showIcon
                        message="取消后，这些人员将不再显示在权限管理页面。"
                        style={{ marginBottom: 12 }}
                    />
                    <div style={{ maxHeight: 240, overflow: 'auto' }}>
                        {users.map(user => (
                            <div key={user.userId} style={{ padding: '6px 0' }}>
                                <Text strong><RatedName userId={user.userId} name={user.realName || user.userName} role={user.role} /></Text>
                                <Text type="secondary">（{user.numberId || user.userAccount}）</Text>
                            </div>
                        ))}
                    </div>
                </div>
            ),
            okText: '确认取消',
            okButtonProps: { danger: true },
            cancelText: '再想想',
            onOk: async () => {
                const res = await axios.post('/api/admin/permission/cancel-admin', {
                    userIds: users.map(user => user.userId)
                });
                if (res.data.code === 200) {
                    message.success('已取消管理员权限');
                    setSelectedRowKeys([]);
                    await refreshUsers();
                } else {
                    message.error(res.data.msg || '取消失败');
                }
            }
        });
    };

    const handleGroupSelectionChange = (groupUsers: UserItem[], keys: React.Key[]) => {
        const groupKeySet = new Set(groupUsers.map(user => user.userId));
        const outsideGroupKeys = selectedRowKeys.filter(key => !groupKeySet.has(Number(key)));
        setSelectedRowKeys([...outsideGroupKeys, ...keys]);
    };

    const columns = [
        { title: '真实姓名', dataIndex: 'realName', render: (name: string, user: UserItem) => <RatedName name={name} userId={user.userId} role={user.role} /> },
        { title: '账号', dataIndex: 'userAccount' },
        { title: '学号/工号', dataIndex: 'numberId' },
        ...(mode === 'roles' ? [{
            title: '管理员级别',
            dataIndex: 'role',
            width: 220,
            render: (role: string, record: UserItem) => (
                <Select
                    value={role === 'super_admin' ? 'supper_admin' : role}
                    style={{ width: 160 }}
                    loading={roleSavingId === record.userId}
                    disabled={record.userAccount === 'admin'}
                    onChange={(value) => handleRoleChange(record, value)}
                    options={[
                        { label: '超级管理员', value: 'supper_admin' },
                        { label: '非超级管理员', value: 'stu_admin' },
                    ]}
                />
            )
        }] : []),
        {
            title: '状态',
            dataIndex: 'role',
            width: 140,
            render: (role: string) => <Tag color={role === 'supper_admin' || role === 'super_admin' ? 'red' : 'blue'}>{roleLabel[role] || role}</Tag>
        },
        {
            title: '操作',
            width: 210,
            render: (_: unknown, record: UserItem) => (
                <Space>
                    {mode === 'permissions' && <Button type="link" onClick={() => handleEditPerms(record)}>设置额外权限</Button>}
                    {mode === 'roles' && (
                        <Button
                            type="link"
                            danger
                            disabled={record.userAccount === 'admin'}
                            onClick={() => confirmCancelAdmins([record])}
                        >
                            取消管理员
                        </Button>
                    )}
                </Space>
            )
        }
    ];

    const selectedUsers = data.filter(user => selectedRowKeys.includes(user.userId));
    const editingDepartment = permissionTarget?.kind === 'department';
    const editingUser = permissionTarget?.kind === 'user' ? permissionTarget.user : null;
    const showSuperPerms = editingUser?.role === 'supper_admin' || editingUser?.role === 'super_admin';
    const permissionGroups = [
        { label: '基础管理权限', options: normalPerms },
        ...(showSuperPerms ? [{ label: '高级管理权限', options: superPerms }] : []),
    ];

    const personalPanel = (
        <>
            <Space style={{ marginBottom: 16, width: '100%', justifyContent: 'space-between' }} wrap>
                <Space wrap>
                    <Input
                        placeholder="搜索姓名或学号"
                        value={keyword}
                        onChange={e => setKeyword(e.target.value)}
                        onPressEnter={refreshUsers}
                        style={{ width: 220 }}
                    />
                    <Button type="primary" icon={<SearchOutlined />} onClick={refreshUsers}>查询</Button>
                    {latestTerm && <Tag color="processing">当前干部学年：{latestTerm}</Tag>}
                </Space>
                {mode === 'roles' && (
                    <Button
                        danger
                        icon={<DeleteOutlined />}
                        disabled={selectedUsers.length === 0}
                        onClick={() => confirmCancelAdmins(selectedUsers)}
                    >
                        批量取消管理员
                    </Button>
                )}
            </Space>

            <Alert
                type="info"
                showIcon
                style={{ marginBottom: 16 }}
                message={mode === 'roles'
                    ? '管理员按当前学年的干部名单分组，其余人员归入“其他管理员”。'
                    : '个人额外权限与部门权限同时生效。可在成员的权限设置中查看所继承的部门权限。'}
            />

            {groupedData.map(group => (
                <Card
                    key={group.department}
                    type="inner"
                    title={`${group.department}（${group.users.length}人）`}
                    style={{ marginBottom: 16 }}
                >
                    <Table
                        columns={columns}
                        dataSource={group.users}
                        rowKey="userId"
                        loading={loading}
                        pagination={false}
                        rowSelection={mode === 'roles' ? {
                            selectedRowKeys,
                            preserveSelectedRowKeys: true,
                            onChange: (keys) => handleGroupSelectionChange(group.users, keys),
                            getCheckboxProps: (record) => ({
                                disabled: record.userAccount === 'admin'
                            })
                        } : undefined}
                    />
                </Card>
            ))}
            {!groupedData.length && (
                <Table columns={columns} dataSource={[]} rowKey="userId" loading={loading} pagination={false}
                    locale={{ emptyText: '没有符合条件的管理员' }} />
            )}
        </>
    );

    const departmentPanel = (
        <>
            {directory.term && <Tag color="processing" style={{ marginBottom: 12 }}>当前干部学年：{directory.term}</Tag>}
            <Alert
                type="info"
                showIcon
                style={{ marginBottom: 16 }}
                message="当前学年具有协会管理角色的部门成员会继承部门权限，个人额外权限同时生效。"
            />
            {departmentError ? (
                <Alert type="error" showIcon message={departmentError} action={<Button size="small" onClick={refreshDepartments}>重试</Button>} />
            ) : (
                <Table<DepartmentPermissions>
                    rowKey="department"
                    pagination={false}
                    loading={departmentLoading}
                    scroll={{ x: 620 }}
                    dataSource={[...directory.departments].sort((a, b) => compareDepartments(a.department, b.department))}
                    locale={{ emptyText: '当前学年暂无部门' }}
                    columns={[
                        { title: '部门', dataIndex: 'department', width: 130 },
                        { title: '适用成员', dataIndex: 'memberCount', width: 100 },
                        {
                            title: '已分配权限', dataIndex: 'permissions',
                            render: (permissions: string[]) => <PermissionTags permissions={permissions} emptyText="未设置" />,
                        },
                        {
                            title: '操作', width: 140,
                            render: (_, record) => <Button type="link" onClick={() => handleEditDepartment(record)}>设置部门权限</Button>,
                        },
                    ]}
                />
            )}
        </>
    );

    return (
        <div>
            <Card title={mode === 'roles' ? '管理员管理' : '权限管理'}>
                {mode === 'roles' ? personalPanel : (
                    <Tabs items={[
                        { key: 'departments', label: '部门权限', children: departmentPanel },
                        { key: 'personal', label: '个人权限', children: personalPanel },
                    ]} />
                )}
            </Card>

            <FormScreen
                title={editingDepartment
                    ? `设置部门权限 · ${permissionTarget.department}`
                    : <>设置个人额外权限 · {editingUser && <RatedName name={editingUser.realName || editingUser.userName || editingUser.userAccount} userId={editingUser.userId} role={editingUser.role} />}</>}
                open={permissionTarget !== null}
                onOk={handleSave}
                onCancel={() => { if (!saveLoading) closePermissionEditor(); }}
                okButtonProps={{ disabled: permissionLoading || Boolean(permissionError) }}
                confirmLoading={saveLoading}
                maskClosable={!saveLoading}
                destroyOnHidden
                width={620}
            >
                {permissionLoading ? <Spin style={{ display: 'block', margin: '24px auto' }} /> : permissionError ? (
                    <Alert type="error" showIcon message={permissionError} action={editingUser && (
                        <Button size="small" onClick={() => handleEditPerms(editingUser)}>重试</Button>
                    )} />
                ) : (
                    <Space orientation="vertical" size={18} style={{ width: '100%' }}>
                        {editingDepartment && <Text type="secondary">适用学年 {permissionTarget.term}</Text>}
                        {userPermissions && (
                            <Space orientation="vertical" size={6}>
                                <Text strong>继承的部门权限</Text>
                                {userPermissions.departments.length > 0 && (
                                    <Text type="secondary">所属部门 {userPermissions.departments.join('、')}</Text>
                                )}
                                <PermissionTags permissions={userPermissions.inheritedPermissions} emptyText="暂无继承的权限" />
                            </Space>
                        )}
                        <Text strong>{editingDepartment ? '授予该部门' : '额外授予该用户'}</Text>
                        {permissionGroups.map(group => (
                            <Space key={group.label} orientation="vertical" size={6}>
                                <Text type="secondary">{group.label}</Text>
                                <Checkbox.Group
                                    options={group.options}
                                    disabled={saveLoading}
                                    style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))' }}
                                    value={selectedPerms.filter(permission => group.options.some(option => option.value === permission))}
                                    onChange={(values: string[]) => setSelectedPerms(current => [
                                        ...current.filter(permission => !group.options.some(option => option.value === permission)),
                                        ...values,
                                    ])}
                                />
                            </Space>
                        ))}
                    </Space>
                )}
            </FormScreen>
        </div>
    );
};

export default PermissionManager;
