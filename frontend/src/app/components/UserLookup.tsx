'use client';

import RatedName from './RatedName';
import { AutoComplete, Select } from 'antd';
import axios from 'axios';
import { useEffect, useState } from 'react';
import { type UserSearchResult, userSearchLabel } from '@/types/user';

type Directory = 'site' | 'school';
interface DirectoryUser extends UserSearchResult { numberId?: string; accountStatus?: string }
const endpoints = { site: '/api/user/search', school: '/api/admin/school-signup/students/search' };
const placeholderText = '输入姓名或学号搜索';

function useDirectory(keyword: string, directory: Directory) {
  const term = keyword.trim();
  const [result, setResult] = useState<{ term: string; users: DirectoryUser[]; failed?: boolean }>();
  useEffect(() => {
    if (!term) return;
    const controller = new AbortController();
    const timer = window.setTimeout(async () => {
      try {
        const { data } = await axios.get(endpoints[directory], { params: { keyword: term }, signal: controller.signal });
        if (!controller.signal.aborted) setResult({ term, users: data.code === 200 ? data.data ?? [] : [], failed: data.code !== 200 });
      } catch {
        if (!controller.signal.aborted) setResult({ term, users: [], failed: true });
      }
    }, 250);
    return () => { window.clearTimeout(timer); controller.abort(); };
  }, [term, directory]);
  const ready = !!term && result?.term === term;
  const users = ready ? result.users : [];
  const hint = !term ? null : !ready ? '搜索中…' : result.failed ? '搜索失败，请重试' : '未找到匹配用户';
  return { users, hint };
}

function label(user: DirectoryUser, directory: Directory) {
  return directory === 'school' && user.numberId ? `${user.realName || '用户'}（${user.numberId}）` : userSearchLabel(user);
}

function directoryLabel(user: DirectoryUser, directory: Directory) {
  const name = user.realName || user.userName || '用户';
  const suffix = directory === 'school' && user.numberId ? `（${user.numberId}）` : ` · #${user.userId}`;
  return <><RatedName name={name} userId={user.userId} />{suffix}</>;
}

interface LookupProps {
  id?: string;
  value?: number;
  onChange?: (id: number | undefined) => void;
  onPick?: (user: UserSearchResult) => void;
  selectedLabel?: string;
  placeholder?: string;
  directory?: Directory;
  excludeIds?: number[];
}

export function UserLookup({ id, value, selectedLabel, onChange, onPick, directory = 'site', placeholder = placeholderText, excludeIds }: LookupProps) {
  const [query, setQuery] = useState('');
  const [picked, setPicked] = useState<DirectoryUser>();
  const { users, hint } = useDirectory(query, directory);
  const choices = users.filter(user => !excludeIds?.includes(user.userId));
  const text = value == null ? query : picked?.userId === value ? label(picked, directory) : selectedLabel || `#${value}`;
  return <AutoComplete id={id} allowClear value={text} placeholder={placeholder} style={{ width: '100%' }}
    showSearch={{ filterOption: false }} defaultActiveFirstOption={false} notFoundContent={hint}
    optionRender={({ data }) => directoryLabel(data.user, directory)}
    options={choices.map(user => ({ value: String(user.userId), label: label(user, directory), disabled: user.accountStatus === 'banned', user }))}
    onChange={next => { setQuery(next ?? ''); if (value != null) onChange?.(undefined); }}
    onSelect={(_, option) => {
      const user = option.user;
      setPicked(user); setQuery(''); onChange?.(user.userId); onPick?.(user);
    }}
  />;
}

interface MultiProps {
  id?: string;
  value?: number[];
  onChange?: (ids: number[]) => void;
  directory?: Directory;
  initialOptions?: { value: number; label: string }[];
  placeholder?: string;
}

export function UserIdsSelect({ id, value, onChange, directory = 'site', placeholder = placeholderText, initialOptions = [] }: MultiProps) {
  const [query, setQuery] = useState('');
  const [chosenLabels, setChosenLabels] = useState<Record<number, string>>({});
  const { users, hint } = useDirectory(query, directory);
  return <Select id={id} mode="multiple" value={value} onChange={onChange} placeholder={placeholder} style={{ width: '100%' }}
    showSearch={{ searchValue: query, onSearch: setQuery, filterOption: false }}
    onSelect={(id, option) => {
      setChosenLabels(labels => ({ ...labels, [id]: option.label }));
      setQuery('');
    }} defaultActiveFirstOption={false} notFoundContent={hint}
    optionRender={({ data }) => directoryLabel(data.user, directory)}
    options={users.map(user => ({ value: user.userId, label: label(user, directory), user, disabled: user.accountStatus === 'banned' }))}
    labelRender={option => {
      const text = chosenLabels[Number(option.value)] ?? initialOptions.find(item => item.value === option.value)?.label ?? option.label;
      if (typeof text !== 'string') return text ?? String(option.value);
      const parts = /^(.*?)( · #\d+|（[^（）]+）)$/.exec(text);
      return <><RatedName userId={Number(option.value)} name={parts?.[1] ?? text} />{parts?.[2]}</>;
    }}
  />;
}

export function PublisherInput({ id, value = '', onChange, placeholder, size }: {
  id?: string; value?: string; onChange?: (value: string) => void; placeholder?: string; size?: 'large';
}) {
  const [query, setQuery] = useState('');
  const { users, hint } = useDirectory(query, 'site');
  return <AutoComplete id={id} value={value} size={size} placeholder={placeholder || '输入署名，或按姓名、学号查找用户'} style={{ width: '100%' }}
    defaultActiveFirstOption={false} notFoundContent={hint} showSearch={{ filterOption: false }}
    optionRender={({ data }) => directoryLabel(data.user, 'site')}
    options={users.map(user => ({ value: String(user.userId), label: userSearchLabel(user), user }))}
    onChange={next => { setQuery(next || ''); onChange?.(next || ''); }}
    onSelect={(_, { user }) => { setQuery(''); onChange?.(user.realName || user.userName || ''); }}
  />;
}
