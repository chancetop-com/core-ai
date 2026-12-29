import type { LandingCopy } from './copy.zh';

export const en: LandingCopy = {
  prefix: '/en',
  hero: {
    title: 'One agent engine, from your desk to your team',
    lead: 'Put agents to work from the desktop app or the terminal, manage your team’s agents, tools and skills on Server, and build them into your own apps with the Java framework.',
    download: 'Download desktop',
    downloadMac: 'Download for Mac',
    downloadWindows: 'Download for Windows',
    film: 'Watch the film (0:54)',
    source: 'View source on GitHub',
    note: 'Preview builds for Apple silicon Macs and Windows x64. Terminal only?',
    noteLink: 'Install the CLI'
  },
  stage: {
    label: 'Product tour',
    tabs: [
      { id: 'desktop', label: 'Desktop session', caption: 'Chat, files and artifacts share one window, and sessions stay on your machine.', link: 'Desktop guide', href: '/desktop' },
      { id: 'cli', label: 'Pick up in terminal', caption: 'The terminal reads the same sessions. Add --continue to carry on where you stopped.', link: 'CLI guide', href: '/cli' },
      { id: 'workflow', label: 'Build workflows', caption: 'Connect agents, HTTP calls, branches and human approval on the Server canvas.', link: 'Server guide', href: '/server' },
      { id: 'server', label: 'Trace every step', caption: 'Every run keeps its call chain: which step was slow, which model ran, how many tokens it used.', link: 'Server guide', href: '/server' },
      { id: 'java', label: 'Embed in Java', caption: 'Annotate a plain Java method and it becomes a tool. The agent runs in your own process.', link: 'Framework guide', href: '/framework' }
    ],
    desktop: {
      project: 'core-ai-demo',
      sessions: ['Summarize expenses', 'What does this project do'],
      title: 'Summarize expenses',
      ask: 'Total the expenses in data/expenses.csv by category and write SUMMARY.md',
      answer: ['Totaled ', ' by category, 12 entries in all. The result is in '],
      stop: '.',
      columns: ['Category', 'Entries', 'Total'],
      total: 'Total',
      share: 'Food is the largest share at 70.3%.',
      input: 'Type a message, Enter to send',
      heading: 'Expense summary'
    },
    cli: {
      ask: 'List the 3 transport entries separately and append them to SUMMARY.md',
      answer: 'Added a "Transport details" section to SUMMARY.md. The 3 entries total 9.00, matching the summary.',
      columns: ['Date', 'Item', 'Amount'],
      rows: [['09-04', 'Metro', '2.50'], ['09-18', 'Bus', '3.00'], ['10-02', 'Metro', '3.50']]
    },
    workflow: {
      title: 'Weekly expense report',
      nodes: { start: 'Start', fetch: 'Fetch bills', classify: 'Sort expenses', check: 'Over budget?', approve: 'Approval', merge: 'Merge results', report: 'Write report', end: 'End' },
      yes: 'Yes',
      no: 'No'
    },
    server: {
      title: 'Report assistant',
      steps: ['Plan the steps', 'Query bills', 'Compute totals', 'Write the report']
    },
    java: {
      ask: 'Total data/expenses.csv by category',
      comment: 'Runs in your own process',
      output: 'food 150.65, books 54.49, transport 9.00, total 214.14'
    }
  },
  film: {
    cut: 'en',
    title: 'One message. The whole job.',
    lead: 'Local SEO for a bakery: find the problems, fix the site, add photos and a video, and check again every Monday.',
    play: 'Play the film',
    note: 'The interface is recorded from the real app. The bakery and the conversation were written for the demo. Generating images requires signing in to Server.'
  },
  core: {
    title: 'The same core, all the way out',
    lead: 'The CLI is built on the framework, the desktop app bundles the CLI engine, and Server uses the same framework to serve a whole team. Start at any layer.',
    layers: [
      { id: 'server', name: 'Server', scope: 'For a team', text: 'Manage agents, tools, skills and datasets over web, REST and SSE.', href: '/server' },
      { id: 'desktop', name: 'Desktop', scope: 'For a window', text: 'Embedded browser, artifact previews and background tasks.', href: '/desktop' },
      { id: 'cli', name: 'CLI', scope: 'For a terminal', text: 'Local agents and editor ACP mode. Sign in to call resources on Server.', href: '/cli' },
      { id: 'framework', name: 'Java framework', scope: 'For your code', text: 'Agents, function tools, memory, RAG and MCP, called directly from Java.', href: '/framework' }
    ],
    sharedTitle: 'Desktop and CLI share the data in ~/.core-ai',
    shared: [
      ['Sessions', 'sessions'],
      ['Sign-in', 'auth.json'],
      ['Models', 'llm-providers.json'],
      ['Skills', 'skills']
    ]
  },
  team: {
    title: 'Tune one agent, share it with the team',
    lead: 'Write the prompt, pick a model and attach tools on Server, then publish once it passes your tests. From there it can start from any entry point.',
    points: [
      ['Draft first, then publish', 'Changes stay in the draft until you publish them to everyone else.'],
      ['Open it by permission', 'Each account sees only the agents and tools it has been granted.'],
      ['Approve before it acts', 'MCP and API tools can require approval, so they run only after someone agrees.'],
      ['Run it in a sandbox', 'Commands and file work can run in a Docker or Kubernetes sandbox.']
    ],
    link: 'Read the Server guide',
    agent: 'Report assistant',
    published: 'Published',
    entriesTitle: 'Ways to start it',
    entries: [
      ['Web chat', 'What did we spend this week?'],
      ['Slack, Telegram', '@report post this week’s expenses here'],
      ['Schedule', 'Mondays at 09:00'],
      ['Webhook', 'POST /api/webhook-triggers/:id'],
      ['REST', 'POST /api/runs/agent/:agentId/trigger']
    ]
  },
  features: {
    title: 'What the work needs, in one window',
    policy: {
      title: 'You decide how much it does alone',
      text: 'Switch between three permission levels at any time. Pick one to see which actions stop and ask.',
      label: 'Permission policy',
      actions: ['Edit a file in the workspace', 'Write a file outside the workspace', 'Run a command'],
      ask: 'Asks you',
      auto: 'Runs'
    },
    browser: { title: 'A browser built in', text: 'Real Chromium tabs inside the window, with sign-in. The agent works on the page you are looking at.', page: 'Order #1042', field: 'Shipping city', value: 'Shanghai', button: 'Save changes' },
    schedule: { title: 'Scheduled tasks', text: 'Turn on background running and tasks still run after you close the window.', rows: [['Check for updates', 'Daily 02:00'], ['Sort this week’s bills', 'Mon 09:00'], ['Archive old logs', '1st monthly']] },
    computer: { title: 'Works in native apps', text: 'With Computer use enabled, agents can take screenshots, click and type. Until then, the model never gets the ability.', steps: ['Screenshot', 'Click', 'Type'] },
    changes: { title: 'See what changed', text: 'Changes, files and a terminal sit next to the conversation. Red is removed, green is new.', file: 'config.yaml', rows: [['-', 'timeout: 30'], ['+', 'timeout: 60'], ['+', 'retries: 3']] },
    trajectory: { title: 'Follow every step', text: 'Trajectory lists each input, reply and tool call in order, so you can find the slow step or the failed one.', rows: [['read_file', '24ms', 8], ['run_bash_command', '3.1s', 64], ['edit_file', '12ms', 5]] },
    resume: { title: 'Carries on after a restart', text: 'Sessions still working when you quit, update or reboot continue by themselves the next time you open the app.', before: 'Run the tests and fix what fails', mark: 'Continued after restart', after: 'First I’ll check how far the last test run got.' },
    chat: { title: 'Hand off work from chat', text: 'Connect QQ, WeChat, Telegram, DingTalk or Discord. The agent picks up messages and replies when it is done.', ask: 'Why did last night’s build fail?', answer: 'A unit test timed out. I reran it and it passed. The log is in Artifacts.' }
  },
  models: {
    title: 'Bring your own model',
    lead: 'Add a provider and key with /model in the CLI or in desktop settings. They stay on your machine. Signed in to Server, you can also use the models in your team’s gateway.',
    plans: 'Already have a plan? The desktop app can sign in to your ChatGPT plan or run chats in the Antigravity CLI on your machine. You can switch models in the middle of a chat.',
    any: 'Any OpenAI-compatible service'
  },
  start: {
    title: 'Get it running in a terminal',
    lead: 'Download, extract, and check that the version prints. Release packages include the runtime, so you don’t need Java.',
    copy: 'Copy',
    copied: 'Copied',
    nextTitle: 'Next steps',
    next: [
      ['Check your setup', 'Pick a version and route for your role', '/quickstart'],
      ['Run the offline demo', 'No key needed. See the input and result first', '/framework#offline-agent'],
      ['Connect to Server', 'Sign in and find the tools you can use', '/cli#connect-server'],
      ['Fix install problems', 'Common errors on Windows and macOS', '/cli-troubleshooting']
    ]
  },
  faq: {
    title: 'Common questions',
    items: [
      ['Do I need to install all four parts?', 'No. The desktop app bundles its engine and CLI packages include their runtime, so each works alone. Add Server or the Java framework when you need them.'],
      ['Do I need Java?', 'Not for the desktop app or the CLI packages. Building from source or developing with the framework needs JDK 25.'],
      ['Which systems are supported?', 'The CLI ships for macOS, Linux and Windows. The desktop app is in preview for Apple silicon Macs and Windows x64. The Mac app is notarized by Apple. The Windows installer isn’t signed yet, so you need to approve it on first launch.'],
      ['Where is my data stored?', 'Local sessions, sign-in state and model settings live in ~/.core-ai on your machine. Conversations are sent to the model service you choose. When you use Server, it keeps its own sessions and traces.'],
      ['What do I need to host Server?', 'Docker, PostgreSQL 16 and a working model. The repository has a Compose file to start from.'],
      ['What is the license?', 'The source is public under MITNC-1.0: MIT terms, with no grant to Anthropic and its affiliates. The LICENSE file in the repository is authoritative.']
    ]
  },
  end: { title: 'Start with one window', docs: 'Read the quick start' },
  footer: [
    { title: 'Product', items: [['Desktop', '/desktop'], ['CLI', '/cli'], ['Server', '/server'], ['Java framework', '/framework']] },
    { title: 'Docs', items: [['Quick start', '/quickstart'], ['Tutorials', '/tutorials'], ['API reference', '/api'], ['Skills', '/skills']] },
    { title: 'Project', items: [['GitHub', 'repo'], ['Releases', 'releases'], ['Report an issue', 'issues'], ['License', 'license']] }
  ]
};
