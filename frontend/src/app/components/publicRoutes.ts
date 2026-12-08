export function usesPublicNavigation(path: string) {
  return !/^\/(?:admin|board)(?:\/|$)/.test(path) && !/^\/contest\/board\/[^/]+/.test(path);
}

const sections: Record<string, string> = {
  intro: '协会简介', member: '协会成员', honor: '协会荣誉', notice: '通知公告', news: '协会新闻',
  publicity: '公示', training: '日常培训', certificate: '证书中心', tracker: 'CP Tracker',
  rank: '积分排名', search: '全站搜索', login: '登录', register: '注册账号', activation: '账号激活',
  profile: '个人主页', busy: '服务状态', error: '服务状态',
};
const contests: Record<string, string> = { intro: '比赛介绍', rule: '比赛规则', signup: '比赛报名', board: '比赛榜单' };

export function publicScreen(path: string) {
  const parts = path.split('/').filter(Boolean);
  const section = parts[0] || '';
  const base = '/' + section;
  let title = sections[section] || '协会官网';
  let parent = '/';
  if (section === 'contest') {
    title = contests[parts[1]] || '赛事';
    parent = parts.length > 2 ? parts.slice(0, -1).map(p => '/' + p).join('') : '/';
    if (parts.at(-1) === 'list') title = '报名名单';
  } else if (section === 'profile' && parts[2] === 'edit') {
    title = '编辑个人资料';
    parent = '/profile/' + parts[1];
  } else if (parts[1] && section !== 'profile' && section !== 'error') {
    parent = base;
    if (section === 'certificate') title = '证书核验';
  }
  return { section, title, parent };
}
