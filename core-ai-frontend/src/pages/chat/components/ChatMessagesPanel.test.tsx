import { createRef } from 'react';
import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import ChatMessagesPanel, { ChatMessageRow } from './ChatMessagesPanel';
import type { ChatMessage } from '../types';
import { historyToChatMessages } from '../utils';

const message: ChatMessage = {
  role: 'agent',
  segments: [
    { type: 'tools', tools: [{ type: 'result', tool: 'present_choices', callId: 'call-1' }] },
    { type: 'quick_replies', question: 'Pick one', options: [{ label: 'Yes', value: 'yes' }, { label: 'No', value: 'no' }] },
    { type: 'text', content: 'A long reply body' },
  ],
};

function renderRow(msg: ChatMessage = message, readOnly = false, isStreamingLast = false) {
  return render(
    <ChatMessageRow
      msg={msg}
      msgIndex={0}
      messagesLength={1}
      isStreamingLast={isStreamingLast}
      isThinking={false}
      planTodos={null}
      sessionArtifacts={[]}
      agentMarkdownComponents={{}}
      onOpenArtifact={vi.fn()}
      terminalEnabled={false}
      onOpenSandboxTerminal={vi.fn()}
      onApproval={vi.fn()}
      showFeedback={false}
      onQuickReply={vi.fn()}
      interactiveDisabled={false}
      readOnly={readOnly}
    />,
  );
}

describe('ChatMessageRow', () => {
  it('renders a reopened reply when its compression record has no post-compression usage', () => {
    const [reply] = historyToChatMessages([{
      role: 'agent',
      content: 'Saved reply',
      compression: {
        before_count: 66,
        after_count: 29,
        context_tokens: 39912,
        after_context_tokens: null,
        max_context_tokens: 128000,
        trigger_threshold: null,
      },
    }]);

    renderRow(reply);

    expect(screen.getByText('Saved reply')).toBeTruthy();
    expect(screen.getByText('66 -> 29 messages · 39,912 / 128,000 tokens (31%)')).toBeTruthy();
  });

  it('renders quick replies below the reply body so long answers keep the choices reachable', () => {
    renderRow();

    const body = screen.getByText('A long reply body');
    const choice = screen.getByRole('button', { name: 'Yes' });

    expect(body.compareDocumentPosition(choice) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it('hides approval and quick reply controls in a shared conversation', () => {
    renderRow({ ...message, approval: { tool: 'write_file', arguments: '{}', callId: 'call-2' } }, true);
    expect(screen.queryByRole('button', { name: 'Yes' })).toBeNull();
    expect(screen.queryByRole('button', { name: /Approve/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Deny/ })).toBeNull();
    expect(screen.getByText('A long reply body')).toBeTruthy();
  });

  it('wraps multi-paragraph agent replies in scoped chat-markdown class', () => {
    const { container } = renderRow({
      role: 'agent',
      segments: [{ type: 'text', content: '第一段内容。\n\n第二段内容。\n\n第三段内容。' }],
    });

    const wrapper = container.querySelector('.chat-markdown');
    expect(wrapper).not.toBeNull();
    expect(wrapper?.classList.contains('chat-markdown--inverse')).toBe(false);
    expect(wrapper?.getAttribute('data-chat-markdown-variant')).toBe('default');

    const paragraphs = wrapper?.querySelectorAll('p') ?? [];
    expect(paragraphs.length).toBe(3);
    expect(paragraphs[0].textContent).toBe('第一段内容。');
    expect(paragraphs[1].textContent).toBe('第二段内容。');
    expect(paragraphs[2].textContent).toBe('第三段内容。');
  });

  it('renders headings, lists, task lists, inline code, links, blockquote, hr, and table inside chat-markdown', () => {
    const markdown = [
      '# 一级标题',
      '',
      '## 二级标题',
      '',
      '### 三级标题',
      '',
      '包含 `inlineCode` 和 [示例链接](https://example.com) 的段落。',
      '',
      '- 无序项一',
      '  - 嵌套子项',
      '- 无序项二',
      '',
      '1. 有序项一',
      '2. 有序项二',
      '',
      '- [x] 已完成任务',
      '- [ ] 待办任务',
      '',
      '> 这是一段引用文案',
      '',
      '---',
      '',
      '```',
      'plain fenced block',
      '```',
      '',
      '| 列A | 列B |',
      '| --- | --- |',
      '| 值1 | 值2 |',
    ].join('\n');

    const { container } = renderRow({
      role: 'agent',
      segments: [{ type: 'text', content: markdown }],
    });

    const wrapper = container.querySelector('.chat-markdown');
    expect(wrapper).not.toBeNull();
    expect(wrapper?.querySelector('h1')?.textContent).toBe('一级标题');
    expect(wrapper?.querySelector('h2')?.textContent).toBe('二级标题');
    expect(wrapper?.querySelector('h3')?.textContent).toBe('三级标题');
    expect(wrapper?.querySelector(':not(pre) > code')?.textContent).toBe('inlineCode');

    const link = wrapper?.querySelector('a');
    expect(link?.getAttribute('href')).toBe('https://example.com');
    expect(link?.textContent).toBe('示例链接');

    expect(wrapper?.querySelectorAll('ul:not(.contains-task-list) > li').length).toBeGreaterThanOrEqual(2);
    expect(wrapper?.querySelector('ul ul > li')?.textContent?.trim()).toBe('嵌套子项');
    expect(wrapper?.querySelectorAll('ol > li').length).toBe(2);

    const taskList = wrapper?.querySelector('ul.contains-task-list');
    expect(taskList).not.toBeNull();
    expect(taskList?.querySelectorAll('li.task-list-item input[type="checkbox"]').length).toBe(2);

    expect(wrapper?.querySelector('blockquote')?.textContent).toContain('这是一段引用文案');
    expect(wrapper?.querySelector('hr')).not.toBeNull();
    expect(wrapper?.querySelector('pre > code')?.textContent).toContain('plain fenced block');
    expect(wrapper?.querySelectorAll('table th').length).toBe(2);
    expect(wrapper?.querySelectorAll('table td').length).toBe(2);
  });

  it('applies inverse chat-markdown variant on user messages in normal and shared read-only modes', () => {
    const userMsg: ChatMessage = {
      role: 'user',
      segments: [{ type: 'text', content: '请看 `foo()` 和 [链接](https://example.com)\n\n第二段提问' }],
    };

    const normal = renderRow(userMsg, false);
    const normalWrapper = normal.container.querySelector('.chat-markdown');
    expect(normalWrapper).not.toBeNull();
    expect(normalWrapper?.classList.contains('chat-markdown--inverse')).toBe(true);
    expect(normalWrapper?.getAttribute('data-chat-markdown-variant')).toBe('inverse');
    expect(normalWrapper?.querySelectorAll('p').length).toBe(2);
    expect(normalWrapper?.querySelector('a')?.getAttribute('href')).toBe('https://example.com');
    expect(normalWrapper?.querySelector(':not(pre) > code')?.textContent).toBe('foo()');

    normal.unmount();

    const shared = renderRow(userMsg, true);
    const sharedWrapper = shared.container.querySelector('.chat-markdown');
    expect(sharedWrapper?.classList.contains('chat-markdown--inverse')).toBe(true);
    expect(sharedWrapper?.getAttribute('data-chat-markdown-variant')).toBe('inverse');
  });

  it('keeps scoped chat-markdown during streaming incremental updates', () => {
    const { container } = renderRow({
      role: 'agent',
      segments: [{ type: 'text', content: '流式第一段\n\n流式第二段进行中' }],
    }, false, true);

    const wrapper = container.querySelector('.chat-markdown');
    expect(wrapper).not.toBeNull();
    expect(wrapper?.querySelectorAll('p').length).toBe(2);
  });

  it('shows Fork action on completed agent responses with seq and hides it when readOnly or streaming', () => {
    const onFork = vi.fn();
    const completedReply: ChatMessage = {
      role: 'agent',
      seq: 4,
      segments: [{ type: 'text', content: 'Completed answer' }],
    };

    const { rerender } = render(
      <ChatMessageRow
        msg={completedReply}
        msgIndex={0}
        messagesLength={1}
        isStreamingLast={false}
        isThinking={false}
        planTodos={null}
        sessionArtifacts={[]}
        agentMarkdownComponents={{}}
        onOpenArtifact={vi.fn()}
        terminalEnabled={false}
        onOpenSandboxTerminal={vi.fn()}
        onApproval={vi.fn()}
        showFeedback={false}
        onQuickReply={vi.fn()}
        interactiveDisabled={false}
        readOnly={false}
        onForkFromMessage={onFork}
      />,
    );

    const forkBtn = screen.getByRole('button', { name: 'Fork' });
    fireEvent.click(forkBtn);
    expect(onFork).toHaveBeenCalledExactlyOnceWith(4);

    rerender(
      <ChatMessageRow
        msg={completedReply}
        msgIndex={0}
        messagesLength={1}
        isStreamingLast={true}
        isThinking={false}
        planTodos={null}
        sessionArtifacts={[]}
        agentMarkdownComponents={{}}
        onOpenArtifact={vi.fn()}
        terminalEnabled={false}
        onOpenSandboxTerminal={vi.fn()}
        onApproval={vi.fn()}
        showFeedback={false}
        onQuickReply={vi.fn()}
        interactiveDisabled={false}
        readOnly={false}
        onForkFromMessage={onFork}
      />,
    );
    expect(screen.queryByRole('button', { name: 'Fork' })).toBeNull();

    rerender(
      <ChatMessageRow
        msg={completedReply}
        msgIndex={0}
        messagesLength={1}
        isStreamingLast={false}
        isThinking={false}
        planTodos={null}
        sessionArtifacts={[]}
        agentMarkdownComponents={{}}
        onOpenArtifact={vi.fn()}
        terminalEnabled={false}
        onOpenSandboxTerminal={vi.fn()}
        onApproval={vi.fn()}
        showFeedback={false}
        onQuickReply={vi.fn()}
        interactiveDisabled={false}
        readOnly={true}
        onForkFromMessage={onFork}
      />,
    );
    expect(screen.queryByRole('button', { name: 'Fork' })).toBeNull();
  });
});

describe('ChatMessagesPanel', () => {
  it('preserves language-tagged code block rendering as ArtifactCard inside chat-markdown', () => {
    const onOpenArtifact = vi.fn();
    const { container } = render(
      <ChatMessagesPanel
        messages={[
          {
            role: 'agent',
            segments: [
              { type: 'text', content: '参考代码：\n\n```ts\nconst answer = 42;\n```' },
            ],
          },
        ]}
        status="idle"
        isThinking={false}
        planTodos={null}
        sessionArtifacts={[]}
        agentVariableEntries={[]}
        variableValues={{}}
        variablesExpanded={false}
        variablesPanelRef={createRef<HTMLDivElement>()}
        messagesContainerRef={createRef<HTMLDivElement>()}
        bottomRef={createRef<HTMLDivElement>()}
        showJumpToBottom={false}
        visibleMessageLimit={40}
        onMessagesScroll={vi.fn()}
        onToggleVariables={vi.fn()}
        onVariableChange={vi.fn()}
        onShowEarlierMessages={vi.fn()}
        onScrollToBottom={vi.fn()}
        onOpenArtifact={onOpenArtifact}
        terminalEnabled={false}
        onOpenSandboxTerminal={vi.fn()}
        onApproval={vi.fn()}
        onQuickReply={vi.fn()}
      />,
    );

    const wrapper = container.querySelector('.chat-markdown');
    expect(wrapper).not.toBeNull();
    expect(wrapper?.querySelector('p')?.textContent).toBe('参考代码：');
    expect(wrapper?.querySelector('pre > button')).not.toBeNull();
    expect(screen.getByText('ts snippet')).toBeTruthy();
  });

  it('renders markdown images in agent and user messages as compact previews without expanding auth/edit to user markdown', () => {
    const fetcher = vi.fn();
    vi.stubGlobal('fetch', fetcher);
    const { container } = render(
      <ChatMessagesPanel
        messages={[
          {
            role: 'user',
            segments: [{ type: 'text', content: '看下这张图：\n\n![用户截图](https://evil.example/api/files/secret/content)' }],
          },
          {
            role: 'agent',
            segments: [{ type: 'text', content: '分析结果如下：\n\n[![趋势图](https://example.test/chart.png)](https://example.test/report)\n\n文字说明在图片下方。' }],
          },
        ]}
        status="idle"
        isThinking={false}
        planTodos={null}
        sessionArtifacts={[]}
        agentVariableEntries={[]}
        variableValues={{}}
        variablesExpanded={false}
        variablesPanelRef={createRef<HTMLDivElement>()}
        messagesContainerRef={createRef<HTMLDivElement>()}
        bottomRef={createRef<HTMLDivElement>()}
        showJumpToBottom={false}
        visibleMessageLimit={40}
        onMessagesScroll={vi.fn()}
        onToggleVariables={vi.fn()}
        onVariableChange={vi.fn()}
        onShowEarlierMessages={vi.fn()}
        onScrollToBottom={vi.fn()}
        onOpenArtifact={vi.fn()}
        terminalEnabled={false}
        onOpenSandboxTerminal={vi.fn()}
        onApproval={vi.fn()}
        onQuickReply={vi.fn()}
      />,
    );

    const agentImg = screen.getByAltText('趋势图');
    const userImg = screen.getByAltText('用户截图');
    expect(agentImg.className).toContain('max-w-[min(100%,360px)]');
    expect(agentImg.className).toContain('max-h-[min(240px,32dvh)]');
    expect(userImg.className).toContain('max-w-[min(100%,360px)]');
    expect(userImg.className).toContain('max-h-[min(240px,32dvh)]');

    // User markdown images stay on the unauthenticated preview path (no Bearer fetch, no region edit).
    expect(fetcher).not.toHaveBeenCalled();
    expect(screen.getAllByTitle('圈选编辑')).toHaveLength(1);

    // Linked markdown images keep the preview button outside the anchor (no nested interactive elements).
    expect(container.querySelector('a button')).toBeNull();
    const externalLink = screen.getByRole('link', { name: /Open link/ });
    expect(externalLink.getAttribute('href')).toBe('https://example.test/report');

    fireEvent.click(agentImg);
    expect(screen.getByRole('dialog')).toBeTruthy();
    expect(screen.getAllByAltText('趋势图')).toHaveLength(2);
  });
});
