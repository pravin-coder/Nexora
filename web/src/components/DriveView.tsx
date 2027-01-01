import { useEffect, useMemo, useRef, useState, type DragEvent } from 'react';
import { useInfiniteQuery, useQueryClient } from '@tanstack/react-query';
import {
  AlertCircle,
  ArrowDown,
  ArrowUp,
  CheckSquare,
  ChevronRight,
  Copy,
  Download,
  File as FileIcon,
  FileArchive,
  FileAudio,
  FileText,
  Folder,
  FolderInput,
  FolderPlus,
  FolderTree as FolderTreeIcon,
  Image as ImageIcon,
  Info,
  LayoutGrid,
  List,
  MoreHorizontal,
  Pencil,
  RefreshCw,
  RotateCcw,
  Search,
  Square,
  Trash2,
  Upload,
  UploadCloud,
  Video,
  X,
} from 'lucide-react';
import { api, formatBytes, type FileItem } from '../lib/api';
import { FolderTree } from './FolderTree';
import { Modal } from './Modal';
import { useToast } from './Toast';
import { useUploadQueue, type UploadRequest } from './UploadQueue';

interface DriveViewProps {
  trashed?: boolean;
  onUserStatsChange: () => void;
}

interface Crumb {
  id: string | null;
  name: string;
}

type TypeFilter = 'all' | 'folders' | 'images' | 'videos' | 'audio' | 'documents';
type DateFilter = 'all' | 'today' | '7d' | '30d';
type SizeFilter = 'all' | 'small' | 'medium' | 'large';
type SortField = 'name' | 'size' | 'updated';
type DuplicateChoice = 'replace' | 'skip' | 'cancel';
const DRIVE_PAGE_SIZE = 100;

interface UploadCandidate {
  file: File;
  relativePath: string;
}

function isFileSystemFileEntry(entry: FileSystemEntry): entry is FileSystemFileEntry {
  return entry.isFile;
}

function isFileSystemDirectoryEntry(entry: FileSystemEntry): entry is FileSystemDirectoryEntry {
  return entry.isDirectory;
}

function getFileIcon(item: FileItem, large = false) {
  const sizeClass = large ? 'h-8 w-8' : 'h-4 w-4';
  if (item.folder) return <Folder className={`${sizeClass} text-sky-400 fill-sky-400/20`} />;
  const mime = item.mimeType ?? '';
  if (mime.startsWith('image/')) return <ImageIcon className={`${sizeClass} text-emerald-400`} />;
  if (mime.startsWith('video/')) return <Video className={`${sizeClass} text-violet-400`} />;
  if (mime.startsWith('audio/')) return <FileAudio className={`${sizeClass} text-pink-400`} />;
  if (mime === 'application/pdf' || mime.startsWith('text/')) {
    return <FileText className={`${sizeClass} text-amber-400`} />;
  }
  if (mime === 'application/zip' || item.name.toLowerCase().endsWith('.zip')) {
    return <FileArchive className={`${sizeClass} text-orange-400`} />;
  }
  return <FileIcon className={`${sizeClass} text-slate-400`} />;
}

function getFileBadgeBg(item: FileItem): string {
  if (item.folder) return 'bg-sky-500/10 border-sky-500/20';
  const mime = item.mimeType ?? '';
  if (mime.startsWith('image/')) return 'bg-emerald-500/10 border-emerald-500/20';
  if (mime.startsWith('video/')) return 'bg-violet-500/10 border-violet-500/20';
  if (mime.startsWith('audio/')) return 'bg-pink-500/10 border-pink-500/20';
  if (mime === 'application/pdf' || mime.startsWith('text/')) {
    return 'bg-amber-500/10 border-amber-500/20';
  }
  return 'bg-slate-800/80 border-slate-700/60';
}

function matchesFilter(item: FileItem, filter: TypeFilter): boolean {
  if (filter === 'all') return true;
  if (filter === 'folders') return item.folder;
  if (item.folder) return false;
  const mime = item.mimeType ?? '';
  if (filter === 'images') return mime.startsWith('image/');
  if (filter === 'videos') return mime.startsWith('video/');
  if (filter === 'audio') return mime.startsWith('audio/');
  if (filter === 'documents') {
    return mime === 'application/pdf' || mime.startsWith('text/') || mime === 'application/json';
  }
  return true;
}

function matchesDateFilter(item: FileItem, filter: DateFilter): boolean {
  if (filter === 'all') return true;
  const updatedMs = Date.parse(item.updatedAt);
  if (!Number.isFinite(updatedMs)) return true;
  const ageMs = Date.now() - updatedMs;
  if (filter === 'today') return ageMs <= 24 * 60 * 60 * 1000;
  if (filter === '7d') return ageMs <= 7 * 24 * 60 * 60 * 1000;
  if (filter === '30d') return ageMs <= 30 * 24 * 60 * 60 * 1000;
  return true;
}

function matchesSizeFilter(item: FileItem, filter: SizeFilter): boolean {
  if (filter === 'all') return true;
  const mb = item.sizeBytes / (1024 * 1024);
  if (filter === 'small') return mb < 1;
  if (filter === 'medium') return mb >= 1 && mb <= 50;
  if (filter === 'large') return mb > 50;
  return true;
}

export function DriveView({ trashed = false, onUserStatsChange }: DriveViewProps) {
  const queryClient = useQueryClient();
  const { notify } = useToast();
  const { enqueueUploads } = useUploadQueue();
  const fileInputRef = useRef<HTMLInputElement>(null);
  const folderInputRef = useRef<HTMLInputElement>(null);
  const duplicateChoiceRef = useRef<((choice: DuplicateChoice) => void) | null>(null);
  const uploadPreparingRef = useRef(false);
  const dragDepthRef = useRef(0);

  const [breadcrumbs, setBreadcrumbs] = useState<Crumb[]>([{ id: null, name: 'My Drive' }]);
  const [search, setSearch] = useState('');
  const [typeFilter, setTypeFilter] = useState<TypeFilter>('all');
  const [dateFilter, setDateFilter] = useState<DateFilter>('all');
  const [sizeFilter, setSizeFilter] = useState<SizeFilter>('all');
  const [sortField, setSortField] = useState<SortField>('name');
  const [sortDir, setSortDir] = useState<'asc' | 'desc'>('asc');
  const [layout, setLayout] = useState<'grid' | 'list'>('list');
  const [dragActive, setDragActive] = useState(false);

  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [detailItem, setDetailItem] = useState<FileItem | null>(null);
  const [treeOpenDesktop, setTreeOpenDesktop] = useState(true);
  const [treeOpenMobile, setTreeOpenMobile] = useState(false);
  const [crumbOverflowOpen, setCrumbOverflowOpen] = useState(false);

  // Modals
  const [newFolderOpen, setNewFolderOpen] = useState(false);
  const [newFolderName, setNewFolderName] = useState('');
  const [renameTarget, setRenameTarget] = useState<FileItem | null>(null);
  const [renameValue, setRenameValue] = useState('');
  const [moveTargets, setMoveTargets] = useState<FileItem[]>([]);
  const [folderPickerMode, setFolderPickerMode] = useState<'move' | 'copy'>('move');
  const [moveBrowseId, setMoveBrowseId] = useState<string | null>(null);
  const [moveCrumbs, setMoveCrumbs] = useState<Crumb[]>([{ id: null, name: 'My Drive' }]);
  const [deleteTargets, setDeleteTargets] = useState<FileItem[]>([]);
  const [actionBusy, setActionBusy] = useState(false);
  const [uploadPreparing, setUploadPreparing] = useState(false);
  const [duplicatePrompt, setDuplicatePrompt] = useState<{
    name: string;
    destination: string;
    count: number;
    inSelection: boolean;
  } | null>(null);

  const currentParentId = trashed ? null : breadcrumbs[breadcrumbs.length - 1].id;

  useEffect(() => {
    folderInputRef.current?.setAttribute('webkitdirectory', '');
    folderInputRef.current?.setAttribute('directory', '');
  }, []);

  useEffect(() => {
    setSelectedIds(new Set());
  }, [currentParentId, trashed, search]);

  const {
    data: filePages,
    isLoading,
    isError,
    error,
    refetch,
    hasNextPage,
    isFetchingNextPage,
    fetchNextPage,
  } = useInfiniteQuery({
    queryKey: ['files', currentParentId, trashed, search, sortField, sortDir],
    initialPageParam: 0,
    queryFn: ({ pageParam }) => api.listFilesPage({
      parentId: currentParentId,
      trashed,
      q: search,
      sortBy: sortField,
      sortDir,
      offset: pageParam,
      limit: DRIVE_PAGE_SIZE,
    }),
    getNextPageParam: (lastPage) =>
      lastPage.hasMore ? lastPage.offset + lastPage.items.length : undefined,
  });

  const rawItems = useMemo(
    () => filePages?.pages.flatMap((page) => page.items) ?? [],
    [filePages]
  );
  const totalCount = filePages?.pages[0]?.totalCount ?? 0;

  const {
    data: moveFolderPages,
    isLoading: moveFoldersLoading,
    hasNextPage: moveFoldersHasMore,
    isFetchingNextPage: moveFoldersFetchingNextPage,
    fetchNextPage: fetchNextMoveFolders,
  } = useInfiniteQuery({
    queryKey: ['move-folders', moveBrowseId],
    initialPageParam: 0,
    queryFn: ({ pageParam }) => api.listFilesPage({
      parentId: moveBrowseId,
      foldersOnly: true,
      offset: pageParam,
      limit: DRIVE_PAGE_SIZE,
    }),
    getNextPageParam: (lastPage) =>
      lastPage.hasMore ? lastPage.offset + lastPage.items.length : undefined,
    enabled: moveTargets.length > 0,
  });
  const moveFolderItems = useMemo(
    () => moveFolderPages?.pages.flatMap((page) => page.items) ?? [],
    [moveFolderPages]
  );

  useEffect(() => {
    if (!detailItem) return;
    const updated = rawItems.find((item) => item.id === detailItem.id);
    if (updated && updated !== detailItem) setDetailItem(updated);
  }, [rawItems, detailItem]);

  const items = useMemo(() => {
    const filtered = rawItems.filter(
      (item) =>
        matchesFilter(item, typeFilter) &&
        matchesDateFilter(item, dateFilter) &&
        matchesSizeFilter(item, sizeFilter)
    );
    const sorted = [...filtered].sort((a, b) => {
      if (a.folder !== b.folder) return a.folder ? -1 : 1;
      let cmp = 0;
      if (sortField === 'name') {
        cmp = a.name.localeCompare(b.name, undefined, { sensitivity: 'base' });
      } else if (sortField === 'size') {
        cmp = a.sizeBytes - b.sizeBytes;
      } else {
        cmp = Date.parse(a.updatedAt) - Date.parse(b.updatedAt);
      }
      return sortDir === 'asc' ? cmp : -cmp;
    });
    return sorted;
  }, [rawItems, typeFilter, dateFilter, sizeFilter, sortField, sortDir]);

  const totalSize = useMemo(
    () => items.reduce((sum, item) => sum + ((trashed || search.trim()) && item.folder ? 0 : item.sizeBytes), 0),
    [items, search, trashed]
  );

  const allSelected = items.length > 0 && items.every((i) => selectedIds.has(i.id));
  const selectedItems = useMemo(
    () => items.filter((i) => selectedIds.has(i.id)),
    [items, selectedIds]
  );

  function refresh() {
    void queryClient.resetQueries({ queryKey: ['files'] });
    void queryClient.resetQueries({ queryKey: ['folder-tree'] });
    void queryClient.resetQueries({ queryKey: ['photos'] });
    void queryClient.resetQueries({ queryKey: ['audio'] });
    void queryClient.resetQueries({ queryKey: ['move-folders'] });
    onUserStatsChange();
  }

  function applyBreadcrumbPath(nextCrumbs: Crumb[]) {
    setSearch('');
    setSelectedIds(new Set());
    setDetailItem(null);
    setCrumbOverflowOpen(false);
    setTreeOpenMobile(false);
    setBreadcrumbs(nextCrumbs.length > 0 ? nextCrumbs : [{ id: null, name: 'My Drive' }]);
  }

  function navigateToFolder(folder: FileItem) {
    if (!folder.folder || trashed) return;
    setSearch('');
    setSelectedIds(new Set());
    setDetailItem(null);
    setBreadcrumbs((prev) => [...prev, { id: folder.id, name: folder.name }]);
  }

  function toggleSelect(id: string) {
    setSelectedIds((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }

  function toggleSelectAll() {
    if (allSelected) {
      setSelectedIds(new Set());
    } else {
      setSelectedIds(new Set(items.map((i) => i.id)));
    }
  }

  function askDuplicateChoice(prompt: {
    name: string;
    destination: string;
    count: number;
    inSelection: boolean;
  }): Promise<DuplicateChoice> {
    return new Promise((resolve) => {
      duplicateChoiceRef.current = resolve;
      setDuplicatePrompt(prompt);
    });
  }

  function resolveDuplicateChoice(choice: DuplicateChoice) {
    const resolve = duplicateChoiceRef.current;
    duplicateChoiceRef.current = null;
    setDuplicatePrompt(null);
    resolve?.(choice);
  }

  async function handleQueueUpload(candidates: UploadCandidate[]) {
    if (candidates.length === 0 || trashed || uploadPreparingRef.current) return;
    uploadPreparingRef.current = true;
    setUploadPreparing(true);
    const createdFolders: FileItem[] = [];
    try {
      const parentKey = (id: string | null) => id ?? '__root__';
      const childrenByName = new Map<string, Map<string, FileItem[]>>();
      const lookupChildren = async (parentId: string | null, names: string[]) => {
        const parent = parentKey(parentId);
        let byName = childrenByName.get(parent);
        if (!byName) {
          byName = new Map();
          childrenByName.set(parent, byName);
        }
        const missingNames = [...new Set(names)].filter((name) => !byName!.has(name));
        for (let start = 0; start < missingNames.length; start += 500) {
          const batch = missingNames.slice(start, start + 500);
          for (const name of batch) byName.set(name, []);
          const found = await api.lookupFiles(parentId, batch);
          for (const item of found) {
            byName.get(item.name)?.push(item);
          }
        }
        return names.flatMap((name) => byName!.get(name) ?? []);
      };
      const prepared: Array<{
        candidate: UploadCandidate;
        destinationId: string | null;
        destination: string;
        fileName: string;
      }> = [];
      const requests: Array<UploadRequest | null> = [];
      const plannedByName = new Map<string, number>();

      for (const candidate of candidates) {
        const segments = candidate.relativePath
          .replace(/\\/g, '/')
          .split('/')
          .filter(Boolean);
        if (segments.length === 0 || segments.some((segment) => segment === '.' || segment === '..')) {
          throw new Error(`Invalid folder path for "${candidate.file.name}"`);
        }

        let destinationId = currentParentId;
        const destinationParts = breadcrumbs.map((crumb) => crumb.name);
        for (const folderName of segments.slice(0, -1)) {
          const siblings = await lookupChildren(destinationId, [folderName]);
          const existing = siblings.find((item) => item.folder) ?? siblings[0];
          if (existing) {
            if (!existing.folder) {
              throw new Error(`A file named "${folderName}" already exists in the upload path`);
            }
            destinationId = existing.id;
          } else {
            const created = await api.createFolder(folderName, destinationId);
            createdFolders.push(created);
            const parentChildren = childrenByName.get(parentKey(destinationId)) ?? new Map<string, FileItem[]>();
            parentChildren.set(folderName, [created]);
            childrenByName.set(parentKey(destinationId), parentChildren);
            destinationId = created.id;
            childrenByName.set(parentKey(destinationId), new Map());
          }
          destinationParts.push(folderName);
        }

        const fileName = segments[segments.length - 1];
        prepared.push({
          candidate,
          destinationId,
          destination: destinationParts.join(' / '),
          fileName,
        });
      }

      const namesByParent = new Map<string, { parentId: string | null; names: Set<string> }>();
      for (const item of prepared) {
        const key = parentKey(item.destinationId);
        const group = namesByParent.get(key) ?? { parentId: item.destinationId, names: new Set<string>() };
        group.names.add(item.fileName);
        namesByParent.set(key, group);
      }
      for (const group of namesByParent.values()) {
        await lookupChildren(group.parentId, [...group.names]);
      }

      for (const item of prepared) {
        const existingFiles = (childrenByName.get(parentKey(item.destinationId))?.get(item.fileName) ?? [])
          .filter((child) => !child.folder);
        const plannedKey = `${parentKey(item.destinationId)}\u0000${item.fileName}`;
        const priorIndex = plannedByName.get(plannedKey);
        const hasConflict = existingFiles.length > 0 || priorIndex !== undefined;

        let replaceIds: string[] = [];
        if (hasConflict) {
          const choice = await askDuplicateChoice({
            name: item.fileName,
            destination: item.destination,
            count: existingFiles.length || 1,
            inSelection: priorIndex !== undefined,
          });
          if (choice === 'cancel') {
            await removeCreatedFolders(createdFolders);
            if (createdFolders.length > 0) refresh();
            return;
          }
          if (choice === 'skip') continue;
          if (priorIndex !== undefined) requests[priorIndex] = null;
          replaceIds = existingFiles.map((item) => item.id);
        }

        const requestIndex = requests.length;
        requests.push({
          file: item.candidate.file,
          parentId: item.destinationId,
          relativePath: item.candidate.relativePath,
          replaceIds,
        });
        plannedByName.set(plannedKey, requestIndex);
      }

      const queued = requests.filter((request): request is UploadRequest => request !== null);
      if (queued.length > 0) {
        enqueueUploads(queued);
      }
      if (createdFolders.length > 0) refresh();
    } catch (err) {
      await removeCreatedFolders(createdFolders);
      if (createdFolders.length > 0) refresh();
      notify('error', 'Could not prepare upload', err instanceof Error ? err.message : undefined);
    } finally {
      uploadPreparingRef.current = false;
      setUploadPreparing(false);
    }
  }

  async function removeCreatedFolders(folders: FileItem[]) {
    const createdIds = new Set(folders.map((folder) => folder.id));
    const roots = folders.filter((folder) => !folder.parentId || !createdIds.has(folder.parentId));
    for (const folder of roots) {
      try {
        await api.deleteItem(folder.id, true);
      } catch (err) {
        notify(
          'error',
          `Could not remove empty folder "${folder.name}"`,
          err instanceof Error ? err.message : undefined
        );
      }
    }
  }

  async function collectEntryFiles(
    entry: FileSystemEntry,
    parentPath = ''
  ): Promise<UploadCandidate[]> {
    const relativePath = [parentPath, entry.name].filter(Boolean).join('/');
    if (isFileSystemFileEntry(entry)) {
      const file = await new Promise<File>((resolve, reject) => {
        entry.file(resolve, reject);
      });
      return [{ file, relativePath }];
    }
    if (!isFileSystemDirectoryEntry(entry)) return [];

    const reader = entry.createReader();
    const entries: FileSystemEntry[] = [];
    while (true) {
      const batch = await new Promise<FileSystemEntry[]>((resolve, reject) => {
        reader.readEntries(resolve, reject);
      });
      if (batch.length === 0) break;
      entries.push(...batch);
    }
    const nested = await Promise.all(entries.map((child) => collectEntryFiles(child, relativePath)));
    return nested.flat();
  }

  async function handleDrop(e: DragEvent) {
    e.preventDefault();
    dragDepthRef.current = 0;
    setDragActive(false);
    if (trashed) return;
    try {
      const items = Array.from(e.dataTransfer.items);
      const entries = items.map((item) => item.webkitGetAsEntry()).filter(
        (entry): entry is FileSystemEntry => entry !== null
      );
      const candidates = entries.length > 0
        ? (await Promise.all(entries.map((entry) => collectEntryFiles(entry)))).flat()
        : Array.from(e.dataTransfer.files).map((file) => ({
            file,
            relativePath: file.webkitRelativePath || file.name,
          }));
      await handleQueueUpload(candidates);
    } catch (err) {
      notify('error', 'Could not read dropped files', err instanceof Error ? err.message : undefined);
    }
  }

  async function submitCreateFolder() {
    const trimmed = newFolderName.trim();
    if (!trimmed) return;
    setActionBusy(true);
    try {
      await api.createFolder(trimmed, currentParentId);
      setNewFolderOpen(false);
      setNewFolderName('');
      notify('success', `Folder "${trimmed}" created`);
      refresh();
    } catch (err) {
      notify('error', 'Could not create folder', err instanceof Error ? err.message : undefined);
    } finally {
      setActionBusy(false);
    }
  }

  async function submitRename() {
    if (!renameTarget) return;
    const trimmed = renameValue.trim();
    if (!trimmed || trimmed === renameTarget.name) {
      setRenameTarget(null);
      return;
    }
    setActionBusy(true);
    try {
      const updated = await api.renameItem(renameTarget.id, trimmed);
      setRenameTarget(null);
      if (detailItem?.id === updated.id) setDetailItem(updated);
      notify('success', `Renamed to "${updated.name}"`);
      refresh();
    } catch (err) {
      notify('error', 'Rename failed', err instanceof Error ? err.message : undefined);
    } finally {
      setActionBusy(false);
    }
  }

  function openMoveModal(targets: FileItem[], mode: 'move' | 'copy' = 'move') {
    setFolderPickerMode(mode);
    setMoveTargets(targets);
    setMoveBrowseId(currentParentId);
    setMoveCrumbs(mode === 'copy' ? [...breadcrumbs] : [{ id: null, name: 'My Drive' }]);
    if (mode === 'move') setMoveBrowseId(null);
  }

  async function submitMove() {
    if (moveTargets.length === 0) return;
    setActionBusy(true);
    let succeeded = 0;
    const failedTargets: FileItem[] = [];
    const succeededIds = new Set<string>();
    for (const target of moveTargets) {
      try {
        if (folderPickerMode === 'copy') {
          await api.copyItem(target.id, moveBrowseId);
        } else {
          await api.moveItem(target.id, moveBrowseId);
        }
        succeeded++;
        succeededIds.add(target.id);
      } catch (err) {
        failedTargets.push(target);
        notify(
          'error',
          `Failed to ${folderPickerMode} "${target.name}"`,
          err instanceof Error ? err.message : undefined
        );
      }
    }
    setActionBusy(false);
    setMoveTargets(failedTargets);
    setSelectedIds(new Set(failedTargets.map((target) => target.id)));
    if (folderPickerMode === 'move' && detailItem && succeededIds.has(detailItem.id)) {
      setDetailItem(null);
    }
    if (succeeded > 0) {
      const destName = moveCrumbs[moveCrumbs.length - 1].name;
      notify(
        'success',
        `${folderPickerMode === 'copy' ? 'Copied' : 'Moved'} ${succeeded} item${succeeded === 1 ? '' : 's'} to ${destName}`
      );
      refresh();
    } else if (failedTargets.length === 0) {
      refresh();
    }
  }

  async function submitDelete() {
    if (deleteTargets.length === 0) return;
    setActionBusy(true);
    let succeeded = 0;
    for (const target of deleteTargets) {
      try {
        await api.deleteItem(target.id, trashed);
        succeeded++;
        if (detailItem?.id === target.id) setDetailItem(null);
      } catch (err) {
        notify('error', `Failed to delete "${target.name}"`, err instanceof Error ? err.message : undefined);
      }
    }
    setActionBusy(false);
    setDeleteTargets([]);
    setSelectedIds(new Set());
    if (succeeded > 0) {
      notify(
        'success',
        trashed
          ? `Permanently deleted ${succeeded} item${succeeded === 1 ? '' : 's'}`
          : `Moved ${succeeded} item${succeeded === 1 ? '' : 's'} to Trash`
      );
      refresh();
    }
  }

  async function handleRestore(targets: FileItem[]) {
    let succeeded = 0;
    for (const item of targets) {
      try {
        await api.restoreItem(item.id);
        succeeded++;
        if (detailItem?.id === item.id) setDetailItem(null);
      } catch (err) {
        notify('error', `Cannot restore "${item.name}"`, err instanceof Error ? err.message : undefined);
      }
    }
    setSelectedIds(new Set());
    if (succeeded > 0) {
      notify('success', `Restored ${succeeded} item${succeeded === 1 ? '' : 's'}`);
      refresh();
    }
  }

  function handleDownload(item: FileItem) {
    void api.triggerDownload(item.id, item.name).catch((err) => {
      notify('error', `Download failed: ${item.name}`, err instanceof Error ? err.message : undefined);
    });
  }

  const moveTargetIds = useMemo(() => new Set(moveTargets.map((t) => t.id)), [moveTargets]);
  const availableMoveFolders = useMemo(
    () => moveFolderItems.filter((f) => f.folder && !moveTargetIds.has(f.id)),
    [moveFolderItems, moveTargetIds]
  );

  return (
    <div
      className="relative flex flex-col h-full min-w-0"
      onDragEnter={(e) => {
        if (!trashed) {
          e.preventDefault();
          dragDepthRef.current += 1;
          setDragActive(true);
        }
      }}
      onDragOver={(e) => {
        if (!trashed) {
          e.preventDefault();
        }
      }}
      onDragLeave={(e) => {
        if (!trashed) {
          e.preventDefault();
          dragDepthRef.current = Math.max(0, dragDepthRef.current - 1);
          if (dragDepthRef.current === 0) setDragActive(false);
        }
      }}
      onDrop={handleDrop}
    >
      {/* Drag & drop overlay */}
      {dragActive && !trashed && (
        <div className="pointer-events-none fixed inset-0 z-50 flex items-center justify-center bg-slate-950/75 backdrop-blur-sm">
          <div className="rounded-3xl border-2 border-dashed border-sky-400 bg-sky-500/10 px-12 py-10 text-center shadow-2xl">
            <UploadCloud className="mx-auto h-12 w-12 text-sky-400 mb-3" />
            <p className="text-lg font-semibold text-white">Drop files to upload</p>
            <p className="mt-1 text-xs text-sky-200/80">
              Files are added to your resilient background upload queue.
            </p>
          </div>
        </div>
      )}

      {/* Top Header Bar */}
      <div className="shrink-0 border-b border-slate-800/80 bg-[#0b0f18]/80 backdrop-blur px-4 sm:px-6 py-3.5 space-y-3">
        <div className="flex flex-wrap items-center justify-between gap-3">
          {/* Breadcrumbs */}
          <div className="flex items-center gap-1.5 min-w-0 flex-wrap">
            {!trashed && (
              <>
                <button
                  type="button"
                  onClick={() => setTreeOpenDesktop((v) => !v)}
                  className={`hidden lg:inline-flex items-center justify-center rounded-lg border p-1.5 text-xs transition shrink-0 ${
                    treeOpenDesktop
                      ? 'border-sky-500/30 bg-sky-500/10 text-sky-300'
                      : 'border-slate-800 bg-slate-900 text-slate-400 hover:text-white'
                  }`}
                  title={treeOpenDesktop ? 'Hide folder tree' : 'Show folder tree'}
                  aria-label={treeOpenDesktop ? 'Hide folder tree' : 'Show folder tree'}
                >
                  <FolderTreeIcon className="h-3.5 w-3.5" />
                </button>
                <button
                  type="button"
                  onClick={() => setTreeOpenMobile(true)}
                  className="lg:hidden inline-flex items-center justify-center rounded-lg border border-slate-800 bg-slate-900 p-1.5 text-slate-400 hover:text-white transition shrink-0"
                  title="Open folder tree"
                  aria-label="Open folder tree"
                >
                  <FolderTreeIcon className="h-3.5 w-3.5" />
                </button>
              </>
            )}

            {trashed ? (
              <div className="flex items-center gap-2">
                <Trash2 className="h-4 w-4 text-rose-400" />
                <h2 className="text-base font-semibold text-white">Trash</h2>
              </div>
            ) : (
              <nav aria-label="Folder breadcrumb" className="min-w-0">
                <ol className="flex items-center gap-1 flex-wrap">
                  {breadcrumbs.length > 3 && (
                    <li className="relative flex items-center gap-1 sm:hidden">
                      <button
                        type="button"
                        onClick={() => setCrumbOverflowOpen((v) => !v)}
                        className="inline-flex items-center justify-center rounded-md px-1.5 py-0.5 text-slate-400 hover:bg-slate-800/60 hover:text-white transition"
                        aria-label="Show hidden parent folders"
                        aria-expanded={crumbOverflowOpen}
                      >
                        <MoreHorizontal className="h-4 w-4" />
                      </button>
                      <ChevronRight aria-hidden="true" className="h-3.5 w-3.5 text-slate-600 shrink-0" />
                      {crumbOverflowOpen && (
                        <div className="absolute left-0 top-full z-40 mt-1 min-w-[160px] rounded-xl border border-slate-700 bg-[#0f141f] p-1 shadow-xl">
                          {breadcrumbs.slice(0, -2).map((hiddenCrumb, hIdx) => (
                            <button
                              key={hiddenCrumb.id ?? `root-${hIdx}`}
                              type="button"
                              onClick={() => applyBreadcrumbPath(breadcrumbs.slice(0, hIdx + 1))}
                              className="w-full text-left rounded-lg px-2.5 py-1.5 text-xs text-slate-300 hover:bg-slate-800 hover:text-white truncate"
                            >
                              {hiddenCrumb.name}
                            </button>
                          ))}
                        </div>
                      )}
                    </li>
                  )}

                  {breadcrumbs.map((crumb, idx) => {
                    const isLast = idx === breadcrumbs.length - 1;
                    const hideOnMobile = breadcrumbs.length > 3 && idx < breadcrumbs.length - 2;
                    return (
                      <li
                        key={crumb.id ?? 'root'}
                        className={`${hideOnMobile ? 'hidden sm:flex' : 'flex'} items-center gap-1`}
                      >
                        {idx > 0 && (
                          <ChevronRight
                            aria-hidden="true"
                            className="h-3.5 w-3.5 text-slate-600 shrink-0"
                          />
                        )}
                        <button
                          type="button"
                          onClick={() => applyBreadcrumbPath(breadcrumbs.slice(0, idx + 1))}
                          aria-current={isLast ? 'page' : undefined}
                          title={crumb.name}
                          className={`rounded-md px-1.5 py-0.5 text-sm transition truncate max-w-[160px] sm:max-w-[200px] ${
                            isLast
                              ? 'font-semibold text-white'
                              : 'text-slate-400 hover:bg-slate-800/60 hover:text-slate-200'
                          }`}
                        >
                          {crumb.name}
                        </button>
                      </li>
                    );
                  })}
                </ol>
              </nav>
            )}
              <span className="ml-2 hidden sm:inline text-xs text-slate-500 tabular-nums">
                {items.length} shown
                {rawItems.length < totalCount ? ` · ${rawItems.length} loaded of ${totalCount}` : ` item${items.length === 1 ? '' : 's'}`}
              {totalSize > 0 ? ` · ${formatBytes(totalSize)}` : ''}
            </span>
          </div>

          {/* Primary Actions */}
          <div className="flex items-center gap-2">
            {!trashed && (
              <div className="relative">
                <Search className="h-3.5 w-3.5 text-slate-500 absolute left-3 top-1/2 -translate-y-1/2" />
                <input
                  type="text"
                  value={search}
                  onChange={(e) => setSearch(e.target.value)}
                  placeholder="Search files..."
                  className="w-40 sm:w-56 rounded-xl border border-slate-800 bg-slate-900/90 pl-8 pr-7 py-1.5 text-xs text-white placeholder:text-slate-500 focus:border-sky-500 focus:ring-2 focus:ring-sky-500/20 focus:outline-none transition"
                />
                {search && (
                  <button
                    type="button"
                    onClick={() => setSearch('')}
                    className="absolute right-2 top-1/2 -translate-y-1/2 text-slate-500 hover:text-white"
                    aria-label="Clear search"
                  >
                    <X className="h-3.5 w-3.5" />
                  </button>
                )}
              </div>
            )}

            <button
              type="button"
              onClick={() => void refetch()}
              className="rounded-xl border border-slate-800 bg-slate-900/90 p-2 text-slate-400 hover:border-slate-700 hover:text-white transition"
              title="Refresh"
            >
              <RefreshCw className="h-3.5 w-3.5" />
            </button>

            <button
              type="button"
              onClick={() => setLayout(layout === 'list' ? 'grid' : 'list')}
              className="rounded-xl border border-slate-800 bg-slate-900/90 p-2 text-slate-400 hover:border-slate-700 hover:text-white transition"
              title="Toggle view layout"
            >
              {layout === 'list' ? <LayoutGrid className="h-3.5 w-3.5" /> : <List className="h-3.5 w-3.5" />}
            </button>

            {!trashed && (
              <>
                <button
                  type="button"
                  onClick={() => {
                    setNewFolderName('');
                    setNewFolderOpen(true);
                  }}
                  className="inline-flex items-center gap-1.5 rounded-xl border border-slate-700/80 bg-slate-900 hover:bg-slate-800 px-3 py-1.5 text-xs font-medium text-slate-200 transition"
                >
                  <FolderPlus className="h-3.5 w-3.5" />
                  <span className="hidden sm:inline">New folder</span>
                </button>

                <button
                  type="button"
                  disabled={uploadPreparing}
                  onClick={() => fileInputRef.current?.click()}
                  className="inline-flex items-center gap-1.5 rounded-xl bg-gradient-to-r from-sky-500 to-blue-500 hover:from-sky-400 hover:to-blue-400 disabled:opacity-60 px-3.5 py-1.5 text-xs font-semibold text-white shadow-lg shadow-sky-500/20 transition"
                >
                  <Upload className="h-3.5 w-3.5" />
                  <span>Upload</span>
                </button>
                <button
                  type="button"
                  disabled={uploadPreparing}
                  onClick={() => folderInputRef.current?.click()}
                  aria-label="Upload folder"
                  title="Upload folder and its contents"
                  className="inline-flex items-center gap-1.5 rounded-xl border border-slate-700/80 bg-slate-900 hover:bg-slate-800 disabled:opacity-60 px-2.5 sm:px-3 py-1.5 text-xs font-medium text-slate-200 transition"
                >
                  <FolderTreeIcon className="h-3.5 w-3.5" />
                  <span className="hidden sm:inline">Upload folder</span>
                </button>
                <input
                  ref={fileInputRef}
                  type="file"
                  multiple
                  className="hidden"
                  onChange={(e) => {
                    // Snapshot FileList synchronously before clearing the input value.
                    const picked = Array.from(e.target.files ?? []);
                    e.target.value = '';
                    void handleQueueUpload(picked.map((file) => ({
                      file,
                      relativePath: file.webkitRelativePath || file.name,
                    })));
                  }}
                />
                <input
                  ref={folderInputRef}
                  type="file"
                  multiple
                  className="hidden"
                  onChange={(e) => {
                    const picked = Array.from(e.target.files ?? []);
                    e.target.value = '';
                    void handleQueueUpload(picked.map((file) => ({
                      file,
                      relativePath: file.webkitRelativePath || file.name,
                    })));
                  }}
                />
              </>
            )}
          </div>
        </div>

        {/* Filter pills + sort */}
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-1.5 overflow-x-auto">
            {(['all', 'folders', 'images', 'videos', 'audio', 'documents'] as TypeFilter[]).map((f) => (
              <button
                key={f}
                type="button"
                onClick={() => setTypeFilter(f)}
                className={`rounded-lg px-2.5 py-1 text-[11px] font-medium capitalize transition shrink-0 ${
                  typeFilter === f
                    ? 'bg-sky-500/15 text-sky-300 border border-sky-500/30'
                    : 'text-slate-400 hover:bg-slate-800/60 hover:text-slate-200 border border-transparent'
                }`}
              >
                {f}
              </button>
            ))}
          </div>

          <div className="flex items-center gap-1.5 flex-wrap">
            <select
              value={dateFilter}
              onChange={(e) => setDateFilter(e.target.value as DateFilter)}
              aria-label="Filter by date"
              className="rounded-lg border border-slate-800 bg-slate-900 px-2 py-1 text-[11px] text-slate-300 focus:border-sky-500 focus:outline-none"
            >
              <option value="all">Any date</option>
              <option value="today">Today</option>
              <option value="7d">Last 7 days</option>
              <option value="30d">Last 30 days</option>
            </select>
            <select
              value={sizeFilter}
              onChange={(e) => setSizeFilter(e.target.value as SizeFilter)}
              aria-label="Filter by size"
              className="rounded-lg border border-slate-800 bg-slate-900 px-2 py-1 text-[11px] text-slate-300 focus:border-sky-500 focus:outline-none"
            >
              <option value="all">Any size</option>
              <option value="small">&lt; 1 MB</option>
              <option value="medium">1–50 MB</option>
              <option value="large">&gt; 50 MB</option>
            </select>
            <select
              value={sortField}
              onChange={(e) => setSortField(e.target.value as SortField)}
              aria-label="Sort files by"
              className="rounded-lg border border-slate-800 bg-slate-900 px-2 py-1 text-[11px] text-slate-300 focus:border-sky-500 focus:outline-none"
            >
              <option value="name">Sort: Name</option>
              <option value="size">Sort: Size</option>
              <option value="updated">Sort: Modified</option>
            </select>
            <button
              type="button"
              onClick={() => setSortDir((d) => (d === 'asc' ? 'desc' : 'asc'))}
              className="rounded-lg border border-slate-800 bg-slate-900 p-1 text-slate-400 hover:text-white transition"
              title={sortDir === 'asc' ? 'Ascending' : 'Descending'}
            >
              {sortDir === 'asc' ? <ArrowUp className="h-3.5 w-3.5" /> : <ArrowDown className="h-3.5 w-3.5" />}
            </button>
          </div>
        </div>
      </div>

      {/* Bulk Selection Toolbar */}
      {selectedItems.length > 0 && (
        <div className="shrink-0 flex flex-wrap items-center justify-between gap-2 px-4 sm:px-6 py-2.5 border-b border-sky-500/25 bg-sky-500/10">
          <div className="flex items-center gap-2 text-xs font-medium text-sky-200">
            <span>{selectedItems.length} selected</span>
            <button
              type="button"
              onClick={() => setSelectedIds(new Set())}
              className="text-sky-300/80 hover:text-white underline"
            >
              Clear
            </button>
          </div>
          <div className="flex items-center gap-1.5 flex-wrap">
            {!trashed && selectedItems.some((i) => !i.folder) && (
              <button
                type="button"
                onClick={() => {
                  for (const item of selectedItems) {
                    if (!item.folder) handleDownload(item);
                  }
                }}
                className="inline-flex items-center gap-1.5 rounded-lg bg-slate-800 border border-slate-700 px-2.5 py-1 text-xs font-medium text-slate-200 hover:bg-slate-700 transition"
              >
                <Download className="h-3.5 w-3.5" />
                Download
              </button>
            )}
            {trashed ? (
              <button
                type="button"
                onClick={() => void handleRestore(selectedItems)}
                className="inline-flex items-center gap-1.5 rounded-lg bg-emerald-500/15 border border-emerald-500/30 px-2.5 py-1 text-xs font-medium text-emerald-200 hover:bg-emerald-500/25 transition"
              >
                <RotateCcw className="h-3.5 w-3.5" />
                Restore
              </button>
            ) : (
              <>
                <button
                  type="button"
                  onClick={() => openMoveModal(selectedItems, 'copy')}
                  className="inline-flex items-center gap-1.5 rounded-lg bg-slate-800 border border-slate-700 px-2.5 py-1 text-xs font-medium text-slate-200 hover:bg-slate-700 transition"
                >
                  <Copy className="h-3.5 w-3.5" />
                  Copy
                </button>
                <button
                  type="button"
                  onClick={() => openMoveModal(selectedItems, 'move')}
                  className="inline-flex items-center gap-1.5 rounded-lg bg-slate-800 border border-slate-700 px-2.5 py-1 text-xs font-medium text-slate-200 hover:bg-slate-700 transition"
                >
                  <FolderInput className="h-3.5 w-3.5" />
                  Move
                </button>
              </>
            )}
            <button
              type="button"
              onClick={() => setDeleteTargets(selectedItems)}
              className="inline-flex items-center gap-1.5 rounded-lg bg-rose-500/15 border border-rose-500/30 px-2.5 py-1 text-xs font-medium text-rose-200 hover:bg-rose-500/25 transition"
            >
              <Trash2 className="h-3.5 w-3.5" />
              {trashed ? 'Delete permanently' : 'Trash'}
            </button>
          </div>
        </div>
      )}

      {/* Body + Folder Tree + Details Drawer */}
      <div className="flex-1 min-h-0 flex overflow-hidden">
        {!trashed && treeOpenDesktop && (
          <aside className="hidden lg:flex w-56 shrink-0 flex-col border-r border-slate-800/80 bg-[#0b0f18]/70">
            <FolderTree
              activeFolderId={currentParentId}
              breadcrumbs={breadcrumbs}
              onSelectPath={applyBreadcrumbPath}
            />
          </aside>
        )}

        {/* Mobile Folder Tree Drawer */}
        {!trashed && treeOpenMobile && (
          <div className="fixed inset-0 z-50 lg:hidden flex">
            <div
              className="fixed inset-0 bg-black/60"
              onClick={() => setTreeOpenMobile(false)}
              aria-hidden="true"
            />
            <div className="relative z-10 w-64 max-w-[80vw] h-full bg-[#0b0f18] border-r border-slate-800 flex flex-col shadow-2xl">
              <div className="flex items-center justify-between px-4 py-3 border-b border-slate-800">
                <span className="text-xs font-semibold uppercase tracking-wider text-slate-400">
                  Folders
                </span>
                <button
                  type="button"
                  onClick={() => setTreeOpenMobile(false)}
                  className="rounded-lg p-1 text-slate-400 hover:bg-slate-800 hover:text-white"
                  aria-label="Close folder tree"
                >
                  <X className="h-4 w-4" />
                </button>
              </div>
              <div className="flex-1 min-h-0">
                <FolderTree
                  activeFolderId={currentParentId}
                  breadcrumbs={breadcrumbs}
                  onSelectPath={applyBreadcrumbPath}
                />
              </div>
            </div>
          </div>
        )}

        <div className="flex-1 overflow-y-auto p-4 sm:p-6">
          {isLoading ? (
            <div className="space-y-2">
              {Array.from({ length: 6 }).map((_, i) => (
                <div key={i} className="h-12 rounded-xl bg-slate-900/70 border border-slate-800/60 animate-pulse" />
              ))}
            </div>
          ) : isError ? (
            <div className="flex flex-col items-center justify-center h-64 rounded-2xl border border-rose-500/30 bg-rose-500/5 text-center px-6">
              <AlertCircle className="h-10 w-10 text-rose-400 mb-3" />
              <p className="text-sm font-semibold text-rose-200">
                {trashed ? 'Failed to load trash' : 'Failed to load files'}
              </p>
              <p className="text-xs text-rose-300/80 mt-1 max-w-sm">
                {error instanceof Error ? error.message : 'An unexpected error occurred.'}
              </p>
              <button
                type="button"
                onClick={() => void refetch()}
                className="mt-4 inline-flex items-center gap-1.5 rounded-xl border border-rose-400/40 bg-rose-500/10 px-4 py-1.5 text-xs font-medium text-rose-100 hover:bg-rose-500/20 transition"
              >
                <RefreshCw className="h-3.5 w-3.5" />
                Retry
              </button>
            </div>
          ) : items.length === 0 && hasNextPage ? (
            <div className="flex flex-col items-center justify-center h-64 rounded-2xl border border-dashed border-slate-800 bg-slate-900/25 text-center px-6">
              <p className="text-sm font-semibold text-slate-200">No matches in the loaded items</p>
              <button
                type="button"
                onClick={() => void fetchNextPage()}
                disabled={isFetchingNextPage}
                className="mt-3 rounded-xl border border-slate-700 px-4 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800 disabled:opacity-50"
              >
                {isFetchingNextPage ? 'Loading...' : 'Load more items'}
              </button>
            </div>
          ) : items.length === 0 ? (
            <div className="flex flex-col items-center justify-center h-72 rounded-2xl border border-dashed border-slate-800 bg-slate-900/25 text-center px-6">
              <div className="h-14 w-14 rounded-2xl bg-slate-900 border border-slate-800 flex items-center justify-center mb-4">
                {trashed ? (
                  <Trash2 className="h-6 w-6 text-slate-600" />
                ) : (
                  <UploadCloud className="h-6 w-6 text-slate-600" />
                )}
              </div>
              <p className="text-sm font-semibold text-slate-200">
                {trashed
                  ? 'Trash is empty'
                  : search || typeFilter !== 'all'
                    ? 'No matching items'
                    : 'This folder is empty'}
              </p>
              <p className="text-xs text-slate-500 mt-1 max-w-xs">
                {trashed
                  ? 'Deleted items stay here until you restore or permanently remove them.'
                  : search || typeFilter !== 'all'
                    ? 'Try adjusting your search query or type filter.'
                    : 'Drag and drop multiple files here or click Upload to add them to your queue.'}
              </p>
              {!trashed && !search && typeFilter === 'all' && (
                <button
                  type="button"
                  onClick={() => fileInputRef.current?.click()}
                  className="mt-4 inline-flex items-center gap-1.5 rounded-xl bg-sky-500/15 border border-sky-500/30 px-4 py-2 text-xs font-semibold text-sky-300 hover:bg-sky-500/25 transition"
                >
                  <Upload className="h-3.5 w-3.5" />
                  Select files
                </button>
              )}
            </div>
          ) : layout === 'grid' ? (
            <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 xl:grid-cols-5 gap-3.5">
              {items.map((item) => {
                const selected = selectedIds.has(item.id);
                return (
                  <div
                    key={item.id}
                    onDoubleClick={() => navigateToFolder(item)}
                    className={`group relative rounded-2xl border p-4 flex flex-col gap-3 transition cursor-pointer ${
                      selected
                        ? 'border-sky-500/60 bg-sky-500/10'
                        : 'border-slate-800/80 bg-[#0e131e]/80 hover:border-slate-700 hover:bg-[#131a29]'
                    }`}
                  >
                    <div className="flex items-start justify-between gap-2">
                      <button
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          toggleSelect(item.id);
                        }}
                        className="text-slate-500 hover:text-sky-400 transition"
                        aria-label={`Select ${item.name}`}
                      >
                        {selected ? (
                          <CheckSquare className="h-4 w-4 text-sky-400" />
                        ) : (
                          <Square className="h-4 w-4 opacity-70 sm:opacity-45 sm:group-hover:opacity-100" />
                        )}
                      </button>
                      <button
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          setDetailItem(item);
                        }}
                        className="rounded-md p-1 text-slate-400 hover:bg-slate-800 hover:text-white opacity-100 sm:opacity-0 sm:group-hover:opacity-100 transition"
                        title="Details"
                      >
                        <Info className="h-3.5 w-3.5" />
                      </button>
                    </div>

                    <div
                      onClick={() => (item.folder && !trashed ? navigateToFolder(item) : setDetailItem(item))}
                      className={`h-16 rounded-xl border flex items-center justify-center ${getFileBadgeBg(item)}`}
                    >
                      {getFileIcon(item, true)}
                    </div>

                    <div className="min-w-0">
                      <p className="text-xs font-semibold text-slate-100 truncate">{item.name}</p>
                      <p className="text-[11px] text-slate-500 mt-0.5 tabular-nums">
                        {item.folder ? `Folder · ${formatBytes(item.sizeBytes)}` : formatBytes(item.sizeBytes)}
                      </p>
                      <p className="text-[10px] text-slate-500 mt-0.5">
                        Modified {new Date(item.updatedAt).toLocaleDateString()}
                      </p>
                    </div>
                  </div>
                );
              })}
            </div>
          ) : (
            <div className="overflow-x-auto rounded-2xl border border-slate-800/80 bg-[#0d121c]/80">
              <table className="w-full text-left text-sm">
                <thead className="border-b border-slate-800/80 text-[11px] uppercase tracking-wider text-slate-500 bg-slate-900/50">
                  <tr>
                    <th className="w-10 px-4 py-3">
                      <button
                        type="button"
                        onClick={toggleSelectAll}
                        className="text-slate-500 hover:text-sky-400 transition"
                        aria-label="Select all loaded items"
                      >
                        {allSelected ? (
                          <CheckSquare className="h-4 w-4 text-sky-400" />
                        ) : (
                          <Square className="h-4 w-4" />
                        )}
                      </button>
                    </th>
                    <th className="px-3 py-3 font-medium">Name</th>
                    <th className="px-3 py-3 font-medium hidden sm:table-cell">Size</th>
                    <th className="px-3 py-3 font-medium hidden md:table-cell">Modified</th>
                    <th className="px-4 py-3 font-medium text-right">Actions</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-800/50">
                  {items.map((item) => {
                    const selected = selectedIds.has(item.id);
                    return (
                      <tr
                        key={item.id}
                        onDoubleClick={() => navigateToFolder(item)}
                        className={`group transition ${
                          selected ? 'bg-sky-500/10' : 'hover:bg-slate-800/35'
                        }`}
                      >
                        <td className="px-4 py-2.5">
                          <button
                            type="button"
                            onClick={() => toggleSelect(item.id)}
                            className="text-slate-500 hover:text-sky-400 transition"
                            aria-label={`Select ${item.name}`}
                          >
                            {selected ? (
                              <CheckSquare className="h-4 w-4 text-sky-400" />
                            ) : (
                              <Square className="h-4 w-4 opacity-50 group-hover:opacity-100" />
                            )}
                          </button>
                        </td>
                        <td className="px-3 py-2.5">
                          <div className="flex items-center gap-3 min-w-0">
                            <div
                              className={`h-8 w-8 rounded-lg border flex items-center justify-center shrink-0 ${getFileBadgeBg(item)}`}
                            >
                              {getFileIcon(item)}
                            </div>
                            {item.folder && !trashed ? (
                              <button
                                type="button"
                                onClick={() => navigateToFolder(item)}
                                className="text-xs font-semibold text-slate-100 hover:text-sky-400 transition truncate"
                              >
                                {item.name}
                              </button>
                            ) : (
                              <button
                                type="button"
                                onClick={() => setDetailItem(item)}
                                className="text-xs font-medium text-slate-100 hover:text-sky-300 transition truncate text-left"
                              >
                                {item.name}
                              </button>
                            )}
                          </div>
                        </td>
                        <td className="px-3 py-2.5 text-xs text-slate-400 hidden sm:table-cell tabular-nums">
                          {formatBytes(item.sizeBytes)}
                        </td>
                        <td className="px-3 py-2.5 text-xs text-slate-400 hidden md:table-cell tabular-nums">
                          {new Date(item.updatedAt).toLocaleDateString()}
                        </td>
                        <td className="px-4 py-2.5">
                          <div className="flex items-center justify-end gap-1">
                            <button
                              type="button"
                              onClick={() => setDetailItem(item)}
                              className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-white transition"
                              title="Details"
                            >
                              <Info className="h-3.5 w-3.5" />
                            </button>
                            {!item.folder && !trashed && (
                              <button
                                type="button"
                                onClick={() => handleDownload(item)}
                                className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-white transition"
                                title="Download"
                              >
                                <Download className="h-3.5 w-3.5" />
                              </button>
                            )}
                            {trashed ? (
                              <button
                                type="button"
                                onClick={() => void handleRestore([item])}
                                className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-emerald-400 transition"
                                title="Restore"
                              >
                                <RotateCcw className="h-3.5 w-3.5" />
                              </button>
                            ) : (
                              <>
                                <button
                                  type="button"
                                  onClick={() => {
                                    setRenameTarget(item);
                                    setRenameValue(item.name);
                                  }}
                                  className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-white transition"
                                  title="Rename"
                                >
                                  <Pencil className="h-3.5 w-3.5" />
                                </button>
                                <button
                                  type="button"
                                  onClick={() => openMoveModal([item], 'copy')}
                                  className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-emerald-300 transition"
                                  title="Copy"
                                >
                                  <Copy className="h-3.5 w-3.5" />
                                </button>
                                <button
                                  type="button"
                                  onClick={() => openMoveModal([item], 'move')}
                                  className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-sky-300 transition"
                                  title="Move"
                                >
                                  <FolderInput className="h-3.5 w-3.5" />
                                </button>
                              </>
                            )}
                            <button
                              type="button"
                              onClick={() => setDeleteTargets([item])}
                              className="rounded-lg p-1.5 text-slate-400 hover:bg-slate-800 hover:text-rose-400 transition"
                              title={trashed ? 'Delete permanently' : 'Move to trash'}
                            >
                              <Trash2 className="h-3.5 w-3.5" />
                            </button>
                          </div>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
          {hasNextPage && items.length > 0 && (
            <div className="flex flex-col items-center gap-2 py-6">
              <p className="text-xs text-slate-500">
                Loaded {rawItems.length} of {totalCount} items
              </p>
              <button
                type="button"
                onClick={() => void fetchNextPage()}
                disabled={isFetchingNextPage}
                className="rounded-xl border border-slate-700 bg-slate-900 px-4 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800 disabled:opacity-50"
              >
                {isFetchingNextPage ? 'Loading...' : `Load next ${DRIVE_PAGE_SIZE}`}
              </button>
            </div>
          )}
        </div>

        {/* File Details Drawer */}
        {detailItem && (
          <aside className="hidden lg:flex w-72 shrink-0 flex-col border-l border-slate-800/80 bg-[#0c111b] p-5 overflow-y-auto">
            <div className="flex items-center justify-between mb-5">
              <h3 className="text-xs font-semibold uppercase tracking-wider text-slate-400">Details</h3>
              <button
                type="button"
                onClick={() => setDetailItem(null)}
                className="rounded-lg p-1 text-slate-400 hover:bg-slate-800 hover:text-white transition"
              >
                <X className="h-4 w-4" />
              </button>
            </div>

            <div className={`h-28 rounded-2xl border flex items-center justify-center mb-4 ${getFileBadgeBg(detailItem)}`}>
              {getFileIcon(detailItem, true)}
            </div>

            <p className="text-sm font-semibold text-white break-words">{detailItem.name}</p>
            <p className="text-xs text-slate-500 mt-1">
              {detailItem.folder ? 'Folder' : detailItem.mimeType || 'application/octet-stream'}
            </p>

            <div className="mt-5 space-y-3 border-t border-slate-800/80 pt-4 text-xs">
              <DetailRow label="Size" value={formatBytes(detailItem.sizeBytes)} />
              <DetailRow label="Created" value={new Date(detailItem.createdAt).toLocaleString()} />
              <DetailRow label="Modified" value={new Date(detailItem.updatedAt).toLocaleString()} />
              <DetailRow label="Status" value={detailItem.trashed ? 'In Trash' : 'Active'} />
            </div>

            <div className="mt-6 space-y-2 border-t border-slate-800/80 pt-4">
              {!detailItem.folder && !trashed && (
                <button
                  type="button"
                  onClick={() => handleDownload(detailItem)}
                  className="w-full inline-flex items-center justify-center gap-2 rounded-xl bg-sky-500 hover:bg-sky-400 py-2 text-xs font-semibold text-slate-950 transition"
                >
                  <Download className="h-3.5 w-3.5" />
                  Download
                </button>
              )}
              {trashed ? (
                <button
                  type="button"
                  onClick={() => void handleRestore([detailItem])}
                  className="w-full inline-flex items-center justify-center gap-2 rounded-xl bg-emerald-500/15 border border-emerald-500/30 py-2 text-xs font-semibold text-emerald-200 hover:bg-emerald-500/25 transition"
                >
                  <RotateCcw className="h-3.5 w-3.5" />
                  Restore item
                </button>
              ) : (
                <>
                  <button
                    type="button"
                    onClick={() => {
                      setRenameTarget(detailItem);
                      setRenameValue(detailItem.name);
                    }}
                    className="w-full inline-flex items-center justify-center gap-2 rounded-xl border border-slate-700 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800 transition"
                  >
                    <Pencil className="h-3.5 w-3.5" />
                    Rename
                  </button>
                  <button
                    type="button"
                    onClick={() => openMoveModal([detailItem])}
                    className="w-full inline-flex items-center justify-center gap-2 rounded-xl border border-slate-700 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800 transition"
                  >
                    <FolderInput className="h-3.5 w-3.5" />
                    Move to folder
                  </button>
                </>
              )}
              <button
                type="button"
                onClick={() => setDeleteTargets([detailItem])}
                className="w-full inline-flex items-center justify-center gap-2 rounded-xl border border-rose-500/30 bg-rose-500/10 py-2 text-xs font-medium text-rose-200 hover:bg-rose-500/20 transition"
              >
                <Trash2 className="h-3.5 w-3.5" />
                {trashed ? 'Delete permanently' : 'Move to trash'}
              </button>
            </div>
          </aside>
        )}
      </div>

      {/* Mobile File Details Modal (for narrow screens / Android APK where side drawer is hidden) */}
      <div className="lg:hidden">
        <Modal
          open={detailItem !== null}
          onClose={() => setDetailItem(null)}
          title={detailItem?.name ?? 'Details'}
          subtitle={detailItem?.folder ? 'Folder' : detailItem?.mimeType || 'application/octet-stream'}
        >
          {detailItem && (
            <div className="space-y-4">
              <div className={`h-24 rounded-2xl border flex items-center justify-center ${getFileBadgeBg(detailItem)}`}>
                {getFileIcon(detailItem, true)}
              </div>
              <div className="space-y-2.5 text-xs">
                <DetailRow label="Size" value={formatBytes(detailItem.sizeBytes)} />
                <DetailRow label="Created" value={new Date(detailItem.createdAt).toLocaleString()} />
                <DetailRow label="Modified" value={new Date(detailItem.updatedAt).toLocaleString()} />
                <DetailRow label="Status" value={detailItem.trashed ? 'In Trash' : 'Active'} />
              </div>
              <div className="space-y-2 pt-2 border-t border-slate-800/80">
                {!detailItem.folder && !trashed && (
                  <button
                    type="button"
                    onClick={() => handleDownload(detailItem)}
                    className="w-full inline-flex items-center justify-center gap-2 rounded-xl bg-sky-500 hover:bg-sky-400 py-2.5 text-xs font-semibold text-slate-950"
                  >
                    <Download className="h-3.5 w-3.5" />
                    Download
                  </button>
                )}
                {trashed ? (
                  <button
                    type="button"
                    onClick={() => void handleRestore([detailItem])}
                    className="w-full inline-flex items-center justify-center gap-2 rounded-xl bg-emerald-500/15 border border-emerald-500/30 py-2.5 text-xs font-semibold text-emerald-200"
                  >
                    <RotateCcw className="h-3.5 w-3.5" />
                    Restore item
                  </button>
                ) : (
                  <div className="grid grid-cols-2 gap-2">
                    <button
                      type="button"
                      onClick={() => {
                        setRenameTarget(detailItem);
                        setRenameValue(detailItem.name);
                      }}
                      className="inline-flex items-center justify-center gap-1.5 rounded-xl border border-slate-700 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800"
                    >
                      <Pencil className="h-3.5 w-3.5" />
                      Rename
                    </button>
                    <button
                      type="button"
                      onClick={() => openMoveModal([detailItem])}
                      className="inline-flex items-center justify-center gap-1.5 rounded-xl border border-slate-700 py-2 text-xs font-medium text-slate-200 hover:bg-slate-800"
                    >
                      <FolderInput className="h-3.5 w-3.5" />
                      Move
                    </button>
                  </div>
                )}
                <button
                  type="button"
                  onClick={() => setDeleteTargets([detailItem])}
                  className="w-full inline-flex items-center justify-center gap-2 rounded-xl border border-rose-500/30 bg-rose-500/10 py-2 text-xs font-medium text-rose-200"
                >
                  <Trash2 className="h-3.5 w-3.5" />
                  {trashed ? 'Delete permanently' : 'Move to trash'}
                </button>
              </div>
            </div>
          )}
        </Modal>
      </div>

      {/* New Folder Modal */}
      <Modal
        open={duplicatePrompt !== null}
        onClose={() => resolveDuplicateChoice('cancel')}
        title="Duplicate file name"
        subtitle={duplicatePrompt?.destination}
      >
        {duplicatePrompt && (
          <div className="space-y-4">
            <p className="text-sm text-slate-200">
              <span className="font-semibold break-all">{duplicatePrompt.name}</span>
              {duplicatePrompt.inSelection
                ? ' is selected more than once for this folder.'
                : ` already exists${duplicatePrompt.count > 1 ? ` (${duplicatePrompt.count} copies)` : ''}.`}
            </p>
            <p className="text-xs text-slate-400">
              Replace uploads the new file first, then moves the existing version to Trash.
            </p>
            <div className="flex flex-col-reverse sm:flex-row sm:justify-end gap-2">
              <button
                type="button"
                onClick={() => resolveDuplicateChoice('cancel')}
                className="rounded-xl border border-slate-700 px-3.5 py-2 text-xs font-medium text-slate-300 hover:bg-slate-800"
              >
                Cancel upload
              </button>
              <button
                type="button"
                onClick={() => resolveDuplicateChoice('skip')}
                className="rounded-xl border border-slate-700 px-3.5 py-2 text-xs font-medium text-slate-300 hover:bg-slate-800"
              >
                Skip this file
              </button>
              <button
                type="button"
                onClick={() => resolveDuplicateChoice('replace')}
                className="rounded-xl bg-sky-500 hover:bg-sky-400 px-4 py-2 text-xs font-semibold text-white"
              >
                Replace
              </button>
            </div>
          </div>
        )}
      </Modal>

      {/* New Folder Modal */}
      <Modal
        open={newFolderOpen}
        onClose={() => setNewFolderOpen(false)}
        title="Create new folder"
        subtitle={`Inside ${breadcrumbs[breadcrumbs.length - 1].name}`}
      >
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submitCreateFolder();
          }}
          className="space-y-4"
        >
          <input
            type="text"
            autoFocus
            required
            value={newFolderName}
            onChange={(e) => setNewFolderName(e.target.value)}
            placeholder="e.g., Projects, Photos 2027"
            className="w-full rounded-xl border border-slate-700 bg-slate-950 px-3.5 py-2.5 text-sm text-white placeholder:text-slate-500 focus:border-sky-500 focus:ring-2 focus:ring-sky-500/20 focus:outline-none"
          />
          <div className="flex justify-end gap-2">
            <button
              type="button"
              onClick={() => setNewFolderOpen(false)}
              className="rounded-xl border border-slate-700 px-3.5 py-2 text-xs font-medium text-slate-300 hover:bg-slate-800"
            >
              Cancel
            </button>
            <button
              type="submit"
              disabled={actionBusy || !newFolderName.trim()}
              className="rounded-xl bg-sky-500 hover:bg-sky-400 disabled:opacity-50 px-4 py-2 text-xs font-semibold text-slate-950"
            >
              {actionBusy ? 'Creating...' : 'Create folder'}
            </button>
          </div>
        </form>
      </Modal>

      {/* Rename Modal */}
      <Modal
        open={renameTarget !== null}
        onClose={() => setRenameTarget(null)}
        title="Rename item"
        subtitle={renameTarget?.name}
      >
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submitRename();
          }}
          className="space-y-4"
        >
          <input
            type="text"
            autoFocus
            required
            value={renameValue}
            onChange={(e) => setRenameValue(e.target.value)}
            className="w-full rounded-xl border border-slate-700 bg-slate-950 px-3.5 py-2.5 text-sm text-white focus:border-sky-500 focus:ring-2 focus:ring-sky-500/20 focus:outline-none"
          />
          <div className="flex justify-end gap-2">
            <button
              type="button"
              onClick={() => setRenameTarget(null)}
              className="rounded-xl border border-slate-700 px-3.5 py-2 text-xs font-medium text-slate-300 hover:bg-slate-800"
            >
              Cancel
            </button>
            <button
              type="submit"
              disabled={actionBusy || !renameValue.trim()}
              className="rounded-xl bg-sky-500 hover:bg-sky-400 disabled:opacity-50 px-4 py-2 text-xs font-semibold text-slate-950"
            >
              {actionBusy ? 'Saving...' : 'Save'}
            </button>
          </div>
        </form>
      </Modal>

      {/* Move / Copy Modal */}
      <Modal
        open={moveTargets.length > 0}
        onClose={() => setMoveTargets([])}
        title={`${folderPickerMode === 'copy' ? 'Copy' : 'Move'} ${moveTargets.length} item${moveTargets.length === 1 ? '' : 's'}`}
        subtitle={`Select a destination folder to ${folderPickerMode} into`}
      >
        <div className="space-y-3">
          <div className="flex items-center gap-1 flex-wrap text-xs text-slate-400">
            {moveCrumbs.map((c, idx) => (
              <div key={c.id ?? 'root'} className="flex items-center gap-1">
                {idx > 0 && <ChevronRight className="h-3 w-3 text-slate-600" />}
                <button
                  type="button"
                  onClick={() => {
                    setMoveCrumbs(moveCrumbs.slice(0, idx + 1));
                    setMoveBrowseId(c.id);
                  }}
                  className={idx === moveCrumbs.length - 1 ? 'text-white font-semibold' : 'hover:text-white'}
                >
                  {c.name}
                </button>
              </div>
            ))}
          </div>

          <div className="max-h-52 overflow-y-auto rounded-xl border border-slate-800 bg-slate-950/70 divide-y divide-slate-800/60">
            {moveFoldersLoading ? (
              <p className="p-4 text-xs text-slate-500">Loading folders...</p>
            ) : moveFolderItems.length === 0 && !moveFoldersHasMore ? (
              <p className="p-4 text-xs text-slate-500">No subfolders here. You can move directly into this folder.</p>
            ) : (
              <>
                {availableMoveFolders.length === 0 && (
                  <p className="p-4 text-xs text-slate-500">No eligible folders on this page.</p>
                )}
                {availableMoveFolders.map((folder) => (
                  <button
                    key={folder.id}
                    type="button"
                    onClick={() => {
                      setMoveBrowseId(folder.id);
                      setMoveCrumbs((prev) => [...prev, { id: folder.id, name: folder.name }]);
                    }}
                    className="w-full flex items-center gap-2.5 px-3.5 py-2.5 text-left text-xs text-slate-200 hover:bg-slate-800/60 transition"
                  >
                    <Folder className="h-4 w-4 text-sky-400 shrink-0" />
                    <span className="truncate flex-1">{folder.name}</span>
                    <ChevronRight className="h-3.5 w-3.5 text-slate-600" />
                  </button>
                ))}
                {moveFoldersHasMore && (
                  <button
                    type="button"
                    onClick={() => void fetchNextMoveFolders()}
                    disabled={moveFoldersFetchingNextPage}
                    className="w-full px-3.5 py-2.5 text-left text-xs text-sky-300 hover:bg-slate-800/60 disabled:opacity-50"
                  >
                    {moveFoldersFetchingNextPage ? 'Loading...' : 'Load more folders'}
                  </button>
                )}
              </>
            )}
          </div>

          <div className="flex justify-end gap-2 pt-1">
            <button
              type="button"
              onClick={() => setMoveTargets([])}
              className="rounded-xl border border-slate-700 px-3.5 py-2 text-xs font-medium text-slate-300 hover:bg-slate-800"
            >
              Cancel
            </button>
            <button
              type="button"
              disabled={actionBusy}
              onClick={() => void submitMove()}
              className="rounded-xl bg-sky-500 hover:bg-sky-400 disabled:opacity-50 px-4 py-2 text-xs font-semibold text-slate-950"
            >
              {actionBusy
                ? folderPickerMode === 'copy'
                  ? 'Copying...'
                  : 'Moving...'
                : folderPickerMode === 'copy'
                  ? 'Copy here'
                  : 'Move here'}
            </button>
          </div>
        </div>
      </Modal>

      {/* Delete Confirmation Modal */}
      <Modal
        open={deleteTargets.length > 0}
        onClose={() => setDeleteTargets([])}
        title={trashed ? 'Delete permanently?' : 'Move to trash?'}
        subtitle={
          deleteTargets.length === 1
            ? deleteTargets[0].name
            : `${deleteTargets.length} selected items`
        }
      >
        <div className="space-y-4">
          <p className="text-xs text-slate-300 leading-relaxed">
            {trashed
              ? 'This action cannot be undone. The selected items and any files inside selected folders will be permanently removed from disk and your quota will be freed.'
              : 'Selected items will be moved to Trash. You can restore them later.'}
          </p>
          <div className="flex justify-end gap-2">
            <button
              type="button"
              onClick={() => setDeleteTargets([])}
              className="rounded-xl border border-slate-700 px-3.5 py-2 text-xs font-medium text-slate-300 hover:bg-slate-800"
            >
              Cancel
            </button>
            <button
              type="button"
              disabled={actionBusy}
              onClick={() => void submitDelete()}
              className="rounded-xl bg-rose-500 hover:bg-rose-400 disabled:opacity-50 px-4 py-2 text-xs font-semibold text-white"
            >
              {actionBusy ? 'Working...' : trashed ? 'Delete permanently' : 'Move to trash'}
            </button>
          </div>
        </div>
      </Modal>
    </div>
  );
}

function DetailRow({ label, value }: { label: string; value: string }) {
  return (
    <div className="flex items-start justify-between gap-3">
      <span className="text-slate-500 shrink-0">{label}</span>
      <span className="text-slate-200 text-right break-words tabular-nums">{value}</span>
    </div>
  );
}
