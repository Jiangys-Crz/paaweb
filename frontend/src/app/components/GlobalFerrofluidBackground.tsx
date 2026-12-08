"use client";

import { useSyncExternalStore } from 'react';
import { usePathname } from 'next/navigation';
import Ferrofluid from './Ferrofluid';
import './site-motion.css';

const palette = ['#7ddcff', '#a7f3e5', '#c9d5ff', '#ffffff'];
const narrow = '(max-width: 767px)';
const reduced = '(prefers-reduced-motion: reduce)';
function subscribe(notify: () => void) {
  const media = [window.matchMedia(narrow), window.matchMedia(reduced)];
  media.forEach(query => query.addEventListener('change', notify));
  return () => media.forEach(query => query.removeEventListener('change', notify));
}
function displayMode() {
  return (window.matchMedia(narrow).matches ? 1 : 0) | (window.matchMedia(reduced).matches ? 2 : 0);
}

export default function GlobalFerrofluidBackground() {
  const path = usePathname();
  const mode = useSyncExternalStore(subscribe, displayMode, () => 0);
  const phone = Boolean(mode & 1);
  const reduceMotion = Boolean(mode & 2);
  // Standings and the resolver share their original renderer and background.
  const board = /^\/contest\/board\/[^/]+/.test(path) || /^\/board(?:\/|$)/.test(path) && !/^\/board\/[^/]+\/balloons\/?$/.test(path);
  const originalHome = path === '/' && !phone;
  const site = !board && !originalHome;
  const className = ['global-ferrofluid-background', originalHome && 'global-ferrofluid-background-home', site && 'global-ferrofluid-background-site'].filter(Boolean).join(' ');
  return (
    <div className={className} aria-hidden="true">
      {(!site || !reduceMotion) && <Ferrofluid
        colors={palette}
        speed={0.28}
        scale={1.85}
        turbulence={0.72}
        fluidity={0.18}
        rimWidth={0.16}
        sharpness={2.15}
        shimmer={0.95}
        glow={1.25}
        flowDirection="down"
        opacity={0.44}
        mouseInteraction={!site || !phone}
        mouseStrength={0.45}
        mouseRadius={0.4}
        mouseDampening={0.22}
        mixBlendMode="multiply"
        dpr={site ? (phone ? 0.75 : 1) : undefined}
        maxFps={site ? (phone ? 20 : 30) : undefined}
      />}
    </div>
  );
}
