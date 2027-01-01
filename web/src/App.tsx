import { useCallback, useEffect, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Cloud,
  HardDrive,
  Image as ImageIcon,
  KeyRound,
  LogOut,
  Menu,
  Moon,
  Music,
  Settings,
  Shield,
  Sun,
  Trash2,
  X,
} from 'lucide-react';
import { api, formatBytes, type UserProfile } from './lib/api';
import { AuthScreen } from './components/AuthScreen';
import { DriveView } from './components/DriveView';
import { PhotosView } from './components/PhotosView';
import { AudioView } from './components/AudioView';
import { SettingsView } from './components/SettingsView';
import { AdminDashboard } from './components/AdminDashboard';
import { Modal } from './components/Modal';
import { useToast } from './components/Toast';
import { UploadQueueProvider } from './components/UploadQueue';

type Tab = 'drive' | 'photos' | 'audio' | 'trash' | 'settings' | 'admin';

const THEME_STORAGE_KEY = 'nexora_theme';

function readInitialTheme(): 'dark' | 'light' {
  try {
    const saved = localStorage.getItem(THEME_STORAGE_KEY);
    if (saved === 'light' || saved === 'dark') return saved;
  } catch {
    // ignore storage restrictions
  }
  return 'light';
}

export default function App() {
  const queryClient = useQueryClient();
  const { notify } = useToast();

  const [tab, setTab] = useState<Tab>('drive');
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const [localUser, setLocalUser] = useState<UserProfile | null>(null);
  const [theme, setTheme] = useState<'dark' | 'light'>(readInitialTheme);
  const [uploadConcurrency, setUploadConcurrency] = useState<number>(1);

  useEffect(() => {
    document.documentElement.dataset.theme = theme;
    try {
      localStorage.setItem(THEME_STORAGE_KEY, theme);
    } catch {
      // ignore storage errors
    }
  }, [theme]);

  // Account security modal
  const [passwordModalOpen, setPasswordModalOpen] = useState(false);
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [securityBusy, setSecurityBusy] = useState(false);

  const { data: fetchedUser, isLoading } = useQuery({
    queryKey: ['me'],
    queryFn: () => api.me(),
    enabled: localUser === null,
    retry: false,
  });

  const user = localUser ?? fetchedUser ?? null;

  const { data: userSettings } = useQuery({
    queryKey: ['settings'],
    queryFn: () => api.getSettings(),
    enabled: user !== null,
    staleTime: 60_000,
  });

  useEffect(() => {
    if (!userSettings) return;
    setTheme(userSettings.theme);
    setUploadConcurrency(userSettings.uploadConcurrency);
  }, [userSettings]);

  const toggleThemeQuick = useCallback(() => {
    const next: 'dark' | 'light' = theme === 'dark' ? 'light' : 'dark';
    setTheme(next);
    if (user) {
      void api.updateSettings({ theme: next }).then((updated) => {
        queryClient.setQueryData(['settings'], updated);
      }).catch(() => {
        // Keep local theme choice even if offline.
      });
    }
  }, [theme, user, queryClient]);

  const refreshUser = useCallback(async () => {
    try {
      const updated = await api.me();
      setLocalUser(updated);
    } catch {
      setLocalUser(null);
    }
  }, []);

  const handleFileUploaded = useCallback(() => {
    void queryClient.invalidateQueries({ queryKey: ['files'] });
    void queryClient.invalidateQueries({ queryKey: ['photos'] });
    void queryClient.invalidateQueries({ queryKey: ['audio'] });
    void refreshUser();
  }, [queryClient, refreshUser]);

  async function handleLogout() {
    await api.logout();
    setLocalUser(null);
    setTab('drive');
    queryClient.clear();
  }

  async function handleLogoutAll() {
    setSecurityBusy(true);
    try {
      await api.logoutAll();
      setLocalUser(null);
      setTab('drive');
      setPasswordModalOpen(false);
      queryClient.clear();
      notify('info', 'Signed out from all devices');
    } catch (err) {
      notify('error', 'Failed to sign out all devices', err instanceof Error ? err.message : undefined);
    } finally {
      setSecurityBusy(false);
    }
  }

  async function handleChangePassword() {
    if (newPassword.length < 8) {
      notify('error', 'New password must be at least 8 characters');
      return;
    }
    if (newPassword !== confirmPassword) {
      notify('error', 'New passwords do not match');
      return;
    }
    setSecurityBusy(true);
    try {
      const res = await api.changePassword(currentPassword, newPassword);
      setLocalUser(res.user);
      setPasswordModalOpen(false);
      setCurrentPassword('');
      setNewPassword('');
      setConfirmPassword('');
      notify('success', 'Password updated', 'Other devices were signed out.');
    } catch (err) {
      notify('error', 'Password change failed', err instanceof Error ? err.message : undefined);
    } finally {
      setSecurityBusy(false);
    }
  }

  if (isLoading && !user) {
    return (
      <div className="min-h-screen nx-canvas flex flex-col items-center justify-center gap-3 text-slate-400 text-sm">
        <div className="h-11 w-11 rounded-2xl bg-sky-500/15 border border-sky-500/30 flex items-center justify-center text-sky-400 animate-pulse">
          <Cloud className="h-6 w-6" />
        </div>
        <p className="text-xs tracking-wide text-slate-500">Connecting to Nexora...</p>
      </div>
    );
  }

  if (!user) {
    return <AuthScreen onAuthenticated={(u) => setLocalUser(u)} />;
  }

  const selectTab = (next: Tab) => {
    setTab(next);
    setSidebarOpen(false);
  };

  const usedPct =
    user.quotaBytes > 0 ? Math.min(100, Math.round((user.usedBytes / user.quotaBytes) * 100)) : 0;

  return (
    <UploadQueueProvider onFileUploaded={handleFileUploaded} maxConcurrency={uploadConcurrency}>
      <div className="h-screen flex flex-col md:flex-row nx-canvas text-slate-100 overflow-hidden">
        {/* Mobile Header */}
        <header className="md:hidden flex items-center justify-between px-4 py-3 nx-safe-top border-b border-slate-800/80 bg-[#0b0f18]/90 backdrop-blur shrink-0">
          <button
            type="button"
            onClick={() => setSidebarOpen(true)}
            className="rounded-xl p-1.5 text-slate-300 hover:bg-slate-800 hover:text-white transition"
            aria-label="Open navigation menu"
          >
            <Menu className="h-5 w-5" />
          </button>
          <div className="flex items-center gap-2">
            <Cloud className="h-5 w-5 text-sky-400" />
            <span className="text-sm font-bold text-white">Nexora</span>
          </div>
          <button
            type="button"
            onClick={toggleThemeQuick}
            className="rounded-xl p-1.5 text-slate-300 hover:bg-slate-800 hover:text-white transition"
            aria-label={theme === 'dark' ? 'Switch to light mode' : 'Switch to dark mode'}
          >
            {theme === 'dark' ? <Sun className="h-4 w-4 text-amber-400" /> : <Moon className="h-4 w-4 text-sky-500" />}
          </button>
        </header>

        {/* Mobile Backdrop */}
        {sidebarOpen && (
          <div
            className="fixed inset-0 z-40 bg-black/65 backdrop-blur-xs md:hidden"
            onClick={() => setSidebarOpen(false)}
            aria-hidden="true"
          />
        )}

        {/* Enterprise Sidebar */}
        <aside
          className={`fixed inset-y-0 left-0 z-50 w-64 shrink-0 border-r border-slate-800/80 bg-[#0b0f18] flex flex-col transition-transform duration-200 md:static md:translate-x-0 md:visible ${
            sidebarOpen ? 'translate-x-0 visible' : '-translate-x-full invisible'
          }`}
        >
          {/* Brand */}
          <div className="flex items-center justify-between gap-2 px-5 py-4 border-b border-slate-800/80">
            <div className="flex items-center gap-3 min-w-0">
              <div className="h-9 w-9 rounded-xl bg-gradient-to-br from-sky-500/25 to-indigo-500/25 border border-sky-400/30 flex items-center justify-center text-sky-300 shrink-0 shadow">
                <Cloud className="h-5 w-5" />
              </div>
              <div className="min-w-0">
                <h1 className="text-sm font-bold text-white leading-tight tracking-tight">Nexora</h1>
                <p className="text-[10px] uppercase tracking-wider text-sky-400/80 font-semibold">
                  Cloud Workspace
                </p>
              </div>
            </div>
            <button
              type="button"
              onClick={() => setSidebarOpen(false)}
              className="md:hidden rounded-lg p-1 text-slate-400 hover:bg-slate-800 hover:text-white"
              aria-label="Close navigation menu"
            >
              <X className="h-4 w-4" />
            </button>
          </div>

          {/* Nav Groups */}
          <nav className="flex-1 overflow-y-auto p-3 space-y-5">
            <div>
              <p className="px-3 mb-1.5 text-[10px] font-semibold uppercase tracking-wider text-slate-500">
                Workspace
              </p>
              <div className="space-y-1">
                <NavButton
                  active={tab === 'drive'}
                  onClick={() => selectTab('drive')}
                  icon={<HardDrive className="h-4 w-4" />}
                  label="Files / Drive"
                />
                <NavButton
                  active={tab === 'photos'}
                  onClick={() => selectTab('photos')}
                  icon={<ImageIcon className="h-4 w-4" />}
                  label="Photos / Videos"
                />
                <NavButton
                  active={tab === 'audio'}
                  onClick={() => selectTab('audio')}
                  icon={<Music className="h-4 w-4" />}
                  label="Audio"
                />
                <NavButton
                  active={tab === 'trash'}
                  onClick={() => selectTab('trash')}
                  icon={<Trash2 className="h-4 w-4" />}
                  label="Trash"
                />
                <NavButton
                  active={tab === 'settings'}
                  onClick={() => selectTab('settings')}
                  icon={<Settings className="h-4 w-4" />}
                  label="Settings"
                />
              </div>
            </div>

            {user.role === 'ROLE_ADMIN' && (
              <div>
                <p className="px-3 mb-1.5 text-[10px] font-semibold uppercase tracking-wider text-slate-500">
                  Administration
                </p>
                <div className="space-y-1">
                  <NavButton
                    active={tab === 'admin'}
                    onClick={() => selectTab('admin')}
                    icon={<Shield className="h-4 w-4 text-amber-400" />}
                    label="Admin Console"
                  />
                </div>
              </div>
            )}
          </nav>

          {/* Storage Quota + User Card */}
          <div className="p-4 border-t border-slate-800/80 space-y-3 bg-slate-950/30">
            <div className="rounded-xl border border-slate-800/80 bg-slate-900/50 p-3">
              <div className="flex justify-between text-[11px] text-slate-300 font-medium mb-1.5 tabular-nums">
                <span>Storage</span>
                <span className={usedPct > 90 ? 'text-rose-400' : 'text-sky-400'}>{usedPct}%</span>
              </div>
              <div className="h-1.5 w-full rounded-full bg-slate-800 overflow-hidden">
                <div
                  className={`h-full transition-all duration-300 ${
                    usedPct > 90 ? 'bg-rose-500' : usedPct > 75 ? 'bg-amber-500' : 'bg-gradient-to-r from-sky-500 to-blue-500'
                  }`}
                  style={{ width: `${usedPct}%` }}
                />
              </div>
              <p className="text-[10px] text-slate-500 mt-1.5 tabular-nums">
                {formatBytes(user.usedBytes)} of {formatBytes(user.quotaBytes)}
              </p>
            </div>

            <div className="flex items-center gap-2.5 px-1">
              <div className="h-8 w-8 rounded-full bg-gradient-to-br from-sky-500/30 to-indigo-500/30 border border-sky-400/25 flex items-center justify-center text-xs font-bold text-sky-200 shrink-0">
                {user.displayName.charAt(0).toUpperCase()}
              </div>
              <div className="min-w-0 flex-1">
                <p className="text-xs font-semibold text-white truncate">{user.displayName}</p>
                <p className="text-[10px] text-slate-500 truncate">{user.email}</p>
              </div>
            </div>

            <div className="grid grid-cols-3 gap-1.5">
              <button
                type="button"
                onClick={toggleThemeQuick}
                className="flex items-center justify-center gap-1 rounded-xl border border-slate-800 bg-slate-900 hover:bg-slate-800 py-1.5 text-[11px] font-medium text-slate-300 transition"
                title={theme === 'dark' ? 'Switch to light mode' : 'Switch to dark mode'}
              >
                {theme === 'dark' ? <Sun className="h-3.5 w-3.5 text-amber-400" /> : <Moon className="h-3.5 w-3.5 text-sky-500" />}
              </button>
              <button
                type="button"
                onClick={() => {
                  setCurrentPassword('');
                  setNewPassword('');
                  setConfirmPassword('');
                  setPasswordModalOpen(true);
                }}
                className="flex items-center justify-center gap-1 rounded-xl border border-slate-800 bg-slate-900 hover:bg-slate-800 py-1.5 text-[11px] font-medium text-slate-300 transition"
                title="Security"
              >
                <KeyRound className="h-3.5 w-3.5" />
              </button>
              <button
                type="button"
                onClick={() => void handleLogout()}
                className="flex items-center justify-center gap-1 rounded-xl border border-slate-800 bg-slate-900 hover:bg-rose-500/15 hover:border-rose-500/30 hover:text-rose-200 py-1.5 text-[11px] font-medium text-slate-300 transition"
                title="Sign out"
              >
                <LogOut className="h-3.5 w-3.5" />
              </button>
            </div>
          </div>
        </aside>

        {/* Main View */}
        <main className="flex-1 min-w-0 flex flex-col overflow-hidden">
          {tab === 'drive' && <DriveView onUserStatsChange={refreshUser} />}
          {tab === 'trash' && <DriveView trashed onUserStatsChange={refreshUser} />}
          {tab === 'photos' && <PhotosView />}
          {tab === 'audio' && <AudioView />}
          {tab === 'settings' && (
            <SettingsView
              user={user}
              theme={theme}
              onThemeChange={setTheme}
              uploadConcurrency={uploadConcurrency}
              onUploadConcurrencyChange={setUploadConcurrency}
              onOpenSecurityModal={() => {
                setCurrentPassword('');
                setNewPassword('');
                setConfirmPassword('');
                setPasswordModalOpen(true);
              }}
              onLogoutAll={() => void handleLogoutAll()}
            />
          )}
          {tab === 'admin' && user.role === 'ROLE_ADMIN' && <AdminDashboard />}
        </main>
      </div>

      {/* Account Security Modal */}
      <Modal
        open={passwordModalOpen}
        onClose={() => setPasswordModalOpen(false)}
        title="Account security"
        subtitle={user.email}
      >
        <div className="space-y-5">
          <form
            onSubmit={(e) => {
              e.preventDefault();
              void handleChangePassword();
            }}
            className="space-y-3"
          >
            <label className="block">
              <span className="text-xs font-medium text-slate-300">Current password</span>
              <input
                type="password"
                required
                value={currentPassword}
                onChange={(e) => setCurrentPassword(e.target.value)}
                className="mt-1 w-full rounded-xl border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-white focus:border-sky-500 focus:outline-none"
              />
            </label>
            <label className="block">
              <span className="text-xs font-medium text-slate-300">New password</span>
              <input
                type="password"
                required
                minLength={8}
                value={newPassword}
                onChange={(e) => setNewPassword(e.target.value)}
                className="mt-1 w-full rounded-xl border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-white focus:border-sky-500 focus:outline-none"
              />
            </label>
            <label className="block">
              <span className="text-xs font-medium text-slate-300">Confirm new password</span>
              <input
                type="password"
                required
                minLength={8}
                value={confirmPassword}
                onChange={(e) => setConfirmPassword(e.target.value)}
                className="mt-1 w-full rounded-xl border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-white focus:border-sky-500 focus:outline-none"
              />
            </label>
            <button
              type="submit"
              disabled={securityBusy}
              className="w-full rounded-xl bg-sky-500 hover:bg-sky-400 disabled:opacity-50 py-2 text-xs font-semibold text-slate-950 transition"
            >
              {securityBusy ? 'Updating...' : 'Update password'}
            </button>
          </form>

          <div className="border-t border-slate-800 pt-4">
            <p className="text-xs text-slate-400 mb-2">
              Revoke all active sessions and force sign-in on every device.
            </p>
            <button
              type="button"
              disabled={securityBusy}
              onClick={() => void handleLogoutAll()}
              className="w-full rounded-xl border border-rose-500/35 bg-rose-500/10 hover:bg-rose-500/20 py-2 text-xs font-semibold text-rose-200 transition"
            >
              Sign out from all devices
            </button>
          </div>
        </div>
      </Modal>
    </UploadQueueProvider>
  );
}

function NavButton({
  active,
  onClick,
  icon,
  label,
}: {
  active: boolean;
  onClick: () => void;
  icon: React.ReactNode;
  label: string;
}) {
  return (
    <button
      type="button"
      onClick={onClick}
      className={`w-full flex items-center gap-2.5 rounded-xl px-3 py-2 text-xs font-semibold transition ${
        active
          ? 'bg-sky-500/15 text-sky-300 border border-sky-500/25 shadow-sm'
          : 'text-slate-400 hover:bg-slate-800/60 hover:text-slate-200 border border-transparent'
      }`}
    >
      {icon}
      <span>{label}</span>
    </button>
  );
}
