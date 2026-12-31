import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useInfiniteQuery, useQuery } from '@tanstack/react-query';
import { AlertCircle, Download, Image as ImageIcon, Play, RefreshCw, X } from 'lucide-react';
import { api, formatBytes, type FileItem } from '../lib/api';

type MediaPurpose = 'view' | 'thumb';
const PHOTOS_PAGE_SIZE = 60;

function directMediaUrl(itemId: string, purpose: MediaPurpose): string {
  return purpose === 'thumb' ? api.thumbnailUrl(itemId) : api.fileDownloadUrl(itemId, true);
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
          className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 px-3 py-1.5 text-xs text-slate-200 hover:bg-slate-800"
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
      className="max-h-full max-w-full rounded-lg"
    />
  ) : (
    <img
      src={url}
      alt={item.name}
      onError={() => {
        void handleMediaError();
      }}
      className="max-h-full max-w-full object-contain rounded-lg"
    />
  );
}

export function PhotosView() {
  const [active, setActive] = useState<FileItem | null>(null);
  const [downloadError, setDownloadError] = useState('');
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

  const items = useMemo(() => {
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

  const signRequests = useMemo(
    () =>
      items
        .filter((item) => !item.mimeType?.startsWith('video/'))
        .map((item) => ({
          id: item.id,
          purpose: (item.thumbnailStatus === 'READY' ? 'thumb' : 'view') as MediaPurpose,
        })),
    [items]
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
    <div className="flex flex-col h-full">
      <div className="border-b border-slate-800 px-6 py-4 flex items-center justify-between">
        <div>
          <h2 className="text-sm font-semibold text-white">Photos Timeline</h2>
          <p className="text-xs text-slate-500">{items.length} media items</p>
        </div>
        {(isError || signedUrlsError) && (
          <button
            type="button"
            onClick={() => {
              if (isError) void refetch();
              if (signedUrlsError) void refetchSignedUrls();
            }}
            className="inline-flex items-center gap-1.5 rounded-lg border border-slate-700 px-3 py-1.5 text-xs text-slate-200 hover:bg-slate-800"
          >
            <RefreshCw className="h-3.5 w-3.5" />
            Retry
          </button>
        )}
      </div>

      <div className="flex-1 overflow-y-auto p-6">
        {bearerMode && signedUrlsError && !isError && (
          <div className="mb-4 flex items-center justify-between gap-3 rounded-lg border border-rose-500/40 bg-rose-500/10 px-4 py-2.5 text-xs text-rose-300">
            <span className="flex items-center gap-2">
              <AlertCircle className="h-4 w-4 shrink-0" />
              {signedUrlsErrObj instanceof Error
                ? signedUrlsErrObj.message
                : 'Failed to load signed media URLs.'}
            </span>
            <button
              type="button"
              onClick={() => void refetchSignedUrls()}
              className="inline-flex items-center gap-1 rounded border border-rose-400/40 px-2.5 py-1 text-rose-200 hover:bg-rose-500/20"
            >
              <RefreshCw className="h-3 w-3" />
              Retry
            </button>
          </div>
        )}

        {isLoading ? (
          <div className="text-sm text-slate-500">Loading timeline...</div>
        ) : isError ? (
          <div className="flex flex-col items-center justify-center h-64 rounded-2xl border border-rose-500/30 bg-rose-500/5 text-center px-6">
            <AlertCircle className="h-10 w-10 text-rose-400 mb-3" />
            <p className="text-sm font-medium text-rose-200">Failed to load photos timeline</p>
            <p className="text-xs text-rose-300/80 mt-1">
              {error instanceof Error ? error.message : 'An unexpected error occurred.'}
            </p>
            <button
              type="button"
              onClick={() => void refetch()}
              className="mt-4 inline-flex items-center gap-1.5 rounded-lg border border-rose-400/40 bg-rose-500/10 px-3.5 py-1.5 text-xs font-medium text-rose-100 hover:bg-rose-500/20"
            >
              <RefreshCw className="h-3.5 w-3.5" />
              Retry
            </button>
          </div>
        ) : items.length === 0 ? (
          <div className="flex flex-col items-center justify-center h-64 rounded-2xl border border-dashed border-slate-800 text-center">
            <ImageIcon className="h-10 w-10 text-slate-700 mb-3" />
            <p className="text-sm font-medium text-slate-300">No photos or videos yet</p>
            <p className="text-xs text-slate-500 mt-1">
              Upload images or videos in Drive and they will appear here automatically.
            </p>
          </div>
        ) : (
          <>
            <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-6 gap-2.5">
              {items.map((item) => {
                const isVideo = item.mimeType?.startsWith('video/');
                const purpose: MediaPurpose = item.thumbnailStatus === 'READY' ? 'thumb' : 'view';
                const cachedUrl = signedUrlMap[`${item.id}:${purpose}`]?.url;
                return (
                  <button
                    key={item.id}
                    type="button"
                    onClick={() => setActive(item)}
                    className="group relative aspect-square overflow-hidden rounded-lg bg-slate-900 border border-slate-800 hover:border-sky-500/60 transition"
                  >
                    {isVideo ? (
                      <div className="flex h-full w-full items-center justify-center bg-slate-900">
                        <Play className="h-8 w-8 text-violet-400" />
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
                    <div className="absolute inset-x-0 bottom-0 bg-gradient-to-t from-black/80 to-transparent p-2 opacity-0 group-hover:opacity-100 transition">
                      <p className="text-[11px] text-white truncate text-left">{item.name}</p>
                    </div>
                  </button>
                );
              })}
            </div>
            {hasNextPage && (
              <div className="mt-6 flex justify-center">
                <button
                  type="button"
                  disabled={isFetchingNextPage}
                  onClick={() => void fetchNextPage()}
                  className="inline-flex items-center gap-2 rounded-lg border border-slate-700 bg-slate-900 px-4 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800 disabled:opacity-60"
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
          </>
        )}
      </div>

      {/* Lightbox */}
      {active && (
        <div className="fixed inset-0 z-50 flex flex-col bg-black/95">
          <div className="flex items-center justify-between px-6 py-4 border-b border-slate-800">
            <div className="min-w-0">
              <p className="text-sm font-medium text-white truncate">{active.name}</p>
              <p className="text-xs text-slate-400">
                {formatBytes(active.sizeBytes)} · {new Date(active.takenAt ?? active.createdAt).toLocaleString()}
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
                className="flex items-center gap-1.5 rounded-lg border border-slate-700 px-3 py-1.5 text-xs text-slate-200 hover:bg-slate-800"
              >
                <Download className="h-3.5 w-3.5" />
                Download
              </button>
              <button
                type="button"
                onClick={() => setActive(null)}
                className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-white"
              >
                <X className="h-5 w-5" />
              </button>
            </div>
          </div>
          {downloadError && (
            <div className="mx-6 mt-3 rounded-lg border border-rose-500/40 bg-rose-500/10 px-4 py-2 text-xs text-rose-300">
              {downloadError}
            </div>
          )}
          <div className="flex-1 flex items-center justify-center p-6 overflow-hidden">
            <LightboxMedia
              item={active}
              bearerMode={bearerMode}
              onRefreshUrl={refreshMediaUrl}
            />
          </div>
        </div>
      )}
    </div>
  );
}
