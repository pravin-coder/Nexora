import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import {
  AlertCircle,
  CheckCircle2,
  ChevronDown,
  ChevronUp,
  Clock,
  Loader2,
  Pause,
  Play,
  RotateCcw,
  UploadCloud,
  X,
} from 'lucide-react';
import { api, formatBytes } from '../lib/api';
import {
  clearPersistedQueue,
  loadPersistedQueue,
  savePersistedQueue,
} from '../lib/uploadQueueDb';
import { useToast } from './Toast';

export type UploadStatus = 'queued' | 'uploading' | 'paused' | 'completed' | 'failed' | 'cancelled';

export interface UploadRequest {
  file: File;
  parentId: string | null;
  relativePath?: string;
  replaceIds?: string[];
}

export interface UploadTask {
  id: string;
  file: File;
  parentId: string | null;
  relativePath?: string;
  replaceIds: string[];
  status: UploadStatus;
  progress: number;
  statusLabel: string;
  startedAtMs?: number;
  speedBps?: number;
  etaSeconds?: number;
  error?: string;
}

interface UploadQueueContextValue {
  tasks: UploadTask[];
  enqueueUploads: (uploads: UploadRequest[]) => void;
  pauseTask: (id: string) => void;
  resumeTask: (id: string) => void;
  retryTask: (id: string) => void;
  retryAllFailed: () => void;
  cancelTask: (id: string) => void;
  clearCompleted: () => void;
  dismissPanel: () => void;
  hasActiveUploads: boolean;
}

const UploadQueueContext = createContext<UploadQueueContextValue | null>(null);

const DEFAULT_MAX_CONCURRENT_UPLOADS = 1;

let nextUploadId = 1;

function formatSpeed(bps?: number): string {
  if (!bps || !Number.isFinite(bps) || bps <= 0) return '';
  return `${formatBytes(bps)}/s`;
}

function formatEta(seconds?: number): string {
  if (seconds === undefined || !Number.isFinite(seconds) || seconds < 0) return '';
  if (seconds < 60) return `${Math.max(1, Math.ceil(seconds))}s left`;
  const mins = Math.floor(seconds / 60);
  const secs = Math.ceil(seconds % 60);
  if (mins < 60) return secs > 0 ? `${mins}m ${secs}s left` : `${mins}m left`;
  const hrs = Math.floor(mins / 60);
  return `${hrs}h ${mins % 60}m left`;
}

function toCleanStatusLabel(raw?: string): string {
  if (!raw) return 'Uploading';
  const lower = raw.toLowerCase();
  if (lower.includes('retry')) return 'Retrying';
  if (lower.includes('assembl')) return 'Finishing';
  if (lower.includes('resum')) return 'Resuming';
  if (lower.includes('complet') || lower.includes('done')) return 'Done';
  return 'Uploading';
}

export function UploadQueueProvider({
  children,
  onFileUploaded,
  maxConcurrency = DEFAULT_MAX_CONCURRENT_UPLOADS,
}: {
  children: ReactNode;
  onFileUploaded: () => void;
  maxConcurrency?: number;
}) {
  const { notify } = useToast();
  const [tasks, setTasks] = useState<UploadTask[]>([]);
  const [interruptedCount, setInterruptedCount] = useState(0);
  const [collapsed, setCollapsed] = useState(false);

  const tasksRef = useRef<UploadTask[]>([]);
  const controllersRef = useRef<Map<string, AbortController>>(new Map());
  const pausedIdsRef = useRef<Set<string>>(new Set());
  const activeCountRef = useRef<number>(0);
  const batchSummarySentRef = useRef<boolean>(true);
  const onFileUploadedRef = useRef(onFileUploaded);
  const maxConcurrencyRef = useRef(Math.max(1, Math.min(3, maxConcurrency)));

  useEffect(() => {
    void loadPersistedQueue().then((rows) => {
      const pending = rows.filter((r) => r.status === 'queued' || r.status === 'uploading' || r.status === 'paused');
      if (pending.length > 0) {
        setInterruptedCount(pending.length);
        void clearPersistedQueue();
      }
    });
  }, []);

  useEffect(() => {
    const metadata = tasks
      .filter((t) => t.status !== 'completed' && t.status !== 'cancelled')
      .map((t) => ({
        id: t.id,
        fileName: t.file.name,
        size: t.file.size,
        mimeType: t.file.type,
        lastModified: t.file.lastModified,
        parentId: t.parentId,
        status: t.status,
        progress: t.progress,
        updatedAt: Date.now(),
      }));
    void savePersistedQueue(metadata);
  }, [tasks]);

  useEffect(() => {
    maxConcurrencyRef.current = Math.max(1, Math.min(3, maxConcurrency));
  }, [maxConcurrency]);

  useEffect(() => {
    onFileUploadedRef.current = onFileUploaded;
  }, [onFileUploaded]);

  const updateTasks = useCallback((updater: (prev: UploadTask[]) => UploadTask[]) => {
    setTasks((prev) => {
      const next = updater(prev);
      tasksRef.current = next;
      return next;
    });
  }, []);

  const maybeEmitBatchSummary = useCallback(() => {
    if (batchSummarySentRef.current) return;
    const all = tasksRef.current;
    const stillRunning = all.some((t) => t.status === 'queued' || t.status === 'uploading');
    if (stillRunning || all.length === 0) return;

    batchSummarySentRef.current = true;
    const done = all.filter((t) => t.status === 'completed').length;
    const failed = all.filter((t) => t.status === 'failed').length;
    const cancelled = all.filter((t) => t.status === 'cancelled').length;

    if (failed > 0) {
      const title = `${done} uploaded, ${failed} failed`;
      const body = cancelled > 0 ? `${cancelled} cancelled.` : 'Select Retry to upload failed files.';
      notify('error', title, body);
      emitOsNotification(title, body);
    } else if (done > 0) {
      const title = done === 1 ? 'Upload complete' : `${done} uploads complete`;
      notify('success', title);
      emitOsNotification(title, 'All queued transfers finished safely.');
    }
  }, [notify]);

  function emitOsNotification(title: string, body: string) {
    try {
      if (typeof Notification !== 'undefined' && Notification.permission === 'granted' && document.hidden) {
        new Notification(title, { body });
      }
    } catch {
      // Toast fallback already shown.
    }
  }

  const pumpQueue = useCallback(() => {
    while (activeCountRef.current < maxConcurrencyRef.current) {
      const nextTask = tasksRef.current.find(
        (t) => t.status === 'queued' && !controllersRef.current.has(t.id)
      );
      if (!nextTask) {
        if (activeCountRef.current === 0) maybeEmitBatchSummary();
        return;
      }

      activeCountRef.current += 1;
      const startedAtMs = Date.now();
      const controller = new AbortController();
      controllersRef.current.set(nextTask.id, controller);

      updateTasks((prev) =>
        prev.map((t) =>
          t.id === nextTask.id
            ? {
                ...t,
                status: 'uploading',
                progress: 0,
                statusLabel: 'Uploading',
                startedAtMs,
                speedBps: undefined,
                etaSeconds: undefined,
                error: undefined,
              }
            : t
        )
      );

      void api
        .uploadFile(
          nextTask.file,
          nextTask.parentId,
          (pct, rawStatus) => {
            const clamped = Math.max(0, Math.min(100, pct));
            const elapsedSec = Math.max(0.25, (Date.now() - startedAtMs) / 1000);
            const bytesDone = (clamped / 100) * nextTask.file.size;
            const speedBps = bytesDone > 0 ? bytesDone / elapsedSec : undefined;
            const remainingBytes = Math.max(0, nextTask.file.size - bytesDone);
            const etaSeconds =
              speedBps && speedBps > 0 && clamped < 100 ? remainingBytes / speedBps : undefined;

            updateTasks((prev) =>
              prev.map((t) =>
                t.id === nextTask.id
                  ? {
                      ...t,
                      progress: clamped,
                      statusLabel: toCleanStatusLabel(rawStatus),
                      speedBps,
                      etaSeconds,
                    }
                  : t
              )
            );
          },
          controller.signal
        )
        .then(async (uploaded) => {
          try {
            for (const replaceId of nextTask.replaceIds) {
              await api.deleteItem(replaceId);
            }
          } catch (err) {
            try {
              await api.deleteItem(uploaded.id, true);
            } catch (cleanupErr) {
              notify(
                'error',
                `Could not roll back replacement: ${nextTask.file.name}`,
                cleanupErr instanceof Error ? cleanupErr.message : undefined
              );
            }
            throw new Error(
              `Could not move the previous version to Trash: ${
                err instanceof Error ? err.message : 'Unknown error'
              }`
            );
          }
          updateTasks((prev) =>
            prev.map((t) =>
              t.id === nextTask.id
                ? {
                    ...t,
                    status: 'completed',
                    progress: 100,
                    statusLabel: 'Done',
                    speedBps: undefined,
                    etaSeconds: undefined,
                    error: undefined,
                  }
                : t
            )
          );
          onFileUploadedRef.current();
        })
        .catch((err) => {
          const isAbort = err instanceof DOMException && err.name === 'AbortError';
          const isPaused = pausedIdsRef.current.has(nextTask.id);
          const message = err instanceof Error ? err.message : 'Upload failed';
          if (isPaused) {
            pausedIdsRef.current.delete(nextTask.id);
            updateTasks((prev) =>
              prev.map((t) =>
                t.id === nextTask.id
                  ? {
                      ...t,
                      status: 'paused',
                      statusLabel: 'Paused',
                      speedBps: undefined,
                      etaSeconds: undefined,
                      error: undefined,
                    }
                  : t
              )
            );
            return;
          }
          updateTasks((prev) =>
            prev.map((t) =>
              t.id === nextTask.id
                ? {
                    ...t,
                    status: isAbort ? 'cancelled' : 'failed',
                    statusLabel: isAbort ? 'Cancelled' : 'Failed',
                    speedBps: undefined,
                    etaSeconds: undefined,
                    error: isAbort ? undefined : message,
                  }
                : t
            )
          );
        })
        .finally(() => {
          controllersRef.current.delete(nextTask.id);
          activeCountRef.current = Math.max(0, activeCountRef.current - 1);
          window.setTimeout(() => pumpQueue(), 0);
        });
    }
  }, [maybeEmitBatchSummary, notify, updateTasks]);

  const enqueueUploads = useCallback(
    (uploads: UploadRequest[]) => {
      if (uploads.length === 0) return;
      batchSummarySentRef.current = false;
      const newTasks: UploadTask[] = uploads.map((upload) => ({
        id: `up_${nextUploadId++}_${Date.now()}`,
        file: upload.file,
        parentId: upload.parentId,
        relativePath: upload.relativePath,
        replaceIds: upload.replaceIds ?? [],
        status: 'queued',
        progress: 0,
        statusLabel: 'Queued',
      }));
      setCollapsed(false);
      updateTasks((prev) => [...prev, ...newTasks].slice(-200));
      window.setTimeout(() => pumpQueue(), 0);
    },
    [pumpQueue, updateTasks]
  );

  const pauseTask = useCallback(
    (id: string) => {
      const controller = controllersRef.current.get(id);
      if (controller) {
        pausedIdsRef.current.add(id);
        controller.abort();
        return;
      }
      updateTasks((prev) =>
        prev.map((t) =>
          t.id === id && t.status === 'queued'
            ? { ...t, status: 'paused', statusLabel: 'Paused', speedBps: undefined, etaSeconds: undefined }
            : t
        )
      );
    },
    [updateTasks]
  );

  const resumeTask = useCallback(
    (id: string) => {
      batchSummarySentRef.current = false;
      updateTasks((prev) =>
        prev.map((t) =>
          t.id === id && t.status === 'paused'
            ? { ...t, status: 'queued', statusLabel: 'Queued', error: undefined }
            : t
        )
      );
      window.setTimeout(() => pumpQueue(), 0);
    },
    [pumpQueue, updateTasks]
  );

  const retryTask = useCallback(
    (id: string) => {
      batchSummarySentRef.current = false;
      updateTasks((prev) =>
        prev.map((t) =>
          t.id === id && (t.status === 'failed' || t.status === 'cancelled')
            ? {
                ...t,
                status: 'queued',
                progress: 0,
                statusLabel: 'Queued',
                speedBps: undefined,
                etaSeconds: undefined,
                error: undefined,
              }
            : t
        )
      );
      setCollapsed(false);
      window.setTimeout(() => pumpQueue(), 0);
    },
    [pumpQueue, updateTasks]
  );

  const retryAllFailed = useCallback(() => {
    batchSummarySentRef.current = false;
    updateTasks((prev) =>
      prev.map((t) =>
        t.status === 'failed' || t.status === 'cancelled'
          ? {
              ...t,
              status: 'queued',
              progress: 0,
              statusLabel: 'Queued',
              speedBps: undefined,
              etaSeconds: undefined,
              error: undefined,
            }
          : t
      )
    );
    window.setTimeout(() => pumpQueue(), 0);
  }, [pumpQueue, updateTasks]);

  const cancelTask = useCallback(
    (id: string) => {
      const controller = controllersRef.current.get(id);
      if (controller) {
        controller.abort();
        return;
      }
      updateTasks((prev) =>
        prev.map((t) =>
          t.id === id && t.status === 'queued'
            ? { ...t, status: 'cancelled', statusLabel: 'Cancelled' }
            : t
        )
      );
      window.setTimeout(() => maybeEmitBatchSummary(), 0);
    },
    [maybeEmitBatchSummary, updateTasks]
  );

  const clearCompleted = useCallback(() => {
    updateTasks((prev) => prev.filter((t) => t.status !== 'completed' && t.status !== 'cancelled'));
  }, [updateTasks]);

  const dismissPanel = useCallback(() => {
    const hasActive = tasksRef.current.some((t) => t.status === 'queued' || t.status === 'uploading');
    if (hasActive) {
      setCollapsed(true);
      return;
    }
    updateTasks(() => []);
  }, [updateTasks]);

  const hasActiveUploads = tasks.some((t) => t.status === 'queued' || t.status === 'uploading');
  useEffect(() => {
    if (!hasActiveUploads) return;
    const onBeforeUnload = (e: BeforeUnloadEvent) => {
      e.preventDefault();
    };
    window.addEventListener('beforeunload', onBeforeUnload);
    return () => window.removeEventListener('beforeunload', onBeforeUnload);
  }, [hasActiveUploads]);

  useEffect(() => {
    const controllers = controllersRef.current;
    return () => {
      controllers.forEach((c) => c.abort());
      controllers.clear();
    };
  }, []);

  const completedCount = tasks.filter((t) => t.status === 'completed').length;
  const failedCount = tasks.filter((t) => t.status === 'failed').length;
  const overallProgress =
    tasks.length > 0
      ? Math.round(
          tasks.reduce((sum, t) => sum + (t.status === 'completed' ? 100 : t.progress), 0) /
            tasks.length
        )
      : 0;

  return (
    <UploadQueueContext.Provider
      value={{
        tasks,
        enqueueUploads,
        pauseTask,
        resumeTask,
        retryTask,
        retryAllFailed,
        cancelTask,
        clearCompleted,
        dismissPanel,
        hasActiveUploads,
      }}
    >
      {children}

      {interruptedCount > 0 && tasks.length === 0 && (
        <div className="fixed bottom-4 right-4 z-[60] w-[calc(100vw-2rem)] max-w-sm rounded-2xl border border-amber-500/35 bg-[#0e131e]/95 px-4 py-3 shadow-2xl backdrop-blur-xl flex items-center justify-between gap-3">
          <div className="min-w-0">
            <p className="text-xs font-semibold text-white">
              {interruptedCount} interrupted transfer{interruptedCount === 1 ? '' : 's'}
            </p>
            <p className="text-[10px] text-slate-400">
              Page reloaded before completion. Re-select files to resume safely.
            </p>
          </div>
          <button
            type="button"
            onClick={() => setInterruptedCount(0)}
            className="rounded-lg p-1 text-slate-400 hover:bg-slate-800 hover:text-white"
            aria-label="Dismiss"
          >
            <X className="h-3.5 w-3.5" />
          </button>
        </div>
      )}

      {tasks.length > 0 && (
        <div className="fixed bottom-4 right-4 z-[60] w-[calc(100vw-2rem)] max-w-sm rounded-2xl border border-slate-700/80 bg-[#0e131e]/95 shadow-2xl backdrop-blur-xl overflow-hidden nx-safe-bottom">
          {/* Header */}
          <div className="flex items-center justify-between gap-2 px-4 py-3 border-b border-slate-800/80 bg-slate-900/60">
            <button
              type="button"
              onClick={() => setCollapsed((c) => !c)}
              className="flex items-center gap-2.5 min-w-0 flex-1 text-left"
            >
              {hasActiveUploads ? (
                <Loader2 className="h-4 w-4 text-sky-400 animate-spin shrink-0" />
              ) : failedCount > 0 ? (
                <AlertCircle className="h-4 w-4 text-rose-400 shrink-0" />
              ) : (
                <CheckCircle2 className="h-4 w-4 text-emerald-400 shrink-0" />
              )}
              <div className="min-w-0">
                <p className="text-xs font-semibold text-white truncate">
                  {hasActiveUploads
                    ? `Uploading ${Math.min(completedCount + 1, tasks.length)} of ${tasks.length}`
                    : failedCount > 0
                      ? `${failedCount} failed · ${completedCount} done`
                      : `${completedCount} upload${completedCount === 1 ? '' : 's'} complete`}
                </p>
                <p className="text-[10px] text-slate-400 tabular-nums">{overallProgress}%</p>
              </div>
            </button>

            <div className="flex items-center gap-1 shrink-0">
              {failedCount > 0 && (
                <button
                  type="button"
                  onClick={retryAllFailed}
                  className="rounded-md px-2 py-1 text-[10px] font-medium text-sky-300 hover:bg-sky-500/15 transition"
                >
                  Retry all
                </button>
              )}
              <button
                type="button"
                onClick={() => setCollapsed((c) => !c)}
                className="rounded-md p-1 text-slate-400 hover:bg-slate-800 hover:text-white transition"
                aria-label={collapsed ? 'Expand uploads' : 'Collapse uploads'}
              >
                {collapsed ? <ChevronUp className="h-3.5 w-3.5" /> : <ChevronDown className="h-3.5 w-3.5" />}
              </button>
              <button
                type="button"
                onClick={dismissPanel}
                className="rounded-md p-1 text-slate-400 hover:bg-slate-800 hover:text-white transition"
                aria-label={hasActiveUploads ? 'Minimize uploads' : 'Close uploads'}
              >
                <X className="h-3.5 w-3.5" />
              </button>
            </div>
          </div>

          {hasActiveUploads && (
            <div className="h-1 w-full bg-slate-800 overflow-hidden">
              <div
                className="h-full bg-gradient-to-r from-sky-500 to-indigo-400 transition-all duration-300"
                style={{ width: `${overallProgress}%` }}
              />
            </div>
          )}

          {!collapsed && (
            <>
              <div className="max-h-64 overflow-y-auto divide-y divide-slate-800/60">
                {tasks.map((t) => {
                  const speedText = formatSpeed(t.speedBps);
                  const etaText = formatEta(t.etaSeconds);
                  const metrics = [speedText, etaText].filter(Boolean).join(' · ');

                  return (
                    <div key={t.id} className="px-4 py-2.5 flex items-start gap-3">
                      <div className="mt-0.5 shrink-0">
                        {t.status === 'completed' ? (
                          <CheckCircle2 className="h-4 w-4 text-emerald-400" />
                        ) : t.status === 'failed' ? (
                          <AlertCircle className="h-4 w-4 text-rose-400" />
                        ) : t.status === 'uploading' ? (
                          <UploadCloud className="h-4 w-4 text-sky-400" />
                        ) : t.status === 'cancelled' ? (
                          <X className="h-4 w-4 text-slate-500" />
                        ) : (
                          <Clock className="h-4 w-4 text-slate-500" />
                        )}
                      </div>

                      <div className="min-w-0 flex-1">
                        <div className="flex items-center justify-between gap-2">
                          <p className="text-xs font-medium text-slate-100 truncate" title={t.relativePath}>
                            {t.relativePath ?? t.file.name}
                          </p>
                          <span className="text-[10px] text-slate-400 shrink-0 tabular-nums">
                            {t.status === 'uploading' ? `${t.progress}%` : t.statusLabel}
                          </span>
                        </div>

                        {t.status === 'uploading' && (
                          <div className="mt-1.5">
                            <div className="h-1 w-full rounded-full bg-slate-800 overflow-hidden">
                              <div
                                className="h-full bg-sky-400 transition-all duration-200"
                                style={{ width: `${t.progress}%` }}
                              />
                            </div>
                            <p className="mt-1 text-[10px] text-slate-400 tabular-nums truncate">
                              {metrics ? `${t.statusLabel} · ${metrics}` : t.statusLabel}
                            </p>
                          </div>
                        )}

                        {t.status === 'failed' && t.error && (
                          <p className="mt-0.5 text-[10px] text-rose-300/90 break-words">{t.error}</p>
                        )}
                      </div>

                      <div className="shrink-0 flex items-center gap-1">
                        {t.status === 'paused' && (
                          <button
                            type="button"
                            onClick={() => resumeTask(t.id)}
                            className="rounded-md p-1 text-slate-400 hover:bg-slate-800 hover:text-sky-300 transition"
                            title="Resume"
                          >
                            <Play className="h-3.5 w-3.5" />
                          </button>
                        )}
                        {(t.status === 'queued' || t.status === 'uploading') && (
                          <button
                            type="button"
                            onClick={() => pauseTask(t.id)}
                            className="rounded-md p-1 text-slate-400 hover:bg-slate-800 hover:text-amber-300 transition"
                            title="Pause"
                          >
                            <Pause className="h-3.5 w-3.5" />
                          </button>
                        )}
                        {(t.status === 'failed' || t.status === 'cancelled') && (
                          <button
                            type="button"
                            onClick={() => retryTask(t.id)}
                            className="rounded-md p-1 text-slate-400 hover:bg-slate-800 hover:text-sky-300 transition"
                            title="Retry"
                          >
                            <RotateCcw className="h-3.5 w-3.5" />
                          </button>
                        )}
                        {(t.status === 'queued' || t.status === 'uploading' || t.status === 'paused') && (
                          <button
                            type="button"
                            onClick={() => cancelTask(t.id)}
                            className="rounded-md p-1 text-slate-400 hover:bg-slate-800 hover:text-rose-300 transition"
                            title="Cancel"
                          >
                            <X className="h-3.5 w-3.5" />
                          </button>
                        )}
                      </div>
                    </div>
                  );
                })}
              </div>
              {completedCount > 0 && (
                <div className="px-4 py-2 border-t border-slate-800/80 bg-slate-900/40 flex justify-end">
                  <button
                    type="button"
                    onClick={clearCompleted}
                    className="text-[11px] font-medium text-slate-400 hover:text-white transition"
                  >
                    Clear completed
                  </button>
                </div>
              )}
            </>
          )}
        </div>
      )}
    </UploadQueueContext.Provider>
  );
}

export function useUploadQueue(): UploadQueueContextValue {
  const ctx = useContext(UploadQueueContext);
  if (!ctx) {
    throw new Error('useUploadQueue must be used within UploadQueueProvider');
  }
  return ctx;
}
