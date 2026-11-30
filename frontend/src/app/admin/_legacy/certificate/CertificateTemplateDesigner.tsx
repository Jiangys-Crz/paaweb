"use client";

import React, { useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Checkbox, Col, Collapse, Dropdown, Empty, Input, InputNumber, Row, Select, Space, Spin, Tooltip, Typography } from 'antd';
import { DeleteOutlined, DownOutlined, PlusOutlined, QrcodeOutlined, ReloadOutlined } from '@ant-design/icons';
import { arrangeBoxes, BOX_NUDGE_STEP, getBoxRect, moveBoxes, resizeBox, rotateBoxDelta } from './certificateBoxGeometry';

const chineseFontOptions = [
  { label: '开源中文字体（Noto Sans SC）', value: 'SIMSUN' },
  { label: '仿宋（可选）', value: 'FANGSONG' },
  { label: '黑体（可选）', value: 'SIMHEI' },
  { label: '华文行楷（可选）', value: 'STXINGKA' },
  { label: '华文中宋（可选）', value: 'STZHONGSONG' },
  { label: '微软雅黑（可选）', value: 'MICROSOFT_YAHEI' },
  { label: '楷体（可选）', value: 'SIMKAI' },
] as const;

const latinFontOptions = [
  { label: 'EB Garamond', value: 'GARAMOND' },
  { label: 'Times New Roman（可选）', value: 'TIMES_NEW_ROMAN' },
  ...chineseFontOptions,
] as const;

type CertificateFont = typeof latinFontOptions[number]['value'];

export type CertificateTextBlock = {
  id: string;
  content: string;
  x: number;
  y: number;
  width: number;
  height?: number | null;
  fontSize: number;
  minFontSize: number;
  fontFamily: CertificateFont;
  chineseFontFamily?: CertificateFont | null;
  latinFontFamily?: CertificateFont | null;
  chineseFontSize?: number | null;
  latinFontSize?: number | null;
  previewText?: string | null;
  alignment: 'LEFT' | 'CENTER' | 'RIGHT';
  verticalAlignment?: 'TOP' | 'MIDDLE' | 'BOTTOM' | null;
  color: string;
  autoFit: boolean;
  bold: boolean;
  underline: boolean;
};

export type CertificateQrCodeBlock = {
  enabled: boolean;
  x: number;
  y: number;
  size: number;
};

type Props = {
  fileId: number | null;
  schemaVersion: number;
  issueDate?: string;
  blocks: CertificateTextBlock[];
  onChange: React.Dispatch<React.SetStateAction<CertificateTextBlock[]>>;
  qrCode: CertificateQrCodeBlock;
  onQrCodeChange: (qrCode: CertificateQrCodeBlock) => void;
  isTeam: boolean;
};

type PlaceholderHelp = {
  label: string;
  token: string;
  source: string;
  example: string;
};

const commonFieldHelp: PlaceholderHelp[] = [
  { label: '奖项中文名', token: '<awardZh>', source: 'Excel 的“奖项中文名”列', example: '一等奖（金奖）' },
  { label: '奖项英文名', token: '<awardEn>', source: 'Excel 的“奖项英文名”列', example: 'First Prize (Gold Medal)' },
  { label: '证书编号', token: '<number>', source: 'Excel 的“编号”列', example: 'PAA-2026-0001' },
  { label: '落款日期', token: '<date>', source: '模板中设置的落款日期', example: '2026年7月16日' },
];

const personalFieldHelp: PlaceholderHelp[] = [
  { label: '姓名', token: '<name>', source: 'Excel 的“姓名”列', example: '张三' },
  { label: '学号', token: '<studentid>', source: 'Excel 的“学号”列', example: '20260001' },
  { label: '学校', token: '<school>', source: 'Excel 的“学校”列', example: '示例大学' },
  ...commonFieldHelp,
];

const teamFieldHelp: PlaceholderHelp[] = [
  { label: '队伍名称', token: '<teamname>', source: 'Excel 的“队伍名称”列', example: '星辰算法队' },
  { label: '全部队员姓名', token: '<members>', source: '本行已填写的所有“队员N姓名”', example: '张三、李四、王五、赵六' },
  { label: '全部队员学号', token: '<studentids>', source: '本行已填写的所有“队员N学号”', example: '20260001、20260002' },
  { label: '全部队员学校', token: '<schools>', source: '本行已填写的所有“队员N学校”', example: '示例大学、示例大学' },
  ...Array.from({ length: 10 }, (_, index) => index + 1).flatMap(index => [
    { label: `队员${index}姓名`, token: `<member${index}name>`, source: `Excel 的“队员${index}姓名”列`, example: ['张三', '李四', '王五', '赵六', '孙七', '周八', '吴九', '郑十', '陈一', '刘二'][index - 1] },
    { label: `队员${index}学号`, token: `<member${index}id>`, source: `Excel 的“队员${index}学号”列`, example: `202600${String(index).padStart(2, '0')}` },
    { label: `队员${index}学校`, token: `<member${index}school>`, source: `Excel 的“队员${index}学校”列`, example: '示例大学' },
  ]),
  ...commonFieldHelp,
];

type TemplateImage = {
  url: string;
  rotation?: 90 | 180 | 270;
};

type TemplatePreview = TemplateImage & { requestBody: string };

type DragStart = { pointerId: number; clientX: number; clientY: number } & (
  | { type: 'move'; blocks: CertificateTextBlock[] }
  | { type: 'resize'; block: CertificateTextBlock }
  | { type: 'qr'; x: number; y: number }
);

const alignmentActions = [
  { key: 'left', label: '左对齐' },
  { key: 'horizontal-center', label: '水平居中对齐' },
  { key: 'right', label: '右对齐' },
  { key: 'top', label: '上对齐' },
  { key: 'vertical-center', label: '竖直居中对齐' },
  { key: 'bottom', label: '下对齐' },
] as const;

const distributionActions = [
  { key: 'distribute-horizontal', label: '水平均匀间距' },
  { key: 'distribute-vertical', label: '竖直均匀间距' },
] as const;

type Arrangement = typeof alignmentActions[number]['key'] | typeof distributionActions[number]['key'];

const nudgeDirections = {
  ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1],
} as const;

async function readTemplateImage(response: Response, fallback: string): Promise<TemplateImage> {
  const contentType = response.headers.get('Content-Type');
  if (!response.ok || !contentType?.includes('image/png')) {
    if (response.status === 429 || response.status === 503) throw new Error('预览服务繁忙，请稍后重试');
    throw new Error(contentType?.includes('text/plain') ? (await response.text()) || fallback : fallback);
  }
  const blob = await response.blob();
  const angle = Number(response.headers.get('X-Certificate-Preview-Rotation'));
  const rotation = angle === 90 || angle === 180 || angle === 270 ? angle : undefined;
  return { rotation, url: URL.createObjectURL(blob) };
}

const exampleContent = (isTeam: boolean) => isTeam
  ? '恭喜<teamname>在本次比赛中获得<awardZh>'
  : '恭喜<name>同学在本次比赛中获得<awardZh>';

const createBlock = (index: number, isTeam: boolean): CertificateTextBlock => ({
  id: `${Date.now()}-${Math.random().toString(36).slice(2)}`,
  content: index === 0 ? exampleContent(isTeam) : '<number>',
  x: 10,
  y: Math.min(35 + index * 10, 85),
  width: 80,
  height: 8,
  fontSize: index === 0 ? 28 : 16,
  minFontSize: 10,
  fontFamily: 'SIMSUN',
  alignment: 'CENTER',
  verticalAlignment: 'TOP',
  color: '#000000',
  autoFit: true,
  bold: false,
  underline: false,
});

const blockSelectionHeight = (block: CertificateTextBlock, imageHeight: number) => {
  if (imageHeight <= 0) return 8;
  const points = Math.max(block.chineseFontSize ?? block.fontSize, block.latinFontSize ?? block.fontSize);
  const lines = (block.previewText ?? block.content).split(/\r\n|\r|\n/).length;
  return points * (1 + (lines - 1) * 1.35) * (120 / 72) / imageHeight * 100;
};

export default function CertificateTemplateDesigner({ fileId, schemaVersion, issueDate, blocks, onChange, qrCode, onQrCodeChange, isTeam }: Props) {
  const [selectedIds, setSelectedIds] = useState<string[]>(() => blocks[0] ? [blocks[0].id] : []);
  const [customField, setCustomField] = useState('');
  const [arrangementError, setArrangementError] = useState(false);
  const [background, setBackground] = useState<(TemplateImage & { key: string }) | null>(null);
  const [backgroundError, setBackgroundError] = useState<{ key: string; message: string } | null>(null);
  const [backgroundRetry, setBackgroundRetry] = useState(0);
  const [preview, setPreview] = useState<TemplatePreview | null>(null);
  const [previewError, setPreviewError] = useState<{ requestBody: string; message: string } | null>(null);
  const [rendering, setRendering] = useState<{ key: string; controller: AbortController } | null>(null);
  const [imageDimensions, setImageDimensions] = useState({ key: '', width: 0, height: 0 });
  const canvasRef = useRef<HTMLDivElement>(null);
  const imageRef = useRef<HTMLImageElement>(null);
  const dragRef = useRef<DragStart | null>(null);
  const previewRequest = useRef<AbortController | null>(null);

  const selectedBlocks = blocks.filter(block => selectedIds.includes(block.id));
  const selected = selectedBlocks.length === 1 ? selectedBlocks[0] : undefined;
  const qrSelected = qrCode.enabled && selectedIds.includes('__qr__');
  const fieldHelp = isTeam ? teamFieldHelp : personalFieldHelp;
  const columnName = customField.trim();
  const customFieldValid = columnName.length > 0 && !/[<>\r\n]/.test(columnName);
  const backgroundKey = fileId ? `${fileId}:${schemaVersion}` : null;
  const requestBody = fileId ? JSON.stringify({
    fileId,
    templateSchema: JSON.stringify({ version: schemaVersion, blocks, qrCode }),
    issueDate,
    isTeam: isTeam ? 1 : 0,
  }) : null;
  const currentBackground = background?.key === backgroundKey ? background : null;
  const activeBackgroundError = backgroundError?.key === backgroundKey ? backgroundError.message : null;
  const currentPreview = preview?.requestBody === requestBody ? preview : null;
  const activePreviewError = previewError?.requestBody === requestBody ? previewError.message : null;
  const refreshing = rendering?.key === backgroundKey && !rendering.controller.signal.aborted;
  const currentImage = currentPreview?.url ?? currentBackground?.url;
  const rotation = currentPreview?.rotation ?? currentBackground?.rotation;
  const sideways = rotation === 90 || rotation === 270;
  const dimensions = imageDimensions.key === backgroundKey ? imageDimensions : { width: 0, height: 0 };
  const imageHeight = sideways ? dimensions.width : dimensions.height;
  const imageAspect = dimensions.width / dimensions.height;
  const selectionLayerStyle: React.CSSProperties = sideways && imageAspect > 0
    ? {
        position: 'absolute',
        left: '50%',
        top: '50%',
        width: `${100 / imageAspect}%`,
        height: `${100 * imageAspect}%`,
        transform: `translate(-50%, -50%) rotate(${rotation}deg)`,
      }
    : { position: 'absolute', inset: 0, transform: rotation ? `rotate(${rotation}deg)` : undefined };

  useEffect(() => {
    if (!fileId || !backgroundKey) return;
    const controller = new AbortController();
    void (async () => {
      try {
        const response = await fetch(`/api/certificate/grant/template/background/${fileId}?schemaVersion=${schemaVersion}`, {
          headers: { Accept: 'image/png' },
          signal: controller.signal,
        });
        const image = await readTemplateImage(response, '无法加载证书底图');
        if (controller.signal.aborted) URL.revokeObjectURL(image.url);
        else setBackground({ ...image, key: backgroundKey });
      } catch (error) {
        if (!controller.signal.aborted) {
          setBackgroundError({ key: backgroundKey, message: error instanceof Error ? error.message : '无法加载证书底图' });
        }
      }
    })();
    return () => controller.abort();
  }, [fileId, schemaVersion, backgroundKey, backgroundRetry]);

  useEffect(() => () => {
    previewRequest.current?.abort();
    previewRequest.current = null;
  }, [backgroundKey]);

  const backgroundUrl = background?.url;
  const previewUrl = preview?.url;
  useEffect(() => () => { if (backgroundUrl) URL.revokeObjectURL(backgroundUrl); }, [backgroundUrl]);
  useEffect(() => () => { if (previewUrl) URL.revokeObjectURL(previewUrl); }, [previewUrl]);

  const refreshPreview = async () => {
    if (!requestBody || !backgroundKey || previewRequest.current) return;
    const controller = new AbortController();
    previewRequest.current = controller;
    setRendering({ key: backgroundKey, controller });
    setPreviewError(null);
    try {
      const response = await fetch('/api/certificate/grant/template/preview-image', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Accept: 'image/png' },
        body: requestBody,
        signal: controller.signal,
      });
      const image = await readTemplateImage(response, '证书预览生成失败');
      if (controller.signal.aborted) URL.revokeObjectURL(image.url);
      else setPreview({ ...image, requestBody });
    } catch (error) {
      if (!controller.signal.aborted) {
        setPreviewError({ requestBody, message: error instanceof Error ? error.message : '证书预览生成失败' });
      }
    } finally {
      if (previewRequest.current === controller) {
        previewRequest.current = null;
      }
      setRendering(previous => previous?.controller === controller ? null : previous);
    }
  };

  const legacyHeight = (block: CertificateTextBlock) => blockSelectionHeight(block, imageHeight);

  const updateBlock = (id: string, patch: Partial<CertificateTextBlock>) => {
    onChange(previous => previous.map(block => block.id === id ? { ...block, ...patch } : block));
  };

  const patchBlockGeometry = (block: CertificateTextBlock, patch: Partial<Pick<CertificateTextBlock, 'x' | 'y' | 'width' | 'height'>>) => {
    const { x, y, height, width } = patch;
    const current = getBoxRect(block, legacyHeight(block));
    if (x !== undefined || y !== undefined) {
      const position = moveBoxes([block], (x ?? current.x) - current.x, (y ?? current.y) - current.y, legacyHeight).get(block.id);
      if (position) updateBlock(block.id, position);
      return;
    }
    const rect = resizeBox(block, { width: width ?? current.width, height: height ?? current.height }, legacyHeight(block));
    updateBlock(block.id, {
      x: rect.x,
      y: rect.y,
      width: rect.width,
      ...(height != null || block.height != null ? { height: rect.height } : {}),
    });
  };

  const applyPositions = (
    previous: CertificateTextBlock[], positions: ReadonlyMap<string, { x: number; y: number }>,
  ) => previous.map(block => {
    const position = positions.get(block.id);
    return position && (position.x !== block.x || position.y !== block.y) ? { ...block, ...position } : block;
  });

  const updateQrCode = (patch: Partial<CertificateQrCodeBlock>) => {
    const next = { ...qrCode, ...patch };
    const size = Math.max(5, Math.min(40, Number(next.size || 14)));
    const x = Math.max(0, Math.min(100 - size, Number(next.x || 0)));
    const y = Math.max(0, Math.min(96, Number(next.y || 0)));
    onQrCodeChange({ enabled: next.enabled, x: Number(x.toFixed(2)), y: Number(y.toFixed(2)), size: Number(size.toFixed(2)) });
  };

  const addBlock = () => {
    const block = createBlock(blocks.length, isTeam);
    onChange(previous => [...previous, block]);
    setSelectedIds([block.id]);
  };

  const removeBlock = (id: string) => {
    onChange(previous => previous.filter(block => block.id !== id));
    setSelectedIds(previous => previous.filter(selectedId => selectedId !== id));
  };

  const toggleBlock = (id: string) => {
    setSelectedIds(previous => previous.includes(id)
      ? previous.filter(selectedId => selectedId !== id)
      : [...previous.filter(selectedId => selectedId !== '__qr__'), id]);
  };

  const insertPlaceholder = (value: string) => {
    if (selected) updateBlock(selected.id, { content: `${selected.content}${value}` });
  };

  const insertCustomField = () => {
    if (!selected || !customFieldValid) return;
    insertPlaceholder(`<${columnName}>`);
    setCustomField('');
  };

  const arrangeSelected = (action: Arrangement) => {
    const positions = arrangeBoxes(selectedBlocks, action, legacyHeight, rotation);
    setArrangementError(positions.size === 0);
    if (positions.size > 0) onChange(previous => applyPositions(previous, positions));
    canvasRef.current?.focus({ preventScroll: true });
  };

  const onCanvasKeyDown = (event: React.KeyboardEvent<HTMLDivElement>) => {
    if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'a' && blocks.length > 0) {
      event.preventDefault();
      setSelectedIds(blocks.map(block => block.id));
      return;
    }
    if (!(event.key in nudgeDirections) || selectedBlocks.length === 0 || event.ctrlKey || event.metaKey || event.altKey) return;
    event.preventDefault();
    const [x, y] = nudgeDirections[event.key as keyof typeof nudgeDirections];
    const [dx, dy] = rotateBoxDelta(x * BOX_NUDGE_STEP, y * BOX_NUDGE_STEP, rotation);
    onChange(previous => applyPositions(previous, moveBoxes(
      previous.filter(block => selectedIds.includes(block.id)), dx, dy, legacyHeight,
    )));
  };

  const captureDrag = (event: React.PointerEvent<HTMLButtonElement>, drag: DragStart) => {
    event.preventDefault();
    canvasRef.current?.focus({ preventScroll: true });
    canvasRef.current?.setPointerCapture(event.pointerId);
    dragRef.current = drag;
  };

  const onBlockPointerDown = (event: React.PointerEvent<HTMLButtonElement>, block: CertificateTextBlock) => {
    if (event.button !== 0 || dragRef.current) return;
    if (event.shiftKey || event.ctrlKey || event.metaKey) {
      event.preventDefault();
      toggleBlock(block.id);
      canvasRef.current?.focus({ preventScroll: true });
      return;
    }
    const group = selectedIds.includes(block.id) ? selectedBlocks : [block];
    setSelectedIds(group.map(item => item.id));
    captureDrag(event, {
      type: 'move', blocks: group, pointerId: event.pointerId, clientX: event.clientX, clientY: event.clientY,
    });
  };

  const onPointerMove = (event: React.PointerEvent<HTMLDivElement>) => {
    const drag = dragRef.current;
    const image = imageRef.current;
    if (!drag || drag.pointerId !== event.pointerId || !image) return;
    const rect = image.getBoundingClientRect();
    if (!rect.width || !rect.height) return;
    const [dx, dy] = rotateBoxDelta(
      (event.clientX - drag.clientX) / rect.width * 100,
      (event.clientY - drag.clientY) / rect.height * 100,
      rotation,
    );
    if (drag.type === 'qr') {
      updateQrCode({ x: drag.x + dx, y: drag.y + dy });
    } else if (drag.type === 'resize') {
      const start = getBoxRect(drag.block, legacyHeight(drag.block));
      patchBlockGeometry(drag.block, { width: start.width + dx, height: start.height + dy });
    } else {
      const positions = moveBoxes(drag.blocks, dx, dy, legacyHeight);
      onChange(previous => applyPositions(previous, positions));
    }
  };

  const finishDrag = (event: React.PointerEvent<HTMLDivElement>) => {
    if (dragRef.current?.pointerId === event.pointerId) dragRef.current = null;
  };

  return (
    <div>
      <Collapse
        size="small"
        defaultActiveKey={['guide']}
        style={{ marginBottom: 16, background: 'rgba(255,255,255,.7)' }}
        items={[
          {
            key: 'guide',
            label: '模板制作教程',
            children: (
              <Space orientation="vertical" size={10} style={{ width: '100%' }}>
                <Typography.Text>
                  上传 1 页 PDF 底图后，可拖动画布上的文字块定位。文字块可以混排普通文字和字段，如
                  <Typography.Text code>{exampleContent(isTeam)}</Typography.Text>。
                </Typography.Text>
                {isTeam && (
                  <Typography.Text>
                    用<Typography.Text code>{'<members>'}</Typography.Text>可在同一位置显示所有队员姓名。需要分别定位时，可为
                    <Typography.Text code>{'<member1name>'}</Typography.Text>到
                    <Typography.Text code>{'<member10name>'}</Typography.Text>分别添加文字块。
                  </Typography.Text>
                )}
                <Typography.Text>
                  在 Excel 增加表头 <Typography.Text code>zdy</Typography.Text> 后，用
                  <Typography.Text code>{'<zdy>'}</Typography.Text>取对应行的值。表头区分大小写，缺少表头或单元格为空时自动留空。
                </Typography.Text>
                <Typography.Text type="secondary">
                  点击刷新预览查看排版，示例 PDF 和最终发放使用相同的排版。多行内容可按 Enter 换行，过宽时会自动折行。
                </Typography.Text>
                <Typography.Text type="secondary">
                  可选字体由部署者配置。服务器缺少对应字库时会使用 Noto Sans SC。
                </Typography.Text>
              </Space>
            ),
          },
          {
            key: 'fields',
            label: `可添加字段（${isTeam ? '团队证书' : '个人证书'}）`,
            children: (
              <div style={{ display: 'grid', gap: 8 }}>
                {fieldHelp.map(item => (
                  <div
                    key={item.token}
                    style={{
                      display: 'grid',
                      gridTemplateColumns: '120px minmax(130px, 180px) 1fr',
                      gap: 12,
                      alignItems: 'center',
                      padding: '8px 10px',
                      border: '1px solid #edf1f5',
                      borderRadius: 6,
                      background: '#fff',
                    }}
                  >
                    <Typography.Text strong>{item.label}</Typography.Text>
                    <Typography.Text code copyable>{item.token}</Typography.Text>
                    <Typography.Text type="secondary">{item.source}，如 {item.example}</Typography.Text>
                  </div>
                ))}
              </div>
            ),
          },
        ]}
      />
      <Row gutter={[16, 16]}>
        <Col xs={24} md={14}>
          <Space wrap size={[8, 8]} style={{ marginBottom: 8 }}>
            <Button type="primary" icon={<ReloadOutlined />} loading={refreshing} disabled={!fileId} onClick={() => void refreshPreview()}>
              刷新预览
            </Button>
            <Dropdown
              menu={{ items: [...alignmentActions], onClick: ({ key }) => arrangeSelected(key as Arrangement) }}
              trigger={['click']}
              disabled={selectedBlocks.length < 2}
            >
              <Button disabled={selectedBlocks.length < 2}>对齐对象 <DownOutlined /></Button>
            </Dropdown>
            <Dropdown
              menu={{ items: [...distributionActions], onClick: ({ key }) => arrangeSelected(key as Arrangement) }}
              trigger={['click']}
              disabled={selectedBlocks.length < 3}
            >
              <Button disabled={selectedBlocks.length < 3}>均匀分布 <DownOutlined /></Button>
            </Dropdown>
            {selectedBlocks.length > 0 && <Typography.Text type="secondary">已选 {selectedBlocks.length} 个</Typography.Text>}
          </Space>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 8 }}>
            按住 Shift、Ctrl 或 ⌘ 点击可多选。在画布上按住方向键可连续微移，拖动选框角点可调整大小。
          </Typography.Paragraph>
          {arrangementError && (
            <Alert type="info" title="当前对象无法在选区内按该方式排列，请调整对象位置后重试。" closable
              onClose={() => setArrangementError(false)} style={{ marginBottom: 8 }} />
          )}
          {fileId && (
            <Typography.Paragraph
              role="status"
              type={currentPreview ? 'secondary' : undefined}
              style={{ marginBottom: 8 }}
            >
              {refreshing ? '正在生成证书预览…' : currentPreview ? '预览已更新' : preview ? '排版已修改，点击「刷新预览」查看效果' : '点击「刷新预览」查看文字排版'}
            </Typography.Paragraph>
          )}
          <div
            ref={canvasRef}
            tabIndex={0}
            role="group"
            aria-label="证书画布"
            onKeyDown={onCanvasKeyDown}
            onPointerDown={event => {
              if (event.target === event.currentTarget && event.button === 0) {
                setSelectedIds([]);
                event.currentTarget.focus({ preventScroll: true });
              }
            }}
            onPointerMove={onPointerMove}
            onPointerUp={finishDrag}
            onPointerCancel={finishDrag}
            onLostPointerCapture={finishDrag}
            style={{
              position: 'relative',
              minHeight: currentImage ? undefined : 360,
              overflow: 'hidden',
              background: '#f4f5f7',
              border: '1px solid #d9d9d9',
              borderRadius: 8,
              userSelect: 'none',
            }}
          >
            {currentImage && backgroundKey ? (
              // eslint-disable-next-line @next/next/no-img-element
              <img
                ref={imageRef}
                src={currentImage}
                alt={currentPreview ? '证书预览' : '证书 PDF 底图'}
                draggable={false}
                onLoad={event => {
                  const { naturalWidth: width, naturalHeight: height } = event.currentTarget;
                  setImageDimensions(previous => previous.key === backgroundKey && previous.width === width && previous.height === height
                    ? previous : { key: backgroundKey, width, height });
                }}
                style={{ width: '100%', height: 'auto', display: 'block', pointerEvents: 'none' }}
              />
            ) : (
              <div style={{ minHeight: 360, display: 'grid', placeItems: 'center' }}>
                {fileId && !activeBackgroundError
                  ? <Space><Spin size="small" /><span>正在加载 PDF 底图</span></Space>
                  : <Empty description={fileId ? 'PDF 底图加载失败' : '请先上传 PDF 模板'} />}
              </div>
            )}
            {currentImage && dimensions.height > 0 && (
              <div style={{ ...selectionLayerStyle, pointerEvents: 'none' }}>
                {blocks.map((block, index) => {
                  const rect = getBoxRect(block, legacyHeight(block));
                  const isSelected = selectedIds.includes(block.id);
                  return (
                    <React.Fragment key={block.id}>
                      <button
                        type="button"
                        aria-label={`在画布中选择文字块 ${index + 1}`}
                        aria-pressed={isSelected}
                        title={`文字块 ${index + 1}`}
                        onFocus={() => { if (!isSelected) setSelectedIds([block.id]); }}
                        onPointerDown={event => onBlockPointerDown(event, block)}
                        style={{
                          position: 'absolute',
                          left: `${rect.x}%`,
                          top: `${rect.y}%`,
                          width: `${rect.width}%`,
                          height: `${rect.height}%`,
                          cursor: 'move',
                          outline: isSelected ? '2px solid #1677ff' : '1px dashed rgba(22,119,255,.55)',
                          background: isSelected && !currentPreview ? 'rgba(22,119,255,.07)' : 'transparent',
                          border: 0,
                          padding: 0,
                          touchAction: 'none',
                          pointerEvents: 'auto',
                        }}
                      />
                      {selected?.id === block.id && (
                        <button
                          type="button"
                          tabIndex={-1}
                          aria-label={`拖动调整文字块 ${index + 1} 大小`}
                          title="拖动调整大小"
                          onPointerDown={event => {
                            if (event.button !== 0 || dragRef.current) return;
                            captureDrag(event, {
                              type: 'resize', block, pointerId: event.pointerId, clientX: event.clientX, clientY: event.clientY,
                            });
                          }}
                          style={{
                            position: 'absolute',
                            left: `${rect.x + rect.width}%`,
                            top: `${rect.y + rect.height}%`,
                            transform: 'translate(-70%, -70%)',
                            width: 12,
                            height: 12,
                            padding: 0,
                            borderRadius: 2,
                            border: '1px solid white',
                            background: '#1677ff',
                            cursor: sideways ? 'nesw-resize' : 'nwse-resize',
                            pointerEvents: 'auto',
                            touchAction: 'none',
                            zIndex: 1,
                          }}
                        />
                      )}
                    </React.Fragment>
                  );
                })}
                {qrCode.enabled && (
                  <button
                    type="button"
                    aria-label="在画布中选择证书二维码"
                    aria-pressed={qrSelected}
                    onFocus={() => setSelectedIds(['__qr__'])}
                    onPointerDown={event => {
                      if (event.button !== 0 || dragRef.current) return;
                      setSelectedIds(['__qr__']);
                      captureDrag(event, {
                        type: 'qr', pointerId: event.pointerId, clientX: event.clientX, clientY: event.clientY, x: qrCode.x, y: qrCode.y,
                      });
                    }}
                    style={{
                      position: 'absolute',
                      left: `${qrCode.x}%`,
                      top: `${qrCode.y}%`,
                      width: `${qrCode.size}%`,
                      aspectRatio: '1 / 1',
                      cursor: 'move',
                      outline: qrSelected ? '2px solid #1677ff' : '1px dashed rgba(22,119,255,.55)',
                      background: 'transparent',
                      border: 0,
                      padding: 0,
                      touchAction: 'none',
                      pointerEvents: 'auto',
                    }}
                  />
                )}
              </div>
            )}
          </div>
          {activeBackgroundError && !currentBackground && (
            <Alert
              style={{ marginTop: 8 }}
              type="error"
              showIcon
              title={activeBackgroundError}
              action={<Button size="small" onClick={() => { setBackgroundError(null); setBackgroundRetry(count => count + 1); }}>重新加载底图</Button>}
            />
          )}
          {activePreviewError && <Alert style={{ marginTop: 8 }} type="error" showIcon title={activePreviewError} />}
          <Space wrap style={{ marginTop: 12 }}>
            <Button icon={<PlusOutlined />} onClick={addBlock}>添加文字块</Button>
            <Button icon={<QrcodeOutlined />} onClick={() => updateQrCode({ enabled: true })} disabled={qrCode.enabled}>添加二维码</Button>
            {fieldHelp.map(item => (
              <Tooltip key={item.token} title={`插入 ${item.token}`}>
                <Button size="small" disabled={!selected} onClick={() => insertPlaceholder(item.token)}>{item.label}</Button>
              </Tooltip>
            ))}
            <Space.Compact>
              <Input
                size="small"
                aria-label="自定义字段表头"
                placeholder="自定义字段表头"
                value={customField}
                onChange={event => setCustomField(event.target.value)}
                onPressEnter={event => { event.preventDefault(); insertCustomField(); }}
              />
              <Button size="small" disabled={!selected || !customFieldValid} onClick={insertCustomField}>插入</Button>
            </Space.Compact>
          </Space>
        </Col>
        <Col xs={24} md={10}>
          <div style={{ maxHeight: 560, overflowY: 'auto', paddingRight: 4 }}>
            {blocks.length === 0 && !qrCode.enabled && <Empty description="请添加文字块或二维码" />}
            <Card
              size="small"
              title="证书二维码"
              onClick={() => setSelectedIds(['__qr__'])}
              style={{ marginBottom: 10, borderColor: qrSelected ? '#1677ff' : undefined }}
              extra={<Checkbox checked={qrCode.enabled} onChange={event => updateQrCode({ enabled: event.target.checked })}>启用</Checkbox>}
            >
              <Typography.Text type="secondary">扫码访问当前部署站点，并自动带入证书编号查询真伪。</Typography.Text>
              <Row gutter={[8, 8]} style={{ marginTop: 10 }}>
                <Col span={8}><InputNumber aria-label="二维码 X 坐标" prefix="X" min={0} max={100} value={qrCode.x} onChange={value => updateQrCode({ x: Number(value || 0) })} style={{ width: '100%' }} /></Col>
                <Col span={8}><InputNumber aria-label="二维码 Y 坐标" prefix="Y" min={0} max={100} value={qrCode.y} onChange={value => updateQrCode({ y: Number(value || 0) })} style={{ width: '100%' }} /></Col>
                <Col span={8}><InputNumber aria-label="二维码大小" prefix="大小" min={5} max={40} value={qrCode.size} onChange={value => updateQrCode({ size: Number(value || 5) })} style={{ width: '100%' }} /></Col>
              </Row>
            </Card>
            {blocks.map((block, index) => {
              const rect = getBoxRect(block, legacyHeight(block));
              const isSelected = selectedIds.includes(block.id);
              return (
                <Card
                  key={block.id}
                  size="small"
                  title={(
                    <Checkbox
                      checked={isSelected}
                      onClick={event => event.stopPropagation()}
                      onChange={() => toggleBlock(block.id)}
                    >
                      文字块 {index + 1}
                    </Checkbox>
                  )}
                  onClick={() => setSelectedIds([block.id])}
                  style={{ marginBottom: 10, borderColor: isSelected ? '#1677ff' : undefined }}
                  extra={<Button type="text" danger size="small" aria-label={`删除文字块 ${index + 1}`} icon={<DeleteOutlined />} onClick={event => { event.stopPropagation(); removeBlock(block.id); }} />}
                >
                  <Input.TextArea
                    value={block.content}
                    rows={2}
                    onChange={event => updateBlock(block.id, { content: event.target.value })}
                    aria-label={`文字块 ${index + 1} 内容`}
                    placeholder={exampleContent(isTeam)}
                  />
                  <Row gutter={[8, 8]} style={{ marginTop: 10 }}>
                    <Col span={12}>
                      <InputNumber aria-label={`文字块 ${index + 1} X 坐标`} prefix="X" suffix="%" min={0}
                        max={100 - rect.width} step={BOX_NUDGE_STEP} precision={2} value={rect.x}
                        onChange={value => { if (value != null) patchBlockGeometry(block, { x: value }); }} style={{ width: '100%' }} />
                    </Col>
                    <Col span={12}>
                      <InputNumber aria-label={`文字块 ${index + 1} Y 坐标`} prefix="Y" suffix="%" min={0}
                        max={Math.min(block.height == null ? 96 : 99, 100 - rect.height)} step={BOX_NUDGE_STEP} precision={2} value={rect.y}
                        onChange={value => { if (value != null) patchBlockGeometry(block, { y: value }); }} style={{ width: '100%' }} />
                    </Col>
                    <Col span={12}>
                      <InputNumber aria-label={`文字块 ${index + 1} 宽度`} prefix="宽" suffix="%" min={1}
                        max={100 - rect.x} step={BOX_NUDGE_STEP} precision={2} value={rect.width}
                        onChange={value => { if (value != null) patchBlockGeometry(block, { width: value }); }} style={{ width: '100%' }} />
                    </Col>
                    <Col span={12}>
                      <InputNumber aria-label={`文字块 ${index + 1} 高度`} prefix="高" suffix="%" min={1}
                        max={100 - rect.y} step={BOX_NUDGE_STEP} precision={2} value={rect.height}
                        onChange={value => { if (value != null) patchBlockGeometry(block, { height: value }); }} style={{ width: '100%' }} />
                    </Col>
                    <Col span={15}>
                      <Select<CertificateFont>
                        aria-label={`文字块 ${index + 1} 汉字字体`}
                        prefix="汉字"
                        value={block.chineseFontFamily ?? block.fontFamily}
                        onChange={value => updateBlock(block.id, { chineseFontFamily: value })}
                        style={{ width: '100%' }}
                        options={[...chineseFontOptions]}
                      />
                    </Col>
                    <Col span={9}>
                      <InputNumber
                        aria-label={`文字块 ${index + 1} 汉字字号`}
                        suffix="pt"
                        min={6}
                        max={120}
                        value={block.chineseFontSize ?? block.fontSize}
                        onChange={value => updateBlock(block.id, { chineseFontSize: value ?? block.fontSize })}
                        style={{ width: '100%' }}
                      />
                    </Col>
                    <Col span={15}>
                      <Select<CertificateFont>
                        aria-label={`文字块 ${index + 1} 字母数字字体`}
                        prefix="字母数字"
                        value={block.latinFontFamily ?? block.fontFamily}
                        onChange={value => updateBlock(block.id, { latinFontFamily: value })}
                        popupMatchSelectWidth={false}
                        style={{ width: '100%' }}
                        options={[...latinFontOptions]}
                      />
                    </Col>
                    <Col span={9}>
                      <InputNumber
                        aria-label={`文字块 ${index + 1} 字母数字字号`}
                        suffix="pt"
                        min={6}
                        max={120}
                        value={block.latinFontSize ?? block.fontSize}
                        onChange={value => updateBlock(block.id, { latinFontSize: value ?? block.fontSize })}
                        style={{ width: '100%' }}
                      />
                    </Col>
                    <Col span={24}>
                      <Select
                        aria-label={`文字块 ${index + 1} 框内水平对齐`}
                        prefix="框内水平"
                        value={block.alignment}
                        onChange={value => updateBlock(block.id, { alignment: value })}
                        style={{ width: '100%' }}
                        options={[{ label: '左对齐', value: 'LEFT' }, { label: '居中', value: 'CENTER' }, { label: '右对齐', value: 'RIGHT' }]}
                      />
                    </Col>
                    <Col span={15}>
                      <Select<NonNullable<CertificateTextBlock['verticalAlignment']>>
                        aria-label={`文字块 ${index + 1} 框内垂直对齐`}
                        prefix="框内垂直"
                        value={block.verticalAlignment ?? 'TOP'}
                        onChange={value => updateBlock(block.id, { height: rect.height, verticalAlignment: value })}
                        style={{ width: '100%' }}
                        options={[{ label: '上对齐', value: 'TOP' }, { label: '居中', value: 'MIDDLE' }, { label: '下对齐', value: 'BOTTOM' }]}
                      />
                    </Col>
                    <Col span={9}>
                      <label style={{ display: 'inline-flex', gap: 6, alignItems: 'center', height: '100%' }}>
                        颜色 <input aria-label={`文字块 ${index + 1} 颜色`} type="color" value={block.color} onChange={event => updateBlock(block.id, { color: event.target.value })} />
                      </label>
                    </Col>
                    {block.autoFit && (
                      <Col span={24}>
                        <InputNumber
                          aria-label={`文字块 ${index + 1} 自适应最小字号`}
                          prefix="最小字号"
                          suffix="pt"
                          min={6}
                          max={120}
                          value={block.minFontSize}
                          onChange={value => updateBlock(block.id, { minFontSize: value ?? 6 })}
                          style={{ width: '100%' }}
                        />
                      </Col>
                    )}
                  </Row>
                  <Space wrap style={{ marginTop: 10 }}>
                    <Checkbox checked={block.autoFit} onChange={event => updateBlock(block.id, { autoFit: event.target.checked })}>字号自适应</Checkbox>
                    <Checkbox checked={!!block.bold} onChange={event => updateBlock(block.id, { bold: event.target.checked })}>加粗</Checkbox>
                    <Checkbox checked={!!block.underline} onChange={event => updateBlock(block.id, { underline: event.target.checked })}>下划线</Checkbox>
                  </Space>
                  <div style={{ marginTop: 6 }}>
                    <Typography.Text type="secondary">
                      {block.height == null ? '设置高度后可启用文本框折行和框高适配。'
                        : block.autoFit ? '按框宽换行，必要时缩小字号，最低为所设最小字号。'
                          : '按设定字号换行，超出框高的内容会裁切。'}
                    </Typography.Text>
                  </div>
                  <div style={{ marginTop: 10 }}>
                    <Checkbox
                      checked={typeof block.previewText === 'string'}
                      onChange={event => updateBlock(block.id, { previewText: event.target.checked ? '' : null })}
                    >自定义预览内容</Checkbox>
                    {typeof block.previewText === 'string' && (
                      <Input.TextArea
                        aria-label={`文字块 ${index + 1} 自定义预览内容`}
                        value={block.previewText}
                        rows={2}
                        onChange={event => updateBlock(block.id, { previewText: event.target.value })}
                        placeholder="输入预览和示例 PDF 使用的完整文字"
                        style={{ marginTop: 6 }}
                      />
                    )}
                  </div>
                </Card>
              );
            })}
          </div>
        </Col>
      </Row>
    </div>
  );
}

export const defaultTemplateBlocks = (isTeam: boolean): CertificateTextBlock[] => {
  const main = createBlock(0, isTeam);
  const number = { ...createBlock(1, isTeam), content: '证书编号：<number>', x: 65, y: 88, width: 30, height: 5, fontSize: 12, alignment: 'RIGHT' as const };
  const date = { ...createBlock(2, isTeam), content: '<date>', x: 65, y: 82, width: 30, height: 6, fontSize: 16, alignment: 'CENTER' as const };
  if (isTeam) {
    const members = { ...createBlock(3, isTeam), content: '获奖成员：<members>', x: 15, y: 50, width: 70, fontSize: 18, alignment: 'CENTER' as const };
    return [main, members, date, number];
  }
  return [main, number, date];
};

export const defaultQrCodeBlock = (): CertificateQrCodeBlock => ({
  enabled: false,
  x: 82,
  y: 72,
  size: 14,
});
