/** 后端 API 客户端。token 存 sessionStorage（关掉标签页即失效）。 */

const TOKEN_KEY = 'notes-agent.token';

export class ApiRequestError extends Error {
  readonly code: string;
  readonly status: number;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

export function getToken(): string | null {
  return sessionStorage.getItem(TOKEN_KEY);
}

export function setToken(token: string | null): void {
  if (token === null) {
    sessionStorage.removeItem(TOKEN_KEY);
  } else {
    sessionStorage.setItem(TOKEN_KEY, token);
  }
}

/** 统一请求：补 Authorization、统一错误体解析。 */
export async function api<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers);
  headers.set('Accept', 'application/json');
  if (init.body !== undefined) {
    headers.set('Content-Type', 'application/json');
  }
  const token = getToken();
  if (token !== null) {
    headers.set('Authorization', `Bearer ${token}`);
  }

  const response = await fetch(path, { ...init, headers });

  if (response.status === 204) {
    return undefined as T;
  }

  const text = await response.text();
  const parsed = text === '' ? null : (JSON.parse(text) as unknown);

  if (!response.ok) {
    const body = (parsed ?? {}) as { code?: string; message?: string };
    throw new ApiRequestError(
      response.status,
      body.code ?? 'UNKNOWN',
      body.message ?? `HTTP ${response.status}`,
    );
  }
  return parsed as T;
}

// ---------- 类型 ----------

export type TermName = { display: string; kind: string };

export type Term = {
  id: string;
  status: string;
  definition: string | null;
  names: TermName[];
};

export type Session = {
  sessionId: string;
  targetTermId: string;
  status: string;
  currentTermId?: string;
  currentTermStatus?: string;
};

export type ActionRequired = 'confirm_mastery' | 'revise';

export type StudyResult = {
  termId: string;
  status: string;
  recitationId?: string;
  userActionRequired?: ActionRequired;
  missingElements?: string[];
};

// ---------- 接口 ----------

export const login = (username: string, password: string) =>
  api<{ token: string; user: { id: string; username: string } }>('/api/auth/login', {
    method: 'POST',
    body: JSON.stringify({ username, password }),
  });

export const listTerms = () => api<{ items: Term[]; total: number }>('/api/terms');

export const getTerm = (id: string) => api<Term>(`/api/terms/${id}`);

/** 按名字查术语；没找到返回 null（聊天入口据此决定是否创建）。 */
export async function lookupTerm(name: string): Promise<Term | null> {
  try {
    return await api<Term>(`/api/terms/lookup?name=${encodeURIComponent(name)}`);
  } catch (error) {
    if (error instanceof ApiRequestError && error.status === 404) {
      return null;
    }
    throw error;
  }
}

export const createTerm = (name: string) =>
  api<Term>('/api/terms', { method: 'POST', body: JSON.stringify({ name }) });

export const enqueueTerm = (termId: string) =>
  api<unknown>('/api/queue', { method: 'POST', body: JSON.stringify({ termId }) });

export const startSession = (targetTermId: string) =>
  api<Session>('/api/sessions', { method: 'POST', body: JSON.stringify({ targetTermId }) });

export const getSession = (id: string) => api<Session>(`/api/sessions/${id}`);

export const nextStep = (id: string) =>
  api<{ completed: boolean; currentTermId?: string }>(`/api/sessions/${id}/next`, {
    method: 'POST',
  });

export const explain = (
  termId: string,
  text: string,
  newTerms: { name: string }[],
) =>
  api<{ status: string; newTermCount: number }>(`/api/terms/${termId}/explain`, {
    method: 'POST',
    body: JSON.stringify({ text, newTerms }),
  });

/** 让 Agent 讲解：模型生成 → 内核校验 → 不合格会带原因重试。 */
export const teach = (termId: string) =>
  api<{
    status: string;
    explanation: string;
    newTerms: string[];
    newTermCount: number;
    agentAttempts: number;
  }>(`/api/terms/${termId}/teach`, { method: 'POST' });

export const restate = (termId: string, text: string, idempotencyKey: string) =>
  api<StudyResult>(`/api/terms/${termId}/restatement`, {
    method: 'POST',
    body: JSON.stringify({ text, idempotencyKey }),
  });

export const confirmMastery = (termId: string, recitationId: string) =>
  api<StudyResult>(`/api/terms/${termId}/confirm`, {
    method: 'POST',
    body: JSON.stringify({ recitationId }),
  });

export const retryBlocked = (termId: string) =>
  api<StudyResult>(`/api/terms/${termId}/retry`, { method: 'POST' });
