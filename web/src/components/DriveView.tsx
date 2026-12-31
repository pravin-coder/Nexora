import { useRef, useState, type DragEvent } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  AlertCircle,
  ChevronRight,
  Download,
  File as FileIcon,
  Folder,
  FolderPlus,
  Image as ImageIcon,
  LayoutGrid,
  List,
  Pencil,
  RefreshCw,
  RotateCcw,
  Search,
  Trash2,
  Upload,
  Video,
} from 'lucide-react';
import { api, formatBytes, type FileItem } from '../lib/api';

interface DriveViewProps {
  trashed?: boolean;
  onUserStatsChange: () => void;
}

interface Crumb {
  id: string | null;
  name: string;
}

export function DriveView({ trashed = false, onUserStatsChange }: DriveViewProps) {
  const queryClient = useQueryClient();
  const fileInputRef = useRef<HTMLInputElement>(null);

  const [breadcrumbs, setBreadcrumbs] = useState<Crumb[]>([{ id: null, name: 'My Drive' }]);
  const [search, setSearch] = useState('');
  const [layout, setLayout] = useState<'grid' | 'list'>('list');
  const [uploadProgress, setUploadProgress] = useState<{ name: string; pct: number; status?: string } | null>(null);
  const [dragActive, setDragActive] = useState(false);
  const [bannerError, setBannerError] = useState('');

  const currentParentId = trashed ? null : breadcrumbs[breadcrumbs.length - 1].id;

  const {
    data: items = [],
    isLoading,
    isError,
    error,
    refetch,
  } = useQuery({
    queryKey: ['files', currentParentId, trashed, search],
    queryFn: () => api.listFiles(currentParentId, trashed, search),
  });

  function refresh() {
    queryClient.invalidateQueries({ queryKey: ['files'] });
    queryClient.invalidateQueries({ queryKey: ['photos'] });
    onUserStatsChange();
  }

  async function handleFiles(fileList: FileList | null) {
    if (!fileList || fileList.length === 0) return;
    setBannerError('');
    for (const file of Array.from(fileList)) {
      try {
        setUploadProgress({ name: file.name, pct: 0, status: 'Preparing...' });
        await api.uploadFile(file, currentParentId, (pct, status) => {
          setUploadProgress({ name: file.name, pct, status });
        });
      } catch (err) {
        setBannerError(err instanceof Error ? err.message : `Failed to upload ${file.name}`);
      }
    }
    setUploadProgress(null);
    refresh();
  }

  async function handleCreateFolder() {
    const name = window.prompt('New folder name:');
    if (!name?.trim()) return;
    setBannerError('');
    try {
      await api.createFolder(name.trim(), currentParentId);
      refresh();
    } catch (err) {
      setBannerError(err instanceof Error ? err.message : 'Could not create folder');
    }
  }

  async function handleRename(item: FileItem) {
    const name = window.prompt('Rename item:', item.name);
    if (!name?.trim() || name.trim() === item.name) return;
    setBannerError('');
    try {
      await api.renameItem(item.id, name.trim());
      refresh();
    } catch (err) {
      setBannerError(err instanceof Error ? err.message : 'Rename failed');
    }
  }

  async function handleDelete(item: FileItem, permanent: boolean) {
    const msg = permanent
      ? `Permanently delete "${item.name}"? This cannot be undone.`
      : `Move "${item.name}" to trash?`;
    if (!window.confirm(msg)) return;
    setBannerError('');
    try {
      await api.deleteItem(item.id, permanent);
      refresh();
    } catch (err) {
      setBannerError(err instanceof Error ? err.message : 'Delete failed');
    }
  }

  async function handleRestore(item: FileItem) {
    setBannerError('');
    try {
      await api.restoreItem(item.id);
      refresh();
    } catch (err) {
      setBannerError(err instanceof Error ? err.message : 'Restore failed');
    }
  }

  function handleDrop(e: DragEvent) {
    e.preventDefault();
    setDragActive(false);
    if (trashed) return;
    void handleFiles(e.dataTransfer.files);
  }

  function renderIcon(item: FileItem) {
    if (item.folder) return <Folder className="h-5 w-5 text-sky-400" />;
    if (item.mimeType?.startsWith('image/')) return <ImageIcon className="h-5 w-5 text-emerald-400" />;
    if (item.mimeType?.startsWith('video/')) return <Video className="h-5 w-5 text-violet-400" />;
    return <FileIcon className="h-5 w-5 text-slate-400" />;
  }

  return (
    <div
      className={`flex flex-col h-full ${dragActive ? 'ring-2 ring-inset ring-sky-500 bg-sky-500/5' : ''}`}
      onDragOver={(e) => {
        if (!trashed) {
          e.preventDefault();
          setDragActive(true);
        }
      }}
      onDragLeave={() => setDragActive(false)}
      onDrop={handleDrop}
    >
      {/* Top toolbar */}
      <div className="flex flex-wrap items-center justify-between gap-3 border-b border-slate-800 px-6 py-4">
        <div className="flex items-center gap-1.5 text-sm">
          {trashed ? (
            <span className="font-semibold text-white">Trash</span>
          ) : (
            breadcrumbs.map((crumb, idx) => (
              <div key={crumb.id ?? 'root'} className="flex items-center gap-1.5">
                {idx > 0 && <ChevronRight className="h-4 w-4 text-slate-600" />}
                <button
                  type="button"
                  onClick={() => setBreadcrumbs(breadcrumbs.slice(0, idx + 1))}
                  className={`hover:text-white transition ${
                    idx === breadcrumbs.length - 1 ? 'font-semibold text-white' : 'text-slate-400'
                  }`}
                >
                  {crumb.name}
                </button>
              </div>
            ))
          )}
        </div>

        <div className="flex items-center gap-2">
          {!trashed && (
            <div className="relative">
              <Search className="h-4 w-4 text-slate-500 absolute left-3 top-1/2 -translate-y-1/2" />
              <input
                type="text"
                value={search}
                onChange={(e) => setSearch(e.target.value)}
                placeholder="Search files..."
                className="w-44 sm:w-56 rounded-lg border border-slate-800 bg-slate-900 pl-9 pr-3 py-1.5 text-sm text-white placeholder:text-slate-500 focus:border-sky-500 focus:outline-none"
              />
            </div>
          )}

          <button
            type="button"
            onClick={() => setLayout(layout === 'list' ? 'grid' : 'list')}
            className="rounded-lg border border-slate-800 bg-slate-900 p-2 text-slate-400 hover:text-white"
            title="Toggle layout"
          >
            {layout === 'list' ? <LayoutGrid className="h-4 w-4" /> : <List className="h-4 w-4" />}
          </button>

          {!trashed && (
            <>
              <button
                type="button"
                onClick={handleCreateFolder}
                className="flex items-center gap-1.5 rounded-lg border border-slate-700 bg-slate-900 hover:bg-slate-800 px-3 py-1.5 text-sm text-slate-200 transition"
              >
                <FolderPlus className="h-4 w-4" />
                <span className="hidden sm:inline">New Folder</span>
              </button>

              <button
                type="button"
                onClick={() => fileInputRef.current?.click()}
                className="flex items-center gap-1.5 rounded-lg bg-sky-500 hover:bg-sky-400 px-3 py-1.5 text-sm font-semibold text-slate-950 transition"
              >
                <Upload className="h-4 w-4" />
                <span>Upload</span>
              </button>
              <input
                ref={fileInputRef}
                type="file"
                multiple
                className="hidden"
                onChange={(e) => {
                  void handleFiles(e.target.files);
                  e.target.value = '';
                }}
              />
            </>
          )}
        </div>
      </div>

      {uploadProgress && (
        <div className="mx-6 mt-4 rounded-lg border border-sky-500/30 bg-sky-500/10 px-4 py-2.5 text-xs text-sky-200">
          <div className="flex justify-between mb-1">
            <span>
              {uploadProgress.status ? `${uploadProgress.status} ` : 'Uploading '}
              {uploadProgress.name}
            </span>
            <span>{uploadProgress.pct}%</span>
          </div>
          <div className="h-1.5 w-full rounded-full bg-slate-800 overflow-hidden">
            <div className="h-full bg-sky-400 transition-all" style={{ width: `${uploadProgress.pct}%` }} />
          </div>
        </div>
      )}

      {bannerError && (
        <div className="mx-6 mt-4 rounded-lg border border-rose-500/40 bg-rose-500/10 px-4 py-2 text-xs text-rose-300">
          {bannerError}
        </div>
      )}

      {/* Content */}
      <div className="flex-1 overflow-y-auto p-6">
        {isLoading ? (
          <div className="text-sm text-slate-500">Loading files...</div>
        ) : isError ? (
          <div className="flex flex-col items-center justify-center h-64 rounded-2xl border border-rose-500/30 bg-rose-500/5 text-center px-6">
            <AlertCircle className="h-10 w-10 text-rose-400 mb-3" />
            <p className="text-sm font-medium text-rose-200">
              {trashed ? 'Failed to load trash' : 'Failed to load files'}
            </p>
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
            <Folder className="h-10 w-10 text-slate-700 mb-3" />
            <p className="text-sm font-medium text-slate-300">
              {trashed ? 'Trash is empty' : 'No files here yet'}
            </p>
            {!trashed && (
              <p className="text-xs text-slate-500 mt-1">
                Drag and drop files here or click Upload to store them on your home server.
              </p>
            )}
          </div>
        ) : layout === 'grid' ? (
          <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-5 gap-4">
            {items.map((item) => (
              <div
                key={item.id}
                onDoubleClick={() => {
                  if (item.folder && !trashed) {
                    setSearch('');
                    setBreadcrumbs([...breadcrumbs, { id: item.id, name: item.name }]);
                  }
                }}
                className="group rounded-xl border border-slate-800 bg-slate-900/60 hover:border-slate-700 p-4 flex flex-col gap-3 transition cursor-pointer"
              >
                <div className="flex items-start justify-between">
                  {renderIcon(item)}
                  <div className="flex items-center gap-1 opacity-0 group-hover:opacity-100 transition">
                    {!item.folder && !trashed && (
                      <button
                        type="button"
                        onClick={() => {
                          void api.triggerDownload(item.id, item.name).catch((err) => {
                            setBannerError(err instanceof Error ? err.message : 'Download failed');
                          });
                        }}
                        className="p-1 text-slate-400 hover:text-white"
                        title="Download"
                      >
                        <Download className="h-3.5 w-3.5" />
                      </button>
                    )}
                    {trashed ? (
                      <button
                        type="button"
                        onClick={() => handleRestore(item)}
                        className="p-1 text-slate-400 hover:text-emerald-400"
                        title="Restore"
                      >
                        <RotateCcw className="h-3.5 w-3.5" />
                      </button>
                    ) : (
                      <button
                        type="button"
                        onClick={() => handleRename(item)}
                        className="p-1 text-slate-400 hover:text-white"
                        title="Rename"
                      >
                        <Pencil className="h-3.5 w-3.5" />
                      </button>
                    )}
                    <button
                      type="button"
                      onClick={() => handleDelete(item, trashed)}
                      className="p-1 text-slate-400 hover:text-rose-400"
                      title={trashed ? 'Delete permanently' : 'Move to trash'}
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                    </button>
                  </div>
                </div>
                <div>
                  <p className="text-sm font-medium text-slate-100 truncate">{item.name}</p>
                  <p className="text-[11px] text-slate-500 mt-0.5">
                    {item.folder ? 'Folder' : formatBytes(item.sizeBytes)}
                  </p>
                </div>
              </div>
            ))}
          </div>
        ) : (
          <div className="overflow-x-auto rounded-xl border border-slate-800 bg-slate-900/40">
            <table className="w-full text-left text-sm">
              <thead className="border-b border-slate-800 text-xs uppercase text-slate-500">
                <tr>
                  <th className="px-4 py-3 font-medium">Name</th>
                  <th className="px-4 py-3 font-medium hidden sm:table-cell">Size</th>
                  <th className="px-4 py-3 font-medium hidden md:table-cell">Modified</th>
                  <th className="px-4 py-3 font-medium text-right">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/70">
                {items.map((item) => (
                  <tr
                    key={item.id}
                    onDoubleClick={() => {
                      if (item.folder && !trashed) {
                        setSearch('');
                        setBreadcrumbs([...breadcrumbs, { id: item.id, name: item.name }]);
                      }
                    }}
                    className="hover:bg-slate-800/40 transition"
                  >
                    <td className="px-4 py-3">
                      <div className="flex items-center gap-3">
                        {renderIcon(item)}
                        {item.folder && !trashed ? (
                          <button
                            type="button"
                            onClick={() => {
                              setSearch('');
                              setBreadcrumbs([...breadcrumbs, { id: item.id, name: item.name }]);
                            }}
                            className="font-medium text-slate-100 hover:text-sky-400 transition truncate"
                          >
                            {item.name}
                          </button>
                        ) : (
                          <span className="font-medium text-slate-100 truncate">{item.name}</span>
                        )}
                      </div>
                    </td>
                    <td className="px-4 py-3 text-slate-400 hidden sm:table-cell">
                      {item.folder ? '—' : formatBytes(item.sizeBytes)}
                    </td>
                    <td className="px-4 py-3 text-slate-400 hidden md:table-cell">
                      {new Date(item.updatedAt).toLocaleDateString()}
                    </td>
                    <td className="px-4 py-3">
                      <div className="flex items-center justify-end gap-1.5">
                        {!item.folder && !trashed && (
                          <button
                            type="button"
                            onClick={() => {
                              void api.triggerDownload(item.id, item.name).catch((err) => {
                                setBannerError(err instanceof Error ? err.message : 'Download failed');
                              });
                            }}
                            className="rounded p-1.5 text-slate-400 hover:bg-slate-800 hover:text-white"
                            title="Download"
                          >
                            <Download className="h-4 w-4" />
                          </button>
                        )}
                        {trashed ? (
                          <button
                            type="button"
                            onClick={() => handleRestore(item)}
                            className="rounded p-1.5 text-slate-400 hover:bg-slate-800 hover:text-emerald-400"
                            title="Restore"
                          >
                            <RotateCcw className="h-4 w-4" />
                          </button>
                        ) : (
                          <button
                            type="button"
                            onClick={() => handleRename(item)}
                            className="rounded p-1.5 text-slate-400 hover:bg-slate-800 hover:text-white"
                            title="Rename"
                          >
                            <Pencil className="h-4 w-4" />
                          </button>
                        )}
                        <button
                          type="button"
                          onClick={() => handleDelete(item, trashed)}
                          className="rounded p-1.5 text-slate-400 hover:bg-slate-800 hover:text-rose-400"
                          title={trashed ? 'Delete permanently' : 'Move to trash'}
                        >
                          <Trash2 className="h-4 w-4" />
                        </button>
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </div>
  );
}
