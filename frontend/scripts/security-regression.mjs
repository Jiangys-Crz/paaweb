import assert from 'node:assert/strict';
import fs from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath, pathToFileURL } from 'node:url';
import path from 'node:path';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import ts from 'typescript';
import MarkdownIt from 'markdown-it';
import katex from 'katex';
import { XSSPlugin } from 'md-editor-rt';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const require = createRequire(import.meta.url);
// Use the same dependency entry points as the TypeScript source loader below.
const axios = require('axios');
const { message } = require('antd');
function moduleUrl(filename, specifier) {
  if (!specifier.startsWith('.') && !specifier.startsWith('@/')) {
    return pathToFileURL(require.resolve(specifier)).href;
  }
  const localPath = specifier.startsWith('@/')
    ? path.join(root, 'src', specifier.slice(2))
    : path.resolve(path.dirname(filename), specifier);
  if (specifier.endsWith('.module.css') && fs.existsSync(localPath)) {
    // CSS class names have no effect on the server-rendered security assertions.
    return 'data:text/javascript,export default {}';
  }
  const resolved = [localPath, `${localPath}.ts`, `${localPath}.tsx`]
    .find(file => fs.statSync(file, { throwIfNoEntry: false })?.isFile());
  if (!resolved) throw new Error(`Cannot resolve ${specifier} from ${filename}`);
  return sourceModule(resolved);
}

function sourceModule(filename) {
  const output = ts.transpileModule(fs.readFileSync(filename, 'utf8'), {
    fileName: filename,
    compilerOptions: { module: ts.ModuleKind.ESNext, jsx: ts.JsxEmit.ReactJSX, target: ts.ScriptTarget.ES2020 },
  }).outputText.replace(/from\s+(['"])([^'"]+)\1/g, (_match, _quote, specifier) => {
    return `from '${moduleUrl(filename, specifier)}'`;
  });
  return `data:text/javascript;base64,${Buffer.from(output).toString('base64')}`;
}
const loadSource = relativePath => import(sourceModule(path.join(root, relativePath)));

const { default: MarkdownContent } = await loadSource('src/app/components/content/MarkdownContent.tsx');
const render = content => renderToStaticMarkup(React.createElement(MarkdownContent, { content }));
const malicious = [
  '<svg><a><animate attributeName="href" values="javascript:window.__SECURITY_PROBE__=1"/><text>probe</text></a></svg>',
  '<svg><set attributeName="href" to="javascript:window.__SECURITY_PROBE__=1"/></svg>',
  '<img src="/safe.png" onerror="window.__SECURITY_PROBE__=1">',
  '<a href="javascript:window.__SECURITY_PROBE__=1" style="position:fixed;inset:0">probe</a>',
  '<iframe srcdoc="probe"></iframe><object data="/probe"></object><base href="https://audit.invalid">',
  '<script>window.__SECURITY_PROBE__=1</script><style>body{display:none}</style>',
];
for (const payload of malicious) {
  const html = render(payload);
  assert.doesNotMatch(html, /<(?:svg|animate|set|iframe|object|base|script|style)\b/i);
  assert.doesNotMatch(html, /\bonerror=|href="javascript:|style="position:fixed/i);
}
const safe = render('## 标题\n\n**加粗** [链接](https://example.com)\n\n| 项目 | 数量 |\n| --- | --- |\n| 算法 | 2 |\n\n![图片](https://example.com/safe.png)\n\n$E=mc^2$\n\n$$\\frac{1}{2}$$');
assert.match(safe, /<h2>标题<\/h2>/);
assert.match(safe, /<strong>加粗<\/strong>/);
assert.match(safe, /<table>/);
assert.match(safe, /href="https:\/\/example.com"/);
assert.match(safe, /src="https:\/\/example.com\/safe.png"/);
assert.match(safe, /class="katex"/);
assert.match(safe, /class="katex-display"/);
assert.match(safe, /<math /);
assert.doesNotMatch(render('$\\href{javascript:window.__SECURITY_PROBE__=1}{click}$'), /href="javascript:/i);

const { editorXssOptions, editorKatexConfig, uploadEditorImages } = await loadSource('src/app/components/content/SecureMarkdownEditor.ts');
const editor = new MarkdownIt({ html: true }).use(XSSPlugin, editorXssOptions);
for (const payload of malicious) {
  const html = editor.render(payload);
  assert.doesNotMatch(html, /<(?:svg|animate|set|iframe|object|base|script|style)\b/i);
  assert.doesNotMatch(html, /\bonerror=|href="javascript:|style="position:fixed/i);
}
assert.match(katex.renderToString('E=mc^2', editorKatexConfig({ throwOnError: false })), /class="katex"/);
assert.match(katex.renderToString('\\frac{1}{2}', editorKatexConfig({ displayMode: true, throwOnError: false })), /class="katex-display"/);
assert.doesNotMatch(katex.renderToString('\\href{javascript:window.__SECURITY_PROBE__=1}{click}', editorKatexConfig({ trust: true, throwOnError: false })), /href="javascript:/i);

const originalPost = axios.post;
const originalMessage = message.error;
let uploads = [];
const errors = [];
const inserted = [];
try {
  axios.post = async (url, fields, options) => {
    const file = fields.get('file');
    uploads.push({ url, file: file.name, options, suppliedUploader: fields.has('uploaderId') });
    if (file.name === 'api-rejected.png') return { data: { code: 400, msg: '像素超限' } };
    if (file.name === 'bad-response.gif') return { data: { code: 200, data: '../private' } };
    if (file.name === 'network.jpeg') throw new axios.AxiosError('Network error');
    return { data: { code: 200, data: file.name === 'image.png' ? '9007199254740993' : 22 } };
  };
  message.error = error => errors.push(error);
  await uploadEditorImages([
    new File(['test'], 'clipboard', { type: 'image/png' }),
    new File(['test'], 'api-rejected.png', { type: 'image/png' }),
    new File(['test'], 'network.jpeg', { type: 'image/jpeg' }),
    new File(['test'], 'photo.jpg', { type: 'image/jpeg' }),
    new File(['test'], 'bad-response.gif', { type: 'image/gif' }),
    new File(['unsafe type'], 'image.svg', { type: 'image/svg+xml' }),
    new File([new Uint8Array(5 * 1024 * 1024 + 1)], 'oversize.png', { type: 'image/png' }),
  ], urls => inserted.push(urls));
  assert.deepEqual(uploads.map(item => item.file), ['image.png', 'api-rejected.png', 'network.jpeg', 'photo.jpg', 'bad-response.gif']);
  assert.ok(uploads.every(item => item.url === '/api/file/upload' && item.options.withCredentials && !item.suppliedUploader));
  assert.deepEqual(inserted, [['/api/file/image/9007199254740993', '/api/file/image/22']]);
  assert.match(errors[0], /像素超限.*网络连接失败.*有效的图片编号.*仅支持.*5 MiB/);
  const image = '![上传图片](/api/file/image/22)';
  assert.match(editor.render(image), /<img src="\/api\/file\/image\/22"/);
  assert.match(render(image), /<img src="\/api\/file\/image\/22"/);

  uploads = [];
  await uploadEditorImages([new File([], 'empty.png', { type: 'image/png' })], urls => inserted.push(urls));
  assert.equal(uploads.length, 0);
  assert.equal(inserted.length, 1, 'a failed upload must not trigger insertion over the selected text');
  assert.match(errors[1], /图片不能为空/);
} finally {
  axios.post = originalPost;
  message.error = originalMessage;
}

const { contentSecurityPolicy } = await loadSource('src/security/contentSecurityPolicy.ts');
const policy = contentSecurityPolicy('test-nonce', false);
const scripts = policy.split('; ').find(directive => directive.startsWith('script-src'));
assert.match(scripts, /'nonce-test-nonce'/);
assert.doesNotMatch(scripts, /unsafe-inline|unsafe-eval/);
for (const directive of ["object-src 'none'", "base-uri 'self'", "frame-ancestors 'none'", "frame-src 'none'"]) assert.ok(policy.includes(directive));
assert.ok(policy.includes("style-src 'self' 'unsafe-inline'"));

const { userCardHtml } = await loadSource('src/types/user.ts');
const card = userCardHtml({ userId: 123, userName: '<svg onload="probe">', realName: '测试姓名', numberId: 'PRIVATE_NUMBER', email: 'PRIVATE_EMAIL' });
assert.match(card, /&lt;svg/);
assert.doesNotMatch(card, /<svg|PRIVATE_NUMBER|PRIVATE_EMAIL|测试姓名/);
assert.equal(userCardHtml({ userId: 'javascript:probe', userName: 'probe' }), '');
const { challengeEnvironment, challengeActivity } = await loadSource('src/app/components/humanChallengeSignals.ts');
const coarseTouch = { matchMedia: query => ({ matches: query === '(pointer: coarse)' }), navigator: { maxTouchPoints: 12, webdriver: false } };
assert.equal(challengeEnvironment(coarseTouch), '1.c.2.0');
assert.equal(challengeEnvironment({ navigator: {} }), '1.u.u.u');
assert.equal(challengeEnvironment({ matchMedia() { throw Error('blocked'); } }), undefined);
const pointer = challengeActivity(1000);
pointer.move(7, 0, 0, false);
pointer.record('down', false);
assert.equal(pointer.header(1001), '1.0.0.0.0.0.0');
pointer.move(7, 0, 10, true);
pointer.move(7, 0, 70, true);
pointer.endPointer();
pointer.move(7, 200, 200, true);
pointer.move(8, 0, 0, true);
pointer.record('down', true);
assert.equal(pointer.header(1800), '1.2.1.0.0.1.2', 'crossing the boundary or changing pointers must not add travel');
pointer.move(8, 200, 10, true);
assert.equal(pointer.header(4100), '1.3.1.0.0.2.3');
const keyboard = challengeActivity(0);
for (let i = 0; i < 10; i++) keyboard.record('key', true);
keyboard.record('activate', true);
assert.equal(keyboard.header(15000), '1.0.0.3.1.3.0', 'each challenge begins fresh and keyboard use needs no pointer');
console.log('Challenge activity regression passed: coarse environment, count and travel boundaries, keyboard and fresh challenges.');
console.log('Security regression passed: Markdown/editor SVG, event and URL filtering; safe tables/images/math; CSP; public user cards.');
