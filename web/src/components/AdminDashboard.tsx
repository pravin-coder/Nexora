import { useMemo, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  Activity,
  Cpu,
  Database,
  HardDrive,
  KeyRound,
  RefreshCw,
  Search,
  Shield,
  Users,
} from 'lucide-react';
import { api, formatBytes, type UserProfile } from '../lib/api';
import { Modal } from './Modal';
import { useToast } from './Toast';

export function AdminDashboard() {
  const queryClient = useQueryClient();
  const { notify } = useToast();

  const [userSearch, setUserSearch] = useState('');
  const [logSearch, setLogSearch] = useState('');
  const [quotaTarget, setQuotaTarget] = useState<UserProfile | null>(null);
  const [quotaGiB, setQuotaGiB] = useState('');
  const [resetTarget, setResetTarget] = useState<UserProfile | null>(null);
  const [resetPasswordValue, setResetPasswordValue] = useState('');
  const [busy, setBusy] = useState(false);

  const { data: overview, refetch: refetchOverview } = useQuery({
    queryKey: ['admin-overview'],
    queryFn: () => api.adminOverview(),
    refetchInterval: 10000,
  });

  const { data: users = [], refetch: refetchUsers } = useQuery({
    queryKey: ['admin-users'],
    queryFn: () => api.adminUsers(),
  });

  const { data: logs = [], refetch: refetchLogs } = useQuery({
    queryKey: ['admin-logs'],
    queryFn: () => api.adminAuditLogs(100),
  });

  const { data: backupStatus, refetch: refetchBackupStatus } = useQuery({
    queryKey: ['admin-backup-status'],
    queryFn: () => api.adminBackupSyncStatus(),
    refetchInterval: 10000,
  });

  const { data: backupDisks = [], refetch: refetchBackupDisks } = useQuery({
    queryKey: ['admin-backup-disks'],
    queryFn: () => api.adminBackupSyncDisks(),
  });

  const filteredUsers = useMemo(() => {
    const q = userSearch.trim().toLowerCase();
    if (!q) return users;
    return users.filter(
      (u) =>
        u.displayName.toLowerCase().includes(q) ||
        u.email.toLowerCase().includes(q) ||
        u.role.toLowerCase().includes(q)
    );
  }, [users, userSearch]);

  const filteredLogs = useMemo(() => {
    const q = logSearch.trim().toLowerCase();
    if (!q) return logs;
    return logs.filter(
      (l) =>
        l.action.toLowerCase().includes(q) ||
        (l.actorEmail ?? '').toLowerCase().includes(q) ||
        (l.details ?? '').toLowerCase().includes(q)
    );
  }, [logs, logSearch]);

  function refreshAll() {
    void refetchOverview();
    void refetchUsers();
    void refetchLogs();
    void refetchBackupStatus();
    void refetchBackupDisks();
  }

  async function updateBackupConfig(payload: {
    enabled?: boolean;
    targetMount?: string;
    schedule?: 'manual' | 'hourly' | 'daily';
  }) {
    try {
      await api.adminUpdateBackupSyncConfig(payload);
      notify('success', 'External backup sync updated');
      void refetchBackupStatus();
      void refetchLogs();
    } catch (err) {
      notify('error', 'Backup sync update failed', err instanceof Error ? err.message : undefined);
    }
  }

  async function triggerBackup(dryRun: boolean) {
    try {
      await api.adminTriggerBackupSync(dryRun);
      notify('info', dryRun ? 'Dry-run sync queued' : 'Backup sync queued');
      void refetchBackupStatus();
      void refetchLogs();
    } catch (err) {
      notify('error', 'Could not trigger sync', err instanceof Error ? err.message : undefined);
    }
  }

  async function toggleEnabled(u: UserProfile) {
    try {
      await api.adminUpdateUser(u.id, { enabled: !u.enabled });
      notify('success', `${u.email} ${u.enabled ? 'disabled' : 'enabled'}`);
      void queryClient.invalidateQueries({ queryKey: ['admin-users'] });
      void queryClient.invalidateQueries({ queryKey: ['admin-logs'] });
    } catch (err) {
      notify('error', 'Failed to update account', err instanceof Error ? err.message : undefined);
    }
  }

  async function submitQuota() {
    if (!quotaTarget) return;
    const gb = Number(quotaGiB);
    if (!Number.isFinite(gb) || gb < 0) {
      notify('error', 'Enter a valid non-negative quota in GiB');
      return;
    }
    setBusy(true);
    try {
      await api.adminUpdateUser(quotaTarget.id, { quotaBytes: Math.round(gb * 1024 ** 3) });
      notify('success', `Updated quota for ${quotaTarget.email}`);
      setQuotaTarget(null);
      void queryClient.invalidateQueries({ queryKey: ['admin-users'] });
      void queryClient.invalidateQueries({ queryKey: ['admin-logs'] });
    } catch (err) {
      notify('error', 'Quota update failed', err instanceof Error ? err.message : undefined);
    } finally {
      setBusy(false);
    }
  }

  async function submitResetPassword() {
    if (!resetTarget) return;
    if (resetPasswordValue.length < 8) {
      notify('error', 'Password must be at least 8 characters');
      return;
    }
    setBusy(true);
    try {
      await api.adminResetPassword(resetTarget.id, resetPasswordValue);
      notify('success', `Password reset for ${resetTarget.email}`, 'All active sessions were revoked.');
      setResetTarget(null);
      setResetPasswordValue('');
      void queryClient.invalidateQueries({ queryKey: ['admin-logs'] });
    } catch (err) {
      notify('error', 'Password reset failed', err instanceof Error ? err.message : undefined);
    } finally {
      setBusy(false);
    }
  }

  async function toggleDiskPolicy() {
    if (!overview) return;
    const current = overview.disk.hardReserveEnabled ?? true;
    const next = !current;
    try {
      await api.adminUpdateDiskPolicy(next);
      notify(
        next ? 'success' : 'info',
        next ? 'Hard disk reserve enabled' : 'Disk over-allocation allowed (warning mode)'
      );
      void queryClient.invalidateQueries({ queryKey: ['admin-overview'] });
      void queryClient.invalidateQueries({ queryKey: ['admin-logs'] });
    } catch (err) {
      notify('error', 'Failed to update disk policy', err instanceof Error ? err.message : undefined);
    }
  }

  async function toggleSsoSetting(field: 'enabled' | 'allowAutoProvision' | 'allowAccountLinkingByEmail') {
    if (!overview?.sso) return;
    const nextVal = !overview.sso[field];
    try {
      await api.adminUpdateSsoPolicy({ [field]: nextVal });
      notify('success', 'SSO policy updated');
      void queryClient.invalidateQueries({ queryKey: ['admin-overview'] });
      void queryClient.invalidateQueries({ queryKey: ['admin-logs'] });
    } catch (err) {
      notify('error', 'Failed to update SSO policy', err instanceof Error ? err.message : undefined);
    }
  }

  const jvmPct =
    overview && overview.jvm.maxMemoryBytes > 0
      ? Math.min(100, Math.round((overview.jvm.usedMemoryBytes / overview.jvm.maxMemoryBytes) * 100))
      : 0;
  const diskPct =
    overview && overview.disk.totalBytes > 0
      ? Math.min(100, Math.round((overview.disk.usedBytes / overview.disk.totalBytes) * 100))
      : 0;

  return (
    <div className="flex flex-col h-full overflow-y-auto">
      <div className="shrink-0 border-b border-slate-800/80 bg-[#0b0f18]/80 backdrop-blur px-4 sm:px-6 py-3.5 flex items-center justify-between">
        <div className="flex items-center gap-2.5">
          <div className="h-9 w-9 rounded-xl bg-amber-500/15 border border-amber-500/30 flex items-center justify-center">
            <Shield className="h-4 w-4 text-amber-400" />
          </div>
          <div>
            <h2 className="text-base font-semibold text-white">Admin Console</h2>
            <p className="text-xs text-slate-500">System health, concurrency queues, accounts &amp; audit trail</p>
          </div>
        </div>
        <button
          type="button"
          onClick={refreshAll}
          className="inline-flex items-center gap-1.5 rounded-xl border border-slate-800 bg-slate-900 hover:bg-slate-800 px-3 py-1.5 text-xs font-medium text-slate-300 transition"
        >
          <RefreshCw className="h-3.5 w-3.5" />
          Refresh
        </button>
      </div>

      <div className="p-4 sm:p-6 space-y-6">
        {/* KPI Cards */}
        <div className="grid grid-cols-1 sm:grid-cols-2 xl:grid-cols-4 gap-4">
          <MetricCard
            icon={<Users className="h-4 w-4 text-sky-400" />}
            label="Accounts & Files"
            value={overview ? `${overview.users.total} users` : '—'}
            sub={overview ? `${overview.users.totalFiles} files · ${formatBytes(overview.users.totalUsedBytes)}` : ''}
          />
          <MetricCard
            icon={<Activity className="h-4 w-4 text-emerald-400" />}
            label="Upload Permits"
            value={overview ? `${overview.uploads.active} / ${overview.uploads.maxConcurrent}` : '—'}
            sub={
              overview
                ? `Waiting: ${overview.uploads.waiting} · Sessions: ${overview.uploads.activeChunkSessions}`
                : ''
            }
            pct={
              overview && overview.uploads.maxConcurrent > 0
                ? Math.round((overview.uploads.active / overview.uploads.maxConcurrent) * 100)
                : undefined
            }
            barColor="bg-emerald-500"
          />
          <MetricCard
            icon={<Cpu className="h-4 w-4 text-violet-400" />}
            label="Thumbnail Pipeline"
            value={overview ? `${overview.thumbnails.queueSize} / ${overview.thumbnails.queueCapacity}` : '—'}
            sub={
              overview
                ? `Workers: ${overview.thumbnails.activeWorkers}/${overview.thumbnails.maxWorkers} · Done: ${overview.thumbnails.completed}`
                : ''
            }
            pct={
              overview && overview.thumbnails.queueCapacity > 0
                ? Math.round((overview.thumbnails.queueSize / overview.thumbnails.queueCapacity) * 100)
                : undefined
            }
            barColor="bg-violet-500"
          />
          <MetricCard
            icon={<HardDrive className="h-4 w-4 text-amber-400" />}
            label="Disk Capacity"
            value={overview ? `${formatBytes(overview.disk.freeBytes)} free` : '—'}
            sub={overview ? `${diskPct}% used of ${formatBytes(overview.disk.totalBytes)}` : ''}
            pct={diskPct}
            barColor={diskPct > 85 ? 'bg-rose-500' : 'bg-amber-500'}
          />
        </div>

        {/* JVM & DB */}
        {overview && (
          <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
            <div className="rounded-2xl border border-slate-800/80 bg-[#0d121c]/80 p-4 space-y-2">
              <div className="flex items-center justify-between">
                <div className="flex items-center gap-2.5">
                  <Cpu className="h-4 w-4 text-sky-400" />
                  <span className="text-xs font-medium text-slate-300">JVM Heap Usage</span>
                </div>
                <span className="text-xs text-slate-400 tabular-nums">
                  Uptime {Math.floor(overview.jvm.uptimeSeconds / 60)}m
                </span>
              </div>
              <p className="text-sm font-semibold text-white tabular-nums">
                {formatBytes(overview.jvm.usedMemoryBytes)} / {formatBytes(overview.jvm.maxMemoryBytes)} ({jvmPct}%)
              </p>
              <div className="h-1.5 rounded-full bg-slate-800 overflow-hidden">
                <div
                  className={`h-full transition-all ${jvmPct > 85 ? 'bg-rose-500' : 'bg-sky-500'}`}
                  style={{ width: `${jvmPct}%` }}
                />
              </div>
            </div>

            <div className="rounded-2xl border border-slate-800/80 bg-[#0d121c]/80 p-4 flex items-center justify-between">
              <div className="flex items-center gap-3">
                <Database className="h-5 w-5 text-emerald-400" />
                <div>
                  <p className="text-xs text-slate-400">Database Engine</p>
                  <p className="text-sm font-semibold text-white">{overview.db.engine}</p>
                  <p className="text-[11px] text-slate-500">
                    {overview.jvm.availableProcessors} CPU cores · Rejected uploads: {overview.uploads.rejected}
                  </p>
                </div>
              </div>
              <span className="rounded-full bg-emerald-500/15 border border-emerald-500/30 px-2.5 py-0.5 text-xs font-medium text-emerald-300">
                {overview.db.status}
              </span>
            </div>
          </div>
        )}

        {/* Disk Reserve Policy */}
        {overview && (
          <div
            className={`rounded-2xl border p-4 flex flex-wrap items-center justify-between gap-4 ${
              overview.disk.lowSpaceWarning
                ? 'border-rose-500/40 bg-rose-500/10'
                : overview.disk.hardReserveEnabled === false
                  ? 'border-amber-500/35 bg-amber-500/10'
                  : 'border-slate-800/80 bg-[#0d121c]/80'
            }`}
          >
            <div className="min-w-0">
              <p className="text-xs font-semibold text-white">
                Disk Headroom Policy:{' '}
                <span
                  className={
                    overview.disk.hardReserveEnabled === false ? 'text-amber-300' : 'text-emerald-300'
                  }
                >
                  {overview.disk.hardReserveEnabled === false ? 'Over-allocation Warning' : 'Hard Reserve'}
                </span>
              </p>
              <p className="text-[11px] text-slate-400 mt-0.5">
                Reserve: {formatBytes(overview.disk.reserveBytes ?? 0)} · Free: {formatBytes(overview.disk.freeBytes)}
                {overview.disk.lowSpaceWarning ? ' — Disk space is below reserve!' : ''}
              </p>
            </div>
            <button
              type="button"
              onClick={() => void toggleDiskPolicy()}
              className="rounded-xl border border-slate-700 bg-slate-900 hover:bg-slate-800 px-3.5 py-1.5 text-xs font-medium text-slate-200 transition shrink-0"
            >
              {overview.disk.hardReserveEnabled === false
                ? 'Enable hard reserve'
                : 'Allow over-allocation'}
            </button>
          </div>
        )}

        {/* Storage Category Breakdown */}
        {overview?.categories && (
          <div className="rounded-2xl border border-slate-800/80 bg-[#0d121c]/80 p-4 space-y-3">
            <h3 className="text-xs font-semibold uppercase tracking-wider text-slate-400">
              Global Storage Breakdown
            </h3>
            <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 text-xs">
              <div className="rounded-xl border border-slate-800/70 bg-slate-900/50 p-3">
                <p className="text-slate-400">Images</p>
                <p className="text-sm font-semibold text-emerald-300 tabular-nums mt-0.5">
                  {formatBytes(overview.categories.imagesBytes)}
                </p>
              </div>
              <div className="rounded-xl border border-slate-800/70 bg-slate-900/50 p-3">
                <p className="text-slate-400">Videos</p>
                <p className="text-sm font-semibold text-violet-300 tabular-nums mt-0.5">
                  {formatBytes(overview.categories.videosBytes)}
                </p>
              </div>
              <div className="rounded-xl border border-slate-800/70 bg-slate-900/50 p-3">
                <p className="text-slate-400">Audio</p>
                <p className="text-sm font-semibold text-pink-300 tabular-nums mt-0.5">
                  {formatBytes(overview.categories.audioBytes)}
                </p>
              </div>
              <div className="rounded-xl border border-slate-800/70 bg-slate-900/50 p-3">
                <p className="text-slate-400">Other</p>
                <p className="text-sm font-semibold text-amber-300 tabular-nums mt-0.5">
                  {formatBytes(overview.categories.otherBytes)}
                </p>
              </div>
            </div>
          </div>
        )}

        {/* SSO Admin Controls */}
        {overview?.sso && (
          <div className="rounded-2xl border border-slate-800/80 bg-[#0d121c]/80 p-4 space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div>
                <h3 className="text-sm font-semibold text-white">
                  SSO / OIDC Controls ({overview.sso.providerName})
                </h3>
                <p className="text-[11px] text-slate-400">
                  {overview.sso.configured
                    ? 'Identity provider endpoints configured.'
                    : 'Configure NEXORA_SSO_* environment variables on the server to enable SSO login.'}
                </p>
              </div>
              <span
                className={`rounded-full px-2.5 py-0.5 text-[10px] font-semibold border ${
                  overview.sso.configured
                    ? 'bg-emerald-500/15 border-emerald-500/30 text-emerald-300'
                    : 'bg-slate-800 border-slate-700 text-slate-400'
                }`}
              >
                {overview.sso.configured ? 'Configured' : 'Not configured'}
              </span>
            </div>
            <div className="flex flex-wrap gap-2">
              <button
                type="button"
                disabled={!overview.sso.configured}
                onClick={() => void toggleSsoSetting('enabled')}
                className="rounded-xl border border-slate-700 bg-slate-900 hover:bg-slate-800 disabled:opacity-50 px-3 py-1.5 text-xs text-slate-200 transition"
              >
                SSO: {overview.sso.enabled ? 'Enabled' : 'Disabled'}
              </button>
              <button
                type="button"
                onClick={() => void toggleSsoSetting('allowAutoProvision')}
                className="rounded-xl border border-slate-700 bg-slate-900 hover:bg-slate-800 px-3 py-1.5 text-xs text-slate-200 transition"
              >
                Auto-provision: {overview.sso.allowAutoProvision ? 'On' : 'Off'}
              </button>
              <button
                type="button"
                onClick={() => void toggleSsoSetting('allowAccountLinkingByEmail')}
                className="rounded-xl border border-slate-700 bg-slate-900 hover:bg-slate-800 px-3 py-1.5 text-xs text-slate-200 transition"
              >
                Email linking: {overview.sso.allowAccountLinkingByEmail ? 'On' : 'Off'}
              </button>
            </div>
          </div>
        )}

        {/* External HDD / Pendrive Backup Sync */}
        {backupStatus && (
          <div className="rounded-2xl border border-slate-800/80 bg-[#0d121c]/80 p-4 space-y-4">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h3 className="text-sm font-semibold text-white">
                  External HDD / Pendrive Backup Sync
                </h3>
                <p className="text-[11px] text-slate-400 mt-0.5">
                  {backupStatus.message || 'Mirrors verified backups via host-side rsync bridge.'}
                </p>
              </div>
              <span
                className={`rounded-full px-2.5 py-0.5 text-[10px] font-semibold border ${
                  backupStatus.state === 'Connected'
                    ? 'bg-emerald-500/15 border-emerald-500/30 text-emerald-300'
                    : backupStatus.state === 'Syncing'
                      ? 'bg-sky-500/15 border-sky-500/30 text-sky-300'
                      : backupStatus.state === 'Error'
                        ? 'bg-rose-500/15 border-rose-500/30 text-rose-300'
                        : 'bg-slate-800 border-slate-700 text-slate-300'
                }`}
              >
                {backupStatus.state}
              </span>
            </div>

            <div className="grid grid-cols-1 md:grid-cols-3 gap-3 items-end">
              <label className="block">
                <span className="text-[11px] font-medium text-slate-400">Target external disk</span>
                <select
                  value={backupStatus.config.targetMount}
                  onChange={(e) => void updateBackupConfig({ targetMount: e.target.value })}
                  className="mt-1 w-full rounded-xl border border-slate-700 bg-slate-950 px-3 py-2 text-xs text-white focus:border-sky-500 focus:outline-none"
                >
                  <option value="">Select mounted drive...</option>
                  {backupDisks.map((d) => (
                    <option key={d.mountPath} value={d.mountPath}>
                      {d.label} ({d.mountPath} · {d.filesystem || 'fs'} · {formatBytes(d.freeBytes)} free)
                    </option>
                  ))}
                  {backupStatus.config.targetMount &&
                    !backupDisks.some((d) => d.mountPath === backupStatus.config.targetMount) && (
                      <option value={backupStatus.config.targetMount}>
                        {backupStatus.config.targetMount} (disconnected)
                      </option>
                    )}
                </select>
              </label>

              <label className="block">
                <span className="text-[11px] font-medium text-slate-400">Schedule preset</span>
                <select
                  value={backupStatus.config.schedule}
                  onChange={(e) =>
                    void updateBackupConfig({
                      schedule: e.target.value as 'manual' | 'hourly' | 'daily',
                    })
                  }
                  className="mt-1 w-full rounded-xl border border-slate-700 bg-slate-950 px-3 py-2 text-xs text-white focus:border-sky-500 focus:outline-none"
                >
                  <option value="manual">Manual</option>
                  <option value="hourly">Hourly</option>
                  <option value="daily">Daily</option>
                </select>
              </label>

              <div className="flex items-center gap-2 flex-wrap">
                <button
                  type="button"
                  onClick={() => void refetchBackupDisks()}
                  className="inline-flex items-center gap-1.5 rounded-xl border border-slate-700 bg-slate-900 hover:bg-slate-800 px-3 py-2 text-xs text-slate-200 transition"
                >
                  <RefreshCw className="h-3.5 w-3.5" />
                  Refresh disks
                </button>
                <button
                  type="button"
                  onClick={() => void updateBackupConfig({ enabled: !backupStatus.config.enabled })}
                  className={`rounded-xl border px-3 py-2 text-xs font-semibold transition ${
                    backupStatus.config.enabled
                      ? 'border-emerald-500/35 bg-emerald-500/15 text-emerald-300'
                      : 'border-slate-700 bg-slate-900 text-slate-300'
                  }`}
                >
                  {backupStatus.config.enabled ? 'Enabled' : 'Disabled'}
                </button>
              </div>
            </div>

            <div className="flex flex-wrap items-center justify-between gap-3 pt-2 border-t border-slate-800/70">
              <div className="text-[11px] text-slate-400 tabular-nums space-x-3">
                <span>
                  Last sync:{' '}
                  {backupStatus.lastSyncAt
                    ? new Date(backupStatus.lastSyncAt).toLocaleString()
                    : 'Never'}
                </span>
                <span>Size: {formatBytes(backupStatus.lastSyncBytes)}</span>
              </div>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  disabled={!backupStatus.config.targetMount}
                  onClick={() => void triggerBackup(true)}
                  className="rounded-xl border border-slate-700 bg-slate-900 hover:bg-slate-800 disabled:opacity-50 px-3 py-1.5 text-xs text-slate-200 transition"
                >
                  Run Dry-Run
                </button>
                <button
                  type="button"
                  disabled={!backupStatus.config.targetMount}
                  onClick={() => void triggerBackup(false)}
                  className="rounded-xl bg-sky-500 hover:bg-sky-400 disabled:opacity-50 px-3.5 py-1.5 text-xs font-semibold text-white transition"
                >
                  Sync Now
                </button>
              </div>
            </div>
          </div>
        )}

        {/* Accounts table */}
        <div className="rounded-2xl border border-slate-800/80 bg-[#0d121c]/80 overflow-hidden">
          <div className="px-4 py-3 border-b border-slate-800/80 flex flex-wrap items-center justify-between gap-2">
            <h3 className="text-sm font-semibold text-white">Accounts &amp; Quotas</h3>
            <div className="relative">
              <Search className="h-3.5 w-3.5 text-slate-500 absolute left-2.5 top-1/2 -translate-y-1/2" />
              <input
                type="text"
                value={userSearch}
                onChange={(e) => setUserSearch(e.target.value)}
                placeholder="Filter users..."
                className="w-48 rounded-lg border border-slate-800 bg-slate-950 pl-8 pr-2.5 py-1 text-xs text-white placeholder:text-slate-500 focus:border-sky-500 focus:outline-none"
              />
            </div>
          </div>
          <div className="overflow-x-auto">
            <table className="w-full text-left text-xs">
              <thead className="border-b border-slate-800/80 uppercase tracking-wider text-[11px] text-slate-500 bg-slate-900/50">
                <tr>
                  <th className="px-4 py-2.5">User</th>
                  <th className="px-4 py-2.5">Role</th>
                  <th className="px-4 py-2.5">Storage Usage</th>
                  <th className="px-4 py-2.5">Status</th>
                  <th className="px-4 py-2.5 text-right">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/60">
                {filteredUsers.map((u) => {
                  const pct = u.quotaBytes > 0 ? Math.min(100, Math.round((u.usedBytes / u.quotaBytes) * 100)) : 0;
                  return (
                    <tr key={u.id} className="hover:bg-slate-800/30 transition">
                      <td className="px-4 py-3">
                        <p className="font-semibold text-slate-100">{u.displayName}</p>
                        <p className="text-[11px] text-slate-500">{u.email}</p>
                      </td>
                      <td className="px-4 py-3">
                        <span className="rounded-md bg-slate-800 border border-slate-700/60 px-2 py-0.5 text-[10px] font-medium text-slate-300">
                          {u.role}
                        </span>
                      </td>
                      <td className="px-4 py-3 min-w-[160px]">
                        <div className="flex justify-between text-[11px] text-slate-400 tabular-nums mb-1">
                          <span>{formatBytes(u.usedBytes)} / {formatBytes(u.quotaBytes)}</span>
                          <span>{pct}%</span>
                        </div>
                        <div className="h-1.5 w-full rounded-full bg-slate-800 overflow-hidden">
                          <div
                            className={`h-full ${pct > 90 ? 'bg-rose-500' : 'bg-sky-500'}`}
                            style={{ width: `${pct}%` }}
                          />
                        </div>
                      </td>
                      <td className="px-4 py-3">
                        <span
                          className={`rounded-full px-2 py-0.5 text-[10px] font-medium ${
                            u.enabled
                              ? 'bg-emerald-500/15 text-emerald-300 border border-emerald-500/25'
                              : 'bg-rose-500/15 text-rose-300 border border-rose-500/25'
                          }`}
                        >
                          {u.enabled ? 'Active' : 'Disabled'}
                        </span>
                      </td>
                      <td className="px-4 py-3 text-right whitespace-nowrap space-x-1.5">
                        <button
                          type="button"
                          onClick={() => {
                            setQuotaTarget(u);
                            setQuotaGiB(String(Math.round(u.quotaBytes / 1024 ** 3)));
                          }}
                          className="rounded-lg border border-slate-700 px-2.5 py-1 text-[11px] text-slate-200 hover:bg-slate-800 transition"
                        >
                          Quota
                        </button>
                        <button
                          type="button"
                          onClick={() => {
                            setResetTarget(u);
                            setResetPasswordValue('');
                          }}
                          className="inline-flex items-center gap-1 rounded-lg border border-slate-700 px-2.5 py-1 text-[11px] text-amber-200 hover:bg-slate-800 transition"
                        >
                          <KeyRound className="h-3 w-3" />
                          Reset PW
                        </button>
                        <button
                          type="button"
                          onClick={() => void toggleEnabled(u)}
                          className={`rounded-lg border px-2.5 py-1 text-[11px] transition ${
                            u.enabled
                              ? 'border-rose-500/30 text-rose-300 hover:bg-rose-500/15'
                              : 'border-emerald-500/30 text-emerald-300 hover:bg-emerald-500/15'
                          }`}
                        >
                          {u.enabled ? 'Disable' : 'Enable'}
                        </button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        </div>

        {/* Audit logs */}
        <div className="rounded-2xl border border-slate-800/80 bg-[#0d121c]/80 overflow-hidden">
          <div className="px-4 py-3 border-b border-slate-800/80 flex flex-wrap items-center justify-between gap-2">
            <h3 className="text-sm font-semibold text-white">Recent Audit Logs</h3>
            <div className="relative">
              <Search className="h-3.5 w-3.5 text-slate-500 absolute left-2.5 top-1/2 -translate-y-1/2" />
              <input
                type="text"
                value={logSearch}
                onChange={(e) => setLogSearch(e.target.value)}
                placeholder="Filter actions or actors..."
                className="w-52 rounded-lg border border-slate-800 bg-slate-950 pl-8 pr-2.5 py-1 text-xs text-white placeholder:text-slate-500 focus:border-sky-500 focus:outline-none"
              />
            </div>
          </div>
          <div className="overflow-x-auto max-h-96">
            <table className="w-full text-left text-xs">
              <thead className="border-b border-slate-800/80 uppercase tracking-wider text-[11px] text-slate-500 bg-slate-900/50">
                <tr>
                  <th className="px-4 py-2">Time</th>
                  <th className="px-4 py-2">Actor</th>
                  <th className="px-4 py-2">Action</th>
                  <th className="px-4 py-2">Details</th>
                  <th className="px-4 py-2">IP</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/50">
                {filteredLogs.map((l) => (
                  <tr key={l.id} className="hover:bg-slate-800/25">
                    <td className="px-4 py-2 text-slate-400 whitespace-nowrap tabular-nums">
                      {new Date(l.createdAt).toLocaleString()}
                    </td>
                    <td className="px-4 py-2 text-slate-300">{l.actorEmail ?? 'system'}</td>
                    <td className="px-4 py-2">
                      <span className="font-mono text-[11px] text-sky-300">{l.action}</span>
                    </td>
                    <td className="px-4 py-2 text-slate-400 truncate max-w-xs">{l.details ?? ''}</td>
                    <td className="px-4 py-2 text-slate-500 tabular-nums">{l.ipAddress ?? ''}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      </div>

      {/* Quota Modal */}
      <Modal
        open={quotaTarget !== null}
        onClose={() => setQuotaTarget(null)}
        title="Update storage quota"
        subtitle={quotaTarget?.email}
      >
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submitQuota();
          }}
          className="space-y-4"
        >
          <label className="block">
            <span className="text-xs font-medium text-slate-300">Quota (GiB)</span>
            <input
              type="number"
              min={0}
              step={1}
              required
              autoFocus
              value={quotaGiB}
              onChange={(e) => setQuotaGiB(e.target.value)}
              className="mt-1.5 w-full rounded-xl border border-slate-700 bg-slate-950 px-3.5 py-2.5 text-sm text-white focus:border-sky-500 focus:outline-none tabular-nums"
            />
          </label>
          <div className="flex justify-end gap-2">
            <button
              type="button"
              onClick={() => setQuotaTarget(null)}
              className="rounded-xl border border-slate-700 px-3.5 py-2 text-xs text-slate-300 hover:bg-slate-800"
            >
              Cancel
            </button>
            <button
              type="submit"
              disabled={busy}
              className="rounded-xl bg-sky-500 hover:bg-sky-400 disabled:opacity-50 px-4 py-2 text-xs font-semibold text-slate-950"
            >
              {busy ? 'Saving...' : 'Save quota'}
            </button>
          </div>
        </form>
      </Modal>

      {/* Admin Reset Password Modal */}
      <Modal
        open={resetTarget !== null}
        onClose={() => setResetTarget(null)}
        title="Reset user password"
        subtitle={`${resetTarget?.email ?? ''} — revokes all active sessions`}
      >
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submitResetPassword();
          }}
          className="space-y-4"
        >
          <label className="block">
            <span className="text-xs font-medium text-slate-300">New password</span>
            <input
              type="password"
              required
              minLength={8}
              autoFocus
              value={resetPasswordValue}
              onChange={(e) => setResetPasswordValue(e.target.value)}
              placeholder="At least 8 characters"
              className="mt-1.5 w-full rounded-xl border border-slate-700 bg-slate-950 px-3.5 py-2.5 text-sm text-white placeholder:text-slate-500 focus:border-sky-500 focus:outline-none"
            />
          </label>
          <div className="flex justify-end gap-2">
            <button
              type="button"
              onClick={() => setResetTarget(null)}
              className="rounded-xl border border-slate-700 px-3.5 py-2 text-xs text-slate-300 hover:bg-slate-800"
            >
              Cancel
            </button>
            <button
              type="submit"
              disabled={busy || resetPasswordValue.length < 8}
              className="rounded-xl bg-amber-500 hover:bg-amber-400 disabled:opacity-50 px-4 py-2 text-xs font-semibold text-slate-950"
            >
              {busy ? 'Resetting...' : 'Reset password'}
            </button>
          </div>
        </form>
      </Modal>
    </div>
  );
}

function MetricCard({
  icon,
  label,
  value,
  sub,
  pct,
  barColor = 'bg-sky-500',
}: {
  icon: React.ReactNode;
  label: string;
  value: string;
  sub: string;
  pct?: number;
  barColor?: string;
}) {
  return (
    <div className="rounded-2xl border border-slate-800/80 bg-[#0d121c]/80 p-4 flex flex-col justify-between">
      <div className="flex items-center gap-2 text-xs text-slate-400 mb-2">
        {icon}
        <span>{label}</span>
      </div>
      <p className="text-xl font-bold text-white tabular-nums">{value}</p>
      {sub && <p className="text-[11px] text-slate-500 mt-1">{sub}</p>}
      {pct !== undefined && (
        <div className="mt-2.5 h-1 rounded-full bg-slate-800 overflow-hidden">
          <div className={`h-full transition-all ${barColor}`} style={{ width: `${Math.min(100, pct)}%` }} />
        </div>
      )}
    </div>
  );
}
