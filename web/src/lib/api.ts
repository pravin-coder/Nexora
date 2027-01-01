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

export interface FilePage {
  items: FileItem[];
  totalCount: number;
  offset: number;
  limit: number;
  hasMore: boolean;
}

export interface UserSettings {
  theme: 'dark' | 'light';
  uploadConcurrency: number;
  notificationsEnabled: boolean;
  storage: {
    usedBytes: number;
    quotaBytes: number;
    filesCount: number;
    imagesBytes: number;
    videosBytes: number;
    audioBytes: number;
    otherBytes: number;
  };
}

export interface SsoStatus {
  enabled: boolean;
  configured: boolean;
  providerName: string;
  allowAutoProvision: boolean;
  allowAccountLinkingByEmail: boolean;
}

export interface ExternalDisk {
  name: string;
  label: string;
  uuid: string;
  filesystem: string;
  mountPath: string;
  size: string;
  totalBytes: number;
  freeBytes: number;
  transport: string;
  removable: boolean;
}

export interface ExternalBackupStatus {
  state: 'Connected' | 'Disconnected' | 'Syncing' | 'Error' | 'Disabled' | string;
  message: string;
  targetMount: string;
  lastSyncBytes: number;
  lastSyncAt: string | null;
  updatedAt: string | null;
  config: {
    enabled: boolean;
    targetMount: string;
    schedule: 'manual' | 'hourly' | 'daily' | string;
    updatedAt: string | null;
  };
}

export interface AdminOverview {
  users: { total: number; totalUsedBytes: number; totalFiles: number };
  categories?: {
    imagesBytes: number;
    videosBytes: number;
    audioBytes: number;
    otherBytes: number;
  };
  sso?: SsoStatus;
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
  disk: {
    totalBytes: number;
    freeBytes: number;
    usedBytes: number;
    reserveBytes?: number;
    hardReserveEnabled?: boolean;
    lowSpaceWarning?: boolean;
  };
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
  parentId?: string | null;
  fileName?: string;
  mimeType?: string | null;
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
  try {
    const map = getSavedUploadSessions();
    map[fingerprint] = sessionId;
    localStorage.setItem(UPLOAD_SESSIONS_KEY, JSON.stringify(map));
  } catch {
    // Ignore storage quota or restricted WebView errors; upload still proceeds without resume cache.
  }
}

function removeUploadSessionId(fingerprint: string): void {
  try {
    const map = getSavedUploadSessions();
    if (fingerprint in map) {
      delete map[fingerprint];
      localStorage.setItem(UPLOAD_SESSIONS_KEY, JSON.stringify(map));
    }
  } catch {
    // Ignore storage errors in restricted WebViews.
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

const FULL_HASH_SLICE_BYTES = 4 * 1024 * 1024; // 4 MiB sequential slices
const WEB_CRYPTO_DIRECT_LIMIT = 64 * 1024 * 1024; // 64 MiB single-shot WebCrypto limit

const SHA256_K = new Uint32Array([
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
  0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
  0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
  0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
  0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
  0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
]);

/**
 * Pure incremental SHA-256 hasher so even 500 MiB files can be hashed completely
 * in 4 MiB slices without loading the full file into memory.
 */
class IncrementalSha256 {
  private h = new Uint32Array([
    0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
    0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
  ]);
  private buffer = new Uint8Array(64);
  private bufferLen = 0;
  private totalBytes = 0;
  private w = new Uint32Array(64);

  update(chunk: Uint8Array): void {
    this.totalBytes += chunk.length;
    let offset = 0;
    if (this.bufferLen > 0) {
      const need = 64 - this.bufferLen;
      const take = Math.min(need, chunk.length);
      this.buffer.set(chunk.subarray(0, take), this.bufferLen);
      this.bufferLen += take;
      offset += take;
      if (this.bufferLen === 64) {
        this.processBlock(this.buffer, 0);
        this.bufferLen = 0;
      }
    }
    while (offset + 64 <= chunk.length) {
      this.processBlock(chunk, offset);
      offset += 64;
    }
    if (offset < chunk.length) {
      this.buffer.set(chunk.subarray(offset), 0);
      this.bufferLen = chunk.length - offset;
    }
  }

  digestHex(): string {
    const bitLen = BigInt(this.totalBytes) * 8n;
    const pad = new Uint8Array(this.bufferLen < 56 ? 64 - this.bufferLen : 128 - this.bufferLen);
    pad[0] = 0x80;
    const view = new DataView(pad.buffer);
    view.setUint32(pad.length - 8, Number((bitLen >> 32n) & 0xffffffffn), false);
    view.setUint32(pad.length - 4, Number(bitLen & 0xffffffffn), false);
    this.update(pad);

    let hex = '';
    for (let i = 0; i < 8; i++) {
      hex += this.h[i].toString(16).padStart(8, '0');
    }
    return hex;
  }

  private processBlock(data: Uint8Array, offset: number): void {
    const w = this.w;
    for (let i = 0; i < 16; i++) {
      const j = offset + i * 4;
      w[i] = ((data[j] << 24) | (data[j + 1] << 16) | (data[j + 2] << 8) | data[j + 3]) >>> 0;
    }
    for (let i = 16; i < 64; i++) {
      const s0 = (((w[i - 15] >>> 7) | (w[i - 15] << 25)) ^ ((w[i - 15] >>> 18) | (w[i - 15] << 14)) ^ (w[i - 15] >>> 3)) >>> 0;
      const s1 = (((w[i - 2] >>> 17) | (w[i - 2] << 15)) ^ ((w[i - 2] >>> 19) | (w[i - 2] << 13)) ^ (w[i - 2] >>> 10)) >>> 0;
      w[i] = (w[i - 16] + s0 + w[i - 7] + s1) >>> 0;
    }

    let [a, b, c, d, e, f, g, hh] = this.h;
    for (let i = 0; i < 64; i++) {
      const S1 = (((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7))) >>> 0;
      const ch = ((e & f) ^ (~e & g)) >>> 0;
      const temp1 = (hh + S1 + ch + SHA256_K[i] + w[i]) >>> 0;
      const S0 = (((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10))) >>> 0;
      const maj = ((a & b) ^ (a & c) ^ (b & c)) >>> 0;
      const temp2 = (S0 + maj) >>> 0;
      hh = g; g = f; f = e; e = (d + temp1) >>> 0;
      d = c; c = b; b = a; a = (temp1 + temp2) >>> 0;
    }
    this.h[0] = (this.h[0] + a) >>> 0;
    this.h[1] = (this.h[1] + b) >>> 0;
    this.h[2] = (this.h[2] + c) >>> 0;
    this.h[3] = (this.h[3] + d) >>> 0;
    this.h[4] = (this.h[4] + e) >>> 0;
    this.h[5] = (this.h[5] + f) >>> 0;
    this.h[6] = (this.h[6] + g) >>> 0;
    this.h[7] = (this.h[7] + hh) >>> 0;
  }
}

export async function computeFileContentFingerprint(file: Blob): Promise<string> {
  if (file.size <= WEB_CRYPTO_DIRECT_LIMIT && typeof globalThis.crypto?.subtle?.digest === 'function') {
    const buf = await file.arrayBuffer();
    const digest = await globalThis.crypto.subtle.digest('SHA-256', buf);
    const bytes = new Uint8Array(digest);
    let hex = '';
    for (let i = 0; i < bytes.length; i++) {
      hex += bytes[i].toString(16).padStart(2, '0');
    }
    return hex;
  }

  // Stream the ENTIRE file sequentially in 4 MiB slices so distinct large files can never collide.
  const hasher = new IncrementalSha256();
  for (let offset = 0; offset < file.size; offset += FULL_HASH_SLICE_BYTES) {
    const end = Math.min(file.size, offset + FULL_HASH_SLICE_BYTES);
    const slice = new Uint8Array(await file.slice(offset, end).arrayBuffer());
    hasher.update(slice);
  }
  return hasher.digestHex();
}

export function buildUploadFingerprint(
  parentId: string | null,
  file: Pick<File, 'name' | 'size' | 'type' | 'lastModified'>,
  fullSha256: string
): string {
  return `v3:${parentId ?? 'root'}:${file.name}:${file.size}:${file.type || 'application/octet-stream'}:${file.lastModified}:${fullSha256}`;
}

export function matchesUploadSession(
  existing: Pick<UploadSessionInfo, 'parentId' | 'fileName' | 'mimeType' | 'totalSize' | 'totalChunks' | 'expiresAt'>,
  parentId: string | null,
  file: Pick<File, 'name' | 'size' | 'type'>,
  totalChunks: number
): boolean {
  const notExpired = Date.parse(existing.expiresAt) > Date.now();
  if (!notExpired) return false;
  if ((existing.parentId ?? null) !== (parentId ?? null)) return false;
  if (existing.totalSize !== file.size) return false;
  if (existing.totalChunks !== totalChunks) return false;
  if (existing.fileName !== undefined && existing.fileName !== file.name) return false;
  if (existing.mimeType && file.type && existing.mimeType !== file.type) return false;
  return true;
}

export class HttpError extends Error {
  readonly status: number;
  readonly retryAfterSeconds?: number;
  constructor(status: number, message: string, retryAfterSeconds?: number) {
    super(message);
    this.name = 'HttpError';
    this.status = status;
    this.retryAfterSeconds = retryAfterSeconds;
  }
}

function isTerminalSessionStatus(status: number): boolean {
  return status === 404 || status === 410;
}

function isRetryableUploadError(err: unknown): boolean {
  if (err instanceof DOMException && err.name === 'AbortError') return false;
  if (err instanceof HttpError) {
    return err.status === 429 || err.status === 502 || err.status === 503 || err.status === 504 || err.status === 500;
  }
  return true; // Network errors / timeouts
}

function getRetryDelayMs(err: unknown, attempt: number): number {
  if (err instanceof HttpError && err.retryAfterSeconds && err.retryAfterSeconds > 0) {
    return Math.min(30_000, err.retryAfterSeconds * 1000);
  }
  const base = 600 * Math.pow(2, attempt);
  const jitter = Math.floor(Math.random() * 250);
  return Math.min(15_000, base + jitter);
}

function sleepAbortable(ms: number, signal?: AbortSignal): Promise<void> {
  if (signal?.aborted) {
    return Promise.reject(new DOMException('Upload cancelled', 'AbortError'));
  }
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      signal?.removeEventListener('abort', onAbort);
      resolve();
    }, ms);
    const onAbort = () => {
      clearTimeout(timer);
      reject(new DOMException('Upload cancelled', 'AbortError'));
    };
    signal?.addEventListener('abort', onAbort, { once: true });
  });
}

function uploadMultipartWithProgress(
  form: FormData,
  onProgress?: (percent: number) => void,
  signal?: AbortSignal,
  retryAuth = true
): Promise<FileItem> {
  return new Promise<FileItem>((resolve, reject) => {
    if (signal?.aborted) {
      reject(new DOMException('Upload cancelled', 'AbortError'));
      return;
    }
    const xhr = new XMLHttpRequest();
    xhr.open('POST', apiUrl('/api/v1/files/upload'), true);
    xhr.withCredentials = true;
    xhr.timeout = 300_000;

    const token = getAccessToken();
    if (token) {
      xhr.setRequestHeader('Authorization', `Bearer ${token}`);
    }

    const onAbort = () => {
      xhr.abort();
    };
    signal?.addEventListener('abort', onAbort, { once: true });

    xhr.upload.onprogress = (ev) => {
      if (ev.lengthComputable && ev.total > 0) {
        onProgress?.(Math.min(99, Math.round((ev.loaded / ev.total) * 100)));
      }
    };

    xhr.onload = () => {
      signal?.removeEventListener('abort', onAbort);
      if (xhr.status === 401 && retryAuth) {
        void tryRefresh().then((refreshed) => {
          if (refreshed) {
            uploadMultipartWithProgress(form, onProgress, signal, false).then(resolve, reject);
          } else {
            reject(new HttpError(401, 'Session expired. Please sign in again.'));
          }
        });
        return;
      }

      if (xhr.status >= 200 && xhr.status < 300) {
        try {
          resolve(JSON.parse(xhr.responseText) as FileItem);
        } catch {
          reject(new Error('Invalid server response'));
        }
        return;
      }

      let message = `Upload failed (${xhr.status})`;
      try {
        const data = JSON.parse(xhr.responseText);
        if (data?.message) message = data.message;
      } catch {
        // ignore non-JSON body
      }
      const retryAfterRaw = xhr.getResponseHeader('Retry-After');
      const retryAfterNum = retryAfterRaw ? Number(retryAfterRaw) : undefined;
      const retryAfterSeconds = retryAfterNum && Number.isFinite(retryAfterNum) && retryAfterNum > 0
        ? retryAfterNum
        : undefined;
      if (retryAfterSeconds && (xhr.status === 429 || xhr.status === 503)) {
        message = `${message} (retry in ${retryAfterSeconds}s)`;
      }
      reject(new HttpError(xhr.status, message, retryAfterSeconds));
    };

    xhr.onerror = () => {
      signal?.removeEventListener('abort', onAbort);
      reject(new Error('Network error during upload'));
    };

    xhr.ontimeout = () => {
      signal?.removeEventListener('abort', onAbort);
      reject(new Error('Upload timed out'));
    };

    xhr.onabort = () => {
      signal?.removeEventListener('abort', onAbort);
      reject(new DOMException('Upload cancelled', 'AbortError'));
    };

    xhr.send(form);
  });
}

export function resolveAndValidateApiBaseUrl(raw: string | undefined, isProd: boolean): string {
  const normalized = raw?.trim().replace(/\/$/, '') ?? '';
  if (!normalized) {
    return '';
  }
  if (isProd) {
    let parsed: URL;
    try {
      parsed = new URL(normalized);
    } catch {
      throw new Error(`Invalid production API base URL: ${normalized}`);
    }
    if (parsed.protocol !== 'https:') {
      throw new Error(`Production API base URL must use https:// (got ${parsed.protocol})`);
    }
    if (parsed.hostname === 'localhost' || parsed.hostname === '127.0.0.1' || parsed.hostname === '::1') {
      throw new Error(`Production API base URL must not point to localhost (${parsed.hostname})`);
    }
  }
  return normalized;
}

export const API_BASE_URL = resolveAndValidateApiBaseUrl(
  import.meta.env.VITE_API_BASE_URL as string | undefined,
  Boolean(import.meta.env.PROD)
);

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
let authEpoch = 0;
let inFlightRefresh: Promise<boolean> | null = null;

export function getAccessToken(): string | null {
  if (!isNativeShell()) return null;
  return inMemoryAccessToken ?? localStorage.getItem(TOKEN_KEY);
}

export function setTokens(accessToken: string, refreshToken: string): void {
  authEpoch += 1;
  inFlightRefresh = null;
  if (!isNativeShell()) {
    // Web sessions authenticate via HttpOnly/SameSite cookies set by the server.
    inMemoryAccessToken = null;
    try {
      localStorage.removeItem(TOKEN_KEY);
      localStorage.removeItem(REFRESH_KEY);
    } catch {
      // ignore storage restrictions
    }
    return;
  }
  inMemoryAccessToken = accessToken;
  try {
    localStorage.setItem(TOKEN_KEY, accessToken);
    localStorage.setItem(REFRESH_KEY, refreshToken);
  } catch {
    // Keep in-memory access token working even if persistent storage is unavailable.
  }
}

export function clearTokens(): void {
  authEpoch += 1;
  inFlightRefresh = null;
  inMemoryAccessToken = null;
  try {
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(REFRESH_KEY);
  } catch {
    // ignore storage restrictions
  }
}

export function apiUrl(path: string): string {
  return `${API_BASE_URL}${path}`;
}

const DEFAULT_REQUEST_TIMEOUT_MS = 30_000;

async function request<T>(path: string, init: RequestInit = {}, retry = true): Promise<T> {
  const token = getAccessToken();
  const headers = new Headers(init.headers);
  if (token && !headers.has('Authorization')) {
    headers.set('Authorization', `Bearer ${token}`);
  }
  if (!(init.body instanceof FormData) && !(init.body instanceof Blob) && init.body && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }

  // Combine caller's AbortSignal with a safety timeout so hung mobile/desktop connections fail cleanly.
  const timeoutController = new AbortController();
  const isChunkOrComplete = path.includes('/uploads/');
  const timeoutMs = isChunkOrComplete ? 180_000 : DEFAULT_REQUEST_TIMEOUT_MS;
  const timer = setTimeout(() => timeoutController.abort(), timeoutMs);
  const callerSignal = init.signal;
  const onCallerAbort = () => timeoutController.abort();
  callerSignal?.addEventListener('abort', onCallerAbort, { once: true });

  let res: Response;
  try {
    res = await fetch(apiUrl(path), {
      ...init,
      headers,
      credentials: 'include',
      signal: timeoutController.signal,
    });
  } catch (err) {
    if (callerSignal?.aborted) {
      throw new DOMException('Request cancelled', 'AbortError');
    }
    if (err instanceof DOMException && err.name === 'AbortError') {
      throw new Error('Request timed out. Please check your connection and retry.');
    }
    throw err;
  } finally {
    clearTimeout(timer);
    callerSignal?.removeEventListener('abort', onCallerAbort);
  }

  const pathname = path.split('?')[0];
  const isAuthEndpointWithoutRefresh =
    pathname === '/api/v1/auth/login' ||
    pathname === '/api/v1/auth/register' ||
    pathname === '/api/v1/auth/refresh';

  if (res.status === 401 && retry && !isAuthEndpointWithoutRefresh) {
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
    throw new HttpError(res.status, message);
  }

  if (res.status === 204) {
    return undefined as T;
  }
  return res.json() as Promise<T>;
}

async function tryRefresh(): Promise<boolean> {
  if (inFlightRefresh) {
    return inFlightRefresh;
  }

  const refreshEpoch = authEpoch;
  const native = isNativeShell();
  const usedRefreshToken = native ? localStorage.getItem(REFRESH_KEY) : null;

  let currentPromise: Promise<boolean> | null = null;
  currentPromise = (async () => {
    try {
      const res = await fetch(apiUrl('/api/v1/auth/refresh'), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        credentials: 'include',
        body: JSON.stringify(usedRefreshToken ? { refreshToken: usedRefreshToken } : {}),
      });
      // Discard result if logout or a newer login superseded this refresh.
      if (authEpoch !== refreshEpoch) {
        return false;
      }
      if (!res.ok) {
        const currentRefreshToken = native ? localStorage.getItem(REFRESH_KEY) : null;
        if (!native || currentRefreshToken === usedRefreshToken) {
          clearTokens();
        }
        return false;
      }
      const data = (await res.json()) as AuthResponse;
      if (authEpoch !== refreshEpoch) {
        return false;
      }
      setTokens(data.accessToken, data.refreshToken);
      return true;
    } catch {
      return false;
    } finally {
      if (currentPromise && inFlightRefresh === currentPromise) {
        inFlightRefresh = null;
      }
    }
  })();

  inFlightRefresh = currentPromise;
  return currentPromise;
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
    // Invalidate any in-flight refresh immediately before sending logout.
    clearTokens();
    try {
      await request<void>('/api/v1/auth/logout', {
        method: 'POST',
        body: JSON.stringify(refreshToken ? { refreshToken } : {}),
      }, false);
    } finally {
      clearTokens();
    }
  },

  async logoutAll(): Promise<void> {
    try {
      await request<void>('/api/v1/auth/logout-all', { method: 'POST' }, false);
    } finally {
      clearTokens();
    }
  },

  async changePassword(currentPassword: string, newPassword: string): Promise<AuthResponse> {
    const res = await request<AuthResponse>('/api/v1/auth/change-password', {
      method: 'POST',
      body: JSON.stringify({ currentPassword, newPassword }),
    });
    setTokens(res.accessToken, res.refreshToken);
    return res;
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

  listFilesPage(options: {
    parentId?: string | null;
    trashed?: boolean;
    q?: string;
    foldersOnly?: boolean;
    sortBy?: 'name' | 'size' | 'updated';
    sortDir?: 'asc' | 'desc';
    offset?: number;
    limit?: number;
  }): Promise<FilePage> {
    const params = new URLSearchParams();
    if (options.parentId) params.set('parentId', options.parentId);
    if (options.trashed) params.set('trashed', 'true');
    if (options.q?.trim()) params.set('q', options.q.trim());
    if (options.foldersOnly) params.set('foldersOnly', 'true');
    if (options.sortBy) params.set('sortBy', options.sortBy);
    if (options.sortDir) params.set('sortDir', options.sortDir);
    params.set('offset', String(options.offset ?? 0));
    params.set('limit', String(options.limit ?? 100));
    return request<FilePage>(`/api/v1/files/page?${params.toString()}`);
  },

  lookupFiles(parentId: string | null, names: string[]): Promise<FileItem[]> {
    return request<FileItem[]>('/api/v1/files/lookup', {
      method: 'POST',
      body: JSON.stringify({ parentId, names }),
    });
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
    onProgress?: (percent: number, status?: string) => void,
    signal?: AbortSignal
  ): Promise<FileItem> {
    if (signal?.aborted) {
      throw new DOMException('Upload cancelled', 'AbortError');
    }

    if (file.size <= CHUNK_THRESHOLD_BYTES) {
      let lastError: unknown;
      for (let attempt = 0; attempt <= CHUNK_MAX_RETRIES; attempt++) {
        const form = new FormData();
        form.append('file', file);
        if (parentId) form.append('parentId', parentId);
        try {
          onProgress?.(0, attempt === 0 ? 'Uploading...' : `Retrying (${attempt}/${CHUNK_MAX_RETRIES})...`);
          const item = await uploadMultipartWithProgress(
            form,
            (pct) => onProgress?.(pct, 'Uploading...'),
            signal
          );
          onProgress?.(100, 'Completed');
          return item;
        } catch (err) {
          lastError = err;
          if (!isRetryableUploadError(err) || attempt >= CHUNK_MAX_RETRIES) {
            throw err;
          }
          const delayMs = getRetryDelayMs(err, attempt);
          onProgress?.(0, `Server busy — retrying in ${Math.ceil(delayMs / 1000)}s...`);
          await sleepAbortable(delayMs, signal);
        }
      }
      throw lastError instanceof Error ? lastError : new Error(`Failed to upload ${file.name}`);
    }

    // Resumable chunked upload with full SHA-256 content digest, strict session match, and backoff retries
    const totalChunks = Math.ceil(file.size / CHUNK_SIZE_BYTES);
    const contentFingerprint = await computeFileContentFingerprint(file);
    const fingerprint = buildUploadFingerprint(parentId, file, contentFingerprint);
    let sessionId: string | null = null;
    let completedChunks = new Set<number>();

    const savedId = getSavedUploadSessions()[fingerprint];
    if (savedId) {
      try {
        const existing = await request<UploadSessionInfo>(`/api/v1/uploads/${savedId}`, { signal });
        if (existing.status === 'ACTIVE' && matchesUploadSession(existing, parentId, file, totalChunks)) {
          sessionId = existing.id;
          completedChunks = parseChunkIndexes(existing.uploadedChunks);
          if (completedChunks.size > 0) {
            onProgress?.(
              Math.round((completedChunks.size / totalChunks) * 100),
              `Resuming (${completedChunks.size}/${totalChunks} chunks)...`
            );
          }
        } else if (existing.status === 'COMPLETED' && matchesUploadSession(existing, parentId, file, totalChunks)) {
          const item = await request<FileItem>(`/api/v1/uploads/${savedId}/complete`, {
            method: 'POST',
            signal,
          });
          removeUploadSessionId(fingerprint);
          onProgress?.(100, 'Completed');
          return item;
        } else {
          removeUploadSessionId(fingerprint);
        }
      } catch (err) {
        if (err instanceof DOMException && err.name === 'AbortError') {
          if (sessionId) {
            void api.cancelUploadSession(sessionId);
            removeUploadSessionId(fingerprint);
          }
          throw err;
        }
        if (err instanceof HttpError && isTerminalSessionStatus(err.status)) {
          removeUploadSessionId(fingerprint);
        }
      }
    }

    if (!sessionId) {
      let lastInitErr: unknown;
      for (let attempt = 0; attempt <= CHUNK_MAX_RETRIES; attempt++) {
        try {
          const session = await request<UploadSessionInfo>('/api/v1/uploads/init', {
            method: 'POST',
            body: JSON.stringify({
              fileName: file.name,
              mimeType: file.type || 'application/octet-stream',
              totalSize: file.size,
              totalChunks,
              parentId,
            }),
            signal,
          });
          sessionId = session.id;
          saveUploadSessionId(fingerprint, sessionId);
          break;
        } catch (err) {
          lastInitErr = err;
          if (!isRetryableUploadError(err) || attempt >= CHUNK_MAX_RETRIES) {
            throw err;
          }
          const delayMs = getRetryDelayMs(err, attempt);
          onProgress?.(0, `Retrying session init in ${Math.ceil(delayMs / 1000)}s...`);
          await sleepAbortable(delayMs, signal);
        }
      }
      if (!sessionId) {
        throw lastInitErr instanceof Error ? lastInitErr : new Error('Failed to start upload session');
      }
    }

    for (let i = 0; i < totalChunks; i++) {
      if (signal?.aborted) {
        throw new DOMException('Upload cancelled', 'AbortError');
      }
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
            signal,
          });
          uploaded = true;
          break;
        } catch (err) {
          lastError = err;
          if (!isRetryableUploadError(err) || attempt >= CHUNK_MAX_RETRIES) {
            throw err;
          }
          const backoffMs = getRetryDelayMs(err, attempt);
          onProgress?.(
            Math.round((completedChunks.size / totalChunks) * 100),
            `Retrying chunk ${i + 1}/${totalChunks} in ${Math.ceil(backoffMs / 1000)}s...`
          );
          await sleepAbortable(backoffMs, signal);
        }
      }

      if (!uploaded) {
        throw lastError instanceof Error
          ? lastError
          : new Error(`Failed to upload chunk ${i + 1} of ${totalChunks}`);
      }

      completedChunks.add(i);
      onProgress?.(
        Math.min(98, Math.round((completedChunks.size / totalChunks) * 100)),
        `Uploading (${completedChunks.size}/${totalChunks} chunks)...`
      );
    }

    onProgress?.(99, 'Assembling file...');
    let lastCompleteErr: unknown;
    for (let attempt = 0; attempt <= CHUNK_MAX_RETRIES; attempt++) {
      try {
        const item = await request<FileItem>(`/api/v1/uploads/${sessionId}/complete`, {
          method: 'POST',
          signal,
        });
        removeUploadSessionId(fingerprint);
        onProgress?.(100, 'Completed');
        return item;
      } catch (err) {
        lastCompleteErr = err;
        if (err instanceof HttpError && isTerminalSessionStatus(err.status)) {
          removeUploadSessionId(fingerprint);
          throw err;
        }
        if (!isRetryableUploadError(err) || attempt >= CHUNK_MAX_RETRIES) {
          throw err;
        }
        const delayMs = getRetryDelayMs(err, attempt);
        onProgress?.(99, `Assembling — retrying in ${Math.ceil(delayMs / 1000)}s...`);
        await sleepAbortable(delayMs, signal);
      }
    }
    throw lastCompleteErr instanceof Error ? lastCompleteErr : new Error('Failed to assemble uploaded file');
  },

  async cancelUploadSession(sessionId: string): Promise<void> {
    try {
      await request<void>(`/api/v1/uploads/${sessionId}`, { method: 'DELETE' }, false);
    } catch {
      // Best-effort server cleanup on client cancel
    }
  },

  renameItem(id: string, name: string): Promise<FileItem> {
    return request<FileItem>(`/api/v1/files/${id}`, {
      method: 'PATCH',
      body: JSON.stringify({ name }),
    });
  },

  moveItem(id: string, parentId: string | null): Promise<FileItem> {
    return request<FileItem>(`/api/v1/files/${id}`, {
      method: 'PATCH',
      body: JSON.stringify(parentId ? { parentId } : { moveToRoot: true }),
    });
  },

  copyItem(id: string, parentId: string | null, name?: string): Promise<FileItem> {
    return request<FileItem>(`/api/v1/files/${id}/copy`, {
      method: 'POST',
      body: JSON.stringify(
        parentId ? { parentId, name } : { copyToRoot: true, name }
      ),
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

  listAudio(page = 0, size = 60): Promise<FileItem[]> {
    return request<FileItem[]>(`/api/v1/audio?page=${page}&size=${size}`);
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

  async createSignedMediaUrls(
    items: Array<{ id: string; purpose: 'view' | 'thumb' | 'download' }>
  ): Promise<Record<string, { url: string; token: string; purpose: string; expiresIn: number }>> {
    if (items.length === 0) return {};
    const BATCH_LIMIT = 120;
    const map: Record<string, { url: string; token: string; purpose: string; expiresIn: number }> = {};
    for (let offset = 0; offset < items.length; offset += BATCH_LIMIT) {
      const chunk = items.slice(offset, offset + BATCH_LIMIT);
      const res = await request<{
        items: Array<{ id: string; purpose: string; url: string; token: string; expiresIn: number }>;
      }>('/api/v1/files/signed-urls', {
        method: 'POST',
        body: JSON.stringify({ items: chunk }),
      });
      for (const entry of res.items) {
        map[`${entry.id}:${entry.purpose}`] = {
          url: apiUrl(entry.url),
          token: entry.token,
          purpose: entry.purpose,
          expiresIn: entry.expiresIn,
        };
      }
    }
    return map;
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

  adminResetPassword(id: string, newPassword: string): Promise<void> {
    return request<void>(`/api/v1/admin/users/${id}/reset-password`, {
      method: 'POST',
      body: JSON.stringify({ newPassword }),
    });
  },

  adminUpdateDiskPolicy(hardReserveEnabled: boolean): Promise<AdminOverview['disk']> {
    return request<AdminOverview['disk']>('/api/v1/admin/settings/disk-policy', {
      method: 'PATCH',
      body: JSON.stringify({ hardReserveEnabled }),
    });
  },

  adminUpdateSsoPolicy(payload: {
    enabled?: boolean;
    allowAutoProvision?: boolean;
    allowAccountLinkingByEmail?: boolean;
  }): Promise<SsoStatus> {
    return request<SsoStatus>('/api/v1/admin/settings/sso-policy', {
      method: 'PATCH',
      body: JSON.stringify(payload),
    });
  },

  getSettings(): Promise<UserSettings> {
    return request<UserSettings>('/api/v1/settings');
  },

  updateSettings(payload: {
    theme?: 'dark' | 'light';
    uploadConcurrency?: number;
    notificationsEnabled?: boolean;
  }): Promise<UserSettings> {
    return request<UserSettings>('/api/v1/settings', {
      method: 'PATCH',
      body: JSON.stringify(payload),
    });
  },

  exportAllDataUrl(includeTrashed = false): string {
    return apiUrl(`/api/v1/settings/export?includeTrashed=${includeTrashed}`);
  },

  async downloadExportZip(includeTrashed = false): Promise<{ complete: boolean; omittedCount: number }> {
    const token = getAccessToken();
    const res = await fetch(this.exportAllDataUrl(includeTrashed), {
      method: 'GET',
      credentials: 'include',
      headers: token ? { Authorization: `Bearer ${token}` } : undefined,
    });
    if (!res.ok) {
      let message = `Export failed (${res.status})`;
      try {
        const data = await res.json();
        if (data?.message) message = data.message;
      } catch {
        // ignore non-JSON
      }
      throw new HttpError(res.status, message);
    }
    const completeHeader = res.headers.get('X-Nexora-Export-Complete');
    const omittedHeader = res.headers.get('X-Nexora-Export-Omitted-Count');
    const omittedCount = omittedHeader ? Number(omittedHeader) || 0 : 0;
    const complete = completeHeader === null ? omittedCount === 0 : completeHeader === 'true';

    const blob = await res.blob();
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `nexora-export-${new Date().toISOString().slice(0, 10)}.zip`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    window.setTimeout(() => URL.revokeObjectURL(url), 10_000);
    return { complete, omittedCount };
  },

  ssoStatus(): Promise<SsoStatus> {
    return request<SsoStatus>('/api/v1/auth/sso/status', {}, false);
  },

  ssoStartUrl(): string {
    return apiUrl('/api/v1/auth/sso/start');
  },

  adminAuditLogs(limit = 100): Promise<AuditLog[]> {
    return request<AuditLog[]>(`/api/v1/admin/audit-logs?limit=${limit}`);
  },

  adminBackupSyncStatus(): Promise<ExternalBackupStatus> {
    return request<ExternalBackupStatus>('/api/v1/admin/backup-sync/status');
  },

  adminBackupSyncDisks(): Promise<ExternalDisk[]> {
    return request<ExternalDisk[]>('/api/v1/admin/backup-sync/disks');
  },

  adminUpdateBackupSyncConfig(payload: {
    enabled?: boolean;
    targetMount?: string;
    schedule?: 'manual' | 'hourly' | 'daily';
  }): Promise<ExternalBackupStatus['config']> {
    return request<ExternalBackupStatus['config']>('/api/v1/admin/backup-sync/config', {
      method: 'PATCH',
      body: JSON.stringify(payload),
    });
  },

  adminTriggerBackupSync(dryRun: boolean): Promise<ExternalBackupStatus> {
    return request<ExternalBackupStatus>('/api/v1/admin/backup-sync/trigger', {
      method: 'POST',
      body: JSON.stringify({ dryRun }),
    });
  },
};

export function formatBytes(bytes: number): string {
  if (bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  const exp = Math.min(units.length - 1, Math.floor(Math.log(bytes) / Math.log(1024)));
  return `${(bytes / Math.pow(1024, exp)).toFixed(exp === 0 ? 0 : 1)} ${units[exp]}`;
}
