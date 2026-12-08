import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import ts from 'typescript';

const source = readFileSync(new URL('../src/app/components/BalloonTaskIdentity.tsx', import.meta.url), 'utf8');
const compiled = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX, target: ts.ScriptTarget.ES2020 },
}).outputText;
const component = {};
new Function('require', 'exports', compiled)(createRequire(import.meta.url), component);
const base = { problemId: 'A', recipientName: '张三', participant: '晨光队', seatNumber: ' 3-07 ', color: '#ff0000' };
const render = (fields = {}) => renderToStaticMarkup(React.createElement(component.default, { task: { ...base, ...fields } }));

const team = render();
assert.match(team, /<dt>收件人姓名<\/dt><dd>张三<\/dd>/);
assert.match(team, /<dt>参赛名称<\/dt><dd>晨光队<\/dd>/);
assert.match(team, /<dt>座位号<\/dt><dd>3-07<\/dd>/);
assert.match(team, /background-color:#ff0000/);
assert.match(team, /红色 <code>#FF0000<\/code>/);
assert.doesNotMatch(render({ participant: '张三' }), /参赛名称/);
assert.match(render({ color: '#fe0101' }), /近红色 <code>#FE0101<\/code>/);
assert.match(render({ color: '#ffffff' }), /白色 <code>#FFFFFF<\/code>/);
assert.match(render({ color: '#000000' }), /黑色 <code>#000000<\/code>/);
const missing = render({ recipientName: undefined, seatNumber: ' ', color: null });
assert.match(missing, /<dt>收件人姓名<\/dt><dd>未提供<\/dd>/);
assert.match(missing, /<dt>座位号<\/dt><dd>未提供<\/dd>/);
assert.match(missing, /气球颜色<\/dt><dd[^>]*>未设置<\/dd>/);
assert.match(missing, /<dt>参赛名称<\/dt><dd>晨光队<\/dd>/);
assert.doesNotMatch(missing, /balloon-swatch/);
assert.match(render({ color: 'invalid' }), /色值无效/);
console.log('Balloon task cards show recipients, seats and exact or approximate colors, including missing data.');
