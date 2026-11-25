'use client';

import NextImage from 'next/image';
import { useEffect, useRef } from 'react';
import { SITE_VERSION } from '@/app/utils/siteVersion';

export default function ResolverSplash({ title, subtitle, pending, cover, compact }: { title: string; subtitle?: string; pending: number; cover?: string; compact: boolean }) {
  const ref = useRef<HTMLCanvasElement>(null);
  useEffect(() => {
    const canvas = ref.current;
    const splash = canvas?.parentElement;
    if (!canvas || !splash) return;
    let active = true;
    const identity = new Image();
    const draw = () => {
      if (!active) return;
      const width = canvas.clientWidth, canvasHeight = canvas.clientHeight;
      const height = splash.clientHeight;
      if (!width || !canvasHeight || !height) return;
      const ratio = window.devicePixelRatio || 1;
      canvas.width = Math.round(width * ratio); canvas.height = Math.round(canvasHeight * ratio);
      const context = canvas.getContext('2d');
      if (!context) return;
      context.scale(ratio, ratio);
      context.fillStyle = '#000'; context.fillRect(0, 0, width, canvasHeight);
      context.fillStyle = '#fff';
      const margin = Math.floor(height / 20), unit = height * 72 / 96 / 10;
      const font = (size: number, bold: boolean) => { context.font = `${bold ? 700 : 400} ${size}px ResolverReference,ResolverFont,sans-serif`; };
      const centered = (text: string, y: number) => context.fillText(text, (width - context.measureText(text).width) / 2, y);
      // Measure each title from its preferred size, so resizing never compounds a previous scale.
      const fitFont = (text: string, preferred: number) => {
        font(preferred, true);
        const size = preferred * Math.min(1, (width - margin * 2) / Math.max(1, context.measureText(text).width));
        font(size, true);
        return size;
      };
      let top = 0;
      if (!compact) {
        const titleSize = fitFont(title, unit * 1.25);
        let y = margin;
        centered(title, y + titleSize * .93);
        y += titleSize * 1.16;
        if (subtitle?.trim()) {
          y += height * .012;
          const subtitleSize = fitFont(subtitle.trim(), unit * .48);
          centered(subtitle.trim(), y + subtitleSize * .93);
          y += subtitleSize * 1.16;
        }
        font(unit * .225, true);
        const pendingText = `${pending} pending submissions`;
        const baseline = y + height * .012 + unit * .225 * 1.16;
        centered(pendingText, baseline);
        top = baseline + (context.measureText(pendingText).actualBoundingBoxDescent ?? unit * .225 * .25);
      }
      const imageGap = Math.max(height / 50, unit * .15);
      const imageTop = top + imageGap;
      const availableHeight = Math.max(0, canvasHeight - imageGap - imageTop);
      if (identity.complete && identity.naturalWidth) {
        const scale = Math.min(width * .8 / identity.naturalWidth, height * .5 / identity.naturalHeight, availableHeight / identity.naturalHeight);
        const imageWidth = identity.naturalWidth * scale, imageHeight = identity.naturalHeight * scale;
        if (scale > 0) {
          context.save();
          context.beginPath(); context.rect(0, imageTop, width, availableHeight); context.clip();
          context.drawImage(identity, (width - imageWidth) / 2, imageTop + (availableHeight - imageHeight) / 2, imageWidth, imageHeight);
          context.restore();
        }
      }
    };
    identity.onload = draw;
    // Resolver reads contest/logo for this image slot, then falls back to images/id.png.
    let fallback = !cover;
    identity.onerror = () => {
      if (!fallback) { fallback = true; identity.src = '/resolver/id.png'; }
      else draw();
    };
    identity.src = cover || '/resolver/id.png';
    const observer = new ResizeObserver(draw); observer.observe(canvas); draw();
    void document.fonts.ready.then(draw);
    return () => { active = false; observer.disconnect(); identity.onload = null; identity.onerror = null; };
  }, [title, subtitle, pending, cover, compact]);

  return (
    <div className="resolver-splash">
      {compact && <header className="resolver-mobile-contest">
        <h1>{title}</h1>
        {subtitle && <strong>{subtitle}</strong>}
        <p>{pending} 次提交待揭晓</p>
      </header>}
      <canvas ref={ref} role="img" aria-label={compact ? '赛事封面' : `${title}${subtitle ? ` - ${subtitle}` : ''}, ${pending} pending submissions`} />
      <footer className="resolver-splash-footer">
        <span className="resolver-splash-title">XCPC Resolver</span>
        <div className="resolver-splash-credits">
          <div className="resolver-splash-credit">
            <strong>平台维护</strong>
            <span>PAA 竞赛管理平台</span>
          </div>
          <NextImage src="/paa-mark.svg" alt="PAA 竞赛管理平台标志" width={512} height={512} loading="eager" unoptimized />
          <div className="resolver-splash-credit">
            <strong>官网版本</strong>
            <span>v{SITE_VERSION}<br />ICPC Tools Resolver</span>
          </div>
        </div>
      </footer>
    </div>
  );
}
