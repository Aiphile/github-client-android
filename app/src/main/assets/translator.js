/*!
 * GitHub 客户端内置中文化引擎（原创实现，MIT）
 * - 纯函数 translateText 可在 Node 中单测；浏览器中 install 后提供 window.__ghTranslate
 * - 只翻译 GitHub 界面标签/控件/相对时间，跳过代码、输入框、README/Issue 正文等文档内容
 * - 通过 MutationObserver 跟随 GitHub 的 React 局部刷新；关闭时精确还原所有原文
 */
(function (root, factory) {
  const lib = factory();
  if (typeof module === 'object' && module && module.exports) module.exports = lib;
  root.__ghTranslateLib = lib;
  if (typeof document === 'undefined' || typeof window === 'undefined' || window.__ghTranslate) return;

  const DICT = lib.DICT;
  const textOriginals = new WeakMap();
  const textLast = new WeakMap();
  const attrOriginals = new WeakMap();
  const trackedText = new Set();
  const trackedAttrs = new Set();
  let scannedShadows = new WeakSet();
  let observer = null;
  let enabled = false;
  let scanTimer = null;
  let applying = false;
  let stats = { translated: 0, scanned: 0, dictionary: Object.keys(DICT).length };

  const SKIP_TAGS = new Set(['SCRIPT', 'STYLE', 'NOSCRIPT', 'TEXTAREA', 'CODE', 'PRE', 'KBD', 'SAMP', 'SVG', 'MATH', 'OPTION']);
  const SKIP_SELECTOR = 'code, pre, kbd, samp, svg, math, textarea, [contenteditable="true"], [translate="no"], .markdown-body, .blob-code, .highlight, .react-code-text, .js-file-line, .CodeMirror, .cm-editor, .monaco-editor';
  const ATTRS = ['placeholder', 'aria-label', 'title'];
  const ATTR_SKIP_SELECTOR = 'code, pre, [contenteditable="true"], .markdown-body';

  function shouldSkipElement(el) {
    if (!el || el.nodeType !== 1) return false;
    if (SKIP_TAGS.has(el.tagName)) return true;
    try { return !!(el.closest && el.closest(SKIP_SELECTOR)); } catch (_) { return false; }
  }

  function inSkippedContext(node) {
    let p = node.parentElement;
    let depth = 0;
    while (p && depth++ < 12) {
      if (shouldSkipElement(p)) return true;
      p = p.parentElement;
    }
    // Shadow DOM 内：继续检查宿主元素是否位于被跳过的区域
    try {
      const root = node.getRootNode && node.getRootNode();
      if (root && root.host) {
        if (shouldSkipElement(root.host)) return true;
        return inSkippedContext(root.host);
      }
    } catch (_) {}
    return false;
  }

  function applyTextNode(node) {
    stats.scanned++;
    if (!node || !node.nodeValue || !node.nodeValue.trim()) return;
    if (inSkippedContext(node)) return;
    const raw = node.nodeValue;
    if (textLast.get(node) === raw) return; // 我们自己的写入
    const out = lib.translateText(raw);
    if (out === raw) return;
    if (!textOriginals.has(node)) { textOriginals.set(node, raw); trackedText.add(node); }
    applying = true;
    try { node.nodeValue = out; } finally { applying = false; }
    textLast.set(node, out);
    stats.translated++;
  }

  function applyAttr(el, attr) {
    if (!(el instanceof Element) || !el.hasAttribute(attr)) return;
    try { if (el.closest(ATTR_SKIP_SELECTOR)) return; } catch (_) {}
    const raw = el.getAttribute(attr);
    if (!raw || !raw.trim()) return;
    let rec = attrOriginals.get(el);
    const prevLast = rec && rec._last ? rec._last[attr] : undefined;
    if (prevLast === raw) return;
    const out = lib.translateText(raw);
    if (out === raw) return;
    if (!rec) { rec = { _last: {}, orig: {} }; attrOriginals.set(el, rec); trackedAttrs.add(el); }
    if (!(attr in rec.orig)) rec.orig[attr] = raw;
    rec._last[attr] = out;
    el.setAttribute(attr, out);
    stats.translated++;
  }

  function applyTree(rootNode) {
    if (!rootNode) return;
    if (rootNode.nodeType === 3) { applyTextNode(rootNode); return; }
    if (rootNode.nodeType !== 1 && rootNode.nodeType !== 9 && rootNode.nodeType !== 11) return;
    const scope = (rootNode.nodeType === 9 || rootNode.nodeType === 11) ? rootNode : rootNode;
    if (!scope) return;
    const elems = scope.nodeType === 1 ? [scope, ...scope.querySelectorAll('*')] : Array.from(scope.querySelectorAll('*'));
    for (const el of elems) {
      if (shouldSkipElement(el)) continue;
      for (const attr of ATTRS) applyAttr(el, attr);
      if (el.tagName === 'INPUT' && (el.type === 'submit' || el.type === 'button')) applyAttr(el, 'value');
      if (el.shadowRoot && !scannedShadows.has(el.shadowRoot)) {
        scannedShadows.add(el.shadowRoot);
        applyTree(el.shadowRoot);
        if (observer) {
          try {
            observer.observe(el.shadowRoot, {
              childList: true, subtree: true, characterData: true, attributes: true,
              attributeFilter: ['placeholder', 'aria-label', 'title', 'value'],
            });
          } catch (_) {}
        }
      }
    }
    const walker = document.createTreeWalker(scope, NodeFilter.SHOW_TEXT, {
      acceptNode(n) { return inSkippedContext(n) ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT; },
    });
    let n;
    while ((n = walker.nextNode())) applyTextNode(n);
  }

  function scheduleScan() {
    if (!enabled || scanTimer) return;
    scanTimer = setTimeout(() => { scanTimer = null; if (enabled) applyTree(document.body); }, 50);
  }

  function onMutations(muts) {
    if (!enabled) return;
    for (const m of muts) {
      if (m.type === 'childList') {
        for (const n of m.addedNodes) {
          if (n.nodeType === 3) applyTextNode(n);
          else if (n.nodeType === 1) applyTree(n);
        }
      } else if (m.type === 'characterData') {
        applyTextNode(m.target);
      } else if (m.type === 'attributes' && ATTRS.includes(m.attributeName)) {
        applyAttr(m.target, m.attributeName);
      }
    }
  }

  function enable() {
    if (!document.body) return { ok: false, error: 'NO_BODY' };
    enabled = true;
    if (!observer) {
      observer = new MutationObserver(onMutations);
      observer.observe(document.documentElement, {
        childList: true, subtree: true, characterData: true, attributes: true,
        attributeFilter: ['placeholder', 'aria-label', 'title', 'value'],
      });
    }
    document.documentElement.setAttribute('data-gh-translated', 'on');
    stats = { translated: 0, scanned: 0, dictionary: Object.keys(DICT).length };
    applyTree(document.body);
    return { ok: true, ...stats };
  }

  function disable() {
    enabled = false;
    if (scanTimer) { clearTimeout(scanTimer); scanTimer = null; }
    if (observer) { observer.disconnect(); observer = null; }
    for (const node of trackedText) {
      if (textOriginals.has(node)) {
        try { node.nodeValue = textOriginals.get(node); } catch (_) {}
        textLast.delete(node);
      }
    }
    trackedText.clear();
    for (const el of trackedAttrs) {
      const rec = attrOriginals.get(el);
      if (rec && rec.orig) {
        for (const k of Object.keys(rec.orig)) { try { el.setAttribute(k, rec.orig[k]); } catch (_) {} }
      }
    }
    trackedAttrs.clear();
    scannedShadows = new WeakSet();
    document.documentElement.setAttribute('data-gh-translated', 'off');
    return { ok: true, enabled: false };
  }

  window.__ghTranslate = {
    enable, disable,
    toggle(on) { return on === false ? disable() : (on === true ? enable() : (enabled ? disable() : enable())); },
    isEnabled() { return enabled; },
    translateString(s) { return lib.translateText(String(s)); },
    stats() { return { ...stats, enabled }; },
  };
})(typeof window !== 'undefined' ? window : globalThis, function () {
  // 精简但覆盖常用的 GitHub 界面词表（原创翻译，遵循常见中文 GitHub 术语）
  const DICT = {
    // 顶部导航 / 账号菜单
    'Dashboard': '仪表板', 'Pull requests': '拉取请求', 'Issues': '议题', 'Codespaces': '云端开发环境',
    'Marketplace': '应用市场', 'Explore': '探索', 'Settings': '设置', 'Your profile': '个人主页',
    'Your repositories': '你的仓库', 'Your enterprises': '你的企业', 'Your sponsors': '你的赞助',
    'Your stars': '你的星标', 'Your gists': '你的代码片段', 'Your projects': '你的项目',
    'Your organizations': '你的组织', 'Sign out': '退出登录', 'New repository': '新建仓库',
    'New gist': '新建代码片段', 'New organization': '新建组织', 'New project': '新建项目',
    'Sign in': '登录', 'Sign up': '注册', 'Sign in to GitHub': '登录到 GitHub',
    'Username or email address': '用户名或邮箱地址', 'Password': '密码', 'Forgot password?': '忘记密码？',
    'Create an account': '创建账号', 'Already have an account?': '已有账号？',
    // 首页 / 动态
    'Home': '首页', 'Feed': '动态', 'Trending': '趋势', 'Repositories': '仓库', 'Developers': '开发者',
    'Topics': '主题', 'Collections': '合集', 'Events': '活动', 'GitHub Sponsors': 'GitHub 赞助',
    'Set status': '设置状态', 'All feeds': '全部动态', 'Following': '关注中', 'For you': '为你推荐',
    'Latest changes': '最新变更', 'Explore repositories': '探索仓库', 'Explore more': '探索更多',
    'Repositories you contribute to': '你参与贡献的仓库', 'Popular repositories': '热门仓库',
    'Recent activity': '最近动态', 'Start writing code': '开始编写代码', 'Top repositories': '热门仓库',
    // 仓库页签与操作
    'Code': '代码', 'Discussions': '讨论', 'Actions': '操作', 'Projects': '项目', 'Wiki': '维基',
    'Security': '安全', 'Insights': '洞察', 'Releases': '发行版', 'Packages': '软件包',
    'Deployments': '部署', 'Environments': '环境', 'Pages': '页面', 'Activity': '动态',
    'Custom properties': '自定义属性', 'Branches': '分支', 'Tags': '标签', 'Contributors': '贡献者',
    'Languages': '编程语言', 'Stargazers': '星标用户', 'Watchers': '关注者', 'Forks': '复刻',
    'Fork': '复刻', 'Star': '星标', 'Starred': '已星标', 'Unstar': '取消星标', 'Watch': '关注',
    'Unwatch': '取消关注', 'Sponsor': '赞助', 'Follow': '关注', 'Unfollow': '取消关注',
    'Public': '公开', 'Private': '私有', 'Internal': '内部', 'Template': '模板',
    'Public template': '公开模板', 'Private template': '私有模板', 'Archived': '已归档',
    'This repository has been archived by the owner.': '该仓库已被所有者归档。',
    'This repository has been archived by the owner on': '该仓库已被所有者归档于',
    'It is now read-only.': '现在为只读状态。',
    'Notifications': '通知', 'Forked from': '复刻自', 'Edit Pinned repositories': '编辑置顶仓库',
    'Customize pins': '自定义置顶', 'Pin': '置顶', 'Unpin': '取消置顶',
    // 仓库文件区
    'Go to file': '转到文件', 'Add file': '添加文件', 'Find file': '查找文件', 'Clone': '克隆',
    'Open in desktop': '在桌面端打开', 'Download ZIP': '下载 ZIP', 'Download': '下载',
    'Copy': '复制', 'Copied!': '已复制！', 'Copy raw file': '复制原始文件', 'Raw': '原始内容',
    'Blame': '追溯', 'History': '历史', 'Preview': '预览', 'Edit': '编辑', 'Edit this file': '编辑此文件',
    'Delete': '删除', 'Delete file': '删除文件', 'Create new file': '新建文件', 'Upload files': '上传文件',
    'Commit changes': '提交更改', 'Commit message': '提交信息', 'Commit': '提交',
    'Create commit': '创建提交', 'Cancel': '取消', 'Save': '保存', 'Save changes': '保存更改',
    'Name': '名称', 'Last commit message': '最近提交信息', 'Last commit date': '最近提交日期',
    'Latest commit': '最新提交', 'commits': '次提交', 'commit': '提交', 'files': '个文件',
    'Search this repository': '搜索此仓库', 'Search or jump to...': '搜索或跳转到…',
    'No results matched': '没有匹配结果', 'Loading…': '加载中…', 'Loading...': '加载中…',
    // 议题 / PR
    'New issue': '新建议题', 'New pull request': '新建拉取请求', 'Open': '开启', 'Closed': '已关闭',
    'Merged': '已合并', 'Draft': '草稿', 'Open issue': '开启的议题', 'Closed issue': '已关闭的议题',
    'Labels': '标签', 'Milestones': '里程碑', 'Milestone': '里程碑', 'Assignees': '负责人',
    'Reviewers': '审查者', 'Projects': '项目', 'Sort': '排序', 'Filters': '筛选',
    'Author': '作者', 'Assignees': '负责人', 'Newest': '最新', 'Oldest': '最早',
    'Most commented': '评论最多', 'Least commented': '评论最少', 'Recently updated': '最近更新',
    'Least recently updated': '最久未更新', 'Clear current search query, filters, and sorts': '清除搜索词、筛选与排序',
    'Comment': '评论', 'Reply': '回复', 'Resolve conversation': '解决对话', 'Subscribe': '订阅',
    'Unsubscribe': '取消订阅', 'Write': '编写', 'No description provided.': '未填写描述。',
    'Nothing to preview': '无可预览内容', 'Leave a comment': '发表评论', 'Close issue': '关闭议题',
    'Reopen issue': '重新开启议题', 'Close with comment': '评论并关闭', 'Close pull request': '关闭拉取请求',
    'Merge pull request': '合并拉取请求', 'Create a merge commit': '创建合并提交',
    'Squash and merge': '压缩合并', 'Rebase and merge': '变基合并', 'Conversation': '对话',
    'Commits': '提交记录', 'Checks': '检查', 'Files changed': '更改的文件', 'Files': '文件',
    'Review changes': '审查更改', 'Approve': '批准', 'Request changes': '请求更改',
    'Submit review': '提交审查', 'Draft pull request': '草稿拉取请求',
    // 资料页 / 设置 / 通用
    'Overview': '概览', 'Profile': '个人资料', 'Followers': '关注者', 'Following': '正在关注',
    'Achievements': '成就', 'Organizations': '组织', 'Highlights': '亮点', 'Popular repositories': '热门仓库',
    'Report abuse': '举报滥用', 'Block or Report': '屏蔽或举报', 'Account settings': '账号设置',
    'Preferences': '偏好设置', 'Appearance': '外观', 'Accessibility': '无障碍', 'Language': '语言',
    'Emails': '邮箱', 'Password and authentication': '密码与认证', 'Sessions': '会话',
    'Developer settings': '开发者设置', 'Personal access tokens': '个人访问令牌', 'Repositories': '仓库',
    'Search': '搜索', 'Search GitHub': '搜索 GitHub', 'More': '更多', 'Show more': '显示更多',
    'Show less': '收起', 'Next': '下一页', 'Previous': '上一页', 'Back': '返回', 'Done': '完成',
    'Refresh': '刷新', 'Try again': '重试', 'Retry': '重试', 'Learn more': '了解更多',
    'Read more': '阅读更多', 'View all': '查看全部', 'Close': '关闭', 'Open menu': '打开菜单',
    'Go back': '返回', 'Go forward': '前进', 'Reload': '重新加载', 'Homepage': '首页',
    'Terms': '条款', 'Privacy': '隐私', 'Status': '状态', 'Docs': '文档', 'Contact': '联系我们',
    'Support': '支持', 'Pricing': '定价', 'Product': '产品', 'Solutions': '解决方案',
    'Resources': '资源', 'Open Source': '开源', 'Enterprise': '企业版', 'Customer stories': '客户案例',
    'Manage cookies': '管理 Cookie', 'Do not share my personal information': '不要分享我的个人信息',
    'GitHub is where people build software.': 'GitHub 是人们构建软件的地方。',
    'Sign up to GitHub': '注册 GitHub', 'Get started': '开始使用', 'Start free': '免费开始',
    'Subscribe to our newsletter': '订阅我们的邮件通讯', 'Your email address': '你的邮箱地址',
    'Subscribe': '订阅', 'Give feedback': '提供反馈', 'Contact GitHub Support': '联系 GitHub 支持',
    // Releases / packages / actions
    'Latest': '最新', 'Assets': '资源文件', 'Source code (zip)': '源代码（zip）',
    'Source code (tar.gz)': '源代码（tar.gz）', 'Release notes': '发行说明', 'Tags': '标签',
    'Workflows': '工作流', 'Runners': '运行器', 'Billing & plans': '账单与套餐',
    'Usage': '用量', 'Storage': '存储', 'Transfer': '传输', 'Minutes': '分钟',
    // 搜索页
    'Filter by': '筛选条件', 'Advanced search': '高级搜索', 'Sort by': '排序方式',
    'Best match': '最佳匹配', 'Most stars': '星标最多', 'Most forks': '复刻最多',
    'Repositories': '仓库', 'Users': '用户', 'Topics': '主题', 'Issues': '议题',
    'Pull requests': '拉取请求', 'Discussions': '讨论', 'Languages': '语言', 'Licenses': '许可证',
    'Search results': '搜索结果', 'results': '条结果', 'result': '条结果',
    // 常见按钮/表单
    'Sign out': '退出登录', 'Submit': '提交', 'Update': '更新', 'Remove': '移除', 'Add': '添加',
    'Create': '创建', 'Create repository': '创建仓库', 'Repository name': '仓库名称',
    'Description': '描述', 'Visibility': '可见性', 'Initialize this repository with': '初始化此仓库',
    'Add a README file': '添加 README 文件', 'Add .gitignore': '添加 .gitignore',
    'Choose a license': '选择许可证', 'Create a new repository': '创建新仓库',
    'Import a repository': '导入仓库', 'New': '新建', 'View': '查看', 'Open in new tab': '在新标签页打开',
    'Copy link': '复制链接', 'Permissions': '权限', 'Collaborators': '协作者', 'Teams': '团队',
    'Webhooks': 'Webhook', 'Integrations': '集成', 'Applications': '应用', 'Installed apps': '已安装应用',
    'Scheduled reminders': '定时提醒', 'Security log': '安全日志', 'Organization settings': '组织设置',
    'Billing and plans': '账单与套餐', 'Post': '发布', 'Comment on this issue': '评论此议题',
    // 仓库页 / 首页 / 相对时间补充
    'Security and quality': '安全与质量', 'About': '关于', 'Readme': '自述文件', 'Readme file': '自述文件',
    'MIT license': 'MIT 许可证', 'Security policy': '安全策略', 'Report repository': '举报仓库',
    'stars': '星标', 'star': '星标', 'watching': '关注', 'forks': '复刻',
    'yesterday': '昨天', 'today': '今天', 'tomorrow': '明天', 'last week': '上周', 'last month': '上个月',
    'last year': '去年', 'this week': '本周', 'this month': '本月', 'this year': '今年', 'just now': '刚刚',
    'a day ago': '1 天前', 'an hour ago': '1 小时前', 'a minute ago': '1 分钟前', 'a week ago': '1 周前',
    'a month ago': '1 个月前', 'a year ago': '1 年前', 'a second ago': '1 秒前',
    'Enter your email': '输入你的邮箱', 'Sign up for GitHub': '注册 GitHub', 'Download GitHub Copilot app': '下载 GitHub Copilot 应用',
    'Software still starts with you': '软件依然始于你', 'Home': '首页', 'Automations': '自动化', 'Customize': '自定义',
    'Sessions': '会话', 'More': '更多', 'License': '许可证', 'Code of conduct': '行为准则', 'Cite this repository': '引用此仓库',
    'Sponsor this project': '赞助此项目', 'No releases published': '尚未发布发行版', 'No packages published': '尚未发布软件包',
    'Used by': '使用者', 'Local': '本地', 'Open with GitHub Desktop': '用 GitHub Desktop 打开', 'Labels': '标签',
    'Clear': '清除', 'Apply': '应用', 'Assignee': '负责人', 'Reviews': '审查', 'Sort': '排序',
    'Go to definition': '跳转到定义', 'Jump to': '跳转到', 'Symbols': '符号',
    'The future of building happens together': '构建的未来，携手共创',
    'Tools and trends evolve, while essential skills endure.': '工具与潮流不断演变，而核心能力历久弥新。',
    'Join the world’s most widely adopted AI-powered developer platform.': '加入全球广泛采用的 AI 驱动开发者平台。',
    'Products': '产品', 'Businesses': '企业方案', 'Solutions': '解决方案', 'Resources': '资源', 'Pricing': '定价',
    'Why GitHub': '为什么选择 GitHub', 'Team': '团队', 'Enterprise': '企业版', 'Integrations': '集成',
    'Explore GitHub': '探索 GitHub', 'Support & Docs': '支持与文档', 'Community': '社区', 'Partners': '合作伙伴',
    'GitHub Advanced Security': 'GitHub 高级安全', 'GitHub Copilot': 'GitHub Copilot', 'GitHub Models': 'GitHub Models',
    'View plans': '查看套餐', 'Get started': '开始使用', 'Sign in': '登录', 'Sign up': '注册', 'Try GitHub Copilot': '试用 GitHub Copilot',
  };

  // 短词大小写不敏感匹配（仅纯字母单标签用，避免误伤正文）
  const CI_KEYS = new Map();
  for (const k of Object.keys(DICT)) {
    if (/^[A-Za-z][A-Za-z0-9 &/−-]*$/.test(k)) CI_KEYS.set(k.toLowerCase(), k);
  }

  const UNITS = { second: '秒', seconds: '秒', minute: '分钟', minutes: '分钟', hour: '小时', hours: '小时', day: '天', days: '天', week: '周', weeks: '周', month: '个月', months: '个月', year: '年', years: '年' };
  const VERBS = { Updated: '更新于', Created: '创建于', Committed: '提交于', Opened: '开启于', Closed: '关闭于', Merged: '合并于', Pushed: '推送于', Started: '开始于', Commented: '评论于', Reviewed: '审查于' };
  const NUM_COUNTS = [
    [/^(\d[\d,\.]*[kKmM]?)\s+stars?$/i, '$1 星标'],
    [/^(\d[\d,\.]*[kKmM]?)\s+forks?$/i, '$1 复刻'],
    [/^(\d[\d,\.]*[kKmM]?)\s+watching$/i, '$1 人关注'],
    [/^(\d[\d,\.]*[kKmM]?)\s+watchers?$/i, '$1 关注者'],
    [/^(\d[\d,\.]*[kKmM]?)\s+contributors?$/i, '$1 位贡献者'],
    [/^(\d[\d,\.]*[kKmM]?)\s+commits?$/i, '$1 次提交'],
    [/^(\d[\d,\.]*[kKmM]?)\s+branches?$/i, '$1 个分支'],
    [/^(\d[\d,\.]*[kKmM]?)\s+tags?$/i, '$1 个标签'],
    [/^(\d[\d,\.]*[kKmM]?)\s+issues?$/i, '$1 个议题'],
    [/^(\d[\d,\.]*[kKmM]?)\s+pull requests?$/i, '$1 个拉取请求'],
    [/^(\d[\d,\.]*[kKmM]?)\s+releases?$/i, '$1 个发行版'],
    [/^(\d[\d,\.]*[kKmM]?)\s+files?$/i, '$1 个文件'],
    [/^(\d[\d,\.]*[kKmM]?)\s+results?$/i, '$1 条结果'],
    [/^Updated\s+(\d+)\s+(second|seconds|minute|minutes|hour|hours|day|days|week|weeks|month|months|year|years)\s+ago$/i, (m) => `更新于 ${m[1]} ${UNITS[m[2].toLowerCase()]}前`],
    [/^(\d+)\s+(second|seconds|minute|minutes|hour|hours|day|days|week|weeks|month|months|year|years)\s+ago$/i, (m) => `${m[1]} ${UNITS[m[2].toLowerCase()]}前`],
    [/^(Updated|Created|Committed|Opened|Closed|Merged|Pushed|Started|Commented|Reviewed)\s+(.+)$/, (m) => (VERBS[m[1]] || m[1]) + ' ' + m[2]],
  ];

  function translateText(input) {
    if (input == null) return input;
    const s = String(input);
    const lead = (s.match(/^\s*/) || [''])[0];
    const trail = (s.match(/\s*$/) || [''])[0];
    const core = s.slice(lead.length, s.length - trail.length);
    if (!core) return s;
    if (/[\u4e00-\u9fff]/.test(core)) return s; // 已是中文，避免重复/回译
    if (Object.prototype.hasOwnProperty.call(DICT, core)) return lead + DICT[core] + trail;
    const ci = CI_KEYS.get(core.toLowerCase());
    if (ci && (core.length <= 40) && !/[.!?]$/.test(core)) return lead + DICT[ci] + trail;
    for (const [re, rep] of NUM_COUNTS) {
      const m = core.match(re);
      if (m) return lead + (typeof rep === 'function' ? rep(m) : core.replace(re, rep)) + trail;
    }
    return s;
  }

  return { translateText, DICT, dictionarySize: Object.keys(DICT).length };
});