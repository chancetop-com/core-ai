import type { DefaultTheme } from 'vitepress';

export const sidebarCn: DefaultTheme.SidebarItem[] = [
  {
    text: '入门',
    collapsed: false,
    items: [
      { text: '快速开始', link: '/cn/quickstart' },
      { text: '概览', link: '/cn/overview' }
    ]
  },
  {
    text: '使用指南',
    collapsed: false,
    items: [
      { text: '桌面端', link: '/cn/desktop' },
      { text: 'CLI', link: '/cn/cli' },
      { text: 'CLI 排障', link: '/cn/cli-troubleshooting' },
      { text: 'Server', link: '/cn/server' },
      { text: '技能', link: '/skills/' }
    ]
  },
  {
    text: 'Java 框架',
    collapsed: false,
    items: [
      { text: '框架上手', link: '/cn/framework' },
      { text: '教程目录', link: '/cn/tutorials' },
      { text: '基础 Agent', link: '/cn/tutorial-basic-agent' },
      { text: '工具', link: '/cn/tutorial-tool-calling' },
      { text: '记忆', link: '/cn/tutorial-memory' },
      { text: '上下文压缩', link: '/cn/tutorial-compression' },
      { text: 'RAG', link: '/cn/tutorial-rag' },
      { text: '编写技能', link: '/cn/tutorial-skills' }
    ]
  },
  {
    text: '参考',
    collapsed: false,
    items: [
      { text: 'API 参考', link: '/cn/api' },
      { text: '架构', link: '/cn/tutorial-architecture' },
      { text: 'CLI 操作手册', link: '/skills/core-ai-cli-manual/SKILL' }
    ]
  },
  {
    text: '设计与历史记录',
    collapsed: true,
    items: [
      { text: 'Server 架构', link: '/cn/design-server-architecture' },
      { text: 'CLI Server A2A', link: '/cn/design-cli-server-a2a' },
      { text: 'A2A 远程 Agent', link: '/cn/design-a2a-remote-agent-tool' },
      { text: '沙箱架构', link: '/cn/design-sandbox-architecture' }
    ]
  }
];
