import { useEffect, useState, type FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  Cloud,
  Eye,
  EyeOff,
  HardDrive,
  Lock,
  LogIn,
  Mail,
  ShieldCheck,
  User as UserIcon,
  Zap,
} from 'lucide-react';
import { api, type UserProfile } from '../lib/api';

interface AuthScreenProps {
  onAuthenticated: (user: UserProfile) => void;
}

export function AuthScreen({ onAuthenticated }: AuthScreenProps) {
  const [mode, setMode] = useState<'login' | 'register'>('login');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [displayName, setDisplayName] = useState('');
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);

  const { data: ssoStatus } = useQuery({
    queryKey: ['sso-status'],
    queryFn: () => api.ssoStatus(),
    staleTime: 60_000,
    retry: false,
  });

  useEffect(() => {
    const params = new URLSearchParams(window.location.search);
    const ssoError = params.get('sso_error');
    if (ssoError) {
      setError(ssoError);
      params.delete('sso_error');
      const next = params.toString();
      window.history.replaceState({}, '', `${window.location.pathname}${next ? `?${next}` : ''}`);
    }
  }, []);

  async function handleSubmit(e: FormEvent) {
    e.preventDefault();
    setError('');
    setLoading(true);
    try {
      const res =
        mode === 'login'
          ? await api.login(email.trim(), password)
          : await api.register(email.trim(), password, displayName.trim());
      onAuthenticated(res.user);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Authentication failed');
    } finally {
      setLoading(false);
    }
  }

  return (
    <div className="min-h-screen nx-canvas flex items-center justify-center p-4 lg:p-8">
      <div className="w-full max-w-5xl grid grid-cols-1 lg:grid-cols-12 rounded-3xl border border-slate-800/80 bg-[#0d121c]/90 shadow-2xl overflow-hidden backdrop-blur-xl">
        {/* Left Enterprise Showcase Panel */}
        <div className="nx-auth-showcase hidden lg:flex lg:col-span-6 flex-col justify-between p-10 bg-gradient-to-br from-slate-900 via-[#0f172a] to-[#0a1628] border-r border-slate-800/80 relative overflow-hidden">
          <div className="pointer-events-none absolute -top-24 -left-24 h-72 w-72 rounded-full bg-sky-500/15 blur-3xl" />
          <div className="pointer-events-none absolute -bottom-24 -right-24 h-72 w-72 rounded-full bg-indigo-500/15 blur-3xl" />

          <div className="relative z-10 flex items-center gap-3">
            <div className="h-11 w-11 rounded-2xl bg-gradient-to-br from-sky-500/25 to-indigo-500/25 border border-sky-400/30 flex items-center justify-center text-sky-300 shadow-lg">
              <Cloud className="h-6 w-6" />
            </div>
            <div>
              <h1 className="text-xl font-bold tracking-tight text-white">Nexora</h1>
              <p className="text-[11px] uppercase tracking-widest text-sky-400/80 font-semibold">
                Enterprise Cloud Workspace
              </p>
            </div>
          </div>

          <div className="relative z-10 my-12 space-y-6">
            <h2 className="text-3xl font-bold tracking-tight text-white leading-tight">
              Private storage built for speed, reliability &amp; control.
            </h2>
            <p className="text-sm text-slate-400 leading-relaxed">
              Manage documents, media timelines, and multi-file resumable uploads inside your own
              isolated server vault—with zero third-party lock-in.
            </p>

            <div className="space-y-4 pt-2">
              <FeatureRow
                icon={<Zap className="h-4 w-4 text-sky-400" />}
                title="Resumable Multi-File Queue"
                desc="Upload batches of files safely with chunking, automatic retries, and live progress tracking."
              />
              <FeatureRow
                icon={<ShieldCheck className="h-4 w-4 text-emerald-400" />}
                title="Strict Tenant Isolation"
                desc="Every account operates in an isolated UUID storage root with token revocation & audit logs."
              />
              <FeatureRow
                icon={<HardDrive className="h-4 w-4 text-indigo-400" />}
                title="Self-Hosted Performance"
                desc="SQLite WAL persistence, adaptive thumbnail pipelines, and HTTP Range media streaming."
              />
            </div>
          </div>

          <div className="relative z-10 flex items-center justify-between text-[11px] text-slate-500 pt-6 border-t border-slate-800/70">
            <span>End-to-end session security</span>
            <span>Nexora v2.0</span>
          </div>
        </div>

        {/* Right Auth Form */}
        <div className="lg:col-span-6 p-7 sm:p-10 flex flex-col justify-center">
          <div className="flex lg:hidden items-center gap-3 mb-7">
            <div className="h-10 w-10 rounded-xl bg-sky-500/15 border border-sky-500/30 flex items-center justify-center text-sky-400">
              <Cloud className="h-5 w-5" />
            </div>
            <div>
              <h1 className="text-xl font-bold tracking-tight text-white">Nexora</h1>
              <p className="text-xs text-slate-400">Nexora v2.0 | Enterprise Drive &amp; Photos</p>
            </div>
          </div>

          <div className="mb-6">
            <h2 className="text-xl font-semibold text-white">
              {mode === 'login' ? 'Welcome back' : 'Create your workspace'}
            </h2>
            <p className="mt-1 text-xs text-slate-400">
              {mode === 'login'
                ? 'Sign in to access your files, photos, and storage vault.'
                : 'Provision a private isolated drive in seconds.'}
            </p>
          </div>

          <div className="grid grid-cols-2 gap-1 rounded-xl bg-slate-950/90 border border-slate-800/80 p-1 mb-6">
            <button
              type="button"
              onClick={() => {
                setMode('login');
                setError('');
              }}
              className={`rounded-lg py-2 text-xs font-semibold transition ${
                mode === 'login'
                  ? 'bg-slate-800 text-white shadow'
                  : 'text-slate-400 hover:text-slate-200'
              }`}
            >
              Sign in
            </button>
            <button
              type="button"
              onClick={() => {
                setMode('register');
                setError('');
              }}
              className={`rounded-lg py-2 text-xs font-semibold transition ${
                mode === 'register'
                  ? 'bg-slate-800 text-white shadow'
                  : 'text-slate-400 hover:text-slate-200'
              }`}
            >
              Create account
            </button>
          </div>

          <form onSubmit={handleSubmit} className="space-y-4">
            {mode === 'register' && (
              <label className="block">
                <span className="text-xs font-medium text-slate-300">Display name</span>
                <div className="mt-1.5 relative">
                  <UserIcon className="h-4 w-4 text-slate-500 absolute left-3.5 top-1/2 -translate-y-1/2" />
                  <input
                    type="text"
                    required
                    value={displayName}
                    onChange={(e) => setDisplayName(e.target.value)}
                    placeholder="Alex Rivera"
                    autoComplete="name"
                    className="w-full rounded-xl border border-slate-700/80 bg-slate-950/80 pl-10 pr-3.5 py-2.5 text-sm text-white placeholder:text-slate-500 focus:border-sky-500 focus:ring-2 focus:ring-sky-500/20 focus:outline-none transition"
                  />
                </div>
              </label>
            )}

            <label className="block">
              <span className="text-xs font-medium text-slate-300">Email address</span>
              <div className="mt-1.5 relative">
                <Mail className="h-4 w-4 text-slate-500 absolute left-3.5 top-1/2 -translate-y-1/2" />
                <input
                  type="email"
                  required
                  value={email}
                  onChange={(e) => setEmail(e.target.value)}
                  placeholder="you@example.com"
                  autoComplete="email"
                  className="w-full rounded-xl border border-slate-700/80 bg-slate-950/80 pl-10 pr-3.5 py-2.5 text-sm text-white placeholder:text-slate-500 focus:border-sky-500 focus:ring-2 focus:ring-sky-500/20 focus:outline-none transition"
                />
              </div>
            </label>

            <label className="block">
              <span className="text-xs font-medium text-slate-300">Password</span>
              <div className="mt-1.5 relative">
                <Lock className="h-4 w-4 text-slate-500 absolute left-3.5 top-1/2 -translate-y-1/2" />
                <input
                  type={showPassword ? 'text' : 'password'}
                  required
                  minLength={8}
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  placeholder="At least 8 characters"
                  autoComplete={mode === 'login' ? 'current-password' : 'new-password'}
                  className="w-full rounded-xl border border-slate-700/80 bg-slate-950/80 pl-10 pr-10 py-2.5 text-sm text-white placeholder:text-slate-500 focus:border-sky-500 focus:ring-2 focus:ring-sky-500/20 focus:outline-none transition"
                />
                <button
                  type="button"
                  onClick={() => setShowPassword((s) => !s)}
                  className="absolute right-3 top-1/2 -translate-y-1/2 text-slate-500 hover:text-slate-300 transition"
                  aria-label={showPassword ? 'Hide password' : 'Show password'}
                >
                  {showPassword ? <EyeOff className="h-4 w-4" /> : <Eye className="h-4 w-4" />}
                </button>
              </div>
            </label>

            {error && (
              <div className="rounded-xl border border-rose-500/35 bg-rose-500/10 px-3.5 py-2.5 text-xs text-rose-200">
                {error}
              </div>
            )}

            <button
              type="submit"
              disabled={loading}
              className="w-full rounded-xl bg-gradient-to-r from-sky-500 to-blue-500 hover:from-sky-400 hover:to-blue-400 disabled:opacity-60 py-2.5 text-sm font-semibold text-white shadow-lg shadow-sky-500/20 transition"
            >
              {loading
                ? 'Authenticating...'
                : mode === 'login'
                  ? 'Sign in to Nexora'
                  : 'Create isolated drive'}
            </button>
          </form>

          {ssoStatus?.enabled && ssoStatus.configured && (
            <div className="mt-5 space-y-4">
              <div className="relative flex items-center">
                <div className="flex-grow border-t border-slate-800" />
                <span className="shrink-0 mx-3 text-[10px] uppercase tracking-wider text-slate-500">
                  Or continue with
                </span>
                <div className="flex-grow border-t border-slate-800" />
              </div>
              <a
                href={api.ssoStartUrl()}
                className="nx-sso-button w-full inline-flex items-center justify-center gap-2 rounded-xl py-2.5 text-xs font-semibold transition"
                aria-label={`Continue with ${ssoStatus.providerName}`}
              >
                <LogIn className="h-4 w-4" />
                Continue with {ssoStatus.providerName}
              </a>
            </div>
          )}

          <p className="mt-6 text-center text-[11px] text-slate-500">
            Protected with HttpOnly session cookies, rate limiting &amp; per-account isolation.
          </p>
        </div>
      </div>
    </div>
  );
}

function FeatureRow({
  icon,
  title,
  desc,
}: {
  icon: React.ReactNode;
  title: string;
  desc: string;
}) {
  return (
    <div className="flex items-start gap-3">
      <div className="mt-0.5 h-8 w-8 rounded-lg bg-slate-800/80 border border-slate-700/70 flex items-center justify-center shrink-0">
        {icon}
      </div>
      <div>
        <p className="text-sm font-semibold text-slate-100">{title}</p>
        <p className="text-xs text-slate-400 leading-relaxed">{desc}</p>
      </div>
    </div>
  );
}
