import { useEffect, useMemo, useState } from 'react';
import { useInfiniteQuery, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  AlertCircle,
  CheckSquare,
  Download,
  Music,
  Play,
  RefreshCw,
  Search,
  SkipBack,
  SkipForward,
  Square,
  Trash2,
  X,
} from 'lucide-react';
import { api, formatBytes, type FileItem } from '../lib/api';
import { useToast } from './Toast';

const AUDIO_PAGE_SIZE = 60;

export function AudioView() {
  const queryClient = useQueryClient();
  const { notify } = useToast();

  const [search, setSearch] = useState('');
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [activeIndex, setActiveIndex] = useState<number | null>(null);
  const bearerMode = api.hasBearerToken();

  const {
    data: pages,
    isLoading,
    isError,
    error,
    refetch,
    hasNextPage,
    isFetchingNextPage,
    fetchNextPage,
  } = useInfiniteQuery({
    queryKey: ['audio'],
    initialPageParam: 0,
    queryFn: ({ pageParam }) => api.listAudio(pageParam, AUDIO_PAGE_SIZE),
    getNextPageParam: (lastPage, allPages) =>
      lastPage.length === AUDIO_PAGE_SIZE ? allPages.length : undefined,
  });

  const allTracks = useMemo(() => {
    if (!pages) return [];
    const seen = new Set<string>();
    const out: FileItem[] = [];
    for (const page of pages.pages) {
      for (const item of page) {
        if (!seen.has(item.id)) {
          seen.add(item.id);
          out.push(item);
        }
      }
    }
    return out;
  }, [pages]);

  const tracks = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return allTracks;
    return allTracks.filter((t) => t.name.toLowerCase().includes(q));
  }, [allTracks, search]);

  const activeTrack =
    activeIndex !== null && activeIndex >= 0 && activeIndex < tracks.length
      ? tracks[activeIndex]
      : null;

  const { data: activeUrl } = useQuery({
    queryKey: ['audio-url', activeTrack?.id],
    queryFn: () =>
      activeTrack
        ? bearerMode
          ? api.createSignedMediaUrl(activeTrack.id, 'view').then((r) => r.url)
          : Promise.resolve(api.fileDownloadUrl(activeTrack.id, true))
        : Promise.resolve(''),
    enabled: activeTrack !== null,
    staleTime: 60_000,
    gcTime: 90_000,
  });

  useEffect(() => {
    if (activeIndex !== null && activeIndex >= tracks.length) {
      setActiveIndex(tracks.length > 0 ? 0 : null);
    }
  }, [activeIndex, tracks.length]);

  const allSelected = tracks.length > 0 && tracks.every((t) => selectedIds.has(t.id));
  const selectedTracks = useMemo(
    () => tracks.filter((t) => selectedIds.has(t.id)),
    [tracks, selectedIds]
  );

  function toggleSelect(id: string) {
    setSelectedIds((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }

  function toggleSelectAll() {
    if (allSelected) setSelectedIds(new Set());
    else setSelectedIds(new Set(tracks.map((t) => t.id)));
  }

  async function handleBulkTrash(items: FileItem[]) {
    let ok = 0;
    for (const item of items) {
      try {
        await api.deleteItem(item.id, false);
        ok++;
      } catch (err) {
        notify('error', `Failed to trash "${item.name}"`, err instanceof Error ? err.message : undefined);
      }
    }
    setSelectedIds(new Set());
    if (ok > 0) {
      notify('success', `Moved ${ok} audio file${ok === 1 ? '' : 's'} to Trash`);
      void queryClient.invalidateQueries({ queryKey: ['audio'] });
      void queryClient.invalidateQueries({ queryKey: ['files'] });
    }
  }

  function handleBulkDownload(items: FileItem[]) {
    for (const item of items) {
      void api.triggerDownload(item.id, item.name).catch((err) => {
        notify('error', `Download failed: ${item.name}`, err instanceof Error ? err.message : undefined);
      });
    }
  }

  return (
    <div className="flex flex-col h-full min-w-0">
      {/* Header */}
      <div className="shrink-0 border-b border-slate-800/80 bg-[#0b0f18]/80 backdrop-blur px-4 sm:px-6 py-3.5 flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-base font-semibold text-white">Audio Library</h2>
          <p className="text-xs text-slate-500 tabular-nums">
            {tracks.length} audio file{tracks.length === 1 ? '' : 's'} · original lossless quality
          </p>
        </div>

        <div className="flex items-center gap-2">
          <div className="relative">
            <Search className="h-3.5 w-3.5 text-slate-500 absolute left-3 top-1/2 -translate-y-1/2" />
            <input
              type="text"
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              placeholder="Search audio..."
              className="w-40 sm:w-56 rounded-xl border border-slate-800 bg-slate-900/90 pl-8 pr-7 py-1.5 text-xs text-white placeholder:text-slate-500 focus:border-sky-500 focus:outline-none"
            />
            {search && (
              <button
                type="button"
                onClick={() => setSearch('')}
                className="absolute right-2 top-1/2 -translate-y-1/2 text-slate-500 hover:text-white"
              >
                <X className="h-3.5 w-3.5" />
              </button>
            )}
          </div>
          <button
            type="button"
            onClick={() => void refetch()}
            className="rounded-xl border border-slate-800 bg-slate-900/90 p-2 text-slate-400 hover:border-slate-700 hover:text-white transition"
            title="Refresh"
          >
            <RefreshCw className="h-3.5 w-3.5" />
          </button>
        </div>
      </div>

      {/* Bulk Toolbar */}
      {selectedTracks.length > 0 && (
        <div className="shrink-0 flex flex-wrap items-center justify-between gap-2 px-4 sm:px-6 py-2.5 border-b border-sky-500/25 bg-sky-500/10">
          <div className="flex items-center gap-2 text-xs font-medium text-sky-200">
            <span>{selectedTracks.length} selected</span>
            <button
              type="button"
              onClick={() => setSelectedIds(new Set())}
              className="text-sky-300/80 hover:text-white underline"
            >
              Clear
            </button>
          </div>
          <div className="flex items-center gap-1.5">
            <button
              type="button"
              onClick={() => handleBulkDownload(selectedTracks)}
              className="inline-flex items-center gap-1.5 rounded-lg bg-slate-800 border border-slate-700 px-2.5 py-1 text-xs font-medium text-slate-200 hover:bg-slate-700"
            >
              <Download className="h-3.5 w-3.5" />
              Download
            </button>
            <button
              type="button"
              onClick={() => void handleBulkTrash(selectedTracks)}
              className="inline-flex items-center gap-1.5 rounded-lg bg-rose-500/15 border border-rose-500/30 px-2.5 py-1 text-xs font-medium text-rose-200 hover:bg-rose-500/25"
            >
              <Trash2 className="h-3.5 w-3.5" />
              Trash
            </button>
          </div>
        </div>
      )}

      {/* Track List */}
      <div className="flex-1 overflow-y-auto p-4 sm:p-6">
        {isLoading ? (
          <div className="space-y-2">
            {Array.from({ length: 5 }).map((_, i) => (
              <div key={i} className="h-12 rounded-xl bg-slate-900/70 animate-pulse" />
            ))}
          </div>
        ) : isError ? (
          <div className="flex flex-col items-center justify-center h-64 rounded-2xl border border-rose-500/30 bg-rose-500/5 text-center px-6">
            <AlertCircle className="h-10 w-10 text-rose-400 mb-3" />
            <p className="text-sm font-semibold text-rose-200">Failed to load audio files</p>
            <p className="text-xs text-rose-300/80 mt-1">
              {error instanceof Error ? error.message : 'An unexpected error occurred.'}
            </p>
            <button
              type="button"
              onClick={() => void refetch()}
              className="mt-4 inline-flex items-center gap-1.5 rounded-xl border border-rose-400/40 bg-rose-500/10 px-4 py-1.5 text-xs font-medium text-rose-100"
            >
              <RefreshCw className="h-3.5 w-3.5" />
              Retry
            </button>
          </div>
        ) : tracks.length === 0 ? (
          <div className="flex flex-col items-center justify-center h-72 rounded-2xl border border-dashed border-slate-800 bg-slate-900/25 text-center px-6">
            <div className="h-14 w-14 rounded-2xl bg-slate-900 border border-slate-800 flex items-center justify-center mb-4">
              <Music className="h-6 w-6 text-slate-600" />
            </div>
            <p className="text-sm font-semibold text-slate-200">No audio files yet</p>
            <p className="text-xs text-slate-500 mt-1 max-w-xs">
              Upload MP3, M4A, OGG, or WAV files in Files / Drive and they will appear here ready to play.
            </p>
          </div>
        ) : (
          <div className="space-y-4">
            <div className="overflow-x-auto rounded-2xl border border-slate-800/80 bg-[#0d121c]/80">
              <table className="w-full text-left text-xs">
                <thead className="border-b border-slate-800/80 uppercase tracking-wider text-[11px] text-slate-500 bg-slate-900/50">
                  <tr>
                    <th className="w-10 px-4 py-3">
                      <button
                        type="button"
                        onClick={toggleSelectAll}
                        className="text-slate-500 hover:text-sky-400"
                        aria-label="Select all audio files"
                      >
                        {allSelected ? (
                          <CheckSquare className="h-4 w-4 text-sky-400" />
                        ) : (
                          <Square className="h-4 w-4" />
                        )}
                      </button>
                    </th>
                    <th className="px-3 py-3">Track</th>
                    <th className="px-3 py-3 hidden sm:table-cell">Format</th>
                    <th className="px-3 py-3 hidden md:table-cell">Size</th>
                    <th className="px-4 py-3 text-right">Actions</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-800/50">
                  {tracks.map((track, idx) => {
                    const selected = selectedIds.has(track.id);
                    const isPlaying = activeTrack?.id === track.id;
                    return (
                      <tr
                        key={track.id}
                        className={`transition ${
                          isPlaying
                            ? 'bg-pink-500/10'
                            : selected
                              ? 'bg-sky-500/10'
                              : 'hover:bg-slate-800/35'
                        }`}
                      >
                        <td className="px-4 py-2.5">
                          <button
                            type="button"
                            onClick={() => toggleSelect(track.id)}
                            className="text-slate-500 hover:text-sky-400"
                          >
                            {selected ? (
                              <CheckSquare className="h-4 w-4 text-sky-400" />
                            ) : (
                              <Square className="h-4 w-4" />
                            )}
                          </button>
                        </td>
                        <td className="px-3 py-2.5">
                          <button
                            type="button"
                            onClick={() => setActiveIndex(idx)}
                            className="flex items-center gap-3 text-left min-w-0 group"
                          >
                            <div
                              className={`h-8 w-8 rounded-lg border flex items-center justify-center shrink-0 transition ${
                                isPlaying
                                  ? 'bg-pink-500/20 border-pink-400/40 text-pink-300'
                                  : 'bg-slate-900 border-slate-800 text-slate-400 group-hover:text-white'
                              }`}
                            >
                              {isPlaying ? <Music className="h-3.5 w-3.5" /> : <Play className="h-3.5 w-3.5 ml-0.5" />}
                            </div>
                            <span className="font-medium text-slate-100 group-hover:text-pink-300 truncate">
                              {track.name}
                            </span>
                          </button>
                        </td>
                        <td className="px-3 py-2.5 text-slate-400 hidden sm:table-cell">
                          {track.mimeType ?? 'audio'}
                        </td>
                        <td className="px-3 py-2.5 text-slate-400 hidden md:table-cell tabular-nums">
                          {formatBytes(track.sizeBytes)}
                        </td>
                        <td className="px-4 py-2.5 text-right whitespace-nowrap space-x-1">
                          <button
                            type="button"
                            onClick={() => handleBulkDownload([track])}
                            className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-white"
                            title="Download"
                          >
                            <Download className="h-3.5 w-3.5" />
                          </button>
                          <button
                            type="button"
                            onClick={() => void handleBulkTrash([track])}
                            className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-rose-400"
                            title="Move to trash"
                          >
                            <Trash2 className="h-3.5 w-3.5" />
                          </button>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>

            {hasNextPage && (
              <div className="flex justify-center">
                <button
                  type="button"
                  disabled={isFetchingNextPage}
                  onClick={() => void fetchNextPage()}
                  className="inline-flex items-center gap-2 rounded-xl border border-slate-700 bg-slate-900 px-5 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800 disabled:opacity-60"
                >
                  {isFetchingNextPage ? 'Loading more...' : 'Load more audio'}
                </button>
              </div>
            )}
          </div>
        )}
      </div>

      {/* Persistent Audio Player Bar */}
      {activeTrack && activeIndex !== null && (
        <div className="shrink-0 border-t border-slate-800/80 bg-[#0b0f18]/95 backdrop-blur px-4 sm:px-6 py-3 nx-safe-bottom">
          <div className="flex flex-wrap items-center gap-4">
            <div className="flex items-center gap-2 min-w-0 max-w-xs">
              <div className="h-9 w-9 rounded-lg bg-pink-500/15 border border-pink-500/30 flex items-center justify-center shrink-0">
                <Music className="h-4 w-4 text-pink-300" />
              </div>
              <div className="min-w-0">
                <p className="text-xs font-semibold text-white truncate">{activeTrack.name}</p>
                <p className="text-[10px] text-slate-400 tabular-nums">{formatBytes(activeTrack.sizeBytes)}</p>
              </div>
            </div>

            <div className="flex items-center gap-1">
              <button
                type="button"
                disabled={activeIndex <= 0}
                onClick={() => setActiveIndex(activeIndex - 1)}
                className="rounded-lg p-1.5 text-slate-300 hover:bg-slate-800 disabled:opacity-30"
                aria-label="Previous track"
              >
                <SkipBack className="h-4 w-4" />
              </button>
              <button
                type="button"
                disabled={activeIndex >= tracks.length - 1}
                onClick={() => setActiveIndex(activeIndex + 1)}
                className="rounded-lg p-1.5 text-slate-300 hover:bg-slate-800 disabled:opacity-30"
                aria-label="Next track"
              >
                <SkipForward className="h-4 w-4" />
              </button>
            </div>

            <div className="flex-1 min-w-[200px]">
              {activeUrl ? (
                <audio
                  key={activeTrack.id}
                  src={activeUrl}
                  controls
                  autoPlay
                  onEnded={() => {
                    if (activeIndex < tracks.length - 1) setActiveIndex(activeIndex + 1);
                  }}
                  className="w-full h-8"
                />
              ) : (
                <div className="h-8 rounded-lg bg-slate-900 animate-pulse" />
              )}
            </div>

            <button
              type="button"
              onClick={() => setActiveIndex(null)}
              className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-white"
              aria-label="Close player"
            >
              <X className="h-4 w-4" />
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
