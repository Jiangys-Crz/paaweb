"use client";

import { createElement, forwardRef } from 'react';
import { message } from 'antd';
import axios from 'axios';
import Cropper from 'cropperjs';
import { config, MdEditor as MarkdownEditor, XSSPlugin, type EditorProps, type ExposeParam, type UploadImgCallBack } from 'md-editor-rt';
import katex, { type KatexOptions } from 'katex';
import { describeRequestError } from '../../../utils/errorMessage';

const MAX_IMAGE_BYTES = 5 * 1024 * 1024;
const imageExtensions: Record<string, string> = {
  'image/png': 'png', 'image/jpeg': 'jpg', 'image/gif': 'gif',
};

interface ImageUploadResponse {
  code: number;
  data?: number | string;
  msg?: string;
}

export async function uploadEditorImages(files: File[], insert: UploadImgCallBack) {
  const results = await Promise.allSettled(files.map(async file => {
    if (!file?.size) throw new Error('图片不能为空');
    const extension = Object.hasOwn(imageExtensions, file.type) ? imageExtensions[file.type] : undefined;
    const name = /\.(png|jpe?g|gif)$/i.test(file.name) ? file.name
      : (extension ? `image.${extension}` : null);
    if (!name) throw new Error('仅支持 PNG、JPG、JPEG、GIF 图片');
    if (file.size > MAX_IMAGE_BYTES) throw new Error('图片大小不能超过 5 MiB');

    const body = new FormData();
    body.append('file', file, name);
    const response = await axios.post<ImageUploadResponse>('/api/file/upload', body, { withCredentials: true });
    if (response.data.code !== 200) throw new Error(response.data.msg || '图片上传失败');
    const fileId = response.data.data;
    if ((typeof fileId === 'number' && !Number.isSafeInteger(fileId)) || !/^[1-9]\d*$/.test(String(fileId ?? ''))) {
      throw new Error('服务器未返回有效的图片编号，请重试');
    }
    return `/api/file/image/${fileId}`;
  }));

  const urls: string[] = [];
  const failures: string[] = [];
  results.forEach((result, index) => {
    if (result.status === 'fulfilled') urls.push(result.value);
    else failures.push(`${files[index]?.name || '图片'}：${describeRequestError(result.reason,
      result.reason instanceof Error ? result.reason.message : '图片上传失败')}`);
  });
  // The editor applies its insertion to the current selection even for an empty URL list.
  // Leave the selected Markdown intact if every file was rejected.
  if (urls.length) insert(urls);
  if (failures.length) message.error(failures.join('；'));
}

export const editorXssOptions: Parameters<typeof XSSPlugin>[1] = {
  xss: (library: Parameters<NonNullable<Parameters<typeof XSSPlugin>[1]['xss']>>[0]) => ({
    whiteList: library.getDefaultWhiteList(),
    stripIgnoreTagBody: ['script', 'style', 'svg', 'math', 'iframe', 'object', 'embed', 'form'],
  }),
};

export const editorKatexConfig = (options: KatexOptions): KatexOptions => ({ ...options, trust: false });

// The editor has its own preview renderer. Sanitize raw author HTML before its
// trusted math/highlight plugins run, rather than leaving the default identity sanitizer.
config({
  // Bundled instances and styles let previews and cropping run under the site's CSP.
  editorExtensions: { cropper: { instance: Cropper }, katex: { instance: katex } },
  katexConfig: editorKatexConfig,
  markdownItConfig: markdown => {
    markdown.use(XSSPlugin, editorXssOptions);
  },
});

export const MdEditor = forwardRef<ExposeParam, EditorProps>((props, ref) => createElement(MarkdownEditor, {
  ...props,
  ref,
  onUploadImg: props.onUploadImg ?? uploadEditorImages,
}));

MdEditor.displayName = 'SecureMarkdownEditor';

export type { ExposeParam } from 'md-editor-rt';
