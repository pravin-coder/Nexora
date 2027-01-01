import { useEffect, useMemo, useState } from 'react';
import { useInfiniteQuery } from '@tanstack/react-query';
import { ChevronDown, ChevronRight, Folder, FolderOpen, HardDrive } from 'lucide-react';
import { api } from '../lib/api';

export interface FolderCrumb {
  id: string | null;
  name: string;
}

interface FolderTreeProps {
  activeFolderId: string | null;
  breadcrumbs: FolderCrumb[];
  onSelectPath: (crumbs: FolderCrumb[]) => void;
}

export function FolderTree({ activeFolderId, breadcrumbs, onSelectPath }: FolderTreeProps) {
  const [expanded, setExpanded] = useState<Set<string>>(() => new Set(['__root__']));

  // Auto-expand all ancestors whenever breadcrumb trail changes
  useEffect(() => {
    setExpanded((prev) => {
      const next = new Set(prev);
      next.add('__root__');
      for (const crumb of breadcrumbs) {
        if (crumb.id) next.add(crumb.id);
      }
      return next;
    });
  }, [breadcrumbs]);

  function toggleExpand(key: string) {
    setExpanded((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  }

  return (
    <div className="h-full overflow-y-auto py-3 px-2 select-none" role="tree" aria-label="Folder tree">
      <div
        className={`flex items-center gap-1 rounded-lg px-2 py-1.5 text-xs transition ${
          activeFolderId === null
            ? 'bg-sky-500/15 text-sky-300 font-semibold border border-sky-500/25'
            : 'text-slate-300 hover:bg-slate-800/60 border border-transparent'
        }`}
      >
        <button
          type="button"
          onClick={() => toggleExpand('__root__')}
          className="p-0.5 rounded hover:bg-slate-700/50 text-slate-400 shrink-0"
          aria-label={expanded.has('__root__') ? 'Collapse My Drive' : 'Expand My Drive'}
        >
          {expanded.has('__root__') ? (
            <ChevronDown className="h-3.5 w-3.5" />
          ) : (
            <ChevronRight className="h-3.5 w-3.5" />
          )}
        </button>
        <button
          type="button"
          onClick={() => onSelectPath([{ id: null, name: 'My Drive' }])}
          aria-current={activeFolderId === null ? 'page' : undefined}
          className="flex items-center gap-2 min-w-0 flex-1 text-left"
        >
          <HardDrive className="h-3.5 w-3.5 text-sky-400 shrink-0" />
          <span className="truncate">My Drive</span>
        </button>
      </div>

      {expanded.has('__root__') && (
        <FolderBranch
          parentId={null}
          parentPath={[{ id: null, name: 'My Drive' }]}
          depth={1}
          activeFolderId={activeFolderId}
          expanded={expanded}
          onToggleExpand={toggleExpand}
          onSelectPath={onSelectPath}
        />
      )}
    </div>
  );
}

interface FolderBranchProps {
  parentId: string | null;
  parentPath: FolderCrumb[];
  depth: number;
  activeFolderId: string | null;
  expanded: Set<string>;
  onToggleExpand: (key: string) => void;
  onSelectPath: (crumbs: FolderCrumb[]) => void;
}

function FolderBranch({
  parentId,
  parentPath,
  depth,
  activeFolderId,
  expanded,
  onToggleExpand,
  onSelectPath,
}: FolderBranchProps) {
  const {
    data: folderPages,
    isLoading,
    hasNextPage,
    isFetchingNextPage,
    fetchNextPage,
  } = useInfiniteQuery({
    queryKey: ['folder-tree', parentId],
    initialPageParam: 0,
    queryFn: ({ pageParam }) => api.listFilesPage({
      parentId,
      foldersOnly: true,
      offset: pageParam,
      limit: 100,
    }),
    getNextPageParam: (lastPage) =>
      lastPage.hasMore ? lastPage.offset + lastPage.items.length : undefined,
    staleTime: 20_000,
  });

  const folders = useMemo(
    () => folderPages?.pages.flatMap((page) => page.items.filter((item) => item.folder)) ?? [],
    [folderPages]
  );

  if (isLoading && folders.length === 0) {
    return (
      <p
        className="py-1 text-[10px] text-slate-500"
        style={{ paddingLeft: `${depth * 14 + 22}px` }}
      >
        Loading...
      </p>
    );
  }

  if (folders.length === 0) {
    return null;
  }

  return (
    <div role="group" className="space-y-0.5 mt-0.5">
      {folders.map((folder) => {
        const isExpanded = expanded.has(folder.id);
        const isActive = activeFolderId === folder.id;
        const nextPath: FolderCrumb[] = [...parentPath, { id: folder.id, name: folder.name }];

        return (
          <div key={folder.id} role="treeitem" aria-expanded={isExpanded} aria-selected={isActive}>
            <div
              className={`flex items-center gap-1 rounded-lg pr-2 py-1 text-xs transition ${
                isActive
                  ? 'bg-sky-500/15 text-sky-300 font-semibold border border-sky-500/25'
                  : 'text-slate-300 hover:bg-slate-800/60 border border-transparent'
              }`}
              style={{ paddingLeft: `${depth * 12 + 6}px` }}
            >
              <button
                type="button"
                onClick={() => onToggleExpand(folder.id)}
                className="p-0.5 rounded hover:bg-slate-700/50 text-slate-400 shrink-0"
                aria-label={isExpanded ? `Collapse ${folder.name}` : `Expand ${folder.name}`}
              >
                {isExpanded ? (
                  <ChevronDown className="h-3 w-3" />
                ) : (
                  <ChevronRight className="h-3 w-3" />
                )}
              </button>
              <button
                type="button"
                onClick={() => onSelectPath(nextPath)}
                aria-current={isActive ? 'page' : undefined}
                className="flex items-center gap-1.5 min-w-0 flex-1 text-left"
              >
                {isExpanded ? (
                  <FolderOpen className="h-3.5 w-3.5 text-sky-400 shrink-0" />
                ) : (
                  <Folder className="h-3.5 w-3.5 text-sky-400/80 shrink-0" />
                )}
                <span className="truncate">{folder.name}</span>
              </button>
            </div>

            {isExpanded && (
              <FolderBranch
                parentId={folder.id}
                parentPath={nextPath}
                depth={depth + 1}
                activeFolderId={activeFolderId}
                expanded={expanded}
                onToggleExpand={onToggleExpand}
                onSelectPath={onSelectPath}
              />
            )}
          </div>
        );
      })}
      {hasNextPage && (
        <button
          type="button"
          onClick={() => void fetchNextPage()}
          disabled={isFetchingNextPage}
          className="py-1 text-left text-[10px] text-sky-400 hover:text-sky-300 disabled:opacity-50"
          style={{ paddingLeft: `${depth * 14 + 22}px` }}
        >
          {isFetchingNextPage ? 'Loading...' : 'Load more folders'}
        </button>
      )}
    </div>
  );
}
