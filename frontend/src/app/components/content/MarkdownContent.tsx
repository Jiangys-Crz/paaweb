"use client";

import { Children, isValidElement, useState } from 'react';
import RatedName from '../RatedName';
import ReactMarkdown, { type Components } from 'react-markdown';
import remarkGfm from 'remark-gfm';
import remarkMath from 'remark-math';
import rehypeRaw from 'rehype-raw';
import rehypeKatex from 'rehype-katex';
import rehypeSanitize, { defaultSchema, type Options } from 'rehype-sanitize';

interface MarkdownContentProps {
  content?: string;
  readingControls?: boolean;
}

const normalizeMathBlocks = (value: string) => {
  return value.replace(
    /^(\s*)\$\$([^\n]+?)\$\$(\s*)$/gm,
    (_match, indent: string, expression: string) => `${indent}$$\n${expression.trim()}\n$$`
  );
};

// Sanitize author HTML before KaTeX creates its trusted MathML and layout styles.
// Only fixed math classes are admitted, never author styles/events/SVG.
export const markdownSchema: Options = {
  ...defaultSchema,
  tagNames: defaultSchema.tagNames?.filter(tag => !['input', 'form', 'button', 'select', 'textarea'].includes(tag)),
  attributes: {
    ...defaultSchema.attributes,
    code: [...(defaultSchema.attributes?.code || []), ['className', /^language-./, 'math-inline', 'math-display']],
  },
  protocols: { ...defaultSchema.protocols, href: ['http', 'https', 'mailto'], src: ['http', 'https'] },
  strip: [...(defaultSchema.strip || []), 'script', 'style', 'iframe', 'object', 'embed', 'form', 'svg', 'math'],
};

const markdownComponents: Components = {
  a({ node, href, children, ...props }) {
    const id = /^\/profile\/([1-9]\d*)\/?$/.exec(href || '')?.[1];
    if (id && node?.children.some(child => child.type === 'element' && child.tagName === 'img')) {
      // Saved user cards already contain a profile link, avatar and display name.
      const parts = Children.toArray(children);
      const image = parts.findIndex(child => isValidElement(child) && child.type === 'img');
      const label = parts.slice(image + 1);
      if (image >= 0 && label.length) {
        const name = label.length === 1 && typeof label[0] === 'string' ? label[0].trim() : label;
        return <a href={href} {...props}>{parts.slice(0, image + 1)} <RatedName userId={id} name={name} /></a>;
      }
    }
    return <a href={href} {...props}>{children}</a>;
  },
};

const MarkdownContent = ({ content = '', readingControls = false }: MarkdownContentProps) => {
  const [largePrint, setLargePrint] = useState(false);
  if (!content.trim()) {
    return <div className="bits-empty">暂无内容</div>;
  }

  const normalizedContent = normalizeMathBlocks(content);

  return (
    <article className={largePrint ? 'markdown-content large-print' : 'markdown-content'}>
      {readingControls && <button type="button" className="public-reading-size" aria-pressed={largePrint} onClick={() => setLargePrint(!largePrint)}>大字号阅读</button>}
      <ReactMarkdown 
        components={markdownComponents}
        remarkPlugins={[remarkGfm, remarkMath]} 
        rehypePlugins={[rehypeRaw, [rehypeSanitize, markdownSchema], [rehypeKatex, { trust: false }]]}
      >
        {normalizedContent}
      </ReactMarkdown>
    </article>
  );
};

export default MarkdownContent;
