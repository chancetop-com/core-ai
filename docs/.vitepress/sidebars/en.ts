import type { DefaultTheme } from 'vitepress';

export const sidebarEn: DefaultTheme.SidebarItem[] = [
  {
    text: 'Get started',
    collapsed: false,
    items: [
      { text: 'Quick start', link: '/en/quickstart' },
      { text: 'Overview', link: '/en/overview' }
    ]
  },
  {
    text: 'Guides',
    collapsed: false,
    items: [
      { text: 'Desktop', link: '/en/desktop' },
      { text: 'CLI', link: '/en/cli' },
      { text: 'CLI troubleshooting', link: '/en/cli-troubleshooting' },
      { text: 'Server', link: '/en/server' },
      { text: 'Skills', link: '/en/skills' }
    ]
  },
  {
    text: 'Java framework',
    collapsed: false,
    items: [
      { text: 'Get started', link: '/en/framework' },
      { text: 'All tutorials', link: '/en/tutorials' },
      { text: 'Agent basics', link: '/en/tutorial-basic-agent' },
      { text: 'Tools', link: '/en/tutorial-tool-calling' },
      { text: 'Memory', link: '/en/tutorial-memory' },
      { text: 'Context compression', link: '/en/tutorial-compression' },
      { text: 'RAG', link: '/en/tutorial-rag' },
      { text: 'Write skills', link: '/en/tutorial-skills' }
    ]
  },
  {
    text: 'Reference',
    collapsed: false,
    items: [
      { text: 'API reference', link: '/en/api' },
      { text: 'Architecture', link: '/en/tutorial-architecture' },
      { text: 'CLI manual', link: '/skills/core-ai-cli-manual/SKILL' }
    ]
  },
  {
    text: 'Design and history',
    collapsed: true,
    items: [
      { text: 'Server architecture', link: '/en/design-server-architecture' },
      { text: 'LLM Wiki', link: '/en/llm-wiki' }
    ]
  }
];
