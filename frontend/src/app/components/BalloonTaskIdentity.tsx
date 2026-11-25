import type { BalloonTask } from '@/types/balloon';

export default function BalloonTaskIdentity({ task }: { task: BalloonTask }) {
  return <>
    <div className="balloon-task-heading">
      <strong>题目 {task.problemId}</strong>
      <span className="balloon-task-color">
        <span className="balloon-swatch" style={{ backgroundColor: task.color ?? '#94a3b8' }} aria-hidden="true" />
        {task.color ?? '颜色未设置'}
      </span>
    </div>
    <div className="balloon-task-person">
      <span>{task.participant}</span>
      <strong>{task.seatNumber ? `座位 ${task.seatNumber}` : '未分配座位'}</strong>
    </div>
  </>;
}
