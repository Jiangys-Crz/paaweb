'use client';

import { useEffect, useState } from 'react';

interface Badge {
  rating: number;
  ratedCount: number;
  role: string;
}

type Entry = { value?: Badge; expires: number };
const cache = new Map<number, Entry>();
const waiting = new Map<number, Set<(badge?: Badge) => void>>();
const queued = new Set<number>();
let scheduled = false;

function finish(id: number, value: Badge | undefined, lifetime: number) {
  cache.delete(id);
  cache.set(id, { value, expires: Date.now() + lifetime });
  if (cache.size > 2500) cache.delete(cache.keys().next().value!);
  waiting.get(id)?.forEach(listener => listener(value));
  waiting.delete(id);
}

async function fetchBatch(ids: number[]) {
  try {
    const response = await fetch('/api/rating/badges?ids=' + ids.join(','));
    if (!response.ok) throw new Error();
    const result = await response.json();
    if (result.code !== 200 || !Array.isArray(result.data)) throw new Error();
    const byId = new Map<number, Badge>();
    for (const row of result.data) byId.set(row.userId, row);
    ids.forEach(id => finish(id, byId.get(id), 60_000));
  } catch {
    ids.forEach(id => finish(id, undefined, 5_000));
  }
}

function flush() {
  scheduled = false;
  const ids = [...queued];
  queued.clear();
  for (let i = 0; i < ids.length; i += 100) void fetchBatch(ids.slice(i, i + 100));
}

export function useRatingBadge(userId?: number | string, enabled = true) {
  const id = Number(userId);
  const [current, setCurrent] = useState<{ id: number; badge?: Badge }>();
  useEffect(() => {
    if (!enabled || !Number.isSafeInteger(id) || id <= 0) return;
    const hit = cache.get(id);
    if (hit && hit.expires > Date.now()) {
      setCurrent({ id, badge: hit.value });
      return;
    }
    const listener = (badge?: Badge) => setCurrent({ id, badge });
    let listeners = waiting.get(id);
    if (!listeners) {
      listeners = new Set();
      waiting.set(id, listeners);
      queued.add(id);
      if (!scheduled) { scheduled = true; queueMicrotask(flush); }
    }
    listeners.add(listener);
    return () => { listeners.delete(listener); };
  }, [id, enabled]);
  return enabled && current?.id === id ? current.badge : undefined;
}
