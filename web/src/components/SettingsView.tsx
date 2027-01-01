import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Bell,
  ChevronDown,
  Download,
  File as FileIcon,
  HardDrive,
  Image as ImageIcon,
  KeyRound,
  Loader2,
  LogOut,
  Moon,
  Music,
  Settings,
  Sun,
  UploadCloud,
  Video,
} from 'lucide-react';
import { api, formatBytes, type UserProfile } from '../lib/api';
import { useToast } from './Toast';

interface SettingsViewProps {
  user: UserProfile;
  theme: 'dark' | 'light';
  onThemeChange: (theme: 'dark' | 'light') => void;
  uploadConcurrency: number;
  onUploadConcurrencyChange: (concurrency: number) => void;
  onOpenSecurityModal: () => void;
  onLogoutAll: () => void;
}

export function SettingsView({
  user,
  theme,
  onThemeChange,
  uploadConcurrency,
  onUploadConcurrencyChange,
  onOpenSecurityModal,
  onLogoutAll,
}: SettingsViewProps) {
  const queryClient = useQueryClient();
  const { notify } = useToast();

  const [includeTrashed, setIncludeTrashed] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [saving, setSaving] = useState(false);

  const { data: settings, isLoading } = useQuery({
    queryKey: ['settings'],
    queryFn: () => api.getSettings(),
  });

  const notificationsEnabled = settings?.notificationsEnabled ?? true;
  const storage = settings?.storage;
  const usedBytes = storage?.usedBytes ?? user.usedBytes;
  const quotaBytes = storage?.quotaBytes ?? user.quotaBytes;
  const usedPct = quotaBytes > 0 ? Math.min(100, Math.round((usedBytes / quotaBytes) * 100)) : 0;

  async function savePreference(payload: {
    theme?: 'dark' | 'light';
    uploadConcurrency?: number;
    notificationsEnabled?: boolean;
  }) {
    setSaving(true);
    try {
      const updated = await api.updateSettings(payload);
      queryClient.setQueryData(['settings'], updated);
      if (payload.theme) onThemeChange(updated.theme);
      if (payload.uploadConcurrency !== undefined) {
        onUploadConcurrencyChange(updated.uploadConcurrency);
      }
      notify('success', 'Settings saved');
    } catch (err) {
      notify('error', 'Failed to save settings', err instanceof Error ? err.message : undefined);
    } finally {
      setSaving(false);
    }
  }

  async function handleExport() {
    setExporting(true);
    try {
      const result = await api.downloadExportZip(includeTrashed);
      if (!result.complete || result.omittedCount > 0) {
        notify(
          'error',
          `Export completed with ${result.omittedCount} omitted file${result.omittedCount === 1 ? '' : 's'}`,
          'See EXPORT_MANIFEST.txt inside the downloaded ZIP for details.'
        );
      } else {
        notify('success', 'Export downloaded', 'Your files were streamed into a ZIP archive.');
      }
    } catch (err) {
      notify('error', 'Export failed', err instanceof Error ? err.message : undefined);
    } finally {
      setExporting(false);
    }
  }

  return (
    <div className="flex flex-col h-full overflow-y-auto">
      <div className="shrink-0 border-b border-slate-800/80 bg-[#0b0f18]/80 backdrop-blur px-4 sm:px-6 py-3.5 flex items-center justify-between">
        <div className="flex items-center gap-2.5">
          <div className="h-9 w-9 rounded-xl bg-sky-500/15 border border-sky-500/30 flex items-center justify-center">
            <Settings className="h-4 w-4 text-sky-400" />
          </div>
          <div>
            <h2 className="text-base font-semibold text-white">Settings</h2>
            <p className="text-xs text-slate-500">Appearance, uploads, storage &amp; data portability</p>
          </div>
        </div>
        {saving && (
          <span className="inline-flex items-center gap-1.5 text-xs text-sky-400">
            <Loader2 className="h-3.5 w-3.5 animate-spin" />
            Saving...
          </span>
        )}
      </div>

      <div className="w-full max-w-7xl mx-auto p-4 sm:p-6 grid grid-cols-1 xl:grid-cols-2 gap-4 content-start">
        {/* Appearance */}
        <details open className="rounded-2xl border border-slate-800/80 bg-[#0d121c]/80 p-5">
          <summary className="flex cursor-pointer list-none items-start justify-between gap-3">
            <div>
              <h3 className="text-sm font-semibold text-white">Appearance</h3>
              <p className="text-xs text-slate-400 mt-0.5">
                Choose your preferred interface theme. Synced across your account and devices.
              </p>
            </div>
            <ChevronDown className="nx-collapse-icon h-4 w-4 shrink-0 text-slate-500 transition-transform" />
          </summary>

          <div className="mt-4 grid grid-cols-1 sm:grid-cols-2 gap-3">
            <button
              type="button"
              onClick={() => void savePreference({ theme: 'dark' })}
              className={`flex items-center gap-3 rounded-xl border p-4 text-left transition ${
                theme === 'dark'
                  ? 'border-sky-500 bg-sky-500/10'
                  : 'border-slate-800 bg-slate-900/50 hover:border-slate-700'
              }`}
            >
              <div className="h-9 w-9 rounded-lg bg-slate-900 border border-slate-700 flex items-center justify-center text-sky-400">
                <Moon className="h-4 w-4" />
              </div>
              <div>
                <p className="text-xs font-semibold text-white">Dark Mode</p>
                <p className="text-[11px] text-slate-400">Low-glare obsidian workspace</p>
              </div>
            </button>

            <button
              type="button"
              onClick={() => void savePreference({ theme: 'light' })}
              className={`flex items-center gap-3 rounded-xl border p-4 text-left transition ${
                theme === 'light'
                  ? 'border-sky-500 bg-sky-500/10'
                  : 'border-slate-800 bg-slate-900/50 hover:border-slate-700'
              }`}
            >
              <div className="h-9 w-9 rounded-lg bg-amber-500/15 border border-amber-500/30 flex items-center justify-center text-amber-400">
                <Sun className="h-4 w-4" />
              </div>
              <div>
                <p className="text-xs font-semibold text-white">Light Mode</p>
                <p className="text-[11px] text-slate-400">Bright, high-contrast daytime view</p>
              </div>
            </button>
          </div>
        </details>

        {/* Upload & Notification Preferences */}
        <details open className="rounded-2xl border border-slate-800/80 bg-[#0d121c]/80 p-5">
          <summary className="flex cursor-pointer list-none items-start justify-between gap-3">
            <div>
              <h3 className="text-sm font-semibold text-white">Uploads &amp; Notifications</h3>
              <p className="text-xs text-slate-400 mt-0.5">
                Tune upload behavior for your network and server capacity.
              </p>
            </div>
            <ChevronDown className="nx-collapse-icon h-4 w-4 shrink-0 text-slate-500 transition-transform" />
          </summary>

          <div className="mt-5 space-y-5">
            <div className="flex flex-wrap items-center justify-between gap-4">
              <div className="flex items-start gap-3">
                <UploadCloud className="h-4 w-4 text-sky-400 mt-0.5 shrink-0" />
                <div>
                  <p className="text-xs font-semibold text-white">Default upload concurrency</p>
                  <p className="text-[11px] text-slate-400">
                    1 is recommended for 2-core home servers to avoid timeouts and OOM spikes.
                  </p>
                </div>
              </div>
              <div className="flex items-center gap-1 rounded-xl border border-slate-800 bg-slate-900/70 p-1">
                {[1, 2, 3].map((n) => (
                  <button
                    key={n}
                    type="button"
                    onClick={() => void savePreference({ uploadConcurrency: n })}
                    className={`rounded-lg px-3 py-1 text-xs font-semibold transition tabular-nums ${
                      uploadConcurrency === n
                        ? 'bg-sky-500 text-white'
                        : 'text-slate-400 hover:text-white'
                    }`}
                  >
                    {n}
                  </button>
                ))}
              </div>
            </div>

            <div className="flex items-center justify-between gap-4 pt-4 border-t border-slate-800/80">
              <div className="flex items-start gap-3">
                <Bell className="h-4 w-4 text-emerald-400 mt-0.5 shrink-0" />
                <div>
                  <p className="text-xs font-semibold text-white">Upload &amp; activity notifications</p>
                  <p className="text-[11px] text-slate-400">
                    Show toast summaries when batches complete or require attention.
                  </p>
                </div>
              </div>
              <button
                type="button"
                onClick={() => void savePreference({ notificationsEnabled: !notificationsEnabled })}
                className={`rounded-full px-3.5 py-1 text-[11px] font-semibold border transition ${
                  notificationsEnabled
                    ? 'bg-emerald-500/15 border-emerald-500/35 text-emerald-300'
                    : 'bg-slate-900 border-slate-700 text-slate-400'
                }`}
              >
                {notificationsEnabled ? 'Enabled' : 'Muted'}
              </button>
            </div>
          </div>
        </details>

        {/* Storage Summary */}
        <details open className="rounded-2xl border border-slate-800/80 bg-[#0d121c]/80 p-5">
          <summary className="flex cursor-pointer list-none items-center justify-between gap-3">
            <div className="flex items-center gap-2.5">
              <HardDrive className="h-4 w-4 text-sky-400" />
              <h3 className="text-sm font-semibold text-white">Storage Summary</h3>
            </div>
            <div className="flex items-center gap-3">
              <span className="text-xs text-slate-400 tabular-nums">
                {formatBytes(usedBytes)} / {formatBytes(quotaBytes)} ({usedPct}%)
              </span>
              <ChevronDown className="nx-collapse-icon h-4 w-4 shrink-0 text-slate-500 transition-transform" />
            </div>
          </summary>

          <div className="mt-4 h-2 w-full rounded-full bg-slate-800 overflow-hidden">
            <div
              className={`h-full transition-all ${
                usedPct > 90 ? 'bg-rose-500' : usedPct > 75 ? 'bg-amber-500' : 'bg-sky-500'
              }`}
              style={{ width: `${usedPct}%` }}
            />
          </div>

          {!isLoading && storage && (
            <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 pt-1">
              <CategoryTile
                icon={<ImageIcon className="h-4 w-4 text-emerald-400" />}
                label="Photos"
                bytes={storage.imagesBytes}
              />
              <CategoryTile
                icon={<Video className="h-4 w-4 text-violet-400" />}
                label="Videos"
                bytes={storage.videosBytes}
              />
              <CategoryTile
                icon={<Music className="h-4 w-4 text-pink-400" />}
                label="Audio"
                bytes={storage.audioBytes}
              />
              <CategoryTile
                icon={<FileIcon className="h-4 w-4 text-amber-400" />}
                label="Other"
                bytes={storage.otherBytes}
              />
            </div>
          )}
        </details>

        {/* Data Portability */}
        <details open className="rounded-2xl border border-slate-800/80 bg-[#0d121c]/80 p-5">
          <summary className="flex cursor-pointer list-none items-start justify-between gap-3">
            <div>
              <h3 className="text-sm font-semibold text-white">Export All Data</h3>
              <p className="text-xs text-slate-400 mt-0.5">
                Download a full ZIP archive of your files streamed directly from disk with zero quality loss.
              </p>
            </div>
            <ChevronDown className="nx-collapse-icon h-4 w-4 shrink-0 text-slate-500 transition-transform" />
          </summary>

          <div className="mt-4 flex flex-wrap items-center justify-between gap-4">
            <label className="inline-flex items-center gap-2 text-xs text-slate-300 cursor-pointer">
              <input
                type="checkbox"
                checked={includeTrashed}
                onChange={(e) => setIncludeTrashed(e.target.checked)}
                className="rounded border-slate-700 bg-slate-900 accent-sky-500"
              />
              Include files currently in Trash
            </label>

            <button
              type="button"
              disabled={exporting}
              onClick={() => void handleExport()}
              className="inline-flex items-center gap-2 rounded-xl bg-sky-500 hover:bg-sky-400 disabled:opacity-60 px-4 py-2 text-xs font-semibold text-white transition"
            >
              {exporting ? (
                <>
                  <Loader2 className="h-3.5 w-3.5 animate-spin" />
                  Streaming ZIP...
                </>
              ) : (
                <>
                  <Download className="h-3.5 w-3.5" />
                  Export All Data (.zip)
                </>
              )}
            </button>
          </div>
        </details>

        {/* Account Security */}
        <details open className="rounded-2xl border border-slate-800/80 bg-[#0d121c]/80 p-5">
          <summary className="flex cursor-pointer list-none items-center justify-between gap-3">
            <h3 className="text-sm font-semibold text-white">Account Security</h3>
            <ChevronDown className="nx-collapse-icon h-4 w-4 shrink-0 text-slate-500 transition-transform" />
          </summary>
          <div className="mt-4 flex flex-wrap gap-2">
            <button
              type="button"
              onClick={onOpenSecurityModal}
              className="inline-flex items-center gap-2 rounded-xl border border-slate-700 bg-slate-900 hover:bg-slate-800 px-3.5 py-2 text-xs font-medium text-slate-200 transition"
            >
              <KeyRound className="h-3.5 w-3.5" />
              Change password
            </button>
            <button
              type="button"
              onClick={onLogoutAll}
              className="inline-flex items-center gap-2 rounded-xl border border-rose-500/35 bg-rose-500/10 hover:bg-rose-500/20 px-3.5 py-2 text-xs font-medium text-rose-200 transition"
            >
              <LogOut className="h-3.5 w-3.5" />
              Sign out all devices
            </button>
          </div>
        </details>
      </div>
    </div>
  );
}

function CategoryTile({
  icon,
  label,
  bytes,
}: {
  icon: React.ReactNode;
  label: string;
  bytes: number;
}) {
  return (
    <div className="rounded-xl border border-slate-800/70 bg-slate-900/50 p-3">
      <div className="flex items-center gap-2 text-xs text-slate-400 mb-1">
        {icon}
        <span>{label}</span>
      </div>
      <p className="text-sm font-semibold text-white tabular-nums">{formatBytes(bytes)}</p>
    </div>
  );
}
