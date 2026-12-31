import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Activity, Cpu, Database, HardDrive, Shield, Users } from 'lucide-react';
import { api, formatBytes, type UserProfile } from '../lib/api';

export function AdminDashboard() {
  const queryClient = useQueryClient();
  const [message, setMessage] = useState('');

  const { data: overview } = useQuery({
    queryKey: ['admin-overview'],
    queryFn: () => api.adminOverview(),
    refetchInterval: 10000,
  });

  const { data: users = [] } = useQuery({
    queryKey: ['admin-users'],
    queryFn: () => api.adminUsers(),
  });

  const { data: logs = [] } = useQuery({
    queryKey: ['admin-logs'],
    queryFn: () => api.adminAuditLogs(50),
  });

  async function toggleEnabled(u: UserProfile) {
    setMessage('');
    try {
      await api.adminUpdateUser(u.id, { enabled: !u.enabled });
      queryClient.invalidateQueries({ queryKey: ['admin-users'] });
      queryClient.invalidateQueries({ queryKey: ['admin-logs'] });
    } catch (err) {
      setMessage(err instanceof Error ? err.message : 'Update failed');
    }
  }

  async function editQuota(u: UserProfile) {
    const currentGb = Math.round(u.quotaBytes / (1024 ** 3));
    const input = window.prompt(`Set storage quota (GiB) for ${u.email}:`, String(currentGb));
    if (!input) return;
    const gb = Number(input);
    if (!Number.isFinite(gb) || gb < 0) return;
    setMessage('');
    try {
      await api.adminUpdateUser(u.id, { quotaBytes: Math.round(gb * 1024 ** 3) });
      queryClient.invalidateQueries({ queryKey: ['admin-users'] });
      queryClient.invalidateQueries({ queryKey: ['admin-logs'] });
    } catch (err) {
      setMessage(err instanceof Error ? err.message : 'Quota update failed');
    }
  }

  return (
    <div className="flex flex-col h-full overflow-y-auto">
      <div className="border-b border-slate-800 px-6 py-4 flex items-center justify-between">
        <div className="flex items-center gap-2">
          <Shield className="h-5 w-5 text-amber-400" />
          <div>
            <h2 className="text-sm font-semibold text-white">Admin Dashboard</h2>
            <p className="text-xs text-slate-500">Server health, queues, users, and audit logs</p>
          </div>
        </div>
      </div>

      <div className="p-6 space-y-6">
        {message && (
          <div className="rounded-lg border border-rose-500/40 bg-rose-500/10 px-4 py-2 text-xs text-rose-300">
            {message}
          </div>
        )}

        {/* Metric Cards */}
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4">
          <MetricCard
            icon={<Users className="h-4 w-4 text-sky-400" />}
            label="Users & Files"
            value={overview ? `${overview.users.total} users` : '—'}
            sub={overview ? `${overview.users.totalFiles} files · ${formatBytes(overview.users.totalUsedBytes)}` : ''}
          />
          <MetricCard
            icon={<Activity className="h-4 w-4 text-emerald-400" />}
            label="Upload Semaphore"
            value={overview ? `${overview.uploads.active} / ${overview.uploads.maxConcurrent}` : '—'}
            sub={overview ? `Waiting: ${overview.uploads.waiting} · Rejected: ${overview.uploads.rejected}` : ''}
          />
          <MetricCard
            icon={<Cpu className="h-4 w-4 text-violet-400" />}
            label="Thumbnail Queue"
            value={overview ? `${overview.thumbnails.queueSize} / ${overview.thumbnails.queueCapacity}` : '—'}
            sub={overview ? `Workers: ${overview.thumbnails.activeWorkers}/${overview.thumbnails.maxWorkers}` : ''}
          />
          <MetricCard
            icon={<HardDrive className="h-4 w-4 text-amber-400" />}
            label="Storage Disk"
            value={overview ? `${formatBytes(overview.disk.freeBytes)} free` : '—'}
            sub={overview ? `Total: ${formatBytes(overview.disk.totalBytes)}` : ''}
          />
        </div>

        {/* JVM & DB health */}
        {overview && (
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
            <div className="rounded-xl border border-slate-800 bg-slate-900/50 p-4 flex items-center justify-between">
              <div className="flex items-center gap-3">
                <Cpu className="h-5 w-5 text-sky-400" />
                <div>
                  <p className="text-xs text-slate-400">JVM Memory</p>
                  <p className="text-sm font-semibold text-white">
                    {formatBytes(overview.jvm.usedMemoryBytes)} / {formatBytes(overview.jvm.maxMemoryBytes)}
                  </p>
                </div>
              </div>
              <span className="text-xs text-slate-400">
                Uptime {Math.floor(overview.jvm.uptimeSeconds / 60)}m
              </span>
            </div>

            <div className="rounded-xl border border-slate-800 bg-slate-900/50 p-4 flex items-center justify-between">
              <div className="flex items-center gap-3">
                <Database className="h-5 w-5 text-emerald-400" />
                <div>
                  <p className="text-xs text-slate-400">Database Engine</p>
                  <p className="text-sm font-semibold text-white">{overview.db.engine}</p>
                </div>
              </div>
              <span className="rounded-full bg-emerald-500/15 border border-emerald-500/30 px-2.5 py-0.5 text-xs font-medium text-emerald-300">
                {overview.db.status}
              </span>
            </div>
          </div>
        )}

        {/* Users table */}
        <div className="rounded-xl border border-slate-800 bg-slate-900/40 overflow-hidden">
          <div className="px-4 py-3 border-b border-slate-800">
            <h3 className="text-sm font-semibold text-white">Accounts &amp; Quotas</h3>
          </div>
          <div className="overflow-x-auto">
            <table className="w-full text-left text-sm">
              <thead className="border-b border-slate-800 text-xs uppercase text-slate-500">
                <tr>
                  <th className="px-4 py-2.5">User</th>
                  <th className="px-4 py-2.5">Role</th>
                  <th className="px-4 py-2.5">Usage / Quota</th>
                  <th className="px-4 py-2.5">Status</th>
                  <th className="px-4 py-2.5 text-right">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/70">
                {users.map((u) => (
                  <tr key={u.id}>
                    <td className="px-4 py-2.5">
                      <p className="font-medium text-slate-100">{u.displayName}</p>
                      <p className="text-xs text-slate-500">{u.email}</p>
                    </td>
                    <td className="px-4 py-2.5 text-xs text-slate-300">{u.role}</td>
                    <td className="px-4 py-2.5 text-xs text-slate-300">
                      {formatBytes(u.usedBytes)} / {formatBytes(u.quotaBytes)}
                    </td>
                    <td className="px-4 py-2.5">
                      <span
                        className={`rounded-full px-2 py-0.5 text-[11px] font-medium ${
                          u.enabled
                            ? 'bg-emerald-500/15 text-emerald-300'
                            : 'bg-rose-500/15 text-rose-300'
                        }`}
                      >
                        {u.enabled ? 'Active' : 'Disabled'}
                      </span>
                    </td>
                    <td className="px-4 py-2.5 text-right space-x-2">
                      <button
                        type="button"
                        onClick={() => editQuota(u)}
                        className="rounded border border-slate-700 px-2 py-1 text-xs text-slate-200 hover:bg-slate-800"
                      >
                        Quota
                      </button>
                      <button
                        type="button"
                        onClick={() => toggleEnabled(u)}
                        className="rounded border border-slate-700 px-2 py-1 text-xs text-slate-200 hover:bg-slate-800"
                      >
                        {u.enabled ? 'Disable' : 'Enable'}
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>

        {/* Audit logs */}
        <div className="rounded-xl border border-slate-800 bg-slate-900/40 overflow-hidden">
          <div className="px-4 py-3 border-b border-slate-800">
            <h3 className="text-sm font-semibold text-white">Recent Audit Logs</h3>
          </div>
          <div className="overflow-x-auto max-h-80">
            <table className="w-full text-left text-xs">
              <thead className="border-b border-slate-800 uppercase text-slate-500">
                <tr>
                  <th className="px-4 py-2">Time</th>
                  <th className="px-4 py-2">Actor</th>
                  <th className="px-4 py-2">Action</th>
                  <th className="px-4 py-2">Details</th>
                  <th className="px-4 py-2">IP</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/60">
                {logs.map((l) => (
                  <tr key={l.id}>
                    <td className="px-4 py-2 text-slate-400 whitespace-nowrap">
                      {new Date(l.createdAt).toLocaleString()}
                    </td>
                    <td className="px-4 py-2 text-slate-300">{l.actorEmail ?? 'system'}</td>
                    <td className="px-4 py-2 font-mono text-sky-300">{l.action}</td>
                    <td className="px-4 py-2 text-slate-400 truncate max-w-xs">{l.details ?? ''}</td>
                    <td className="px-4 py-2 text-slate-500">{l.ipAddress ?? ''}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      </div>
    </div>
  );
}

function MetricCard({
  icon,
  label,
  value,
  sub,
}: {
  icon: React.ReactNode;
  label: string;
  value: string;
  sub: string;
}) {
  return (
    <div className="rounded-xl border border-slate-800 bg-slate-900/60 p-4">
      <div className="flex items-center gap-2 text-xs text-slate-400 mb-2">
        {icon}
        <span>{label}</span>
      </div>
      <p className="text-lg font-bold text-white">{value}</p>
      {sub && <p className="text-[11px] text-slate-500 mt-1">{sub}</p>}
    </div>
  );
}
