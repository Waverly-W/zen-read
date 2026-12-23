// The boundary between the interface (T08) and storage + sync (T06/T07). The interface never
// touches tables or the network; failures are typed results, never empty data.
export type WorkspaceId = string;
export type Outcome<T> = { ok: true; value: T } | { ok: false; code: string; detail?: string };
/** `backup`: a read-only library opened from a backup file, apart from the one it came from. */
export type WorkspaceType = 'local' | 'account' | 'backup';

/** `ready`: the verified file is on this device. `missing`: the cloud lists the book but not yet its file. `absent`: a backup without the file. */
export type Availability = 'ready' | 'remote' | 'downloading' | 'missing' | 'failed' | 'unsupported' | 'absent';
export type BookView = {
  hash: string; title: string; author: string; format: string; group: string | null; createdAt: number;
  location: string | null; progress: number; readAt: number | null;
  availability: Availability; downloadError: string | null; hasCover: boolean;
};
export type AnnotationType = 'highlight' | 'underline' | 'bookmark';
export type AnnotationView = {
  uuid: string; book: string; type: AnnotationType; cfi: string; text: string; chapter: string;
  color: string; note: string; position: number; createdAt: number; updatedAt: number; tags: string[];
};
/** A mark to make. Making it where one exists restyles that one, as in the app. */
export type MarkDraft = { type: AnnotationType; cfi: string; text: string; chapter: string; color: string; position: number; note?: string };
export type MarkChange = { type?: 'highlight' | 'underline'; color?: string; note?: string };
export type SyncPhase = 'disconnected' | 'idle' | 'checking' | 'listing' | 'reading' | 'applying' | 'publishing' | 'confirming' | 'failed';
export type SyncStatus = { phase: SyncPhase; error: string | null; detail: string | null; done: number; total: number };
/** Where a backup came from: the id of the library and when it was made. */
export type BackupOrigin = { source: WorkspaceId; sourceType: 'local' | 'account'; label: string; createdAt: number };
export type WorkspaceView = { id: WorkspaceId; type: WorkspaceType; label: string; baseURL: string; folder: string; username: string; backup: BackupOrigin | null };
export type Snapshot = {
  workspace: WorkspaceView; revision: number;
  /** Public books only. An account lists nothing until one complete cloud snapshot says which books are private. */
  books: BookView[]; policyReady: boolean;
  /** Rows of listed books changed here that no verified cloud copy covers yet. */
  pending: number;
  snapshotAt: number | null; cloudConfirmedAt: number | null;
  sync: SyncStatus;
};
export type ReadingLocation = { cfi: string; fraction: number };
export type AccountInput = { baseURL: string; folder: string; username: string; password: string };
export type SyncSummary = { cloudEmpty: boolean; published: number; books: number };

export interface SyncFacade {
  readSnapshot(ws: WorkspaceId): Promise<Outcome<Snapshot>>;
  readAnnotations(ws: WorkspaceId, book?: string): Promise<AnnotationView[]>;
  sync(ws: WorkspaceId, signal?: AbortSignal): Promise<Outcome<SyncSummary>>;
  download(ws: WorkspaceId, hash: string, signal?: AbortSignal): Promise<Outcome<Blob>>;
  submitProgress(ws: WorkspaceId, writer: WriterToken, location: ReadingLocation): Promise<Outcome<{ updatedAt: number }>>;
  submitMark(ws: WorkspaceId, writer: WriterToken, draft: MarkDraft): Promise<Outcome<AnnotationView>>;
  changeMark(ws: WorkspaceId, writer: WriterToken, uuid: string, change: MarkChange): Promise<Outcome<AnnotationView>>;
  removeMarks(ws: WorkspaceId, writer: WriterToken, uuids: string[]): Promise<Outcome<null>>;
  subscribe(ws: WorkspaceId, onRevision: () => void): () => void;
}

/** Proof of holding the book's writer lock; only `acquireWriter` makes one that is active. */
export type WriterToken = { readonly ws: WorkspaceId; readonly book: string; readonly active: boolean; release(): Promise<void> };
export const LOCAL_FORMAT = 'EPUB';
