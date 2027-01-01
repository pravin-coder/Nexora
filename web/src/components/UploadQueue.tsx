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
  RotateCcw,
  UploadCloud,
  X,
} from 'lucide-react';
import { api, formatBytes } from '../lib/api';
import { useToast } from './Toast';

export type UploadStatus = 'queued' | 'uploading' | 'completed' | 'failed' | 'cancelled';

export interface UploadTask {
  id: string;
  file: File;
  parentId: string | null;
  status: UploadStatus;
  progress: number;
  statusText: string;
  error?: string;
}

interface UploadQueueContextValue {
  tasks: UploadTask[];
  enqueueFiles: (files: File[], parentId: string | null) => void;
  retryTask: (id: string) => void;
  retryAllFailed: () => void;
  cancelTask: (id: string) => void;
  clearCompleted: () => void;
  dismissPanel: () => void;
  hasActiveUploads: boolean;
}

const UploadQueueContext = createContext<UploadQueueContextValue | null>(null);

const MAX_CONCURRENT_SMALL = 2;
const LARGE_FILE_THRESHOLD = 10 * 1024 * 1024; // 10 MiB

let nextUploadId = 1;

export function UploadQueueProvider({
  children,
  onFileUploaded,
}: {
  children: ReactNode;
  onFileUploaded: () => void;
}) {
  const { notify } = useToast();
  const [tasks, setTasks] = useState<UploadTask[]>([]);
  const [collapsed, setCollapsed] = useState(false);

  const tasksRef = useRef<UploadTask[]>([]);
  const controllersRef = useRef<Map<string, AbortController>>(new Map());
  const activeIdsRef = useRef<Set<string>>(new Set());
  const activeLargeRef = useRef<boolean>(false);
  const onFileUploadedRef = useRef(onFileUploaded);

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

  const pumpQueue = useCallback(() => {
    const current = tasksRef.current;
    const queued = current.filter((t) => t.status === 'queued' && !activeIdsRef.current.has(t.id));
    if (queued.length === 0) return;

    for (const candidate of queued) {
      const isLarge = candidate.file.size > LARGE_FILE_THRESHOLD;
      if (isLarge) {
        if (activeLargeRef.current || activeIdsRef.current.size > 0) {
          continue;
        }
      } else {
        if (activeLargeRef.current || activeIdsRef.current.size >= MAX_CONCURRENT_SMALL) {
          continue;
        }
      }

      activeIdsRef.current.add(candidate.id);
      if (isLarge) {
        activeLargeRef.current = true;
      }

      const controller = new AbortController();
      controllersRef.current.set(candidate.id, controller);

      updateTasks((prev) =>
        prev.map((t) =>
          t.id === candidate.id
            ? { ...t, status: 'uploading', progress: 0, statusText: 'Starting...', error: undefined }
            : t
        )
      );

      void api
        .uploadFile(
          candidate.file,
          candidate.parentId,
          (pct, statusText) => {
            updateTasks((prev) =>
              prev.map((t) =>
                t.id === candidate.id
                  ? {
                      ...t,
                      progress: pct,
                      statusText: statusText ?? 'Uploading...',
                    }
                  : t
              )
            );
          },
          controller.signal
        )
        .then(() => {
          updateTasks((prev) =>
            prev.map((t) =>
              t.id === candidate.id
                ? { ...t, status: 'completed', progress: 100, statusText: 'Completed', error: undefined }
                : t
            )
          );
          onFileUploadedRef.current();
        })
        .catch((err) => {
          const isAbort = err instanceof DOMException && err.name === 'AbortError';
          const message = err instanceof Error ? err.message : 'Upload failed';
          updateTasks((prev) =>
            prev.map((t) =>
              t.id === candidate.id
                ? {
                    ...t,
                    status: isAbort ? 'cancelled' : 'failed',
                    statusText: isAbort ? 'Cancelled' : 'Failed',
                    error: isAbort ? undefined : message,
                  }
                : t
            )
          );
          if (!isAbort) {
            notify('error', `Failed: ${candidate.file.name}`, message);
          }
        })
        .finally(() => {
          controllersRef.current.delete(candidate.id);
          activeIdsRef.current.delete(candidate.id);
          if (isLarge) {
            activeLargeRef.current = false;
          }
          // Schedule next tick so state commits cleanly before picking the next task.
          window.setTimeout(() => pumpQueue(), 0);
        });
    }
  }, [notify, updateTasks]);

  const enqueueFiles = useCallback(
    (files: File[], parentId: string | null) => {
      if (files.length === 0) return;
      const newTasks: UploadTask[] = files.map((file) => ({
        id: `up_${nextUploadId++}_${Date.now()}`,
        file,
        parentId,
        status: 'queued',
        progress: 0,
        statusText: 'Waiting in queue',
      }));
      setCollapsed(false);
      updateTasks((prev) => [...newTasks, ...prev].slice(0, 200));
      notify(
        'info',
        files.length === 1 ? `Added "${files[0].name}"` : `Added ${files.length} files to upload queue`
      );
      window.setTimeout(() => pumpQueue(), 0);
    },
    [notify, pumpQueue, updateTasks]
  );

  const retryTask = useCallback(
    (id: string) => {
      updateTasks((prev) =>
        prev.map((t) =>
          t.id === id && (t.status === 'failed' || t.status === 'cancelled')
            ? { ...t, status: 'queued', progress: 0, statusText: 'Queued for retry', error: undefined }
            : t
        )
      );
      setCollapsed(false);
      window.setTimeout(() => pumpQueue(), 0);
    },
    [pumpQueue, updateTasks]
  );

  const retryAllFailed = useCallback(() => {
    updateTasks((prev) =>
      prev.map((t) =>
        t.status === 'failed' || t.status === 'cancelled'
          ? { ...t, status: 'queued', progress: 0, statusText: 'Queued for retry', error: undefined }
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
            ? { ...t, status: 'cancelled', statusText: 'Cancelled' }
            : t
        )
      );
    },
    [updateTasks]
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

  // Warn user before closing tab while uploads are in progress
  const hasActiveUploads = tasks.some((t) => t.status === 'queued' || t.status === 'uploading');
  useEffect(() => {
    if (!hasActiveUploads) return;
    const onBeforeUnload = (e: BeforeUnloadEvent) => {
      e.preventDefault();
    };
    window.addEventListener('beforeunload', onBeforeUnload);
    return () => window.removeEventListener('beforeunload', onBeforeUnload);
  }, [hasActiveUploads]);

  // Abort pending uploads on unmount
  useEffect(() => {
    const controllers = controllersRef.current;
    return () => {
      controllers.forEach((c) => c.abort());
      controllers.clear();
    };
  }, []);

  const completedCount = tasks.filter((t) => t.status === 'completed').length;
  const failedCount = tasks.filter((t) => t.status === 'failed').length;
  const activeCount = tasks.filter((t) => t.status === 'uploading' || t.status === 'queued').length;
  const overallProgress =
    tasks.length > 0
      ? Math.round(tasks.reduce((sum, t) => sum + (t.status === 'completed' ? 100 : t.progress), 0) / tasks.length)
      : 0;

  return (
    <UploadQueueContext.Provider
      value={{
        tasks,
        enqueueFiles,
        retryTask,
        retryAllFailed,
        cancelTask,
        clearCompleted,
        dismissPanel,
        hasActiveUploads,
      }}
    >
      {children}

      {tasks.length > 0 && (
        <div className="fixed bottom-4 right-4 z-[60] w-[calc(100vw-2rem)] max-w-sm rounded-2xl border border-slate-700/80 bg-[#0e131e]/95 shadow-2xl backdrop-blur-xl overflow-hidden">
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
                    ? `Uploading ${activeCount} item${activeCount === 1 ? '' : 's'}...`
                    : failedCount > 0
                      ? `${failedCount} failed · ${completedCount} done`
                      : `${completedCount} upload${completedCount === 1 ? '' : 's'} complete`}
                </p>
                <p className="text-[10px] text-slate-400 tabular-nums">
                  {overallProgress}% overall · {tasks.length} total
                </p>
              </div>
            </button>

            <div className="flex items-center gap-1 shrink-0">
              {failedCount > 0 && (
                <button
                  type="button"
                  onClick={retryAllFailed}
                  className="rounded-md px-2 py-1 text-[10px] font-medium text-sky-300 hover:bg-sky-500/15 transition"
                  title="Retry all failed"
                >
                  Retry all
                </button>
              )}
              <button
                type="button"
                onClick={() => setCollapsed((c) => !c)}
                className="rounded-md p-1 text-slate-400 hover:bg-slate-800 hover:text-white transition"
                aria-label={collapsed ? 'Expand upload queue' : 'Collapse upload queue'}
              >
                {collapsed ? <ChevronUp className="h-3.5 w-3.5" /> : <ChevronDown className="h-3.5 w-3.5" />}
              </button>
              <button
                type="button"
                onClick={dismissPanel}
                className="rounded-md p-1 text-slate-400 hover:bg-slate-800 hover:text-white transition"
                aria-label={hasActiveUploads ? 'Minimize upload queue' : 'Close upload queue'}
              >
                <X className="h-3.5 w-3.5" />
              </button>
            </div>
          </div>

          {/* Overall thin progress bar */}
          {hasActiveUploads && (
            <div className="h-1 w-full bg-slate-800 overflow-hidden">
              <div
                className="h-full bg-gradient-to-r from-sky-500 to-indigo-400 transition-all duration-300"
                style={{ width: `${overallProgress}%` }}
              />
            </div>
          )}

          {/* Task list */}
          {!collapsed && (
            <>
              <div className="max-h-64 overflow-y-auto divide-y divide-slate-800/60">
                {tasks.map((t) => (
                  <div key={t.id} className="px-4 py-2.5 flex items-start gap-3">
                    <div className="mt-0.5 shrink-0">
                      {t.status === 'completed' ? (
                        <CheckCircle2 className="h-4 w-4 text-emerald-400" />
                      ) : t.status === 'failed' ? (
                        <AlertCircle className="h-4 w-4 text-rose-400" />
                      ) : t.status === 'uploading' ? (
                        <UploadCloud className="h-4 w-4 text-sky-400 animate-pulse" />
                      ) : t.status === 'cancelled' ? (
                        <X className="h-4 w-4 text-slate-500" />
                      ) : (
                        <Clock className="h-4 w-4 text-slate-500" />
                      )}
                    </div>
                    <div className="min-w-0 flex-1">
                      <div className="flex items-center justify-between gap-2">
                        <p className="text-xs font-medium text-slate-200 truncate">{t.file.name}</p>
                        <span className="text-[10px] text-slate-500 shrink-0 tabular-nums">
                          {formatBytes(t.file.size)}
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
                          <div className="mt-1 flex justify-between text-[10px] text-slate-400">
                            <span className="truncate">{t.statusText}</span>
                            <span className="tabular-nums ml-2">{t.progress}%</span>
                          </div>
                        </div>
                      )}
                      {t.status === 'queued' && (
                        <p className="mt-0.5 text-[10px] text-slate-500">{t.statusText}</p>
                      )}
                      {t.status === 'failed' && (
                        <p className="mt-0.5 text-[10px] text-rose-300/90 break-words">
                          {t.error || 'Upload failed'}
                        </p>
                      )}
                      {t.status === 'cancelled' && (
                        <p className="mt-0.5 text-[10px] text-slate-500">Cancelled</p>
                      )}
                    </div>
                    <div className="shrink-0 flex items-center gap-1">
                      {(t.status === 'failed' || t.status === 'cancelled') && (
                        <button
                          type="button"
                          onClick={() => retryTask(t.id)}
                          className="rounded-md p-1 text-slate-400 hover:bg-slate-800 hover:text-sky-300 transition"
                          title="Retry upload"
                        >
                          <RotateCcw className="h-3.5 w-3.5" />
                        </button>
                      )}
                      {(t.status === 'queued' || t.status === 'uploading') && (
                        <button
                          type="button"
                          onClick={() => cancelTask(t.id)}
                          className="rounded-md p-1 text-slate-400 hover:bg-slate-800 hover:text-rose-300 transition"
                          title="Cancel upload"
                        >
                          <X className="h-3.5 w-3.5" />
                        </button>
                      )}
                    </div>
                  </div>
                ))}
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
