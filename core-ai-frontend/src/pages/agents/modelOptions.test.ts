import { describe, expect, it } from 'vitest';
import { isChatModel } from './modelOptions';

describe('isChatModel', () => {
  it('includes responses-only models', () => {
    expect(isChatModel({ endpointTypes: ['responses'] })).toBe(true);
  });

  it('includes chat.completions-only models', () => {
    expect(isChatModel({ endpointTypes: ['chat.completions'] })).toBe(true);
  });

  it('includes models with missing or empty endpointTypes', () => {
    expect(isChatModel({})).toBe(true);
    expect(isChatModel({ endpointTypes: undefined })).toBe(true);
    expect(isChatModel({ endpointTypes: null })).toBe(true);
    expect(isChatModel({ endpointTypes: [] })).toBe(true);
  });

  it('excludes image.generations-only models', () => {
    expect(isChatModel({ endpointTypes: ['image.generations'] })).toBe(false);
  });

  it('returns false safely for null or undefined input', () => {
    expect(isChatModel(null)).toBe(false);
    expect(isChatModel(undefined)).toBe(false);
  });
});
