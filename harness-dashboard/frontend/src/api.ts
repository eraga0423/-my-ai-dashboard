import type {
  GitInfoResponse,
  MergeRequestItem,
  MrPublishInfo,
  ProbeClaudeResponse,
  ReportsResponse,
  RunnerId,
  RunnersStatusResponse,
  TaskDetail,
  TasksResponse,
  UsageDashboardResponse,
} from "./types";

class ApiError extends Error {
  status: number;
  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}

async function request<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, {
    credentials: "include",
    headers: {
      "Content-Type": "application/json",
      ...(init?.headers ?? {}),
    },
    ...init,
  });

  if (!res.ok) {
    let detail = `HTTP ${res.status}`;
    try {
      const data = await res.json();
      if (data?.detail) detail = String(data.detail);
    } catch {
      // ignore non-json
    }
    throw new ApiError(detail, res.status);
  }
  return res.json() as Promise<T>;
}

export const api = {
  me: () => request<{ username: string }>("/api/v1/auth/me"),
  login: (username: string, password: string) =>
    request<{ access_token: string; username: string }>("/api/v1/auth/login", {
      method: "POST",
      body: JSON.stringify({ username, password }),
    }),
  logout: () => request<{ ok: boolean }>("/api/v1/auth/logout", { method: "POST" }),
  listTasks: () => request<TasksResponse>("/api/v1/tasks"),
  getTask: (taskId: string) => request<TaskDetail>(`/api/v1/tasks/${encodeURIComponent(taskId)}`),
  getReports: (taskId: string, path?: string) => {
    const qs = path ? `?path=${encodeURIComponent(path)}` : "";
    return request<ReportsResponse>(`/api/v1/tasks/${encodeURIComponent(taskId)}/reports${qs}`);
  },
  reportDownloadUrl: (taskId: string, path?: string | null) => {
    const qs = path ? `?path=${encodeURIComponent(path)}` : "";
    return `/api/v1/tasks/${encodeURIComponent(taskId)}/reports/download${qs}`;
  },
  getGit: (taskId: string) =>
    request<GitInfoResponse>(`/api/v1/tasks/${encodeURIComponent(taskId)}/git`),
  answerQuestion: (taskId: string, questionId: string, answer: string) =>
    request<{ ok: boolean; output: string; pending: boolean }>(
      `/api/v1/tasks/${encodeURIComponent(taskId)}/answer`,
      {
        method: "POST",
        body: JSON.stringify({ question_id: questionId, answer }),
      }
    ),
  startWatch: (taskId: string) =>
    request<{ ok: boolean; pid: number; log_file: string }>(
      `/api/v1/tasks/${encodeURIComponent(taskId)}/actions/watch`,
      { method: "POST" }
    ),
  stopTask: (taskId: string) =>
    request<{ ok: boolean; stopped_pids: number[] }>(
      `/api/v1/tasks/${encodeURIComponent(taskId)}/actions/stop`,
      {
        method: "POST",
        body: JSON.stringify({ confirm: true }),
      }
    ),
  resolveApproval: (taskId: string, note: string, expectedIteration?: number) =>
    request<{ ok: boolean; action: string; task_id: string; iteration: number; output: string }>(
      `/api/v1/tasks/${encodeURIComponent(taskId)}/actions/resolve-approval`,
      {
        method: "POST",
        body: JSON.stringify({
          note,
          expected_iteration: expectedIteration ?? null,
        }),
      }
    ),
  resumePaused: (taskId: string, note?: string, expectedIteration?: number) =>
    request<{ ok: boolean; action: string; task_id: string; iteration: number; output: string }>(
      `/api/v1/tasks/${encodeURIComponent(taskId)}/actions/resume-paused`,
      {
        method: "POST",
        body: JSON.stringify({
          note: note?.trim() ? note.trim() : null,
          expected_iteration: expectedIteration ?? null,
        }),
      }
    ),
  publishMr: (taskId: string) =>
    request<{
      ok: boolean;
      action: string;
      task_id: string;
      merge_requests: MergeRequestItem[];
      mr_publish: MrPublishInfo | null;
      output: string;
    }>(`/api/v1/tasks/${encodeURIComponent(taskId)}/actions/publish-mr`, {
      method: "POST",
    }),
  triggerTick: () =>
    request<{ ok: boolean; pid: number; log_file: string }>("/api/v1/actions/tick", {
      method: "POST",
    }),
  listWorkspaces: () => request<{ workspaces: string[] }>("/api/v1/workspaces"),
  getRunners: () => request<RunnersStatusResponse>("/api/v1/runners"),
  getUsage: (refresh = false) =>
    request<UsageDashboardResponse>(`/api/v1/usage${refresh ? "?refresh=1" : ""}`),
  probeClaudeUsage: () =>
    request<ProbeClaudeResponse>("/api/v1/usage/probe-claude", {
      method: "POST",
    }),
  setDefaultRunner: (runner: RunnerId, model?: string | null, effort?: string | null) =>
    request<RunnersStatusResponse>("/api/v1/runners/default", {
      method: "PUT",
      body: JSON.stringify({ runner, model: model ?? null, effort: effort ?? null }),
    }),
  setTaskRunner: (
    taskId: string,
    runner: RunnerId | null,
    model?: string | null,
    effort?: string | null
  ) =>
    request<TaskDetail>(`/api/v1/tasks/${encodeURIComponent(taskId)}/runner`, {
      method: "PUT",
      body: JSON.stringify({ runner, model: model ?? null, effort: effort ?? null }),
    }),
  createTask: (payload: {
    task_id: string;
    task_markdown: string;
    workspace_mode: "clone_from" | "existing";
    source_workspace?: string;
    runner?: RunnerId;
    model?: string;
    effort?: string;
  }) =>
    request<{ ok: boolean; task_id: string; output: string }>("/api/v1/tasks", {
      method: "POST",
      body: JSON.stringify(payload),
    }),
};

export { ApiError };
