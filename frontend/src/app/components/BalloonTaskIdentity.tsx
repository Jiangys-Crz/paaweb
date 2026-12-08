import type { BalloonTask } from '@/types/balloon';

const colors: readonly [number, string][] = [
  [0x000000, '黑色'], [0x808080, '灰色'], [0xc0c0c0, '银灰色'], [0xffffff, '白色'],
  [0xff0000, '红色'], [0x8b0000, '深红色'], [0xff6347, '橙红色'], [0xffa500, '橙色'],
  [0xffd700, '金色'], [0xffff00, '黄色'], [0xffc0cb, '粉色'], [0xff69b4, '亮粉色'],
  [0xff00ff, '品红色'], [0x800080, '紫色'], [0x8a2be2, '蓝紫色'], [0xee82ee, '淡紫色'],
  [0x0000ff, '蓝色'], [0x000080, '藏蓝色'], [0x4169e1, '宝蓝色'], [0x87ceeb, '天蓝色'],
  [0x00ffff, '青色'], [0x008080, '青绿色'], [0x008000, '绿色'], [0x00ff00, '亮绿色'],
  [0x808000, '橄榄色'], [0x8b4513, '棕色'], [0xd2b48c, '浅棕色'],
];

function balloonColorName(hex: string) {
  const rgb = Number.parseInt(hex.slice(1), 16);
  const red = rgb >> 16;
  const green = (rgb >> 8) & 255;
  const blue = rgb & 255;
  let nearest = '';
  let shortest = Infinity;
  for (const [reference, name] of colors) {
    if (rgb === reference) return name;
    const distance = 2 * (red - (reference >> 16)) ** 2
      + 4 * (green - ((reference >> 8) & 255)) ** 2
      + 3 * (blue - (reference & 255)) ** 2;
    if (distance < shortest) {
      shortest = distance;
      nearest = name;
    }
  }
  return `近${nearest}`;
}

export default function BalloonTaskIdentity({ task }: { task: BalloonTask }) {
  const name = task.recipientName?.trim();
  const participant = task.participant?.trim();
  const color = task.color?.trim();
  const validColor = color && /^#[0-9a-f]{6}$/i.test(color);
  return <>
    <strong className="balloon-task-problem">题目 {task.problemId}</strong>
    <dl className="balloon-task-details">
      <div><dt>座位号</dt><dd>{task.seatNumber?.trim() || '未提供'}</dd></div>
      <div><dt>收件人姓名</dt><dd>{name || '未提供'}</dd></div>
      {participant && participant !== name && <div><dt>参赛名称</dt><dd>{participant}</dd></div>}
      <div><dt>气球颜色</dt><dd className="balloon-task-color">
        {validColor ? <>
          <span className="balloon-swatch" style={{ backgroundColor: color }} aria-hidden="true" />
          {balloonColorName(color)} <code>{color.toUpperCase()}</code>
        </> : color ? '色值无效' : '未设置'}
      </dd></div>
    </dl>
  </>;
}
