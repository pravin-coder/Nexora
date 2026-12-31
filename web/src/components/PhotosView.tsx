import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Download, Image as ImageIcon, Play, X } from 'lucide-react';
import { api, formatBytes, type FileItem } from '../lib/api';

function useResolvedMediaUrl(item: FileItem, purpose: 'view' | 'thumb') {
  const bearerMode = api.hasBearerToken();
  const directUrl = purpose === 'thumb' ? api.thumbnailUrl(item.id) : api.fileDownloadUrl(item.id, true);
  const { data } = useQuery({
    queryKey: ['media-url', item.id, purpose],
    queryFn: () => api.resolveMediaUrl(item.id, purpose),
    enabled: bearerMode,
    staleTime: 60_000,
    gcTime: 90_000,
  });
  return bearerMode ? data : directUrl;
}

function PhotoTileImage({ item }: { item: FileItem }) {
  const purpose = item.thumbnailStatus === 'READY' ? 'thumb' : 'view';
  const url = useResolvedMediaUrl(item, purpose);
  if (!url) {
    return <div className="h-full w-full bg-slate-900 animate-pulse" />;
  }
  return (
    <img
      src={url}
      alt={item.name}
      loading="lazy"
      className="h-full w-full object-cover group-hover:scale-105 transition duration-300"
    />
  );
}

function LightboxMedia({ item }: { item: FileItem }) {
  const url = useResolvedMediaUrl(item, 'view');
  if (!url) {
    return <div className="text-sm text-slate-400">Preparing secure stream...</div>;
  }
  return item.mimeType?.startsWith('video/') ? (
    <video
      src={url}
      controls
      autoPlay
      className="max-h-full max-w-full rounded-lg"
    />
  ) : (
    <img
      src={url}
      alt={item.name}
      className="max-h-full max-w-full object-contain rounded-lg"
    />
  );
}

export function PhotosView() {
  const [active, setActive] = useState<FileItem | null>(null);
  const [downloadError, setDownloadError] = useState('');

  const { data: items = [], isLoading } = useQuery({
    queryKey: ['photos'],
    queryFn: () => api.listPhotos(0, 120),
  });

  return (
    <div className="flex flex-col h-full">
      <div className="border-b border-slate-800 px-6 py-4 flex items-center justify-between">
        <div>
          <h2 className="text-sm font-semibold text-white">Photos Timeline</h2>
          <p className="text-xs text-slate-500">{items.length} media items</p>
        </div>
      </div>

      <div className="flex-1 overflow-y-auto p-6">
        {isLoading ? (
          <div className="text-sm text-slate-500">Loading timeline...</div>
        ) : items.length === 0 ? (
          <div className="flex flex-col items-center justify-center h-64 rounded-2xl border border-dashed border-slate-800 text-center">
            <ImageIcon className="h-10 w-10 text-slate-700 mb-3" />
            <p className="text-sm font-medium text-slate-300">No photos or videos yet</p>
            <p className="text-xs text-slate-500 mt-1">
              Upload images or videos in Drive and they will appear here automatically.
            </p>
          </div>
        ) : (
          <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-6 gap-2.5">
            {items.map((item) => {
              const isVideo = item.mimeType?.startsWith('video/');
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
                    <PhotoTileImage item={item} />
                  )}
                  <div className="absolute inset-x-0 bottom-0 bg-gradient-to-t from-black/80 to-transparent p-2 opacity-0 group-hover:opacity-100 transition">
                    <p className="text-[11px] text-white truncate text-left">{item.name}</p>
                  </div>
                </button>
              );
            })}
          </div>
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
            <LightboxMedia item={active} />
          </div>
        </div>
      )}
    </div>
  );
}
