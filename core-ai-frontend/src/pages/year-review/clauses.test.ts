import { describe, expect, it } from 'vitest';
import { clausesOf } from './clauses';

describe('clausesOf', () => {
  it('breaks a sentence where the voice does', () => {
    expect(clausesOf('从菜单文案到短片画面，你总想先看看它长什么样。')).toEqual(['从菜单文案到短片画面，', '你总想先看看它长什么样。']);
    expect(clausesOf('没有标点的一句')).toEqual(['没有标点的一句']);
    expect(clausesOf('')).toEqual(['']);
  });

  it('writes years out, because digits would lie on their side', () => {
    expect(clausesOf('愿 2027 年灵感来得早些，夜晚留给你自己。')[0]).toBe('愿二〇二七年灵感来得早些，');
    expect(clausesOf('2026年你常来')[0]).toBe('二〇二六年你常来');
  });
});
