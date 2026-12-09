import { useEffect, useMemo, useRef, useState } from 'react';
import { EditorContent, useEditor } from '@tiptap/react';
import StarterKit from '@tiptap/starter-kit';
import Placeholder from '@tiptap/extension-placeholder';
import { TableKit } from '@tiptap/extension-table';
import { Markdown } from '@tiptap/markdown';
import {
  AtSign,
  Bold,
  Bot,
  Code,
  Code2,
  FileCode2,
  FileText,
  Heading2,
  Heading3,
  Italic,
  Link2,
  List,
  ListOrdered,
  Quote,
  Search,
  Sparkles,
  Table as TableIcon,
  X,
} from 'lucide-react';
import CodeMirrorEditor from '../../components/CodeMirrorEditor';
import { api } from '../../api/client';
import type { KnowledgeDocumentSummaryView } from '../../api/knowledge';

export type EditorSyntaxMode = 'wysiwyg' | 'source';

interface ReferenceOption {
  kind: 'doc' | 'agent' | 'skill';
  label: string;
  href: string;
  subtitle?: string;
}

interface Props {
  docKey: string;
  value: string;
  onChange: (markdown: string) => void;
  mode: EditorSyntaxMode;
  onModeChange: (mode: EditorSyntaxMode) => void;
  documents: KnowledgeDocumentSummaryView[];
  placeholder?: string;
}

export default function MarkdownWysiwygEditor({
  docKey,
  value,
  onChange,
  mode,
  onModeChange,
  documents,
  placeholder = 'Start writing… Paste from Feishu/Notion/web to auto-convert to Markdown, or insert @ references.',
}: Props) {
  const lastEmittedRef = useRef<string>(value);
  const [mentionOpen, setMentionOpen] = useState(false);
  const [mentionTab, setMentionTab] = useState<'doc' | 'agent' | 'skill'>('doc');
  const [mentionQuery, setMentionQuery] = useState('');
  const [agentRefs, setAgentRefs] = useState<ReferenceOption[]>([]);
  const [skillRefs, setSkillRefs] = useState<ReferenceOption[]>([]);
  const [refsLoaded, setRefsLoaded] = useState(false);

  const editor = useEditor({
    extensions: [
      StarterKit.configure({
        link: {
          openOnClick: false,
          autolink: true,
        },
      }),
      TableKit.configure({
        table: { resizable: false },
      }),
      Placeholder.configure({
        placeholder,
      }),
      Markdown,
    ],
    content: value,
    contentType: 'markdown',
    onUpdate: ({ editor: instance }) => {
      const md = instance.getMarkdown();
      lastEmittedRef.current = md;
      onChange(md);
    },
  });

  useEffect(() => {
    if (!editor) return;
    if (value !== lastEmittedRef.current) {
      lastEmittedRef.current = value;
      editor.commands.setContent(value, { contentType: 'markdown' });
    }
  }, [editor, value, docKey]);

  useEffect(() => {
    if (mode === 'wysiwyg' && editor) {
      const current = editor.getMarkdown();
      if (current !== value) {
        lastEmittedRef.current = value;
        editor.commands.setContent(value, { contentType: 'markdown' });
      }
    }
  }, [mode, editor, value]);

  const openMentionPicker = () => {
    setMentionOpen(prev => !prev);
    if (!refsLoaded) {
      setRefsLoaded(true);
      api.agents.listPickers(false)
        .then(res => {
          setAgentRefs((res.agents || []).map(a => ({
            kind: 'agent',
            label: a.name,
            href: `/agents/${encodeURIComponent(a.name)}.md`,
            subtitle: a.description || a.model || undefined,
          })));
        })
        .catch(() => {});
      api.skills.list(undefined, undefined, undefined, undefined, 0, 100)
        .then(res => {
          setSkillRefs((res.skills || []).map(s => ({
            kind: 'skill',
            label: s.qualified_name || s.name,
            href: `/skills/${encodeURIComponent(s.name)}.md`,
            subtitle: s.description || undefined,
          })));
        })
        .catch(() => {});
    }
  };

  const docRefs = useMemo<ReferenceOption[]>(
    () => documents
      .filter(d => d.status !== 'ARCHIVED')
      .map(d => ({
        kind: 'doc',
        label: d.title || d.path,
        href: d.path,
        subtitle: d.path,
      })),
    [documents],
  );

  const filteredRefs = useMemo(() => {
    const pool = mentionTab === 'doc' ? docRefs : mentionTab === 'agent' ? agentRefs : skillRefs;
    const q = mentionQuery.trim().toLowerCase();
    if (!q) return pool.slice(0, 20);
    return pool
      .filter(item => item.label.toLowerCase().includes(q) || (item.subtitle || '').toLowerCase().includes(q))
      .slice(0, 20);
  }, [mentionTab, mentionQuery, docRefs, agentRefs, skillRefs]);

  const insertReference = (option: ReferenceOption) => {
    if (mode === 'wysiwyg' && editor) {
      editor
        .chain()
        .focus()
        .insertContent([
          {
            type: 'text',
            text: option.label,
            marks: [{ type: 'link', attrs: { href: option.href } }],
          },
          { type: 'text', text: ' ' },
        ])
        .run();
    } else {
      const mdLink = `[${option.label}](${option.href})`;
      const next = value ? `${value}\n${mdLink}` : mdLink;
      lastEmittedRef.current = next;
      onChange(next);
    }
    setMentionOpen(false);
    setMentionQuery('');
  };

  const handleSetLink = () => {
    if (!editor) return;
    const prev = editor.getAttributes('link').href || '';
    const url = window.prompt('Link URL or document path (e.g. /processes/refund.md):', prev);
    if (url === null) return;
    if (!url.trim()) {
      editor.chain().focus().extendMarkRange('link').unsetLink().run();
      return;
    }
    editor.chain().focus().extendMarkRange('link').setLink({ href: url.trim() }).run();
  };

  const toolBtn = (active: boolean) => ({
    background: active ? 'var(--color-primary-bg)' : 'transparent',
    color: active ? 'var(--color-primary)' : 'var(--color-text-secondary)',
  });

  return (
    <div className="space-y-3">
      {/* Compact Sticky Toolbar */}
      <div
        className="sticky top-0 z-10 flex flex-wrap items-center gap-1 px-2 py-1.5 rounded-xl border"
        style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}
      >
        {mode === 'wysiwyg' && editor && (
          <>
            <button type="button" onClick={() => editor.chain().focus().toggleHeading({ level: 2 }).run()}
              className="p-1.5 rounded-md cursor-pointer hover:opacity-85" style={toolBtn(editor.isActive('heading', { level: 2 }))} title="Heading 2">
              <Heading2 size={15} />
            </button>
            <button type="button" onClick={() => editor.chain().focus().toggleHeading({ level: 3 }).run()}
              className="p-1.5 rounded-md cursor-pointer hover:opacity-85" style={toolBtn(editor.isActive('heading', { level: 3 }))} title="Heading 3">
              <Heading3 size={15} />
            </button>
            <span className="h-4 w-px mx-1" style={{ background: 'var(--color-border)' }} />
            <button type="button" onClick={() => editor.chain().focus().toggleBold().run()}
              className="p-1.5 rounded-md cursor-pointer hover:opacity-85" style={toolBtn(editor.isActive('bold'))} title="Bold">
              <Bold size={15} />
            </button>
            <button type="button" onClick={() => editor.chain().focus().toggleItalic().run()}
              className="p-1.5 rounded-md cursor-pointer hover:opacity-85" style={toolBtn(editor.isActive('italic'))} title="Italic">
              <Italic size={15} />
            </button>
            <button type="button" onClick={() => editor.chain().focus().toggleCode().run()}
              className="p-1.5 rounded-md cursor-pointer hover:opacity-85" style={toolBtn(editor.isActive('code'))} title="Inline Code">
              <Code size={15} />
            </button>
            <span className="h-4 w-px mx-1" style={{ background: 'var(--color-border)' }} />
            <button type="button" onClick={() => editor.chain().focus().toggleBulletList().run()}
              className="p-1.5 rounded-md cursor-pointer hover:opacity-85" style={toolBtn(editor.isActive('bulletList'))} title="Bullet List">
              <List size={15} />
            </button>
            <button type="button" onClick={() => editor.chain().focus().toggleOrderedList().run()}
              className="p-1.5 rounded-md cursor-pointer hover:opacity-85" style={toolBtn(editor.isActive('orderedList'))} title="Ordered List">
              <ListOrdered size={15} />
            </button>
            <button type="button" onClick={() => editor.chain().focus().toggleBlockquote().run()}
              className="p-1.5 rounded-md cursor-pointer hover:opacity-85" style={toolBtn(editor.isActive('blockquote'))} title="Blockquote">
              <Quote size={15} />
            </button>
            <button type="button" onClick={() => editor.chain().focus().toggleCodeBlock().run()}
              className="p-1.5 rounded-md cursor-pointer hover:opacity-85" style={toolBtn(editor.isActive('codeBlock'))} title="Code Block">
              <FileCode2 size={15} />
            </button>
            <button type="button" onClick={() => editor.chain().focus().insertTable({ rows: 3, cols: 3, withHeaderRow: true }).run()}
              className="p-1.5 rounded-md cursor-pointer hover:opacity-85" style={toolBtn(editor.isActive('table'))} title="Insert Table">
              <TableIcon size={15} />
            </button>
            <button type="button" onClick={handleSetLink}
              className="p-1.5 rounded-md cursor-pointer hover:opacity-85" style={toolBtn(editor.isActive('link'))} title="Insert Link">
              <Link2 size={15} />
            </button>
            <span className="h-4 w-px mx-1" style={{ background: 'var(--color-border)' }} />
          </>
        )}

        {/* @ Reference Inserter */}
        <div className="relative">
          <button
            type="button"
            onClick={openMentionPicker}
            className="inline-flex items-center gap-1 px-2 py-1 rounded-md text-xs font-medium cursor-pointer"
            style={{
              background: mentionOpen ? 'var(--color-primary)' : 'var(--color-primary-bg)',
              color: mentionOpen ? '#fff' : 'var(--color-primary)',
            }}
            title="Insert link to a Document, Agent handbook, or Skill handbook"
          >
            <AtSign size={13} /> Reference
          </button>

          {mentionOpen && (
            <div
              className="absolute left-0 top-full mt-1.5 w-80 rounded-xl border shadow-xl z-30 overflow-hidden"
              style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}
            >
              <div className="p-2 border-b flex items-center gap-1.5" style={{ borderColor: 'var(--color-border)' }}>
                <Search size={13} style={{ color: 'var(--color-text-muted)' }} />
                <input
                  autoFocus
                  value={mentionQuery}
                  onChange={e => setMentionQuery(e.target.value)}
                  placeholder="Search docs, agents, skills..."
                  className="flex-1 text-xs bg-transparent outline-none"
                  style={{ color: 'var(--color-text)' }}
                />
                <button type="button" onClick={() => setMentionOpen(false)} className="cursor-pointer" style={{ color: 'var(--color-text-muted)' }}>
                  <X size={13} />
                </button>
              </div>
              <div className="flex border-b text-xs" style={{ borderColor: 'var(--color-border)' }}>
                {([
                  ['doc', 'Docs', FileText],
                  ['agent', 'Agents', Bot],
                  ['skill', 'Skills', Sparkles],
                ] as const).map(([key, label, Icon]) => (
                  <button
                    key={key}
                    type="button"
                    onClick={() => setMentionTab(key)}
                    className="flex-1 py-1.5 flex items-center justify-center gap-1 cursor-pointer border-b-2 transition-colors"
                    style={{
                      borderColor: mentionTab === key ? 'var(--color-primary)' : 'transparent',
                      color: mentionTab === key ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                    }}
                  >
                    <Icon size={12} /> {label}
                  </button>
                ))}
              </div>
              <div className="max-h-56 overflow-y-auto p-1">
                {filteredRefs.length === 0 ? (
                  <div className="py-6 text-center text-xs" style={{ color: 'var(--color-text-muted)' }}>
                    No matches
                  </div>
                ) : (
                  filteredRefs.map(item => (
                    <button
                      key={`${item.kind}:${item.href}`}
                      type="button"
                      onClick={() => insertReference(item)}
                      className="w-full text-left px-2.5 py-1.5 rounded-lg hover:bg-[var(--color-bg-tertiary)] cursor-pointer"
                    >
                      <div className="text-xs font-medium truncate" style={{ color: 'var(--color-text)' }}>
                        {item.label}
                      </div>
                      {item.subtitle && (
                        <div className="text-[11px] truncate" style={{ color: 'var(--color-text-muted)' }}>
                          {item.subtitle}
                        </div>
                      )}
                    </button>
                  ))
                )}
              </div>
            </div>
          )}
        </div>

        {/* Mode Switcher: WYSIWYG <-> Raw Markdown */}
        <div className="ml-auto flex items-center rounded-lg border overflow-hidden text-xs" style={{ borderColor: 'var(--color-border)' }}>
          <button
            type="button"
            onClick={() => onModeChange('wysiwyg')}
            className="px-2.5 py-1 cursor-pointer transition-colors"
            style={{
              background: mode === 'wysiwyg' ? 'var(--color-primary-bg)' : 'transparent',
              color: mode === 'wysiwyg' ? 'var(--color-primary)' : 'var(--color-text-secondary)',
              fontWeight: mode === 'wysiwyg' ? 600 : 400,
            }}
          >
            Rich Text
          </button>
          <button
            type="button"
            onClick={() => onModeChange('source')}
            className="px-2.5 py-1 cursor-pointer transition-colors inline-flex items-center gap-1"
            style={{
              background: mode === 'source' ? 'var(--color-primary-bg)' : 'transparent',
              color: mode === 'source' ? 'var(--color-primary)' : 'var(--color-text-secondary)',
              fontWeight: mode === 'source' ? 600 : 400,
            }}
          >
            <Code2 size={12} /> Markdown
          </button>
        </div>
      </div>

      {/* Editor Surface */}
      {mode === 'wysiwyg' ? (
        <div
          data-testid="knowledge-wysiwyg-surface"
          className="knowledge-editor rounded-xl border px-5 py-4"
          style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}
        >
          <EditorContent editor={editor} />
        </div>
      ) : (
        <div className="space-y-1.5">
          <div
            data-testid="knowledge-source-surface"
            className="rounded-xl border overflow-hidden"
            style={{ height: '420px', borderColor: 'var(--color-border)' }}
          >
            <CodeMirrorEditor
              value={value}
              filename="document.md"
              onChange={next => {
                lastEmittedRef.current = next;
                onChange(next);
              }}
            />
          </div>
          <div className="text-[11px]" style={{ color: 'var(--color-text-muted)' }}>
            Stored verbatim as pure Markdown for server Agents and core-ai-cli.
          </div>
        </div>
      )}
    </div>
  );
}
