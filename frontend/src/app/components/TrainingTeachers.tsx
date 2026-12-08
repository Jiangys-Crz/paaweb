import { Fragment, type ReactNode } from 'react';
import RatedName from './RatedName';

export interface TrainingTeacher {
  teacherId: number;
  teacherName: string;
}

export default function TrainingTeachers({ teachers, fallback }: { teachers?: TrainingTeacher[]; fallback?: ReactNode }) {
  if (!teachers?.length) return <>{fallback}</>;
  return <>{teachers.map((teacher, index) => <Fragment key={teacher.teacherId}>
    {index > 0 && '、'}<RatedName userId={teacher.teacherId} name={teacher.teacherName} />
  </Fragment>)}</>;
}
