import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { UserPlus } from 'lucide-react';
import { authApi } from '../../api/client';
import { useTheme } from '../../hooks/useTheme';
import NewYearAuthBackdrop from '../../components/new-year/NewYearAuthBackdrop';
import NewYearAuthControls from '../../components/new-year/NewYearAuthControls';
import { useNewYearTheme } from '../../components/new-year/useNewYearTheme';

export default function Register() {
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);
  const { dark, toggle } = useTheme();
  const { on: newYear } = useNewYearTheme();
  const navigate = useNavigate();

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!email.trim() || !password.trim()) return;
    if (password !== confirmPassword) {
      setError('Passwords do not match');
      return;
    }
    if (password.length < 6) {
      setError('Password must be at least 6 characters');
      return;
    }
    setError('');
    setLoading(true);
    try {
      await authApi.register(email, password, name || undefined);
      navigate('/login', { state: { registered: true } });
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Registration failed');
    } finally {
      setLoading(false);
    }
  };

  const inputStyle = {
    background: 'var(--color-bg-tertiary)',
    borderColor: 'var(--color-border)',
    color: 'var(--color-text)',
  };

  return (
    <div className={`min-h-screen flex items-center justify-center relative overflow-hidden px-4 py-10 ${newYear ? 'new-year-auth' : ''}`} style={{ background: 'var(--color-bg)' }}>
      <NewYearAuthBackdrop />
      <NewYearAuthControls dark={dark} onToggleDark={toggle} />
      <div className="w-full max-w-sm relative z-10">
        <div className={newYear ? 'new-year-auth-head' : 'text-center mb-8'}>
          <img
            src={dark || newYear ? '/logo-lockup-dark.svg' : '/logo-lockup.svg'}
            alt="core-ai"
            className="h-14 mx-auto mb-3"
          />
          <h1 className="text-xl font-semibold">Create Account</h1>
          <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
            {newYear ? 'Happy New Year! Sign up to get started' : 'Sign up to get started'}
          </p>
        </div>

        <form onSubmit={handleSubmit}
          className={`rounded-xl border p-6 space-y-4 ${newYear ? 'new-year-auth-card' : ''}`}
          style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>

          {error && (
            <div className="px-3 py-2 rounded-lg text-sm" style={{ background: '#ef444420', color: 'var(--color-error)' }}>
              {error}
            </div>
          )}

          <div>
            <label className="block text-sm font-medium mb-1">Name (optional)</label>
            <input type="text" value={name} onChange={e => setName(e.target.value)}
              className="w-full px-3 py-2.5 rounded-lg border text-sm outline-none"
              style={inputStyle}
              placeholder="Your name" />
          </div>

          <div>
            <label className="block text-sm font-medium mb-1">Email</label>
            <input type="email" value={email} onChange={e => setEmail(e.target.value)}
              className="w-full px-3 py-2.5 rounded-lg border text-sm outline-none"
              style={inputStyle}
              placeholder="you@example.com"
              autoFocus />
          </div>

          <div>
            <label className="block text-sm font-medium mb-1">Password</label>
            <input type="password" value={password} onChange={e => setPassword(e.target.value)}
              className="w-full px-3 py-2.5 rounded-lg border text-sm outline-none"
              style={inputStyle}
              placeholder="At least 6 characters" />
          </div>

          <div>
            <label className="block text-sm font-medium mb-1">Confirm Password</label>
            <input type="password" value={confirmPassword} onChange={e => setConfirmPassword(e.target.value)}
              className="w-full px-3 py-2.5 rounded-lg border text-sm outline-none"
              style={inputStyle}
              placeholder="Re-enter your password" />
          </div>

          <button type="submit" disabled={loading || !email.trim() || !password.trim() || !confirmPassword.trim()}
            className="w-full flex items-center justify-center gap-2 px-4 py-2.5 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-50"
            style={{ background: 'var(--color-primary)' }}>
            <UserPlus size={16} />
            {loading ? 'Creating account...' : 'Create Account'}
          </button>

          <div className="text-center text-sm" style={{ color: 'var(--color-text-secondary)' }}>
            Already have an account?{' '}
            <Link to="/login" className="font-medium cursor-pointer" style={{ color: 'var(--color-primary)' }}>
              Sign in
            </Link>
          </div>
        </form>

        <p className={`text-xs text-center mt-4 ${newYear ? 'new-year-auth-note' : ''}`} style={{ color: 'var(--color-text-secondary)' }}>
          After registration, your account requires admin approval to activate.
        </p>
      </div>
    </div>
  );
}