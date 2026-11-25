export async function balloonRequest<T>(path: string, options?: RequestInit): Promise<T> {
  const response = await fetch(path, { cache: 'no-store', ...options });
  const payload = await response.json().catch(() => null);
  if (!response.ok || payload?.code !== 200) {
    const message = payload?.msg || (response.status === 401 ? '请重新登录后再试' : '操作失败，请重试');
    throw new Error(message);
  }
  return payload.data as T;
}

export function balloonJson(body: unknown, method = 'POST'): RequestInit {
  return { method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) };
}
