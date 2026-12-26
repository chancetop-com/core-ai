import { Link } from 'react-router-dom';
import { ShieldAlert } from 'lucide-react';

/** Shown instead of the login or authorize page when the link carries an unsafe callback. */
export default function InvalidCallback() {
  return (
    <div className="min-h-screen flex items-center justify-center px-4" style={{ background: 'var(--color-bg)' }}>
      <div role="alert" className="w-full max-w-md rounded-xl border p-6 text-center space-y-3"
           style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
        <ShieldAlert size={32} className="mx-auto" style={{ color: 'var(--color-error)' }} />
        <h1 className="text-xl font-semibold" style={{ color: 'var(--color-text)' }}>
          Invalid callback address
        </h1>
        <p className="text-sm" style={{ color: 'var(--color-text-secondary)' }}>
          This link asks to send your API key to an address that is not a local address on this computer.
          The request was blocked and nothing was sent.
        </p>
        <p className="text-sm" style={{ color: 'var(--color-text-secondary)' }}>
          To sign in to the CLI or desktop app, start again from that app.
        </p>
        <Link to="/" className="inline-block text-sm font-medium" style={{ color: 'var(--color-primary)' }}>
          Go to core-ai
        </Link>
      </div>
    </div>
  );
}
