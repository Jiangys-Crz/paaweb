import { useEffect, useState } from 'react';
import { Button, Empty, Image, Input, InputNumber, Popconfirm, Select, Upload, message, type UploadProps } from 'antd';
import { DeleteOutlined, EditOutlined, PictureOutlined, PlusOutlined, UploadOutlined } from '@ant-design/icons';
import FormScreen from '@/app/components/FormScreen';
import HonorYearSelect from '@/app/honor/HonorYearSelect';
import { availableHonorYears, compareHonorPeriods, fetchHonorTerms, honorYear, itemSemester, semester, semesterLabel, type SchoolTerm } from '@/app/honor/academicYears';
import styles from './intro-image-gallery.module.css';

export interface ImageItem {
    uid: string;
    imageUrl: string;
    linkUrl?: string;
    title?: string;
    theme?: 'light' | 'dark';
    academicYear?: string;
    termName?: string;
    sortOrder?: number;
}

type Option = { value: string; label: string };
interface Props {
    honors: boolean;
    loadState: 'loading' | 'ready' | 'error';
    items: ImageItem[];
    onChange: (items: ImageItem[]) => void;
    uploaderId?: number;
}

function termFields(value: string) {
    const termName = semester(value) || undefined;
    return { academicYear: honorYear(value) || undefined, termName };
}

function itemPeriodLabel(item: ImageItem) {
    const term = itemSemester(item);
    if (term) return semesterLabel(term);
    return item.academicYear ? honorYear(item.academicYear) + ' 学年 · 学期未指定' : '未指定学期';
}

export default function IntroImageGallery({ honors, loadState, items, onChange, uploaderId }: Props) {
    const [terms, setTerms] = useState<SchoolTerm[]>([]);
    const [filter, setFilter] = useState('all');
    const [editIndex, setEditIndex] = useState<number | null>(null);

    useEffect(() => {
        if (!honors) return;
        const abort = new AbortController();
        fetchHonorTerms(abort.signal).then(list => {
            if (!abort.signal.aborted) setTerms(list);
        }).catch(() => { /* Saved periods stay selectable when the calendar is unavailable. */ });
        return () => abort.abort();
    }, [honors]);

    const selectedPeriod = filter === 'all' || filter === 'unassigned' ? '' : filter;
    const semesters = [...new Set([...terms.map(t => semester(t.termName)), ...items.map(itemSemester), semester(selectedPeriod)].filter(Boolean))].sort().reverse();
    const years = availableHonorYears(terms, [
        ...items, ...semesters.map(academicYear => ({ academicYear })), { academicYear: selectedPeriod },
    ]);
    const periods: Option[] = years.flatMap(year => [
        { value: year, label: year + ' 学年' },
        ...semesters.filter(term => honorYear(term) === year).map(term => ({ value: term, label: semesterLabel(term) })),
    ]);
    const visible = items.map((item, index) => ({ item, index })).filter(({ item }) => {
        if (!honors || filter === 'all') return true;
        const term = itemSemester(item);
        if (filter === 'unassigned') return !term;
        return filter === term || filter === honorYear(term || item.academicYear);
    });
    if (honors) visible.sort((a, b) => compareHonorPeriods(a.item, b.item));
    const addLabel = honors ? '添加荣誉项' : '添加轮播项';
    const creating = editIndex === -1;

    return (
        <div className={styles.gallery}>
            <div className={styles.toolbar}>
                {honors && (
                    <label className={styles.filter}>
                        <span>学期筛选</span>
                        <HonorYearSelect label="学期筛选" value={filter} onChange={setFilter} options={[
                            { value: 'all', label: '全部学期' }, ...periods, { value: 'unassigned', label: '未指定学期' },
                        ]} />
                    </label>
                )}
                <Button icon={<PlusOutlined />} onClick={() => setEditIndex(-1)} disabled={loadState !== 'ready'}>{addLabel}</Button>
            </div>
            {visible.length ? (
                <div className={styles.grid}>
                    {visible.map(({ item, index }) => {
                        const title = item.title || (honors ? '未命名荣誉' : '未命名轮播图');
                        return (
                            <article className={styles.card} key={item.uid || index}>
                                <div className={styles.thumbnail}>
                                    {item.imageUrl ? (
                                        <Image src={item.imageUrl} alt={title} loading="lazy"
                                            classNames={{ root: styles.imageRoot, image: honors ? styles.honorImage : styles.coverImage }} />
                                    ) : <PictureOutlined aria-label="暂无图片" />}
                                </div>
                                <div className={styles.details}>
                                    <h3 title={title}>{title}</h3>
                                    <p>{honors ? itemPeriodLabel(item) : item.theme === 'light' ? '黑色文字与图标' : '白色文字与图标'}
                                        {honors && <span className={styles.order}>排序 {item.sortOrder ?? 0}</span>}
                                    </p>
                                </div>
                                <div className={styles.actions}>
                                    <Button type="text" size="small" icon={<EditOutlined />} onClick={() => setEditIndex(index)}>编辑</Button>
                                    <Popconfirm title={'删除“' + title + '”？'} okText="删除" cancelText="取消" okButtonProps={{ danger: true }}
                                        onConfirm={() => onChange(items.filter((_, position) => position !== index))}>
                                        <Button danger type="text" size="small" icon={<DeleteOutlined />}>删除</Button>
                                    </Popconfirm>
                                </div>
                            </article>
                        );
                    })}
                </div>
            ) : <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={loadState === 'loading' ? '正在加载' : loadState === 'error' ? '图片加载失败，请刷新重试' : honors && filter !== 'all' ? '该筛选条件下暂无荣誉' : '暂无图片'} />}
            {editIndex !== null && (
                <ImageEditor honors={honors} title={creating ? addLabel : honors ? '编辑荣誉' : '编辑轮播图'}
                    initial={creating
                        ? { uid: '', imageUrl: '', title: '', linkUrl: '', sortOrder: 0, ...(honors && filter !== 'all' && filter !== 'unassigned' ? termFields(filter) : {}) }
                        : items[editIndex]}
                    uploaderId={uploaderId} periods={periods} onCancel={() => setEditIndex(null)} onSave={item => {
                        onChange(creating ? [...items, { ...item, uid: crypto.randomUUID?.() || Date.now().toString() }] : items.map((old, index) => index === editIndex ? item : old));
                        setEditIndex(null);
                    }} />
            )}
        </div>
    );
}

function ImageEditor({ honors, title, initial, uploaderId, periods, onCancel, onSave }: {
    honors: boolean; title: string; initial: ImageItem; uploaderId?: number; periods: Option[];
    onCancel: () => void; onSave: (item: ImageItem) => void;
}) {
    const [draft, setDraft] = useState(initial);
    const [uploading, setUploading] = useState(false);
    function patch(changes: Partial<ImageItem>) { setDraft(current => ({ ...current, ...changes })); }
    const upload: UploadProps = {
        name: 'file', action: '/api/file/upload', data: { uploaderId }, showUploadList: false, accept: 'image/*',
        beforeUpload: file => {
            if (file.size < 50 * 1024 * 1024) return true;
            message.error('图片大小不能超过 50 MB');
            return Upload.LIST_IGNORE;
        },
        onChange: ({ file }) => {
            setUploading(file.status === 'uploading');
            if (file.status === 'done' && file.response?.code === 200 && file.response.data != null) {
                patch({ imageUrl: '/api/file/image/' + file.response.data });
                message.success('图片上传成功');
            } else if (file.status === 'error' || file.status === 'done') message.error('图片上传失败');
        },
    };
    return (
        <FormScreen open title={title} onCancel={onCancel} onOk={() => onSave(draft)} okButtonProps={{ disabled: uploading }}>
            <div className={styles.editor}>
                <div className={styles.editorPreview}>
                    {draft.imageUrl ? <img src={draft.imageUrl} alt={draft.title || '图片预览'} /> : <PictureOutlined aria-label="暂无图片" />}
                </div>
                <Upload {...upload}><Button icon={<UploadOutlined />} loading={uploading} disabled={uploading}>上传图片</Button></Upload>
                <label>图片地址<Input value={draft.imageUrl} placeholder="图片地址（上传后自动生成）" onChange={e => patch({ imageUrl: e.target.value })} /></label>
                <label>{honors ? '荣誉名称' : '标题/备注'}<Input value={draft.title} onChange={e => patch({ title: e.target.value })} /></label>
                {honors ? (
                    <>
                        <label>荣誉所属学期
                            <HonorYearSelect label="荣誉所属学期" value={itemSemester(draft) || honorYear(draft.academicYear)}
                                options={[{ value: '', label: '未指定学期或学年' }, ...periods]} onChange={value => patch(termFields(value))} />
                        </label>
                        <label>排序权重<InputNumber aria-label="排序权重" min={0} value={draft.sortOrder ?? 0}
                            onChange={value => patch({ sortOrder: value ?? 0 })} /></label>
                    </>
                ) : (
                    <label>前台文字与图标颜色<Select aria-label="前台文字与图标颜色" value={draft.theme || 'dark'} onChange={value => patch({ theme: value })}
                        options={[{ value: 'dark', label: '白色文字/图标（适合深色/彩色背景）' }, { value: 'light', label: '黑色文字/图标（适合纯白/浅色背景）' }]} /></label>
                )}
            </div>
        </FormScreen>
    );
}
