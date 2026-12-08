import { TrophyOutlined } from '@ant-design/icons';
import { Empty } from 'antd';
import styles from './profile-honors.module.css';

export interface ProfileHonor {
  id: string;
  name: string;
  source?: 'official' | 'verified';
  levelType?: string;
  levelName?: string;
  rankType?: string;
  awardName?: string;
  awardDate?: string;
}

function awardTone(award: string) {
  if (/特等奖|一等奖|金奖|金牌|冠军|^第?一名$|gold|first prize/i.test(award)) return styles.gold;
  if (/二等奖|银奖|银牌|亚军|^第?二名$|silver|second prize/i.test(award)) return styles.silver;
  if (/三等奖|铜奖|铜牌|季军|^第?三名$|bronze|third prize/i.test(award)) return styles.bronze;
  if (/优秀|优胜|荣誉|honorable|merit/i.test(award)) return styles.merit;
  return '';
}

export default function ProfileHonorWall({ honors }: { honors: ProfileHonor[] }) {
  if (!honors.length) return <Empty description="暂无荣誉记录" />;
  return (
    <ul className={styles.wall} aria-label="个人荣誉">
      {honors.map(honor => {
        const award = honor.awardName || honor.rankType;
        const official = honor.source ? honor.source === 'official' : String(honor.id).startsWith('G-');
        return (
          <li key={honor.id} className={`${styles.card} ${awardTone(award || honor.levelName || '')}`}>
            <div className={styles.header}>
              <span className={styles.icon}><TrophyOutlined aria-hidden="true" /></span>
              <span className={styles.source}>{official ? '官网颁发' : '已认证奖项'}</span>
              {honor.levelType && <span className={styles.scope}>{honor.levelType}</span>}
            </div>
            <div className={styles.description}>
              <h3>{honor.name}</h3>
              {honor.levelName && <p>{honor.levelName}</p>}
            </div>
            <div className={styles.footer}>
              {award && <strong>{award}</strong>}
              {honor.awardDate && <time dateTime={honor.awardDate}>{honor.awardDate}</time>}
            </div>
          </li>
        );
      })}
    </ul>
  );
}
