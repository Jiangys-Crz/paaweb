import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import ts from 'typescript';

const requirePackage = createRequire(import.meta.url);

export function loadResolverAwards(react = requirePackage('react')) {
  function loadSource(file) {
    const source = readFileSync(new URL(file, import.meta.url), 'utf8');
    const { outputText } = ts.transpileModule(source, {
      compilerOptions: { module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
    });
    const exports = {};
    new Function('require', 'exports', outputText)(requireDependency, exports);
    return exports;
  }

  function requireDependency(name) {
    if (name === 'react') return react;
    if (name.endsWith('.css')) return {};
    if (name.startsWith('@/')) return loadSource(`../src/${name.slice(2)}.ts`);
    return requirePackage(name);
  }

  return loadSource('../src/app/components/ResolverAwards.tsx');
}
