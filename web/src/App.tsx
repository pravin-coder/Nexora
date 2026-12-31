import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Cloud, HardDrive, Image as ImageIcon, LogOut, Menu, Shield, Trash2, X } from 'lucide-react';
import { api, formatBytes, type UserProfile } from './lib/api';
import { AuthScreen } from './components/AuthScreen';
import { DriveView } from './components/DriveView';
import { PhotosView } from './components/PhotosView';
import { AdminDashboard } from './components/AdminDashboard';

type Tab = 'drive' | 'photos' | 'trash' | 'admin';

export default function App() {
  const queryClient = useQueryClient();
  const [tab, setTab] = useState<Tab>('drive');
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const [localUser, setLocalUser] = useState<UserProfile | null>(null);

  const { data: fetchedUser, isLoading } = useQuery({
    queryKey: ['me'],
    queryFn: () => api.me(),
    enabled: localUser === null,
    retry: false,
  });

  const user = localUser ?? fetchedUser ?? null;

  async function refreshUser() {
    try {
      const updated = await api.me();
      setLocalUser(updated);
    } catch {
      setLocalUser(null);
    }
  }

  async function handleLogout() {
    await api.logout();
    setLocalUser(null);
    setTab('drive');
    queryClient.clear();
  }

  if (isLoading && !user) {
    return (
      <div className="min-h-screen flex items-center justify-center bg-slate-950 text-slate-400 text-sm">
        Connecting to Nexora...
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

  const usedPct = user.quotaBytes > 0 ? Math.min(100, Math.round((user.usedBytes / user.quotaBytes) * 100)) : 0;

  return (
    <div className="h-screen flex flex-col md:flex-row bg-slate-950 text-slate-100 overflow-hidden">
      {/* Mobile Header */}
      <header className="md:hidden flex items-center justify-between px-4 py-3 border-b border-slate-800 bg-slate-900/70 shrink-0">
        <button
          type="button"
          onClick={() => setSidebarOpen(true)}
          className="rounded-lg p-1.5 text-slate-300 hover:bg-slate-800 hover:text-white"
          aria-label="Open navigation menu"
        >
          <Menu className="h-5 w-5" />
        </button>
        <div className="flex items-center gap-2">
          <Cloud className="h-5 w-5 text-sky-400" />
          <span className="text-sm font-bold text-white">Nexora</span>
        </div>
        <span className="w-8" aria-hidden="true" />
      </header>

      {/* Mobile Backdrop */}
      {sidebarOpen && (
        <div
          className="fixed inset-0 z-40 bg-black/60 md:hidden"
          onClick={() => setSidebarOpen(false)}
          aria-hidden="true"
        />
      )}

      {/* Sidebar */}
      <aside
        className={`fixed inset-y-0 left-0 z-50 w-60 shrink-0 border-r border-slate-800 bg-slate-900 md:bg-slate-900/50 flex flex-col transition-transform duration-200 md:static md:translate-x-0 md:visible ${
          sidebarOpen ? 'translate-x-0 visible' : '-translate-x-full invisible'
        }`}
      >
        <div className="flex items-center justify-between gap-2 px-5 py-4 border-b border-slate-800">
          <div className="flex items-center gap-2.5 min-w-0">
            <div className="h-9 w-9 rounded-lg bg-sky-500/15 border border-sky-500/30 flex items-center justify-center text-sky-400 shrink-0">
              <Cloud className="h-5 w-5" />
            </div>
            <div className="min-w-0">
              <h1 className="text-base font-bold text-white leading-tight">Nexora</h1>
              <p className="text-[11px] text-slate-500 truncate">{user.displayName}</p>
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

        <nav className="flex-1 p-3 space-y-1">
          <NavButton
            active={tab === 'drive'}
            onClick={() => selectTab('drive')}
            icon={<HardDrive className="h-4 w-4" />}
            label="My Drive"
          />
          <NavButton
            active={tab === 'photos'}
            onClick={() => selectTab('photos')}
            icon={<ImageIcon className="h-4 w-4" />}
            label="Photos"
          />
          <NavButton
            active={tab === 'trash'}
            onClick={() => selectTab('trash')}
            icon={<Trash2 className="h-4 w-4" />}
            label="Trash"
          />
          {user.role === 'ROLE_ADMIN' && (
            <NavButton
              active={tab === 'admin'}
              onClick={() => selectTab('admin')}
              icon={<Shield className="h-4 w-4 text-amber-400" />}
              label="Admin"
            />
          )}
        </nav>

        {/* Storage Quota & Logout */}
        <div className="p-4 border-t border-slate-800 space-y-3">
          <div>
            <div className="flex justify-between text-[11px] text-slate-400 mb-1.5">
              <span>Storage</span>
              <span>{usedPct}%</span>
            </div>
            <div className="h-1.5 w-full rounded-full bg-slate-800 overflow-hidden">
              <div
                className={`h-full transition-all ${usedPct > 90 ? 'bg-rose-500' : 'bg-sky-500'}`}
                style={{ width: `${usedPct}%` }}
              />
            </div>
            <p className="text-[11px] text-slate-500 mt-1.5">
              {formatBytes(user.usedBytes)} of {formatBytes(user.quotaBytes)}
            </p>
          </div>

          <button
            type="button"
            onClick={handleLogout}
            className="w-full flex items-center justify-center gap-2 rounded-lg border border-slate-800 bg-slate-900 hover:bg-slate-800 py-1.5 text-xs text-slate-300 transition"
          >
            <LogOut className="h-3.5 w-3.5" />
            Sign out
          </button>
        </div>
      </aside>

      {/* Main Content */}
      <main className="flex-1 min-w-0 flex flex-col">
        {tab === 'drive' && <DriveView onUserStatsChange={refreshUser} />}
        {tab === 'trash' && <DriveView trashed onUserStatsChange={refreshUser} />}
        {tab === 'photos' && <PhotosView />}
        {tab === 'admin' && user.role === 'ROLE_ADMIN' && <AdminDashboard />}
      </main>
    </div>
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
      className={`w-full flex items-center gap-2.5 rounded-lg px-3 py-2 text-sm font-medium transition ${
        active
          ? 'bg-sky-500/15 text-sky-300 border border-sky-500/25'
          : 'text-slate-400 hover:bg-slate-800/70 hover:text-slate-200 border border-transparent'
      }`}
    >
      {icon}
      <span>{label}</span>
    </button>
  );
}
