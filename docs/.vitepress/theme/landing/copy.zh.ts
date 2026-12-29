export const zh = {
  prefix: '/cn',
  hero: {
    title: '一个 Agent 引擎，从桌面到团队',
    lead: '在桌面端或终端里让 Agent 干活，用 Server 统一管理团队的 Agent、工具和技能，用 Java 框架把它装进自己的应用。',
    download: '下载桌面端',
    downloadMac: '下载 macOS 版',
    downloadWindows: '下载 Windows 版',
    film: '看 54 秒演示',
    source: '在 GitHub 查看源码',
    note: '预览版，支持 Apple 芯片的 Mac 和 Windows x64。只用终端？',
    noteLink: '安装 CLI'
  },
  stage: {
    label: '产品演示',
    tabs: [
      { id: 'desktop', label: '桌面会话', caption: '对话、文件和产物都在一个窗口里，会话保存在本机。', link: '桌面端指南', href: '/desktop' },
      { id: 'cli', label: '终端接着干', caption: '终端和桌面端读同一份会话。加上 --continue，从刚才停下的地方继续。', link: 'CLI 指南', href: '/cli' },
      { id: 'workflow', label: '编排工作流', caption: '把 Agent、HTTP、分支和人工审批连成流程，在 Server 的画布上运行。', link: 'Server 指南', href: '/server' },
      { id: 'server', label: '追踪每一步', caption: '每次运行都留下调用链：哪一步慢，用了哪个模型，花了多少 token。', link: 'Server 指南', href: '/server' },
      { id: 'java', label: '写进 Java 应用', caption: '给普通 Java 方法加上注解就是工具，Agent 运行在你自己的进程里。', link: '框架指南', href: '/framework' }
    ],
    desktop: {
      project: 'core-ai-demo',
      sessions: ['按分类汇总支出', '这个项目是做什么的'],
      title: '按分类汇总支出',
      ask: '把 data/expenses.csv 里各分类的支出汇总，写进 SUMMARY.md',
      answer: ['已按分类汇总 ', '，共 12 笔，结果写入了 '],
      stop: '。',
      columns: ['分类', '笔数', '合计'],
      total: '合计',
      share: 'food 占 70.3%，是最大的一项。',
      input: '输入消息，Enter 发送',
      heading: '支出汇总'
    },
    cli: {
      ask: '把 transport 的 3 笔单独列成明细，追加到 SUMMARY.md',
      answer: '已在 SUMMARY.md 末尾追加「交通明细」一节，3 笔合计 9.00，和汇总表一致。',
      columns: ['日期', '说明', '金额'],
      rows: [['09-04', '地铁', '2.50'], ['09-18', '公交', '3.00'], ['10-02', '地铁', '3.50']]
    },
    workflow: {
      title: '每周支出报告',
      nodes: { start: '开始', fetch: '拉取账单', classify: '归类支出', check: '超出预算？', approve: '主管审批', merge: '合并结果', report: '生成报告', end: '结束' },
      yes: '是',
      no: '否'
    },
    server: {
      title: '周报助手',
      steps: ['规划步骤', '查询账单', '计算汇总', '写成报告']
    },
    java: {
      ask: '按分类汇总 data/expenses.csv',
      comment: '在你自己的进程里运行',
      output: 'food 150.65，books 54.49，transport 9.00，合计 214.14'
    }
  },
  film: {
    cut: 'cn',
    title: '说一句话，整件事做完',
    lead: '给一家面包店做本地 SEO：找出问题、改好网站、配上图片和视频，再定好每周一复查。',
    play: '播放演示',
    note: '界面录自真实的桌面端，面包店和对话是为演示编写的。生成图片需要登录 Server。'
  },
  core: {
    title: '从里到外，同一个核心',
    lead: 'CLI 基于框架，桌面端内置 CLI 引擎，Server 用同一套框架服务整个团队。从哪一层进来都可以。',
    layers: [
      { id: 'server', name: 'Server', scope: '给一个团队', text: '管理 Agent、工具、技能和数据集，从网页、REST 和 SSE 接入。', href: '/server' },
      { id: 'desktop', name: '桌面端', scope: '给一个窗口', text: '内嵌浏览器、产物预览和后台定时任务，不用单独安装 CLI。', href: '/desktop' },
      { id: 'cli', name: 'CLI', scope: '给一个终端', text: '本地 Agent 和编辑器 ACP 模式，登录后可以调用 Server 上的资源。', href: '/cli' },
      { id: 'framework', name: 'Java 框架', scope: '给一段代码', text: 'Agent、函数工具、记忆、RAG 和 MCP，在 Java 里直接调用。', href: '/framework' }
    ],
    sharedTitle: '桌面端和 CLI 共用 ~/.core-ai 里的数据',
    shared: [
      ['会话', 'sessions'],
      ['登录', 'auth.json'],
      ['模型', 'llm-providers.json'],
      ['技能', 'skills']
    ]
  },
  team: {
    title: '调好一个 Agent，全团队都能用',
    lead: '在 Server 上写提示词、选模型、挂工具，测试通过后发布。之后，它可以从任何一个入口启动。',
    points: [
      ['先草稿，后发布', '改动先留在草稿里，发布之后其他人才会用到。'],
      ['按权限开放', '每个账号只能看到授权给自己的 Agent 和工具。'],
      ['调用前先审批', 'MCP 和 API 工具可以设成先审批，有人同意后才会执行。'],
      ['放进沙箱执行', '命令和文件操作可以在 Docker 或 Kubernetes 沙箱里运行。']
    ],
    link: '查看 Server 指南',
    agent: '周报助手',
    published: '已发布',
    entriesTitle: '启动方式',
    entries: [
      ['网页对话', '这周花了多少？和上周比呢？'],
      ['Slack、Telegram', '@周报助手 把这周的支出发到群里'],
      ['定时', '每周一 09:00'],
      ['Webhook', 'POST /api/webhook-triggers/:id'],
      ['REST', 'POST /api/runs/agent/:agentId/trigger']
    ]
  },
  features: {
    title: '干活需要的，窗口里都有',
    policy: {
      title: '你决定它能自己做多少',
      text: '三档权限随时切换。选一档，看看下面三个动作哪些会停下来问你。',
      label: '权限策略',
      actions: ['修改工作区里的文件', '写入工作区外的文件', '运行命令'],
      ask: '先问你',
      auto: '直接执行'
    },
    browser: { title: '自带浏览器', text: '窗口里是真实的 Chromium 标签页，可以登录网站。Agent 操作的就是你看到的那一页。', page: '订单 #1042', field: '收货城市', value: '上海', button: '保存修改' },
    schedule: { title: '定时任务', text: '开启后台运行后，关掉窗口任务也会照常执行。', rows: [['检查依赖更新', '每天 02:00'], ['整理本周支出', '周一 09:00'], ['归档旧日志', '每月 1 日']] },
    computer: { title: '操作本机应用', text: '启用 Computer use 后，Agent 可以截图、点击和输入。没启用时，模型拿不到这个能力。', steps: ['截图', '点击', '输入'] },
    changes: { title: '看清改了哪里', text: '改动、文件和终端都在对话旁边。红色是删掉的，绿色是新加的。', file: 'config.yaml', rows: [['-', 'timeout: 30'], ['+', 'timeout: 60'], ['+', 'retries: 3']] },
    trajectory: { title: '看清每一步', text: '轨迹按顺序列出每次输入、回复和工具调用，哪一步慢、哪一步失败，一眼就能找到。', rows: [['read_file', '24ms', 8], ['run_bash_command', '3.1s', 64], ['edit_file', '12ms', 5]] },
    resume: { title: '重启后接着干', text: '退出、更新或电脑重启时还没做完的会话，下次打开应用会自己继续。', before: '运行测试并修复失败的用例', mark: '重启后继续', after: '先确认上次的测试跑到了哪里。' },
    chat: { title: '在聊天软件里派活', text: '连接 QQ、微信、Telegram、钉钉或 Discord，Agent 收到消息就处理，做完直接回复。', ask: '帮我看下昨晚的构建为什么失败', answer: '单元测试超时。已重跑并通过，日志在产物面板里。' }
  },
  models: {
    title: '模型由你选',
    lead: '在 CLI 里输入 /model，或在桌面端设置里添加服务商和密钥，配置保存在本机。登录 Server 后，也可以直接用团队网关里的模型。',
    plans: '已经有套餐？桌面端可以登录 ChatGPT 套餐，也可以把对话交给本机的 Antigravity。聊到一半也能换模型。',
    any: '任何兼容 OpenAI 接口的服务'
  },
  start: {
    title: '先在终端里跑起来',
    lead: '下载、解压，看到版本号就说明装好了。发布包自带运行时，不需要 Java。',
    copy: '复制',
    copied: '已复制',
    nextTitle: '接下来',
    next: [
      ['确认环境', '按你的角色选择版本和安装路线', '/quickstart'],
      ['跑通离线演示', '不需要密钥，先看懂输入和结果', '/framework#offline-agent'],
      ['连接 Server', '登录团队服务，查找可用的工具', '/cli#connect-server'],
      ['排查安装问题', 'Windows 和 macOS 上的常见报错', '/cli-troubleshooting']
    ]
  },
  faq: {
    title: '常见问题',
    items: [
      ['四个部分要一起安装吗？', '不用。桌面端自带引擎，CLI 发布包自带运行时，都可以单独使用。Server 和 Java 框架按需要再加。'],
      ['需要安装 Java 吗？', '使用桌面端或 CLI 发布包不需要。从源码构建，或者用框架开发，需要 JDK 25。'],
      ['支持哪些系统？', 'CLI 提供 macOS、Linux 和 Windows 发布包。桌面端目前是预览版，支持 Apple 芯片的 Mac 和 Windows x64。macOS 版已经过 Apple 公证，Windows 安装包还没有签名，首次打开需要手动放行。'],
      ['我的数据保存在哪里？', '本地会话、登录状态和模型配置都在本机的 ~/.core-ai 目录。对话内容会发送给你选择的模型服务。使用 Server 时，它会保存自己那一侧的会话和追踪记录。'],
      ['自己部署 Server 要准备什么？', 'Docker、PostgreSQL 16 和一个可用的模型。仓库里有 Compose 文件可以参考。'],
      ['用的是什么许可证？', '源码公开，许可证是 MITNC-1.0：在 MIT 条款的基础上，不授权给 Anthropic 及其关联方。具体条款以仓库里的 LICENSE 为准。']
    ]
  },
  end: { title: '从一个窗口开始', docs: '先看快速开始' },
  footer: [
    { title: '产品', items: [['桌面端', '/desktop'], ['CLI', '/cli'], ['Server', '/server'], ['Java 框架', '/framework']] },
    { title: '文档', items: [['快速开始', '/quickstart'], ['教程', '/tutorials'], ['API 参考', '/api'], ['技能', '/skills/']] },
    { title: '项目', items: [['GitHub', 'repo'], ['版本发布', 'releases'], ['反馈问题', 'issues'], ['许可证', 'license']] }
  ]
};

export type LandingCopy = typeof zh;
