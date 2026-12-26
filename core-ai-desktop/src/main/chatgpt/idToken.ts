// Verification of the ID token that names the account behind a sign-in (OpenID Connect Core, 3.1.3.7).
import { createPublicKey, verify } from 'node:crypto';

const CLOCK_SKEW_SECONDS = 60;

export interface SigningKey extends JsonWebKey {
  kid?: string;
}

export interface Identity {
  subject: string;
  email: string | null;
}

export function verifyIdToken(token: string, keys: SigningKey[], expected: { issuer: string; clientId: string; nonce: string }, now: number): Identity {
  const parts = token.split('.');
  if (parts.length !== 3) throw new Error('the ID token is malformed');
  const header = decode(parts[0]);
  const claims = decode(parts[1]);
  // The algorithm is fixed here: a token must not choose how it is checked.
  if (header.alg !== 'RS256') throw new Error('the ID token is signed with an unexpected algorithm');
  const key = keys.find((candidate) => candidate.kid === header.kid && candidate.kty === 'RSA');
  if (!key) throw new Error('the ID token is signed with an unknown key');
  if (!verify('RSA-SHA256', Buffer.from(`${parts[0]}.${parts[1]}`), createPublicKey({ key, format: 'jwk' }), Buffer.from(parts[2], 'base64url'))) {
    throw new Error('the ID token signature is not valid');
  }
  const audience = Array.isArray(claims.aud) ? claims.aud : [claims.aud];
  if (claims.iss !== expected.issuer) throw new Error('the ID token comes from another issuer');
  if (!audience.includes(expected.clientId)) throw new Error('the ID token was issued to another app');
  if (typeof claims.exp !== 'number' || claims.exp + CLOCK_SKEW_SECONDS < now / 1000) throw new Error('the ID token has expired');
  if (claims.nonce !== expected.nonce) throw new Error('the ID token belongs to another sign-in');
  if (typeof claims.sub !== 'string' || !claims.sub) throw new Error('the ID token names no account');
  return { subject: claims.sub, email: typeof claims.email === 'string' ? claims.email : null };
}

function decode(part: string): Record<string, unknown> {
  try {
    const value: unknown = JSON.parse(Buffer.from(part, 'base64url').toString('utf8'));
    if (value && typeof value === 'object') return value as Record<string, unknown>;
  } catch {
    // reported below
  }
  throw new Error('the ID token is malformed');
}
