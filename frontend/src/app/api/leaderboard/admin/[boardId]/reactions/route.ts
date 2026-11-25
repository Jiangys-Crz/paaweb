export async function POST(request: Request, { params }: { params: Promise<{ boardId: string }> }) {
  const { boardId } = await params;
  if (!/^[1-9]\d{0,18}$/.test(boardId) || !request.body) {
    return Response.json({ code: 400, msg: '请选择有效外榜和 ZIP 文件' }, { status: 400 });
  }

  const headers = new Headers();
  for (const name of ['content-type', 'content-length', 'cookie', 'origin', 'sec-fetch-site']) {
    const value = request.headers.get(name);
    if (value !== null) headers.set(name, value);
  }
  const options: RequestInit & { duplex: 'half' } = {
    method: 'POST', headers, body: request.body, duplex: 'half', signal: request.signal, redirect: 'manual',
  };
  try {
    const backend = process.env.API_URL || 'http://localhost:8080';
    const response = await fetch(`${backend}/leaderboard/admin/${boardId}/reactions`, options);
    return new Response(response.body, {
      status: response.status,
      headers: { 'Content-Type': response.headers.get('Content-Type') ?? 'application/json', 'Cache-Control': 'no-store' },
    });
  } catch {
    return Response.json({ code: 502, msg: '暂时无法连接 Reaction 导入服务' }, { status: 502 });
  }
}
