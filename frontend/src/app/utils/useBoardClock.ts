'use client';

import { useEffect, useState } from 'react';

export interface BoardClockSample {
  epochMs: number;
  monotonicMs: number;
}

/** Calibrate from the contest server. Between samples only elapsed time comes from the browser. */
export function useBoardClockSample(enabled = true): BoardClockSample | null {
  const [sample, setSample] = useState<BoardClockSample | null>(null);

  useEffect(() => {
    if (!enabled) return;
    let stopped = false;
    let request: AbortController | undefined;
    let nextSync: number | undefined;
    const synchronize = async () => {
      if (stopped || document.hidden || request) return;
      window.clearTimeout(nextSync);
      const controller = new AbortController();
      request = controller;
      const timeout = window.setTimeout(() => controller.abort(), 5000);
      let retryAfter = 10_000;
      try {
        const sent = performance.now();
        const response = await fetch('/api/leaderboard/time', { cache: 'no-store', signal: controller.signal });
        if (!response.ok) return;
        const { code, data } = await response.json();
        const received = performance.now();
        if (stopped || controller.signal.aborted || code !== 200 || !Number.isSafeInteger(data) || data <= 0) return;
        const epochMs = Math.round(data + (received - sent) / 2);
        setSample({ epochMs, monotonicMs: received });
        retryAfter = 300_000;
      } catch {
        // Retain the previous sample on a transient network failure.
      } finally {
        window.clearTimeout(timeout);
        request = undefined;
        if (!stopped) nextSync = window.setTimeout(synchronize, retryAfter);
      }
    };
    void synchronize();
    document.addEventListener('visibilitychange', synchronize);
    window.addEventListener('pageshow', synchronize);
    window.addEventListener('online', synchronize);
    return () => {
      stopped = true;
      window.clearTimeout(nextSync);
      request?.abort();
      document.removeEventListener('visibilitychange', synchronize);
      window.removeEventListener('pageshow', synchronize);
      window.removeEventListener('online', synchronize);
    };
  }, [enabled]);

  return enabled ? sample : null;
}

export function readBoardClock(sample: BoardClockSample): number {
  return Math.floor(sample.epochMs + performance.now() - sample.monotonicMs);
}

// Archived boards only need a new reading when they resynchronize or their schedule changes.
export function useBoardClockReading(sample: BoardClockSample | null, tickUntil = Infinity): number | null {
  const [reading, setReading] = useState<{ sample: BoardClockSample; now: number } | null>(null);
  const now = sample && (reading?.sample === sample ? reading.now : sample.epochMs);
  const ticking = now !== null && now < tickUntil;
  useEffect(() => {
    if (!ticking || !sample) return;
    let timer: number;
    const schedule = () => {
      timer = window.setTimeout(() => {
        const current = readBoardClock(sample);
        if (!document.hidden) setReading({ sample, now: current });
        schedule();
      }, 1000 - readBoardClock(sample) % 1000);
    };
    schedule();
    return () => window.clearTimeout(timer);
  }, [sample, ticking]);
  return now;
}

export function useBoardClock(enabled = true): number | null {
  return useBoardClockReading(useBoardClockSample(enabled));
}
