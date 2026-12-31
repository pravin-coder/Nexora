export interface UserProfile {
  id: string;
  email: string;
  displayName: string;
  role: 'ROLE_USER' | 'ROLE_ADMIN';
  quotaBytes: number;
  usedBytes: number;
  enabled: boolean;
  createdAt: string;
}

export interface AuthResponse {
  accessToken: string;
  refreshToken: string;
  expiresIn: number;
  user: UserProfile;
}

export interface FileItem {
  id: string;
  parentId: string | null;
  name: string;
  folder: boolean;
  mimeType: string | null;
  sizeBytes: number;
  trashed: boolean;
  thumbnailStatus: 'NONE' | 'PENDING' | 'READY' | 'FAILED';
  takenAt: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface AdminOverview {
  users: { total: number; totalUsedBytes: number; totalFiles: number };
  uploads: { active: number; maxConcurrent: number; waiting: number; rejected: number; activeChunkSessions: number };
  thumbnails: {
    activeWorkers: number;
    maxWorkers: number;
    queueSize: number;
    queueCapacity: number;
    completed: number;
    failed: number;
    rejected: number;
  };
  disk: { totalBytes: number; freeBytes: number; usedBytes: number };
  jvm: { usedMemoryBytes: number; maxMemoryBytes: number; availableProcessors: number; uptimeSeconds: number };
  db: { status: string; engine: string };
}

export interface AuditLog {
  id: number;
  actorUserId: string | null;
  actorEmail: string | null;
  action: string;
  targetType: string | null;
  targetId: string | null;
  details: string | null;
  ipAddress: string | null;
  createdAt: string;
}

const TOKEN_KEY = 'nexora_access_token';
const REFRESH_KEY = 'nexora_refresh_token';
const UPLOAD_SESSIONS_KEY = 'nexora_upload_sessions';
const CHUNK_THRESHOLD_BYTES = 10 * 1024 * 1024; // 10 MiB
const CHUNK_SIZE_BYTES = 5 * 1024 * 1024; // 5 MiB
const CHUNK_MAX_RETRIES = 3;

interface UploadSessionInfo {
  id: string;
  totalSize: number;
  totalChunks: number;
  uploadedChunks: string;
  status: string;
  expiresAt: string;
}

function getSavedUploadSessions(): Record<string, string> {
  try {
    const raw = localStorage.getItem(UPLOAD_SESSIONS_KEY);
    return raw ? (JSON.parse(raw) as Record<string, string>) : {};
  } catch {
    return {};
  }
}

function saveUploadSessionId(fingerprint: string, sessionId: string): void {
  const map = getSavedUploadSessions();
  map[fingerprint] = sessionId;
  localStorage.setItem(UPLOAD_SESSIONS_KEY, JSON.stringify(map));
}

function removeUploadSessionId(fingerprint: string): void {
  const map = getSavedUploadSessions();
  if (fingerprint in map) {
    delete map[fingerprint];
    localStorage.setItem(UPLOAD_SESSIONS_KEY, JSON.stringify(map));
  }
}

function parseChunkIndexes(raw: string | null | undefined): Set<number> {
  const set = new Set<number>();
  if (!raw) return set;
  for (const part of raw.split(',')) {
    const n = Number(part.trim());
    if (Number.isInteger(n) && n >= 0) set.add(n);
  }
  return set;
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

export const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL as string | undefined)?.replace(/\/$/, '') ?? '';

/**
 * Native shells (Tauri / Capacitor) cannot rely on cross-origin HttpOnly cookies and use Bearer tokens.
 * Standard web browsers rely solely on HttpOnly/SameSite cookies so tokens are never exposed to JS/localStorage.
 */
export function isNativeShell(): boolean {
  if (typeof window === 'undefined') return false;
  const win = window as unknown as Record<string, unknown>;
  const protocol = window.location?.protocol ?? '';
  const hostname = window.location?.hostname ?? '';
  return (
    Boolean(win.__TAURI_INTERNALS__) ||
    Boolean(win.__TAURI__) ||
    Boolean(win.Capacitor) ||
    protocol === 'capacitor:' ||
    protocol === 'tauri:' ||
    hostname === 'tauri.localhost'
  );
}

let inMemoryAccessToken: string | null = null;

export function getAccessToken(): string | null {
  if (!isNativeShell()) return null;
  return inMemoryAccessToken ?? localStorage.getItem(TOKEN_KEY);
}

export function setTokens(accessToken: string, refreshToken: string): void {
  if (!isNativeShell()) {
    // Web sessions authenticate via HttpOnly/SameSite cookies set by the server.
    inMemoryAccessToken = null;
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(REFRESH_KEY);
    return;
  }
  inMemoryAccessToken = accessToken;
  localStorage.setItem(TOKEN_KEY, accessToken);
  localStorage.setItem(REFRESH_KEY, refreshToken);
}

export function clearTokens(): void {
  inMemoryAccessToken = null;
  localStorage.removeItem(TOKEN_KEY);
  localStorage.removeItem(REFRESH_KEY);
}

export function apiUrl(path: string): string {
  return `${API_BASE_URL}${path}`;
}

async function request<T>(path: string, init: RequestInit = {}, retry = true): Promise<T> {
  const token = getAccessToken();
  const headers = new Headers(init.headers);
  if (token && !headers.has('Authorization')) {
    headers.set('Authorization', `Bearer ${token}`);
  }
  if (!(init.body instanceof FormData) && !(init.body instanceof Blob) && init.body && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }

  const res = await fetch(apiUrl(path), {
    ...init,
    headers,
    credentials: 'include',
  });

  if (res.status === 401 && retry && !path.startsWith('/api/v1/auth/')) {
    const refreshed = await tryRefresh();
    if (refreshed) {
      return request<T>(path, init, false);
    }
  }

  if (!res.ok) {
    let message = `Request failed (${res.status})`;
    try {
      const data = await res.json();
      if (data?.message) message = data.message;
    } catch {
      // ignore non-JSON body
    }
    const retryAfter = res.headers.get('Retry-After');
    if (retryAfter && (res.status === 429 || res.status === 503)) {
      message = `${message} (retry in ${retryAfter}s)`;
    }
    throw new Error(message);
  }

  if (res.status === 204) {
    return undefined as T;
  }
  return res.json() as Promise<T>;
}

async function tryRefresh(): Promise<boolean> {
  const refreshToken = isNativeShell() ? localStorage.getItem(REFRESH_KEY) : null;
  try {
    const res = await fetch(apiUrl('/api/v1/auth/refresh'), {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      credentials: 'include',
      body: JSON.stringify(refreshToken ? { refreshToken } : {}),
    });
    if (!res.ok) {
      clearTokens();
      return false;
    }
    const data = (await res.json()) as AuthResponse;
    setTokens(data.accessToken, data.refreshToken);
    return true;
  } catch {
    return false;
  }
}

export const api = {
  async register(email: string, password: string, displayName: string): Promise<AuthResponse> {
    const res = await request<AuthResponse>('/api/v1/auth/register', {
      method: 'POST',
      body: JSON.stringify({ email, password, displayName }),
    });
    setTokens(res.accessToken, res.refreshToken);
    return res;
  },

  async login(email: string, password: string): Promise<AuthResponse> {
    const res = await request<AuthResponse>('/api/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ email, password }),
    });
    setTokens(res.accessToken, res.refreshToken);
    return res;
  },

  async logout(): Promise<void> {
    const refreshToken = isNativeShell() ? localStorage.getItem(REFRESH_KEY) : null;
    try {
      await request<void>('/api/v1/auth/logout', {
        method: 'POST',
        body: JSON.stringify(refreshToken ? { refreshToken } : {}),
      }, false);
    } finally {
      clearTokens();
    }
  },

  me(): Promise<UserProfile> {
    return request<UserProfile>('/api/v1/auth/me');
  },

  listFiles(parentId: string | null, trashed = false, q = ''): Promise<FileItem[]> {
    const params = new URLSearchParams();
    if (parentId) params.set('parentId', parentId);
    if (trashed) params.set('trashed', 'true');
    if (q.trim()) params.set('q', q.trim());
    const qs = params.toString();
    return request<FileItem[]>(`/api/v1/files${qs ? `?${qs}` : ''}`);
  },

  createFolder(name: string, parentId: string | null): Promise<FileItem> {
    return request<FileItem>('/api/v1/files/folders', {
      method: 'POST',
      body: JSON.stringify({ name, parentId }),
    });
  },

  async uploadFile(
    file: File,
    parentId: string | null,
    onProgress?: (percent: number, status?: string) => void
  ): Promise<FileItem> {
    if (file.size <= CHUNK_THRESHOLD_BYTES) {
      const form = new FormData();
      form.append('file', file);
      if (parentId) form.append('parentId', parentId);
      onProgress?.(50, 'Uploading...');
      const item = await request<FileItem>('/api/v1/files/upload', {
        method: 'POST',
        body: form,
      });
      onProgress?.(100, 'Done');
      return item;
    }

    // Resumable chunked upload with session reuse and exponential backoff retries
    const totalChunks = Math.ceil(file.size / CHUNK_SIZE_BYTES);
    const fingerprint = `${parentId ?? 'root'}:${file.name}:${file.size}:${file.lastModified}`;
    let sessionId: string | null = null;
    let completedChunks = new Set<number>();

    const savedId = getSavedUploadSessions()[fingerprint];
    if (savedId) {
      try {
        const existing = await request<UploadSessionInfo>(`/api/v1/uploads/${savedId}`);
        const notExpired = Date.parse(existing.expiresAt) > Date.now();
        if (
          existing.status === 'ACTIVE' &&
          notExpired &&
          existing.totalSize === file.size &&
          existing.totalChunks === totalChunks
        ) {
          sessionId = existing.id;
          completedChunks = parseChunkIndexes(existing.uploadedChunks);
          if (completedChunks.size > 0) {
            onProgress?.(
              Math.round((completedChunks.size / totalChunks) * 100),
              `Resuming (${completedChunks.size}/${totalChunks} chunks already uploaded)...`
            );
          }
        } else {
          removeUploadSessionId(fingerprint);
        }
      } catch {
        removeUploadSessionId(fingerprint);
      }
    }

    if (!sessionId) {
      const session = await request<UploadSessionInfo>('/api/v1/uploads/init', {
        method: 'POST',
        body: JSON.stringify({
          fileName: file.name,
          mimeType: file.type || 'application/octet-stream',
          totalSize: file.size,
          totalChunks,
          parentId,
        }),
      });
      sessionId = session.id;
      saveUploadSessionId(fingerprint, sessionId);
    }

    for (let i = 0; i < totalChunks; i++) {
      if (completedChunks.has(i)) {
        continue;
      }
      const start = i * CHUNK_SIZE_BYTES;
      const end = Math.min(file.size, start + CHUNK_SIZE_BYTES);
      const chunk = file.slice(start, end);

      let lastError: unknown;
      let uploaded = false;
      for (let attempt = 0; attempt <= CHUNK_MAX_RETRIES; attempt++) {
        try {
          await request(`/api/v1/uploads/${sessionId}/chunks/${i}`, {
            method: 'PUT',
            headers: { 'Content-Type': 'application/octet-stream' },
            body: chunk,
          });
          uploaded = true;
          break;
        } catch (err) {
          lastError = err;
          if (attempt < CHUNK_MAX_RETRIES) {
            const backoffMs = 500 * Math.pow(2, attempt);
            onProgress?.(
              Math.round((completedChunks.size / totalChunks) * 100),
              `Retrying chunk ${i + 1}/${totalChunks} in ${backoffMs}ms...`
            );
            await sleep(backoffMs);
          }
        }
      }

      if (!uploaded) {
        throw lastError instanceof Error
          ? lastError
          : new Error(`Failed to upload chunk ${i + 1} of ${totalChunks}`);
      }

      completedChunks.add(i);
      onProgress?.(
        Math.round((completedChunks.size / totalChunks) * 100),
        `Uploading (${completedChunks.size}/${totalChunks} chunks)...`
      );
    }

    onProgress?.(100, 'Assembling file...');
    try {
      const item = await request<FileItem>(`/api/v1/uploads/${sessionId}/complete`, {
        method: 'POST',
      });
      removeUploadSessionId(fingerprint);
      return item;
    } catch (err) {
      removeUploadSessionId(fingerprint);
      throw err;
    }
  },

  renameItem(id: string, name: string): Promise<FileItem> {
    return request<FileItem>(`/api/v1/files/${id}`, {
      method: 'PATCH',
      body: JSON.stringify({ name }),
    });
  },

  deleteItem(id: string, permanent = false): Promise<void> {
    return request<void>(`/api/v1/files/${id}?permanent=${permanent}`, {
      method: 'DELETE',
    });
  },

  restoreItem(id: string): Promise<FileItem> {
    return request<FileItem>(`/api/v1/files/${id}/restore`, {
      method: 'POST',
    });
  },

  listPhotos(page = 0, size = 60): Promise<FileItem[]> {
    return request<FileItem[]>(`/api/v1/photos?page=${page}&size=${size}`);
  },

  /** Cookie-auth URL (same-origin web). In Bearer mode, prefer `resolveMediaUrl` / `triggerDownload`. */
  fileDownloadUrl(id: string, inline = false): string {
    return apiUrl(`/api/v1/files/${id}/download?inline=${inline}`);
  },

  /** Cookie-auth thumbnail URL (same-origin web). In Bearer mode, prefer `resolveMediaUrl`. */
  thumbnailUrl(id: string): string {
    return apiUrl(`/api/v1/files/${id}/thumbnail`);
  },

  hasBearerToken(): boolean {
    return getAccessToken() !== null;
  },

  async createSignedMediaUrl(
    id: string,
    purpose: 'view' | 'thumb' | 'download'
  ): Promise<{ url: string; token: string; purpose: string; expiresIn: number }> {
    const res = await request<{ url: string; token: string; purpose: string; expiresIn: number }>(
      `/api/v1/files/${id}/signed-url?purpose=${purpose}`,
      { method: 'POST' }
    );
    return { ...res, url: apiUrl(res.url) };
  },

  async resolveMediaUrl(id: string, purpose: 'view' | 'thumb' | 'download'): Promise<string> {
    if (getAccessToken()) {
      const signed = await this.createSignedMediaUrl(id, purpose);
      return signed.url;
    }
    if (purpose === 'thumb') return this.thumbnailUrl(id);
    return this.fileDownloadUrl(id, purpose === 'view');
  },

  async triggerDownload(id: string, fileName: string): Promise<void> {
    const url = await this.resolveMediaUrl(id, 'download');
    const a = document.createElement('a');
    a.href = url;
    a.download = fileName;
    a.rel = 'noopener noreferrer';
    document.body.appendChild(a);
    a.click();
    a.remove();
  },

  adminOverview(): Promise<AdminOverview> {
    return request<AdminOverview>('/api/v1/admin/overview');
  },

  adminUsers(): Promise<UserProfile[]> {
    return request<UserProfile[]>('/api/v1/admin/users');
  },

  adminUpdateUser(id: string, payload: { quotaBytes?: number; enabled?: boolean }): Promise<UserProfile> {
    return request<UserProfile>(`/api/v1/admin/users/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(payload),
    });
  },

  adminAuditLogs(limit = 100): Promise<AuditLog[]> {
    return request<AuditLog[]>(`/api/v1/admin/audit-logs?limit=${limit}`);
  },
};

export function formatBytes(bytes: number): string {
  if (bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  const exp = Math.min(units.length - 1, Math.floor(Math.log(bytes) / Math.log(1024)));
  return `${(bytes / Math.pow(1024, exp)).toFixed(exp === 0 ? 0 : 1)} ${units[exp]}`;
}
