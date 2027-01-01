import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useInfiniteQuery, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  AlertCircle,
  CheckSquare,
  ChevronLeft,
  ChevronRight,
  Download,
  Image as ImageIcon,
  Play,
  RefreshCw,
  Square,
  Trash2,
  X,
} from 'lucide-react';
import { api, formatBytes, type FileItem } from '../lib/api';
import { Modal } from './Modal';
import { useToast } from './Toast';

type MediaPurpose = 'view' | 'thumb';
type MediaFilter = 'all' | 'photos' | 'videos';
const PHOTOS_PAGE_SIZE = 60;

function directMediaUrl(itemId: string, purpose: MediaPurpose): string {
  return purpose === 'thumb' ? api.thumbnailUrl(itemId) : api.fileDownloadUrl(itemId, true);
}

function formatDateGroup(iso: string): string {
  const date = new Date(iso);
  const now = new Date();
  const todayKey = now.toDateString();
  const yesterday = new Date(now);
  yesterday.setDate(now.getDate() - 1);
  if (date.toDateString() === todayKey) return 'Today';
  if (date.toDateString() === yesterday.toDateString()) return 'Yesterday';
  return date.toLocaleDateString(undefined, { weekday: 'short', month: 'short', day: 'numeric', year: 'numeric' });
}

interface PhotoTileImageProps {
  item: FileItem;
  bearerMode: boolean;
  cachedUrl?: string;
  batchLoading: boolean;
  batchError: boolean;
  onRefreshUrl: (id: string, purpose: MediaPurpose) => Promise<string>;
}

function PhotoTileImage({
  item,
  bearerMode,
  cachedUrl,
  batchLoading,
  batchError,
  onRefreshUrl,
}: PhotoTileImageProps) {
  const purpose: MediaPurpose = item.thumbnailStatus === 'READY' ? 'thumb' : 'view';
  const [overrideUrl, setOverrideUrl] = useState<string | null>(null);
  const [loadError, setLoadError] = useState(false);
  const [retrying, setRetrying] = useState(false);
  const autoRefreshedRef = useRef(false);

  useEffect(() => {
    setOverrideUrl(null);
    setLoadError(false);
    autoRefreshedRef.current = false;
  }, [item.id, purpose]);

  const url = bearerMode ? (overrideUrl ?? cachedUrl) : directMediaUrl(item.id, purpose);

  const handleError = async () => {
    if (!bearerMode) {
      setLoadError(true);
      return;
    }
    if (!autoRefreshedRef.current) {
      autoRefreshedRef.current = true;
      setRetrying(true);
      try {
        const freshUrl = await onRefreshUrl(item.id, purpose);
        setOverrideUrl(freshUrl);
        setLoadError(false);
      } catch {
        setLoadError(true);
      } finally {
        setRetrying(false);
      }
      return;
    }
    setLoadError(true);
  };

  if (loadError || (bearerMode && !url && !batchLoading)) {
    return (
      <div className="flex h-full w-full flex-col items-center justify-center gap-1 bg-slate-900 p-2 text-center">
        <AlertCircle className="h-5 w-5 text-rose-400" />
        <span className="text-[10px] text-slate-400">
          {batchError ? 'Preview failed' : 'Preview unavailable'}
        </span>
      </div>
    );
  }

  if (!url || retrying) {
    return <div className="h-full w-full bg-slate-900 animate-pulse" />;
  }

  return (
    <img
      src={url}
      alt={item.name}
      loading="lazy"
      onError={() => {
        void handleError();
      }}
      className="h-full w-full object-cover group-hover:scale-105 transition duration-300"
    />
  );
}

interface LightboxMediaProps {
  item: FileItem;
  bearerMode: boolean;
  onRefreshUrl: (id: string, purpose: MediaPurpose) => Promise<string>;
}

function LightboxMedia({ item, bearerMode, onRefreshUrl }: LightboxMediaProps) {
  const [overrideUrl, setOverrideUrl] = useState<string | null>(null);
  const [mediaError, setMediaError] = useState(false);
  const autoRefreshedRef = useRef(false);

  const {
    data: queriedUrl,
    isLoading,
    isError,
    error,
    refetch,
  } = useQuery({
    queryKey: ['media-url', item.id, 'view'],
    queryFn: () => onRefreshUrl(item.id, 'view'),
    enabled: bearerMode,
    staleTime: 60_000,
    gcTime: 90_000,
  });

  useEffect(() => {
    setOverrideUrl(null);
    setMediaError(false);
    autoRefreshedRef.current = false;
  }, [item.id]);

  const url = bearerMode ? (overrideUrl ?? queriedUrl) : directMediaUrl(item.id, 'view');

  const handleMediaError = async () => {
    if (!bearerMode) {
      setMediaError(true);
      return;
    }
    if (!autoRefreshedRef.current) {
      autoRefreshedRef.current = true;
      try {
        const freshUrl = await onRefreshUrl(item.id, 'view');
        setOverrideUrl(freshUrl);
        setMediaError(false);
      } catch {
        setMediaError(true);
      }
      return;
    }
    setMediaError(true);
  };

  if (isError || mediaError) {
    return (
      <div className="flex flex-col items-center gap-3 text-center">
        <AlertCircle className="h-8 w-8 text-rose-400" />
        <p className="text-sm text-rose-300">
          {error instanceof Error ? error.message : 'Unable to load media preview.'}
        </p>
        <button
          type="button"
          onClick={() => {
            autoRefreshedRef.current = false;
            setMediaError(false);
            setOverrideUrl(null);
            if (bearerMode) {
              void refetch();
            }
          }}
          className="inline-flex items-center gap-1.5 rounded-xl border border-slate-700 px-3.5 py-1.5 text-xs text-slate-200 hover:bg-slate-800"
        >
          <RefreshCw className="h-3.5 w-3.5" />
          Retry
        </button>
      </div>
    );
  }

  if (isLoading || !url) {
    return <div className="text-sm text-slate-400">Preparing secure stream...</div>;
  }

  return item.mimeType?.startsWith('video/') ? (
    <video
      src={url}
      controls
      autoPlay
      onError={() => {
        void handleMediaError();
      }}
      className="max-h-full max-w-full rounded-xl shadow-2xl"
    />
  ) : (
    <img
      src={url}
      alt={item.name}
      onError={() => {
        void handleMediaError();
      }}
      className="max-h-full max-w-full object-contain rounded-xl shadow-2xl"
    />
  );
}

export function PhotosView() {
  const queryClient = useQueryClient();
  const { notify } = useToast();
  const [activeIndex, setActiveIndex] = useState<number | null>(null);
  const [filter, setFilter] = useState<MediaFilter>('all');
  const [downloadError, setDownloadError] = useState('');
  const [selectionMode, setSelectionMode] = useState(false);
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [deleteConfirmOpen, setDeleteConfirmOpen] = useState(false);
  const [bulkBusy, setBulkBusy] = useState(false);
  const bearerMode = api.hasBearerToken();

  const {
    data: photoPages,
    isLoading,
    isError,
    error,
    refetch,
    hasNextPage,
    isFetchingNextPage,
    fetchNextPage,
  } = useInfiniteQuery({
    queryKey: ['photos'],
    initialPageParam: 0,
    queryFn: ({ pageParam }) => api.listPhotos(pageParam, PHOTOS_PAGE_SIZE),
    getNextPageParam: (lastPage, allPages) =>
      lastPage.length === PHOTOS_PAGE_SIZE ? allPages.length : undefined,
  });

  const allItems = useMemo(() => {
    if (!photoPages) return [];
    const seen = new Set<string>();
    const merged: FileItem[] = [];
    for (const page of photoPages.pages) {
      for (const item of page) {
        if (!seen.has(item.id)) {
          seen.add(item.id);
          merged.push(item);
        }
      }
    }
    return merged;
  }, [photoPages]);

  const items = useMemo(() => {
    if (filter === 'all') return allItems;
    if (filter === 'videos') return allItems.filter((i) => i.mimeType?.startsWith('video/'));
    return allItems.filter((i) => !i.mimeType?.startsWith('video/'));
  }, [allItems, filter]);

  const selectedItems = useMemo(
    () => allItems.filter((item) => selectedIds.has(item.id)),
    [allItems, selectedIds]
  );

  function toggleSelected(id: string) {
    setSelectedIds((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }

  function toggleSelectionMode() {
    setSelectionMode((enabled) => !enabled);
    setSelectedIds(new Set());
    setActiveIndex(null);
  }

  async function downloadSelected() {
    setBulkBusy(true);
    const failures: string[] = [];
    try {
      for (const item of selectedItems) {
        try {
          await api.triggerDownload(item.id, item.name);
        } catch (err) {
          failures.push(`${item.name}: ${err instanceof Error ? err.message : 'Download failed'}`);
        }
      }
      if (failures.length > 0) {
        notify('error', `${failures.length} of ${selectedItems.length} downloads failed`, failures.join('\n'));
      } else {
        notify('success', `Started ${selectedItems.length} download${selectedItems.length === 1 ? '' : 's'}`);
      }
    } finally {
      setBulkBusy(false);
    }
  }

  async function moveSelectedToTrash() {
    setBulkBusy(true);
    const results = await Promise.allSettled(selectedItems.map((item) => api.deleteItem(item.id)));
    const failed = results.filter((result) => result.status === 'rejected');
    const succeeded = results.length - failed.length;
    const failedIds = new Set(
      selectedItems.filter((_, index) => results[index].status === 'rejected').map((item) => item.id)
    );
    setBulkBusy(false);
    setDeleteConfirmOpen(false);
    setSelectedIds(failedIds);
    if (succeeded > 0) {
      await queryClient.invalidateQueries({ queryKey: ['photos'] });
      notify('success', `Moved ${succeeded} item${succeeded === 1 ? '' : 's'} to Trash`);
    }
    if (failed.length > 0) {
      const messages = failed.map((result) =>
        result.status === 'rejected' && result.reason instanceof Error
          ? result.reason.message
          : 'Could not move an item to Trash'
      );
      notify('error', `${failed.length} item${failed.length === 1 ? '' : 's'} could not be moved`, messages.join('\n'));
    }
  }

  const grouped = useMemo(() => {
    const groups: Array<{ label: string; entries: Array<{ item: FileItem; index: number }> }> = [];
    const byLabel = new Map<string, Array<{ item: FileItem; index: number }>>();
    items.forEach((item, index) => {
      const label = formatDateGroup(item.takenAt ?? item.createdAt);
      if (!byLabel.has(label)) {
        const list: Array<{ item: FileItem; index: number }> = [];
        byLabel.set(label, list);
        groups.push({ label, entries: list });
      }
      byLabel.get(label)!.push({ item, index });
    });
    return groups;
  }, [items]);

  const active = activeIndex !== null && activeIndex >= 0 && activeIndex < items.length ? items[activeIndex] : null;

  useEffect(() => {
    if (activeIndex === null) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setActiveIndex(null);
      if (e.key === 'ArrowRight') {
        setActiveIndex((prev) => (prev !== null && prev < items.length - 1 ? prev + 1 : prev));
      }
      if (e.key === 'ArrowLeft') {
        setActiveIndex((prev) => (prev !== null && prev > 0 ? prev - 1 : prev));
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [activeIndex, items.length]);

  const signRequests = useMemo(
    () =>
      allItems
        .filter((item) => !item.mimeType?.startsWith('video/'))
        .map((item) => ({
          id: item.id,
          purpose: (item.thumbnailStatus === 'READY' ? 'thumb' : 'view') as MediaPurpose,
        })),
    [allItems]
  );

  const signKey = useMemo(
    () => signRequests.map((r) => `${r.id}:${r.purpose}`).join(','),
    [signRequests]
  );

  const {
    data: signedUrlMap = {},
    isLoading: signedUrlsLoading,
    isFetching: signedUrlsFetching,
    isError: signedUrlsError,
    error: signedUrlsErrObj,
    refetch: refetchSignedUrls,
  } = useQuery({
    queryKey: ['photo-media-urls', signKey],
    queryFn: () => api.createSignedMediaUrls(signRequests),
    enabled: bearerMode && signRequests.length > 0,
    staleTime: 60_000,
    gcTime: 90_000,
  });

  const signedUrlsBusy = signedUrlsLoading || (signedUrlsFetching && Object.keys(signedUrlMap).length === 0);

  const refreshMediaUrl = useCallback(async (id: string, purpose: MediaPurpose): Promise<string> => {
    const signed = await api.createSignedMediaUrl(id, purpose);
    return signed.url;
  }, []);

  return (
    <div className="flex flex-col h-full min-w-0">
      {/* Header */}
      <div className="shrink-0 border-b border-slate-800/80 bg-[#0b0f18]/80 backdrop-blur px-4 sm:px-6 py-3.5 flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-base font-semibold text-white">Photos Timeline</h2>
          <p className="text-xs text-slate-500 tabular-nums">{items.length} media item{items.length === 1 ? '' : 's'}</p>
        </div>

        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={toggleSelectionMode}
            aria-pressed={selectionMode}
            className={`inline-flex items-center gap-1.5 rounded-xl border px-2.5 py-1.5 text-xs font-medium transition ${
              selectionMode
                ? 'border-sky-500/40 bg-sky-500/15 text-sky-300'
                : 'border-slate-800 bg-slate-900/90 text-slate-300 hover:border-slate-700'
            }`}
          >
            <CheckSquare className="h-3.5 w-3.5" />
            <span>{selectionMode ? 'Done' : 'Select'}</span>
          </button>
          <div className="flex items-center gap-1 rounded-xl border border-slate-800 bg-slate-900/90 p-0.5">
            {(['all', 'photos', 'videos'] as MediaFilter[]).map((f) => (
              <button
                key={f}
                type="button"
                onClick={() => {
                  setFilter(f);
                  setActiveIndex(null);
                  setSelectedIds(new Set());
                }}
                className={`rounded-lg px-2.5 py-1 text-[11px] font-medium capitalize transition ${
                  filter === f ? 'bg-slate-800 text-white' : 'text-slate-400 hover:text-slate-200'
                }`}
              >
                {f}
              </button>
            ))}
          </div>

          <button
            type="button"
            onClick={() => {
              void refetch();
              if (bearerMode && signRequests.length > 0) void refetchSignedUrls();
            }}
            className="rounded-xl border border-slate-800 bg-slate-900/90 p-2 text-slate-400 hover:border-slate-700 hover:text-white transition"
            title="Refresh timeline"
          >
            <RefreshCw className="h-3.5 w-3.5" />
          </button>
        </div>
      </div>

      {/* Gallery Body */}
      <div className="flex-1 overflow-y-auto p-4 sm:p-6">
        {selectionMode && (
          <div className="mb-4 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-sky-500/25 bg-sky-500/10 px-3 py-2">
            <div className="flex items-center gap-2 text-xs font-medium text-sky-200">
              <span>{selectedItems.length} selected</span>
              <button
                type="button"
                onClick={() => {
                  setSelectedIds((prev) =>
                    prev.size === items.length && items.every((item) => prev.has(item.id))
                      ? new Set()
                      : new Set(items.map((item) => item.id))
                  );
                }}
                className="text-sky-300 underline hover:text-white"
              >
                {items.length > 0 && items.every((item) => selectedIds.has(item.id))
                  ? 'Clear visible'
                  : 'Select visible'}
              </button>
            </div>
            <div className="flex items-center gap-2">
              <button
                type="button"
                disabled={selectedItems.length === 0 || bulkBusy}
                onClick={() => void downloadSelected()}
                className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 bg-slate-800 px-2.5 py-1.5 text-xs font-medium text-slate-200 hover:bg-slate-700 disabled:opacity-50"
              >
                <Download className="h-3.5 w-3.5" />
                Download
              </button>
              <button
                type="button"
                disabled={selectedItems.length === 0 || bulkBusy}
                onClick={() => setDeleteConfirmOpen(true)}
                className="inline-flex items-center gap-1.5 rounded-lg border border-rose-500/30 bg-rose-500/10 px-2.5 py-1.5 text-xs font-medium text-rose-200 hover:bg-rose-500/20 disabled:opacity-50"
              >
                <Trash2 className="h-3.5 w-3.5" />
                Move to Trash
              </button>
            </div>
          </div>
        )}

        {bearerMode && signedUrlsError && !isError && (
          <div className="mb-4 flex items-center justify-between gap-3 rounded-xl border border-rose-500/40 bg-rose-500/10 px-4 py-2.5 text-xs text-rose-300">
            <span className="flex items-center gap-2">
              <AlertCircle className="h-4 w-4 shrink-0" />
              {signedUrlsErrObj instanceof Error
                ? signedUrlsErrObj.message
                : 'Failed to load signed media URLs.'}
            </span>
            <button
              type="button"
              onClick={() => void refetchSignedUrls()}
              className="inline-flex items-center gap-1 rounded-lg border border-rose-400/40 px-2.5 py-1 text-rose-200 hover:bg-rose-500/20"
            >
              <RefreshCw className="h-3 w-3" />
              Retry
            </button>
          </div>
        )}

        {isLoading ? (
          <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-6 gap-2.5">
            {Array.from({ length: 12 }).map((_, i) => (
              <div key={i} className="aspect-square rounded-xl bg-slate-900/80 animate-pulse" />
            ))}
          </div>
        ) : isError ? (
          <div className="flex flex-col items-center justify-center h-64 rounded-2xl border border-rose-500/30 bg-rose-500/5 text-center px-6">
            <AlertCircle className="h-10 w-10 text-rose-400 mb-3" />
            <p className="text-sm font-semibold text-rose-200">Failed to load photos timeline</p>
            <p className="text-xs text-rose-300/80 mt-1">
              {error instanceof Error ? error.message : 'An unexpected error occurred.'}
            </p>
            <button
              type="button"
              onClick={() => void refetch()}
              className="mt-4 inline-flex items-center gap-1.5 rounded-xl border border-rose-400/40 bg-rose-500/10 px-4 py-1.5 text-xs font-medium text-rose-100 hover:bg-rose-500/20"
            >
              <RefreshCw className="h-3.5 w-3.5" />
              Retry
            </button>
          </div>
        ) : items.length === 0 ? (
          <div className="flex flex-col items-center justify-center h-72 rounded-2xl border border-dashed border-slate-800 bg-slate-900/25 text-center px-6">
            <div className="h-14 w-14 rounded-2xl bg-slate-900 border border-slate-800 flex items-center justify-center mb-4">
              <ImageIcon className="h-6 w-6 text-slate-600" />
            </div>
            <p className="text-sm font-semibold text-slate-200">No photos or videos yet</p>
            <p className="text-xs text-slate-500 mt-1 max-w-xs">
              Upload images or videos in My Drive and they will automatically appear here.
            </p>
          </div>
        ) : (
          <div className="space-y-6">
            {grouped.map((group) => (
              <section key={group.label}>
                <h3 className="text-xs font-semibold text-slate-400 mb-2.5 px-0.5">{group.label}</h3>
                <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-5 xl:grid-cols-6 gap-2.5">
                  {group.entries.map(({ item, index }) => {
                    const isVideo = item.mimeType?.startsWith('video/');
                    const selected = selectedIds.has(item.id);
                    const purpose: MediaPurpose = item.thumbnailStatus === 'READY' ? 'thumb' : 'view';
                    const cachedUrl = signedUrlMap[`${item.id}:${purpose}`]?.url;
                    return (
                      <div
                        key={item.id}
                        className={`group relative aspect-square overflow-hidden rounded-xl bg-slate-900 border transition ${
                          selected
                            ? 'border-sky-400 ring-2 ring-sky-500/30'
                            : 'border-slate-800/80 hover:border-sky-500/60'
                        }`}
                      >
                        <button
                          type="button"
                          aria-label={`${selectionMode ? 'Select' : 'View'} ${item.name}`}
                          aria-pressed={selectionMode ? selected : undefined}
                          onClick={() => {
                            if (selectionMode) {
                              toggleSelected(item.id);
                            } else {
                              setDownloadError('');
                              setActiveIndex(index);
                            }
                          }}
                          className="absolute inset-0 w-full text-left"
                        >
                          {isVideo ? (
                            <div className="flex h-full w-full flex-col items-center justify-center gap-1.5 bg-gradient-to-br from-slate-900 to-violet-950/40">
                              <div className="h-10 w-10 rounded-full bg-violet-500/20 border border-violet-400/30 flex items-center justify-center">
                                <Play className="h-4 w-4 text-violet-300 fill-violet-300/30 ml-0.5" />
                              </div>
                              <span className="text-[10px] text-violet-200/80 font-medium">Video</span>
                            </div>
                          ) : (
                            <PhotoTileImage
                              item={item}
                              bearerMode={bearerMode}
                              cachedUrl={cachedUrl}
                              batchLoading={signedUrlsBusy}
                              batchError={signedUrlsError}
                              onRefreshUrl={refreshMediaUrl}
                            />
                          )}
                          <div className={`absolute inset-x-0 bottom-0 bg-gradient-to-t from-black/85 via-black/40 to-transparent p-2.5 transition ${
                            selected ? 'opacity-100' : 'opacity-0 group-hover:opacity-100'
                          }`}>
                            <p className="text-[11px] font-medium text-white truncate">{item.name}</p>
                          </div>
                        </button>
                        {selectionMode && (
                          <button
                            type="button"
                            onClick={() => toggleSelected(item.id)}
                            aria-label={`${selected ? 'Deselect' : 'Select'} ${item.name}`}
                            aria-pressed={selected}
                            className="absolute left-2 top-2 z-10 rounded-md bg-black/60 p-1 text-white backdrop-blur-sm"
                          >
                            {selected ? (
                              <CheckSquare className="h-4 w-4 text-sky-300" />
                            ) : (
                              <Square className="h-4 w-4" />
                            )}
                          </button>
                        )}
                      </div>
                    );
                  })}
                </div>
              </section>
            ))}

            {hasNextPage && (
              <div className="pt-2 flex justify-center">
                <button
                  type="button"
                  disabled={isFetchingNextPage}
                  onClick={() => void fetchNextPage()}
                  className="inline-flex items-center gap-2 rounded-xl border border-slate-700 bg-slate-900 px-5 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800 disabled:opacity-60 transition"
                >
                  {isFetchingNextPage ? (
                    <>
                      <RefreshCw className="h-3.5 w-3.5 animate-spin" />
                      Loading more...
                    </>
                  ) : (
                    'Load more photos'
                  )}
                </button>
              </div>
            )}
          </div>
        )}
      </div>

      {/* Lightbox */}
      {active && activeIndex !== null && (
        <div className="fixed inset-0 z-[75] flex flex-col bg-black/95 backdrop-blur-sm">
          <div className="flex items-center justify-between px-4 sm:px-6 py-3.5 nx-safe-top border-b border-slate-800/80">
            <div className="min-w-0">
              <p className="text-sm font-semibold text-white truncate">{active.name}</p>
              <p className="text-xs text-slate-400 tabular-nums">
                {formatBytes(active.sizeBytes)} · {new Date(active.takenAt ?? active.createdAt).toLocaleString()} · {activeIndex + 1} / {items.length}
              </p>
            </div>
            <div className="flex items-center gap-2">
              <button
                type="button"
                onClick={() => {
                  setDownloadError('');
                  void api.triggerDownload(active.id, active.name).catch((err) => {
                    setDownloadError(err instanceof Error ? err.message : 'Download failed');
                  });
                }}
                className="inline-flex items-center gap-1.5 rounded-xl border border-slate-700 px-3 py-1.5 text-xs font-medium text-slate-200 hover:bg-slate-800 transition"
              >
                <Download className="h-3.5 w-3.5" />
                <span className="hidden sm:inline">Download</span>
              </button>
              <button
                type="button"
                onClick={() => setActiveIndex(null)}
                className="rounded-xl p-1.5 text-slate-400 hover:bg-slate-800 hover:text-white transition"
                aria-label="Close lightbox"
              >
                <X className="h-5 w-5" />
              </button>
            </div>
          </div>

          {downloadError && (
            <div className="mx-6 mt-3 rounded-xl border border-rose-500/40 bg-rose-500/10 px-4 py-2 text-xs text-rose-300">
              {downloadError}
            </div>
          )}

          <div className="relative flex-1 flex items-center justify-center p-4 sm:p-8 overflow-hidden">
            {activeIndex > 0 && (
              <button
                type="button"
                onClick={() => setActiveIndex(activeIndex - 1)}
                className="absolute left-3 sm:left-6 z-10 rounded-full bg-slate-900/80 border border-slate-700 p-2 text-slate-200 hover:bg-slate-800 transition"
                aria-label="Previous media"
              >
                <ChevronLeft className="h-5 w-5" />
              </button>
            )}

            <LightboxMedia
              item={active}
              bearerMode={bearerMode}
              onRefreshUrl={refreshMediaUrl}
            />

            {activeIndex < items.length - 1 && (
              <button
                type="button"
                onClick={() => setActiveIndex(activeIndex + 1)}
                className="absolute right-3 sm:right-6 z-10 rounded-full bg-slate-900/80 border border-slate-700 p-2 text-slate-200 hover:bg-slate-800 transition"
                aria-label="Next media"
              >
                <ChevronRight className="h-5 w-5" />
              </button>
            )}
          </div>
        </div>
      )}

      <Modal
        open={deleteConfirmOpen}
        onClose={() => setDeleteConfirmOpen(false)}
        title="Move selected media to Trash?"
        subtitle={`${selectedItems.length} item${selectedItems.length === 1 ? '' : 's'} selected`}
      >
        <div className="space-y-4">
          <p className="text-sm text-slate-300">
            You can restore these photos and videos from Trash later.
          </p>
          <div className="flex justify-end gap-2">
            <button
              type="button"
              disabled={bulkBusy}
              onClick={() => setDeleteConfirmOpen(false)}
              className="rounded-xl border border-slate-700 px-3.5 py-2 text-xs font-medium text-slate-300 hover:bg-slate-800 disabled:opacity-50"
            >
              Cancel
            </button>
            <button
              type="button"
              disabled={bulkBusy || selectedItems.length === 0}
              onClick={() => void moveSelectedToTrash()}
              className="inline-flex items-center gap-1.5 rounded-xl bg-rose-500 px-4 py-2 text-xs font-semibold text-white hover:bg-rose-400 disabled:opacity-50"
            >
              <Trash2 className="h-3.5 w-3.5" />
              {bulkBusy ? 'Moving...' : 'Move to Trash'}
            </button>
          </div>
        </div>
      </Modal>
    </div>
  );
}
