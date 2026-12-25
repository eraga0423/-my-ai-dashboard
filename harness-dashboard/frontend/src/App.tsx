import { FormEvent, useCallback, useEffect, useMemo, useRef, useState } from "react";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import { ApiError, api } from "./api";
import { PortfolioView } from "./components/PortfolioView";
import { TaskOverviewTab } from "./components/TaskOverviewTab";
import { UsageDashboard } from "./components/UsageDashboard";
import type {
  GitInfoResponse,
  QuestionItem,
  ReportsResponse,
  RunnerId,
  RunnersStatusResponse,
  SchedulerStatus,
  StreamPacket,
  TaskDetail,
  TaskSummary,
  UsageDashboardResponse,
} from "./types";
import {
  STATUS_META,
  formatCountdown,
  formatDate,
  formatDuration,
  formatTokens,
  formatUsd,
  getEffortLabel,
  getStatusMeta,
  getTestStatusMeta,
  getWindowShortLabel,
  normalizeApproval,
  APPROVAL_PROVIDED_TEMPLATE,
  unfilledApprovalPlaceholders,
  runnerBadgeClass,
  runnerLabel,
  statusClass,
} from "./utils";

type ViewMode = "portfolio" | "usage" | "task";
type TabKey = "overview" | "questions" | "iterations" | "reports" | "stream";

function parseEventLine(packet: StreamPacket): {
  kind: string;
  title: string;
  body: string;
} {
  if (packet.source === "supervisor_log") {
    return { kind: "log", title: "Журнал супервизора", body: packet.line };
  }
  try {
    const obj = JSON.parse(packet.line);
    if (obj.type === "item.completed" && obj.item) {
      const item = obj.item;
      if (item.type === "agent_message") {
        return { kind: "agent", title: "Агент", body: item.text ?? "" };
      }
      if (item.type === "command_execution") {
        const exitPart =
          item.exit_code !== undefined ? ` (код ${item.exit_code})` : "";
        return {
          kind: "cmd",
          title: `Команда${exitPart}`,
          body: `${item.command ?? ""}${
            item.aggregated_output ? "\n" + item.aggregated_output.slice(0, 1200) : ""
          }`,
        };
      }
      return {
        kind: "item",
        title: String(item.type ?? "событие"),
        body: JSON.stringify(item, null, 2),
      };
    }
    if (obj.type === "turn.completed") {
      return {
        kind: "turn",
        title: "Ход завершён",
        body: obj.usage ? JSON.stringify(obj.usage) : "готово",
      };
    }
    // Claude Code stream-json events
    if (obj.type === "assistant" && Array.isArray(obj.message?.content)) {
      const parts: string[] = [];
      const tools: string[] = [];
      for (const blk of obj.message.content) {
        if (blk?.type === "text" && blk.text) parts.push(String(blk.text));
        else if (blk?.type === "tool_use") {
          const inp = blk.input ? JSON.stringify(blk.input).slice(0, 600) : "";
          tools.push(`${blk.name}: ${inp}`);
        }
      }
      if (tools.length > 0) {
        return {
          kind: "cmd",
          title: "Claude: инструмент",
          body: [...parts, ...tools].join("\n"),
        };
      }
      return { kind: "agent", title: "Claude", body: parts.join("\n") || packet.line };
    }
    if (obj.type === "user" && Array.isArray(obj.message?.content)) {
      const blk = obj.message.content.find((b: { type?: string }) => b?.type === "tool_result");
      if (blk) {
        const txt = typeof blk.content === "string" ? blk.content : JSON.stringify(blk.content ?? "");
        return {
          kind: blk.is_error ? "cmd" : "item",
          title: blk.is_error ? "Claude: ошибка инструмента" : "Claude: результат инструмента",
          body: txt.slice(0, 1200),
        };
      }
    }
    if (obj.type === "result") {
      const body =
        obj.structured_output !== undefined
          ? JSON.stringify(obj.structured_output, null, 2).slice(0, 1200)
          : String(obj.result ?? "").slice(0, 1200);
      return {
        kind: "turn",
        title: obj.is_error ? "Claude: ошибка" : "Claude: итог",
        body,
      };
    }
    return { kind: "meta", title: String(obj.type ?? "событие"), body: packet.line };
  } catch {
    return { kind: "raw", title: "сырой вывод", body: packet.line };
  }
}

function normalizeOptions(
  options: QuestionItem["options"]
): Array<{ key: string; label: string }> {
  if (!options) return [];
  if (Array.isArray(options)) {
    return options.map((opt) => ({ key: opt, label: opt }));
  }
  return Object.entries(options).map(([k, v]) => ({
    key: k,
    label: `${k}: ${v}`,
  }));
}

export default function App() {
  const [user, setUser] = useState<string | null>(null);
  const [authChecking, setAuthChecking] = useState(true);
  const [loginUser, setLoginUser] = useState("admin");
  const [loginPass, setLoginPass] = useState("");
  const [loginError, setLoginError] = useState<string | null>(null);

  const [tasks, setTasks] = useState<TaskSummary[]>([]);
  const [runnersStatus, setRunnersStatus] = useState<RunnersStatusResponse | null>(null);
  const [usageData, setUsageData] = useState<UsageDashboardResponse | null>(null);
  const [usageLoading, setUsageLoading] = useState(false);
  const [probingClaude, setProbingClaude] = useState(false);
  const [viewMode, setViewMode] = useState<ViewMode>("portfolio");
  const [switchingRunner, setSwitchingRunner] = useState(false);
  const [globalLock, setGlobalLock] = useState(false);
  const [scheduler, setScheduler] = useState<SchedulerStatus | null>(null);
  const [selectedTaskId, setSelectedTaskId] = useState<string | null>(null);
  const [taskDetail, setTaskDetail] = useState<TaskDetail | null>(null);
  const [activeTab, setActiveTab] = useState<TabKey>("overview");

  const [reports, setReports] = useState<ReportsResponse | null>(null);
  const [reportsLoading, setReportsLoading] = useState(false);
  const [gitInfo, setGitInfo] = useState<GitInfoResponse | null>(null);
  const [selectedIterIdx, setSelectedIterIdx] = useState<number>(0);
  const [helpOpen, setHelpOpen] = useState(false);

  const [answerDrafts, setAnswerDrafts] = useState<Record<string, string>>({});
  const [sending, setSending] = useState<Record<string, boolean>>({});
  const [actionBusy, setActionBusy] = useState(false);
  const [approvalNoteQ, setApprovalNoteQ] = useState("");
  const currentTask = useRef(selectedTaskId);
  currentTask.current = selectedTaskId;
  const detailRequest = useRef(0);
  const [toast, setToast] = useState<{ type: "ok" | "err"; text: string } | null>(
    null
  );
  const [confirmStopOpen, setConfirmStopOpen] = useState(false);

  const [createOpen, setCreateOpen] = useState(false);
  const [workspaces, setWorkspaces] = useState<string[]>([]);
  const [newTaskId, setNewTaskId] = useState("");
  const [newTaskMode, setNewTaskMode] = useState<"clone_from" | "existing">("clone_from");
  const [sourceWorkspace, setSourceWorkspace] = useState("");
  const [newTaskMarkdown, setNewTaskMarkdown] = useState("");
  const [newTaskRunner, setNewTaskRunner] = useState<"" | RunnerId>("");
  const [creatingTask, setCreatingTask] = useState(false);

  const [streamPackets, setStreamPackets] = useState<StreamPacket[]>([]);
  const [autoScroll, setAutoScroll] = useState(true);
  const streamEndRef = useRef<HTMLDivElement | null>(null);

  const notify = useCallback((type: "ok" | "err", text: string) => {
    setToast({ type, text });
    window.setTimeout(() => {
      setToast((prev) => (prev?.text === text ? null : prev));
    }, 5000);
  }, []);

  const refreshUsage = useCallback(async (force = false) => {
    setUsageLoading(true);
    try {
      const data = await api.getUsage(force);
      setUsageData(data);
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        setUser(null);
      } else if (force && err instanceof Error) {
        notify("err", err.message);
      }
    } finally {
      setUsageLoading(false);
    }
  }, [notify]);

  const handleProbeClaude = useCallback(async () => {
    setProbingClaude(true);
    try {
      const res = await api.probeClaudeUsage();
      setUsageData(res.usage);
      if (res.probed) {
        notify("ok", "Актуальные лимиты Claude Code получены");
      } else {
        notify(
          "ok",
          `Показан недавний замер (повтор возможен через ${res.cooldown_remaining_seconds ?? 30} с)`
        );
      }
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        setUser(null);
      } else {
        notify("err", err instanceof Error ? err.message : "Ошибка замера Claude Code");
      }
    } finally {
      setProbingClaude(false);
    }
  }, [notify]);

  const refreshTasks = useCallback(async () => {
    try {
      const [data, rStatus, uData] = await Promise.all([
        api.listTasks(),
        api.getRunners().catch(() => null),
        api.getUsage(false).catch(() => null),
      ]);
      setTasks(data.tasks);
      setGlobalLock(data.execution_lock_held);
      setScheduler(data.scheduler ?? null);
      if (rStatus) setRunnersStatus(rStatus);
      if (uData) setUsageData(uData);
      setSelectedTaskId((prev) => {
        if (prev && data.tasks.some((t) => t.id === prev)) return prev;
        const prioritized =
          data.tasks.find((t) => t.questions_count > 0) ?? data.tasks[0];
        return prioritized ? prioritized.id : null;
      });
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        setUser(null);
      }
    }
  }, []);

  const refreshTaskDetail = useCallback(async (taskId: string) => {
    if (currentTask.current !== taskId) return;
    const request = ++detailRequest.current;
    try {
      const detail = await api.getTask(taskId);
      if (currentTask.current !== taskId || request !== detailRequest.current) return;
      setTaskDetail(detail);
      setSelectedIterIdx(Math.max(0, detail.iterations.length - 1));
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        setUser(null);
      }
    }
  }, []);

  useEffect(() => {
    api
      .me()
      .then((res) => setUser(res.username))
      .catch(() => setUser(null))
      .finally(() => setAuthChecking(false));
  }, []);

  useEffect(() => {
    if (!user) return;
    refreshTasks();
    const timer = window.setInterval(refreshTasks, 10000);
    return () => window.clearInterval(timer);
  }, [user, refreshTasks]);

  useEffect(() => {
    if (!user || !selectedTaskId) return;
    refreshTaskDetail(selectedTaskId);
    setReports(null);
    setGitInfo(null);
    let cancelled = false;
    setReportsLoading(true);
    api
      .getReports(selectedTaskId)
      .then((res) => {
        if (!cancelled) setReports(res);
      })
      .catch(() => {
        if (!cancelled) setReports(null);
      })
      .finally(() => {
        if (!cancelled) setReportsLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [user, selectedTaskId, refreshTaskDetail]);

  const hasPending = taskDetail?.questions.some((q) => q.pending);
  useEffect(() => {
    if (!user || !selectedTaskId || activeTab !== "questions" || !hasPending) return;
    const timer = window.setInterval(() => refreshTaskDetail(selectedTaskId), 5000);
    return () => window.clearInterval(timer);
  }, [user, selectedTaskId, activeTab, hasPending, refreshTaskDetail]);

  useEffect(() => {
    if (!user || !selectedTaskId || activeTab !== "reports") return;
    if (!reports) {
      setReportsLoading(true);
      api
        .getReports(selectedTaskId)
        .then(setReports)
        .catch((err) => notify("err", err.message))
        .finally(() => setReportsLoading(false));
    }
    api
      .getGit(selectedTaskId)
      .then(setGitInfo)
      .catch((err) => notify("err", err.message));
  }, [user, selectedTaskId, activeTab, reports, notify]);

  useEffect(() => {
    if (!user || !selectedTaskId || activeTab !== "stream") return;
    setStreamPackets([]);
    const es = new EventSource(
      `/api/v1/tasks/${encodeURIComponent(selectedTaskId)}/events/stream?tail=100`,
      { withCredentials: true }
    );

    const onPacket = (source: "events" | "supervisor_log") => (ev: MessageEvent) => {
      try {
        const parsed = JSON.parse(ev.data);
        setStreamPackets((prev) => [
          ...prev.slice(-399),
          {
            source,
            line: parsed.line ?? ev.data,
            receivedAt: new Date().toLocaleTimeString("ru-RU"),
          },
        ]);
      } catch {
        setStreamPackets((prev) => [
          ...prev.slice(-399),
          {
            source,
            line: ev.data,
            receivedAt: new Date().toLocaleTimeString("ru-RU"),
          },
        ]);
      }
    };

    es.addEventListener("harness_event", onPacket("events"));
    es.addEventListener("supervisor_log", onPacket("supervisor_log"));

    return () => es.close();
  }, [user, selectedTaskId, activeTab]);

  useEffect(() => {
    if (autoScroll && activeTab === "stream") {
      streamEndRef.current?.scrollIntoView({ behavior: "smooth" });
    }
  }, [streamPackets, autoScroll, activeTab]);

  async function handleLogin(e: FormEvent) {
    e.preventDefault();
    setLoginError(null);
    try {
      const res = await api.login(loginUser, loginPass);
      setUser(res.username);
      setLoginPass("");
    } catch (err) {
      setLoginError(err instanceof Error ? err.message : "Ошибка входа");
    }
  }

  async function handleAnswer(questionId: string) {
    if (!selectedTaskId || taskDetail?.id !== selectedTaskId) return;
    const key = selectedTaskId + "/" + questionId;
    if (sending[key]) return;
    const text = (answerDrafts[key] ?? "").trim();
    if (!text) {
      notify("err", "Введите ответ или выберите вариант");
      return;
    }
    setSending((prev) => ({ ...prev, [key]: true }));
    try {
      const res = await api.answerQuestion(selectedTaskId, questionId, text);
      notify("ok", res.pending ? "Ответ сохранён, ожидает применения" : "Ответ применён");
      setAnswerDrafts((prev) => ({ ...prev, [key]: "" }));
      await refreshTasks();
      await refreshTaskDetail(selectedTaskId);
    } catch (err) {
      notify("err", err instanceof Error ? err.message : "Ошибка отправки");
      if (err instanceof ApiError && err.status === 409) await refreshTaskDetail(selectedTaskId);
    } finally {
      setSending((prev) => ({ ...prev, [key]: false }));
    }
  }

  async function handleWatch() {
    if (!selectedTaskId) return;
    try {
      const res = await api.startWatch(selectedTaskId);
      notify("ok", `Запуск задачи начат (PID ${res.pid})`);
      await refreshTasks();
      await refreshTaskDetail(selectedTaskId);
    } catch (err) {
      notify("err", err instanceof Error ? err.message : "Ошибка запуска задачи");
    }
  }

  async function handleTick() {
    try {
      const res = await api.triggerTick();
      notify("ok", `Проверка очереди запущена (PID ${res.pid})`);
      await refreshTasks();
    } catch (err) {
      notify("err", err instanceof Error ? err.message : "Ошибка запуска очереди");
    }
  }

  async function handleStopConfirmed() {
    if (!selectedTaskId) return;
    setConfirmStopOpen(false);
    try {
      const res = await api.stopTask(selectedTaskId);
      notify("ok", `Остановлены процессы: ${res.stopped_pids.join(", ")}`);
      await refreshTasks();
      await refreshTaskDetail(selectedTaskId);
    } catch (err) {
      notify("err", err instanceof Error ? err.message : "Ошибка остановки");
    }
  }

  async function handleResolveApproval(note: string) {
    if (!selectedTaskId || !taskDetail) return;
    const cleaned = note.trim();
    if (!cleaned) {
      notify("err", "Укажите комментарий оператора для агента");
      return;
    }
    const unfilled = unfilledApprovalPlaceholders(cleaned);
    if (unfilled.length > 0) {
      notify("err", `Заполните поля шаблона: ${unfilled.join(", ")}`);
      return;
    }
    setActionBusy(true);
    try {
      await api.resolveApproval(selectedTaskId, cleaned, taskDetail.iteration);
      notify("ok", "Согласование закрыто — задача возвращена в очередь (CONTINUE)");
      setApprovalNoteQ("");
      await refreshTasks();
      await refreshTaskDetail(selectedTaskId);
    } catch (err) {
      notify("err", err instanceof Error ? err.message : "Ошибка закрытия согласования");
      if (err instanceof ApiError && err.status === 409) await refreshTaskDetail(selectedTaskId);
    } finally {
      setActionBusy(false);
    }
  }

  async function handleResumePaused(note?: string) {
    if (!selectedTaskId || !taskDetail) return;
    setActionBusy(true);
    try {
      await api.resumePaused(selectedTaskId, note, taskDetail.iteration);
      notify("ok", "Задача возобновлена и возвращена в очередь (CONTINUE)");
      await refreshTasks();
      await refreshTaskDetail(selectedTaskId);
    } catch (err) {
      notify("err", err instanceof Error ? err.message : "Ошибка возобновления задачи");
      if (err instanceof ApiError && err.status === 409) await refreshTaskDetail(selectedTaskId);
    } finally {
      setActionBusy(false);
    }
  }

  async function handlePublishMr() {
    if (!selectedTaskId) return;
    setActionBusy(true);
    try {
      const res = await api.publishMr(selectedTaskId);
      const count = res.merge_requests.filter((m) => Boolean(m.url)).length;
      notify("ok", count > 0 ? `Подготовлено MR: ${count}` : "Публикация MR завершена");
      await refreshTasks();
      await refreshTaskDetail(selectedTaskId);
    } catch (err) {
      notify("err", err instanceof Error ? err.message : "Ошибка подготовки MR");
      await refreshTaskDetail(selectedTaskId);
    } finally {
      setActionBusy(false);
    }
  }

  async function openCreateModal() {
    setCreateOpen(true);
    try {
      const res = await api.listWorkspaces();
      setWorkspaces(res.workspaces);
      if (!sourceWorkspace && res.workspaces.length > 0) {
        const preferred =
          res.workspaces.find((w) => w === "product-permissions-20261214") ??
          res.workspaces[0];
        setSourceWorkspace(preferred);
      }
    } catch {
      // ignore
    }
  }

  async function handleSetDefaultRunner(
    runner: RunnerId,
    model?: string | null,
    effort?: string | null
  ) {
    setSwitchingRunner(true);
    try {
      const updated = await api.setDefaultRunner(runner, model, effort);
      setRunnersStatus(updated);
      const details = [model, effort].filter(Boolean).join(", ");
      notify("ok", `ИИ по умолчанию: ${runnerLabel(runner)}${details ? ` (${details})` : ""}`);
      await refreshTasks();
      if (selectedTaskId) await refreshTaskDetail(selectedTaskId);
    } catch (err) {
      notify("err", err instanceof Error ? err.message : "Ошибка смены ИИ");
    } finally {
      setSwitchingRunner(false);
    }
  }

  async function handleSetTaskRunner(
    taskId: string,
    runner: RunnerId | null,
    model?: string | null,
    effort?: string | null
  ) {
    setSwitchingRunner(true);
    try {
      const updated = await api.setTaskRunner(taskId, runner, model, effort);
      setTaskDetail(updated);
      const details = [model, effort].filter(Boolean).join(", ");
      notify(
        "ok",
        runner
          ? `Для ${taskId} выбран ${runnerLabel(runner)}${details ? ` (${details})` : ""}`
          : `Для ${taskId} используется ИИ по умолчанию`
      );
      await refreshTasks();
    } catch (err) {
      notify("err", err instanceof Error ? err.message : "Ошибка смены ИИ задачи");
    } finally {
      setSwitchingRunner(false);
    }
  }

  async function handleCreateTask(e: FormEvent) {
    e.preventDefault();
    setCreatingTask(true);
    try {
      const res = await api.createTask({
        task_id: newTaskId.trim(),
        task_markdown: newTaskMarkdown,
        workspace_mode: newTaskMode,
        source_workspace: newTaskMode === "clone_from" ? sourceWorkspace : undefined,
        runner: newTaskRunner || undefined,
      });
      notify("ok", `Задача ${res.task_id} создана (В очереди)`);
      setCreateOpen(false);
      setNewTaskId("");
      setNewTaskMarkdown("");
      setNewTaskRunner("");
      await refreshTasks();
      setSelectedTaskId(res.task_id);
    } catch (err) {
      notify("err", err instanceof Error ? err.message : "Ошибка создания задачи");
    } finally {
      setCreatingTask(false);
    }
  }

  const currentIter = useMemo(() => {
    if (!taskDetail || taskDetail.iterations.length === 0) return null;
    return taskDetail.iterations[selectedIterIdx] ?? taskDetail.iterations[0];
  }, [taskDetail, selectedIterIdx]);

  if (authChecking) {
    return <div className="center-screen">Проверка сессии…</div>;
  }

  if (!user) {
    return (
      <div className="center-screen">
        <form className="login-card" onSubmit={handleLogin}>
          <h1>Voxspire AI Harness</h1>
          <p className="muted">Авторизация оператора</p>
          {loginError && <div className="alert-err">{loginError}</div>}
          <label>
            Логин
            <input
              value={loginUser}
              onChange={(e) => setLoginUser(e.target.value)}
              autoComplete="username"
              required
            />
          </label>
          <label>
            Пароль
            <input
              type="password"
              value={loginPass}
              onChange={(e) => setLoginPass(e.target.value)}
              autoComplete="current-password"
              required
            />
          </label>
          <button type="submit" className="btn btn-primary">
            Войти
          </button>
        </form>
      </div>
    );
  }

  function openTask(taskId: string, tab: TabKey = "overview") {
    setSelectedTaskId(taskId);
    setActiveTab(tab);
    setViewMode("task");
  }

  return (
    <div className="layout">
      <aside className="sidebar">
        <div className="sidebar-header">
          <div>
            <strong>Voxspire Harness</strong>
            <div className="muted small">
              <span className={globalLock ? "status-dot-busy" : "status-dot-ok"} />
              Очередь: {globalLock ? "занята" : "свободна"}
              {scheduler?.timer_active === true ? ` · Авто: ${scheduler.interval_seconds}с` : ""}
              {` · ${user}`}
            </div>
          </div>
          <div className="row gap-xs wrap">
            <button className="btn btn-sm btn-primary" onClick={openCreateModal}>
              + Задача
            </button>
            <button
              className="btn btn-sm"
              onClick={handleTick}
              title="Запустить один цикл планировщика очереди (task_queue.py tick): выбрать следующую готовую задачу и запустить её. Автоматически проверяется раз в 60 секунд."
            >
              Проверить очередь
            </button>
            <button
              className="btn btn-sm btn-ghost"
              onClick={() => setHelpOpen(true)}
              title="Справка: как устроены очередь, лимиты и статусы"
            >
              ?
            </button>
            <button
              className="btn btn-sm btn-ghost"
              onClick={() => api.logout().then(() => setUser(null))}
            >
              Выйти
            </button>
          </div>
        </div>

        <nav className="sidebar-nav">
          <button
            type="button"
            className={`nav-btn ${viewMode === "portfolio" ? "active" : ""}`}
            onClick={() => setViewMode("portfolio")}
          >
            <span>Обзор задач</span>
            <span className="badge badge-gray">{tasks.length}</span>
          </button>
          <button
            type="button"
            className={`nav-btn ${viewMode === "usage" ? "active" : ""}`}
            onClick={() => {
              setViewMode("usage");
              refreshUsage(false);
            }}
          >
            <span>Лимиты и токены ИИ</span>
            {usageData && (
              <span
                className={
                  usageData.runners[usageData.default_runner]?.cooldown_active
                    ? "badge badge-amber"
                    : "badge badge-green"
                }
              >
                {formatTokens(usageData.totals.total_tokens)}
              </span>
            )}
          </button>
        </nav>

        {runnersStatus && (
          <div className="runner-panel">
            <div className="row space-between align-center">
              <span className="small muted">ИИ по умолчанию</span>
              <button
                type="button"
                className="link-btn small"
                onClick={() => {
                  setViewMode("usage");
                  refreshUsage(false);
                }}
              >
                Все лимиты →
              </button>
            </div>
            <div className="runner-toggle">
              {runnersStatus.runners.map((r) => {
                const active = runnersStatus.default_runner === r.id;
                const rUsage = usageData?.runners[r.id];
                const allWins = rUsage?.windows ?? [];
                let stateText = "Готов";
                let stateCls = "runner-state-ok";
                if (!r.installed) {
                  stateText = "Не установлен";
                  stateCls = "runner-state-err";
                } else if (!r.authenticated) {
                  stateText = "Нет входа";
                  stateCls = "runner-state-err";
                } else if (r.cooldown_until && rUsage?.cooldown_active) {
                  stateText = `Лимит ${formatCountdown(r.cooldown_until)}`;
                  stateCls = "runner-state-warn";
                }
                const miniWins = allWins.slice(0, 2);
                return (
                  <button
                    key={r.id}
                    type="button"
                    className={`runner-btn ${active ? "active" : ""}`}
                    disabled={switchingRunner}
                    title={r.auth_error ?? undefined}
                    onClick={() =>
                      handleSetDefaultRunner(
                        r.id,
                        runnersStatus.default_model[r.id] ?? null,
                        runnersStatus.default_effort?.[r.id] ?? null
                      )
                    }
                  >
                    <div className="row space-between align-center gap-xs" style={{ width: "100%" }}>
                      <span className="runner-name">{r.label}</span>
                      <span className={stateCls}>{stateText}</span>
                    </div>
                    {r.installed && r.authenticated && miniWins.length > 0 && (
                      <div className="runner-mini-bars">
                        {miniWins.map((w) => {
                          const expIdle = w.is_expired && w.status !== "cooldown";
                          const pct = expIdle ? 0 : Math.min(100, Math.max(3, w.used_percent));
                          const fillColor =
                            w.status === "cooldown" || w.status === "rejected" || w.used_percent >= 85
                              ? "var(--danger)"
                              : expIdle
                              ? "#64748b"
                              : w.used_percent >= 60
                              ? "var(--amber)"
                              : "var(--green)";
                          return (
                            <div key={w.key} className="mini-bar-row">
                              <div className="mini-bar-head">
                                <span>{getWindowShortLabel(w.key)}</span>
                                <span>
                                  {expIdle ? "100% своб." : `${w.remaining_percent}% ост.`}
                                </span>
                              </div>
                              <div className="mini-bar-track">
                                <div
                                  className="mini-bar-fill"
                                  style={{ width: `${pct}%`, background: fillColor }}
                                />
                              </div>
                            </div>
                          );
                        })}
                      </div>
                    )}
                  </button>
                );
              })}
            </div>
            {(() => {
              const activeInfo = runnersStatus.runners.find(
                (r) => r.id === runnersStatus.default_runner
              );
              if (!activeInfo) return null;
              const showModels = activeInfo.available_models.length > 1;
              const showEfforts = (activeInfo.available_efforts?.length ?? 0) > 1;
              if (!showModels && !showEfforts) return null;
              return (
                <>
                  {showModels && (
                    <div className="row space-between align-center gap-xs">
                      <span className="small muted">Модель</span>
                      <select
                        className="runner-select-compact"
                        disabled={switchingRunner}
                        value={activeInfo.default_model ?? ""}
                        onChange={(e) =>
                          handleSetDefaultRunner(
                            activeInfo.id,
                            e.target.value || null,
                            activeInfo.default_effort ?? null
                          )
                        }
                      >
                        {activeInfo.available_models.map((m) => (
                          <option key={m ?? "default"} value={m ?? ""}>
                            {m ?? "По умолчанию"}
                          </option>
                        ))}
                      </select>
                    </div>
                  )}
                  {showEfforts && (
                    <div className="row space-between align-center gap-xs">
                      <span className="small muted" title="Глубина рассуждений (effort)">
                        Глубина
                      </span>
                      <select
                        className="runner-select-compact"
                        disabled={switchingRunner}
                        value={activeInfo.default_effort ?? ""}
                        onChange={(e) =>
                          handleSetDefaultRunner(
                            activeInfo.id,
                            activeInfo.default_model ?? null,
                            e.target.value || null
                          )
                        }
                      >
                        {(activeInfo.available_efforts ?? [null]).map((ef) => (
                          <option key={ef ?? "default"} value={ef ?? ""}>
                            {getEffortLabel(ef)}
                          </option>
                        ))}
                      </select>
                    </div>
                  )}
                </>
              );
            })()}
          </div>
        )}

        <div className="task-list">
          {tasks.map((t) => {
            const meta = getStatusMeta(t.status);
            const isSelected = viewMode === "task" && selectedTaskId === t.id;
            return (
              <button
                key={t.id}
                className={`task-item ${isSelected ? "active" : ""}`}
                onClick={() => openTask(t.id, "overview")}
              >
                <div className="row space-between gap-xs">
                  <span className="task-id">{t.title || t.id}</span>
                  {t.active_process && <span className="pulse-dot" title="Активный процесс" />}
                </div>
                {t.title && t.title !== t.id && (
                  <div className="muted small" style={{ fontSize: "0.74rem" }}>
                    <code>{t.id}</code>
                  </div>
                )}
                <div className="row space-between mt-xs">
                  <span className={meta.badgeClass} title={t.status}>
                    {meta.label}
                  </span>
                  <div className="row gap-xs align-center">
                    <span className={runnerBadgeClass(t.runner)}>{t.runner}</span>
                    <span className="muted small">итер. {t.iteration}</span>
                  </div>
                </div>
                <div className="row space-between mt-xs muted small">
                  <span>
                    {t.total_completed_count !== undefined || t.remaining_count !== undefined
                      ? `✓ ${t.total_completed_count ?? 0} · ⏳ ${t.remaining_count ?? 0}`
                      : formatDate(t.updated_at)}
                  </span>
                  {t.questions_count > 0 && (
                    <span className="q-pill">? {t.questions_count}</span>
                  )}
                </div>
                {t.status === "RATE_LIMITED" && t.retry_at && (
                  <div className="muted small mt-xs">
                    повтор: {formatDate(t.retry_at)}
                  </div>
                )}
              </button>
            );
          })}
        </div>
      </aside>

      <main className="main">
        {toast && (
          <div className={`toast ${toast.type === "err" ? "toast-err" : "toast-ok"}`}>
            {toast.text}
          </div>
        )}

        {viewMode === "portfolio" ? (
          <PortfolioView
            tasks={tasks}
            usage={usageData}
            onSelectTask={(tid, tab) => openTask(tid, tab ?? "overview")}
            onOpenUsage={() => {
              setViewMode("usage");
              refreshUsage(false);
            }}
            onOpenCreate={openCreateModal}
          />
        ) : viewMode === "usage" ? (
          <UsageDashboard
            usage={usageData}
            loading={usageLoading}
            probingClaude={probingClaude}
            switchingRunner={switchingRunner}
            onRefresh={() => refreshUsage(true)}
            onProbeClaude={handleProbeClaude}
            onSetDefaultRunner={(r) =>
              handleSetDefaultRunner(
                r,
                runnersStatus?.default_model[r] ?? null,
                runnersStatus?.default_effort?.[r] ?? null
              )
            }
            onSelectTask={(tid) => openTask(tid, "overview")}
          />
        ) : !taskDetail || taskDetail.id !== selectedTaskId ? (
          <div className="empty-state">Выберите задачу слева</div>
        ) : (
          <>
            <header className="task-header">
              <div>
                <div className="row gap-sm align-center wrap">
                  <h2>{taskDetail.title || taskDetail.id}</h2>
                  {taskDetail.title && taskDetail.title !== taskDetail.id && (
                    <code className="chip">{taskDetail.id}</code>
                  )}
                  <span className={statusClass(taskDetail.status)}>
                    {getStatusMeta(taskDetail.status).label}
                  </span>
                  <span className={runnerBadgeClass(taskDetail.runner)}>
                    {runnerLabel(taskDetail.runner)}
                    {(taskDetail.model || taskDetail.effort)
                      ? ` (${[taskDetail.model, taskDetail.effort].filter(Boolean).join(", ")})`
                      : ""}
                  </span>
                  {taskDetail.status === "RATE_LIMITED" &&
                    taskDetail.rate_limited_runner &&
                    taskDetail.rate_limited_runner !== taskDetail.runner && (
                      <span className="badge badge-green">
                        Лимит {runnerLabel(taskDetail.rate_limited_runner)} · переключится на{" "}
                        {runnerLabel(taskDetail.runner)}
                      </span>
                    )}
                  {taskDetail.active_process && (
                    <span className="badge badge-blue">
                      Выполняется (PID {taskDetail.pids.join(", ") || "блокировка"})
                    </span>
                  )}
                </div>
                <div className="muted small mt-xs">
                  Итерация: {taskDetail.iteration} · Обновлено:{" "}
                  {formatDate(taskDetail.updated_at)} · Профиль: {taskDetail.profile}
                  {taskDetail.retry_at ? ` · Повтор после: ${formatDate(taskDetail.retry_at)}` : ""}
                </div>
              </div>

              <div className="row gap-xs align-center wrap">
                {taskDetail.id !== "pilot-001" && (
                  <>
                    <select
                      className="runner-select-compact"
                      title="ИИ для этой задачи"
                      disabled={switchingRunner || taskDetail.active_process}
                      value={taskDetail.configured_runner ?? ""}
                      onChange={(e) => {
                        const val = e.target.value as "" | RunnerId;
                        handleSetTaskRunner(taskDetail.id, val || null, null);
                      }}
                    >
                      <option value="">
                        ИИ: По умолчанию ({runnerLabel(runnersStatus?.default_runner ?? "codex")})
                      </option>
                      <option value="codex">ИИ: Codex</option>
                      <option value="claude">ИИ: Claude Code</option>
                    </select>
                    {taskDetail.configured_runner === "claude" && (
                      <>
                        <select
                          className="runner-select-compact"
                          title="Модель Claude Code для задачи"
                          disabled={switchingRunner || taskDetail.active_process}
                          value={taskDetail.model ?? ""}
                          onChange={(e) =>
                            handleSetTaskRunner(
                              taskDetail.id,
                              "claude",
                              e.target.value || null,
                              taskDetail.effort ?? null
                            )
                          }
                        >
                          <option value="">Модель: по умолчанию</option>
                          <option value="opus">opus</option>
                          <option value="sonnet">sonnet</option>
                          <option value="haiku">haiku</option>
                        </select>
                        <select
                          className="runner-select-compact"
                          title="Уровень рассуждения (effort) Claude Code"
                          disabled={switchingRunner || taskDetail.active_process}
                          value={taskDetail.effort ?? ""}
                          onChange={(e) =>
                            handleSetTaskRunner(
                              taskDetail.id,
                              "claude",
                              taskDetail.model ?? null,
                              e.target.value || null
                            )
                          }
                        >
                          <option value="">Глубина: по умолчанию</option>
                          <option value="low">{getEffortLabel("low")}</option>
                          <option value="medium">{getEffortLabel("medium")}</option>
                          <option value="high">{getEffortLabel("high")}</option>
                          <option value="xhigh">{getEffortLabel("xhigh")}</option>
                          <option value="max">{getEffortLabel("max")}</option>
                        </select>
                      </>
                    )}
                  </>
                )}
                <button
                  className="btn"
                  onClick={() => {
                    refreshTasks();
                    refreshTaskDetail(taskDetail.id);
                  }}
                >
                  Обновить
                </button>
                {(taskDetail.status === "ITERATION_LIMIT" ||
                  taskDetail.status === "NO_PROGRESS") && (
                  <button
                    className="btn btn-primary"
                    onClick={() => handleResumePaused()}
                    disabled={actionBusy || taskDetail.active_process}
                  >
                    {actionBusy ? "Возобновление…" : "Возобновить задачу"}
                  </button>
                )}
                <button
                  className="btn btn-primary"
                  onClick={handleWatch}
                  disabled={taskDetail.active_process}
                >
                  Запустить задачу
                </button>
                <button
                  className="btn btn-danger"
                  onClick={() => setConfirmStopOpen(true)}
                  disabled={!taskDetail.active_process}
                >
                  Остановить
                </button>
              </div>
            </header>

            <nav className="tabs">
              <button
                className={activeTab === "overview" ? "tab active" : "tab"}
                onClick={() => setActiveTab("overview")}
              >
                Прогресс и итог
              </button>
              <button
                className={activeTab === "questions" ? "tab active" : "tab"}
                onClick={() => setActiveTab("questions")}
              >
                Вопросы ({taskDetail.questions.filter((q) => !q.answered && !q.pending).length})
              </button>
              <button
                className={activeTab === "iterations" ? "tab active" : "tab"}
                onClick={() => setActiveTab("iterations")}
              >
                Итерации ({taskDetail.iterations.length})
              </button>
              <button
                className={activeTab === "reports" ? "tab active" : "tab"}
                onClick={() => setActiveTab("reports")}
              >
                Итоговый отчёт и Diff
              </button>
              <button
                className={activeTab === "stream" ? "tab active" : "tab"}
                onClick={() => setActiveTab("stream")}
              >
                Лог в реальном времени
              </button>
            </nav>

            <div className="tab-body">
              {activeTab === "overview" && (
                <TaskOverviewTab
                  task={taskDetail}
                  reports={reports}
                  reportsLoading={reportsLoading}
                  actionBusy={actionBusy}
                  onResolveApproval={handleResolveApproval}
                  onResumePaused={handleResumePaused}
                  onPublishMr={handlePublishMr}
                  onJumpTab={(tab, iterIdx) => {
                    if (iterIdx !== undefined) setSelectedIterIdx(iterIdx);
                    setActiveTab(tab);
                  }}
                />
              )}

              {activeTab === "questions" && (
                <div className="stack">
                  {taskDetail.approval_requests.length > 0 && (
                    <section className="card">
                      <h3>Запросы на одобрение / окружение</h3>
                      <div className="stack-sm mt-sm">
                        {taskDetail.approval_requests.map((req, idx) => {
                          const norm = normalizeApproval(req);
                          return (
                            <div key={idx} className="approval-card">
                              <div>{norm.title}</div>
                              {norm.details && (
                                <div className="muted small mt-xs">{norm.details}</div>
                              )}
                              {norm.command && (
                                <code className="small mt-xs" style={{ display: "block" }}>
                                  {norm.command}
                                </code>
                              )}
                              {taskDetail.approval_repeats?.[idx] && (
                                <div className="small mt-xs" style={{ color: "var(--warn, #d97706)" }}>
                                  Повторный запрос: похожий уже закрывали в итерации{" "}
                                  {taskDetail.approval_repeats[idx]?.iteration ?? "?"} с комментарием «
                                  {(taskDetail.approval_repeats[idx]?.note || "").slice(0, 160)}». Агент
                                  сообщает, что этого по-прежнему нет — проверьте, что среда реально доставлена.
                                </div>
                              )}
                            </div>
                          );
                        })}
                      </div>
                      {taskDetail.status === "WAITING_FOR_APPROVAL" && (
                        <div className="stack-sm mt-sm">
                          <div className="row gap-xs wrap">
                            <button
                              type="button"
                              className="btn"
                              disabled={actionBusy || taskDetail.active_process}
                              onClick={() =>
                                setApprovalNoteQ(
                                  "Запрошенная среда/логи сейчас не предоставляются. Продолжай реализацию всех доступных задач по уже данным ответам без этих проверок и фиксируй ограничения в отчёте."
                                )
                              }
                            >
                              Продолжить без этой среды
                            </button>
                            <button
                              type="button"
                              className="btn"
                              disabled={actionBusy || taskDetail.active_process}
                              onClick={() =>
                                setApprovalNoteQ(APPROVAL_PROVIDED_TEMPLATE)
                              }
                            >
                              Среда предоставлена
                            </button>
                          </div>
                          <div className="muted small">
                            Кнопки только заполняют комментарий для агента — сами они ничего не создают и не
                            доставляют. «Среда предоставлена» нажимайте после того, как файлы, доступы или
                            сервисы реально доставлены, и опишите, что именно, где и как пользоваться.
                          </div>
                          <textarea
                            rows={5}
                            placeholder="Укажите решение оператора для агента (что предоставлено или что выполнять без этой среды)..."
                            value={approvalNoteQ}
                            onChange={(e) => setApprovalNoteQ(e.target.value)}
                            disabled={actionBusy || taskDetail.active_process}
                          />
                          <div className="row gap-xs wrap">
                            <button
                              className="btn btn-primary"
                              disabled={
                                actionBusy ||
                                taskDetail.active_process ||
                                !approvalNoteQ.trim() ||
                                unfilledApprovalPlaceholders(approvalNoteQ).length > 0
                              }
                              title={
                                unfilledApprovalPlaceholders(approvalNoteQ).length > 0
                                  ? "Заполните поля шаблона: " + unfilledApprovalPlaceholders(approvalNoteQ).join(", ")
                                  : undefined
                              }
                              onClick={() => handleResolveApproval(approvalNoteQ)}
                            >
                              {actionBusy ? "Применение…" : "Закрыть согласование и продолжить"}
                            </button>
                          </div>
                        </div>
                      )}
                    </section>
                  )}

                  {taskDetail.questions.length === 0 ? (
                    <div className="card muted">Открытых вопросов нет.</div>
                  ) : (
                    taskDetail.questions.map((q) => {
                      const opts = normalizeOptions(q.options);
                      const key = taskDetail.id + "/" + q.id;
                      return (
                        <section key={key} className="card">
                          <div className="row space-between align-center">
                            <code className="qid">{q.id}</code>
                            <span className={q.answered ? "badge badge-green" : "badge badge-amber"}>
                              {q.pending ? "Ответ сохранён, ожидает применения" :
                                q.answered ? "Ответ применён" : "Ожидает ответа"}
                            </span>
                          </div>
                          <h3 className="mt-sm">{q.question}</h3>
                          {q.reason && <p className="muted mt-xs">{q.reason}</p>}

                          {q.recommendation && (
                            <div className="rec-box mt-sm">
                              <strong>Рекомендация:</strong> {q.recommendation}
                            </div>
                          )}

                          {q.blocked_tasks && q.blocked_tasks.length > 0 && (
                            <div className="row gap-xs wrap mt-sm">
                              <span className="muted small">Блокирует:</span>
                              {q.blocked_tasks.map((bt) => (
                                <span key={bt} className="chip">
                                  {bt}
                                </span>
                              ))}
                            </div>
                          )}

                          {q.conflict && (
                            <div className="rec-box mt-sm" role="alert">
                              Вопрос изменился. Проверьте и отправьте ответ заново.
                              <div>Предыдущий ответ — {q.conflict.answer}</div>
                            </div>
                          )}
                          {(q.answered || q.pending) && q.answer_data ? (
                            <div className="answered-box mt-sm">
                              <div>
                                <strong>Ответ:</strong> {q.answer_data.answer}
                              </div>
                              <div className="muted small">
                                {formatDate(q.answer_data.answered_at)}
                              </div>
                            </div>
                          ) : (
                            <div className="mt-md stack-sm">
                              {taskDetail.status === "RUNNING" && (
                                <p className="muted small">Ответ сохранится сразу. Текущая итерация продолжит работу без изменений.</p>
                              )}
                              {opts.length > 0 && (
                                <div className="options-grid">
                                  {opts.map((opt) => (
                                    <button
                                      key={opt.key}
                                      className="option-btn"
                                      disabled={sending[key]}
                                      onClick={() =>
                                        setAnswerDrafts((prev) => ({
                                          ...prev,
                                          [key]: opt.key,
                                        }))
                                      }
                                    >
                                      {opt.label}
                                    </button>
                                  ))}
                                </div>
                              )}
                              <textarea
                                rows={3}
                                placeholder="Введите свой ответ или выберите вариант выше…"
                                disabled={sending[key]}
                                value={answerDrafts[key] ?? ""}
                                onChange={(e) =>
                                  setAnswerDrafts((prev) => ({
                                    ...prev,
                                    [key]: e.target.value,
                                  }))
                                }
                              />
                              <div className="row gap-xs">
                                <button
                                  className="btn btn-primary"
                                  onClick={() => handleAnswer(q.id)}
                                  disabled={sending[key]}
                                >
                                  {sending[key] ? "Сохраняем…" : "Отправить ответ"}
                                </button>
                              </div>
                            </div>
                          )}
                        </section>
                      );
                    })
                  )}
                </div>
              )}

              {activeTab === "iterations" && (
                <div className="stack">
                  {taskDetail.iterations.length === 0 ? (
                    <div className="card muted">Итераций пока нет.</div>
                  ) : (
                    <>
                      <div className="row gap-xs wrap">
                        {taskDetail.iterations.map((it, idx) => (
                          <button
                            key={it.name}
                            className={`btn btn-sm ${
                              selectedIterIdx === idx ? "btn-primary" : ""
                            }`}
                            onClick={() => setSelectedIterIdx(idx)}
                          >
                            {it.name}
                            {it.runner ? ` [${it.runner}]` : ""}
                            {it.exit_code !== null ? ` (код ${it.exit_code})` : ""}
                          </button>
                        ))}
                      </div>

                      {currentIter?.result ? (
                        <div className="stack">
                          <section className="card">
                            <div className="row space-between">
                              <div className="row gap-xs align-center wrap">
                                <h3>{currentIter.name}</h3>
                                {currentIter.runner && (
                                  <span className={runnerBadgeClass(currentIter.runner)}>
                                    {runnerLabel(currentIter.runner)}
                                    {(currentIter.model || currentIter.effort)
                                      ? ` (${[currentIter.model, currentIter.effort].filter(Boolean).join(", ")})`
                                      : ""}
                                  </span>
                                )}
                                {currentIter.usage && currentIter.usage.total_tokens > 0 && (
                                  <span className="chip">
                                    Токены: {formatTokens(currentIter.usage.total_tokens)}
                                    {currentIter.usage.cached_tokens > 0
                                      ? ` (кэш ${formatTokens(currentIter.usage.cached_tokens)})`
                                      : ""}
                                    {currentIter.usage.cost_usd !== null
                                      ? ` · ${formatUsd(currentIter.usage.cost_usd)}`
                                      : ""}
                                    {currentIter.usage.duration_ms
                                      ? ` · ${formatDuration(currentIter.usage.duration_ms)}`
                                      : ""}
                                  </span>
                                )}
                              </div>
                              <span
                                className={statusClass(currentIter.result.status ?? "")}
                                title={currentIter.result.status}
                              >
                                {getStatusMeta(currentIter.result.status).label}
                              </span>
                            </div>
                            <p className="mt-sm">{currentIter.result.summary}</p>
                            {currentIter.result.next_step && (
                              <div className="rec-box mt-sm">
                                <strong>Следующий шаг:</strong> {currentIter.result.next_step}
                              </div>
                            )}
                          </section>

                          {currentIter.result.tests && currentIter.result.tests.length > 0 && (
                            <section className="card">
                              <h3>Тесты</h3>
                              <table className="table mt-sm">
                                <thead>
                                  <tr>
                                    <th>Тест</th>
                                    <th>Статус</th>
                                    <th>Детали</th>
                                  </tr>
                                </thead>
                                <tbody>
                                  {currentIter.result.tests.map((t, i) => (
                                    <tr key={i}>
                                      <td>
                                        <div>{t.name}</div>
                                        {t.command && (
                                          <code className="small muted">{t.command}</code>
                                        )}
                                      </td>
                                      <td>
                                        {(() => {
                                          const tm = getTestStatusMeta(t.status);
                                          return (
                                            <span className={tm.badgeClass} title={t.status}>
                                              {tm.label}
                                            </span>
                                          );
                                        })()}
                                      </td>
                                      <td className="small">{t.details}</td>
                                    </tr>
                                  ))}
                                </tbody>
                              </table>
                            </section>
                          )}

                          <div className="two-col">
                            <section className="card">
                              <h3>Выполнено</h3>
                              <ul className="list mt-xs">
                                {(currentIter.result.completed ?? []).map((c, i) => (
                                  <li key={i}>{c}</li>
                                ))}
                              </ul>
                            </section>
                            <section className="card">
                              <h3>Осталось</h3>
                              <ul className="list mt-xs">
                                {(currentIter.result.remaining ?? []).map((r, i) => (
                                  <li key={i}>{r}</li>
                                ))}
                              </ul>
                            </section>
                          </div>

                          {(currentIter.result.errors?.length ?? 0) > 0 && (
                            <section className="card">
                              <h3>Ошибки</h3>
                              <ul className="list mt-xs">
                                {currentIter.result.errors!.map((er, i) => (
                                  <li key={i} className="text-red">
                                    {er}
                                  </li>
                                ))}
                              </ul>
                            </section>
                          )}

                          {(currentIter.result.changed_files?.length ?? 0) > 0 && (
                            <section className="card">
                              <h3>
                                Изменённые файлы ({currentIter.result.changed_files!.length})
                              </h3>
                              <ul className="file-list mt-xs">
                                {currentIter.result.changed_files!.map((f) => (
                                  <li key={f}>
                                    <code>{f}</code>
                                  </li>
                                ))}
                              </ul>
                            </section>
                          )}
                        </div>
                      ) : (
                        <div className="card muted">
                          У {currentIter?.name} пока нет <code>result.json</code>.
                        </div>
                      )}
                    </>
                  )}
                </div>
              )}

              {activeTab === "reports" && (
                <div className="stack">
                  <section className="card">
                    <div className="row space-between align-center wrap gap-xs">
                      <h3>Сводный итоговый отчёт по задаче</h3>
                      <span className={getStatusMeta(taskDetail.status).badgeClass} title={taskDetail.status}>
                        {getStatusMeta(taskDetail.status).label}
                      </span>
                    </div>
                    <p className="muted small mt-xs">
                      {getStatusMeta(taskDetail.status).description}
                    </p>
                    {taskDetail.overview?.summary && (
                      <div className="summary-callout mt-sm">
                        <strong>Итоговая сводка:</strong> {taskDetail.overview.summary}
                      </div>
                    )}
                    {taskDetail.overview?.next_step && (
                      <div className="rec-box mt-sm">
                        <strong>Следующий шаг:</strong> {taskDetail.overview.next_step}
                      </div>
                    )}
                    <div className="kpi-grid mt-sm">
                      <div className="kpi-mini">
                        <span className="muted small">Выполнено пунктов</span>
                        <strong className="text-green">
                          {taskDetail.overview?.total_completed_count ?? 0}
                        </strong>
                      </div>
                      <div className="kpi-mini">
                        <span className="muted small">Осталось пунктов</span>
                        <strong>{taskDetail.overview?.remaining.length ?? 0}</strong>
                      </div>
                      <div className="kpi-mini">
                        <span className="muted small">Затронуто файлов</span>
                        <strong>{taskDetail.overview?.changed_files.length ?? 0}</strong>
                      </div>
                      <div className="kpi-mini">
                        <span className="muted small">Итераций / Токенов</span>
                        <strong>
                          {taskDetail.iteration} ·{" "}
                          {formatTokens(taskDetail.overview?.usage_summary.total_tokens ?? 0)}
                        </strong>
                      </div>
                    </div>
                    {taskDetail.overview?.tests_summary && (
                      <div className="row gap-xs wrap mt-sm small align-center">
                        <span className="muted">
                          Проверки ({taskDetail.overview.tests_summary.iteration}):
                        </span>
                        <span className="badge badge-green">
                          {taskDetail.overview.tests_summary.pass} пройдено
                        </span>
                        {taskDetail.overview.tests_summary.fail > 0 && (
                          <span className="badge badge-red">
                            {taskDetail.overview.tests_summary.fail} упало
                          </span>
                        )}
                        {taskDetail.overview.tests_summary.skip > 0 && (
                          <span className="badge badge-amber">
                            {taskDetail.overview.tests_summary.skip} пропущено
                          </span>
                        )}
                        {taskDetail.overview.tests_summary.not_run > 0 && (
                          <span className="badge badge-gray">
                            {taskDetail.overview.tests_summary.not_run} не запускались
                          </span>
                        )}
                      </div>
                    )}
                  </section>

                  <section className="card">
                    <div className="row space-between align-center wrap gap-xs">
                      <h3>Подробные отчёты из workspace</h3>
                      {reports && reports.files.length > 0 && (
                        <div className="row gap-xs align-center wrap">
                          <select
                            value={reports.selected ?? ""}
                            onChange={(e) =>
                              api
                                .getReports(taskDetail.id, e.target.value)
                                .then(setReports)
                            }
                          >
                            {reports.files.map((f) => (
                              <option key={f} value={f}>
                                {f}
                              </option>
                            ))}
                          </select>
                          {reports.selected && (
                            <a
                              className="btn btn-sm"
                              href={api.reportDownloadUrl(taskDetail.id, reports.selected)}
                              download
                            >
                              Скачать .md
                            </a>
                          )}
                        </div>
                      )}
                    </div>
                    {!reports || reportsLoading ? (
                      <p className="muted mt-sm">Загрузка отчёта…</p>
                    ) : reports.files.length === 0 ? (
                      <p className="muted mt-sm">
                        Отдельные Markdown-файлы отчёта в workspace не найдены — выше показана автоматическая сводка по итерациям.
                      </p>
                    ) : (
                      <div className="markdown-body mt-md">
                        <ReactMarkdown remarkPlugins={[remarkGfm]}>
                          {reports.content}
                        </ReactMarkdown>
                      </div>
                    )}
                  </section>

                  <section className="card">
                    <h3>Изменения в Git (status и diff)</h3>
                    {!gitInfo ? (
                      <p className="muted mt-sm">Загрузка git diff…</p>
                    ) : (
                      <div className="stack-sm mt-sm">
                        {gitInfo.error && (
                          <div className="alert-err">{gitInfo.error}</div>
                        )}
                        {gitInfo.status && (
                          <pre className="code-block">{gitInfo.status}</pre>
                        )}
                        {gitInfo.diff_stat && (
                          <pre className="code-block">{gitInfo.diff_stat}</pre>
                        )}
                        <pre className="diff-block">
                          {(gitInfo.diff || "Нет незакоммиченных изменений").split("\n").map((line, i) => {
                            const cls = line.startsWith("+")
                              ? "diff-add"
                              : line.startsWith("-")
                              ? "diff-del"
                              : line.startsWith("@@")
                              ? "diff-hunk"
                              : "";
                            return (
                              <div key={i} className={cls}>
                                {line}
                              </div>
                            );
                          })}
                        </pre>
                      </div>
                    )}
                  </section>
                </div>
              )}

              {activeTab === "stream" && (
                <section className="card">
                  <div className="row space-between align-center">
                    <h3>Лог в реальном времени (events.jsonl и supervisor.log)</h3>
                    <label className="row gap-xs align-center small">
                      <input
                        type="checkbox"
                        checked={autoScroll}
                        onChange={(e) => setAutoScroll(e.target.checked)}
                      />
                      Автопрокрутка
                    </label>
                  </div>
                  <div className="stream-box mt-sm">
                    {streamPackets.length === 0 ? (
                      <div className="muted">Ожидание событий…</div>
                    ) : (
                      streamPackets.map((pkt, i) => {
                        const parsed = parseEventLine(pkt);
                        return (
                          <div key={i} className={`stream-line stream-${parsed.kind}`}>
                            <div className="stream-meta">
                              <span>{parsed.title}</span>
                              <span>{pkt.receivedAt}</span>
                            </div>
                            <pre>{parsed.body}</pre>
                          </div>
                        );
                      })
                    )}
                    <div ref={streamEndRef} />
                  </div>
                </section>
              )}
            </div>
          </>
        )}
      </main>

      {helpOpen && (
        <div className="modal-backdrop">
          <div className="modal modal-lg stack">
            <div className="row space-between align-center">
              <h3>Справка по Voxspire Harness</h3>
              <button
                type="button"
                className="btn btn-sm btn-ghost"
                onClick={() => setHelpOpen(false)}
              >
                ✕
              </button>
            </div>

            <div className="help-section">
              <h4>Что такое «Проверить очередь» (ранее Tick) и «Авто: 60с»?</h4>
              <p className="small muted">
                Это один цикл планировщика очереди (<code>task_queue.py tick</code>). Он проверяет все задачи, находит следующую готовую задачу (<code>В очереди</code> или <code>Продолжается</code>), для которой выбранный ИИ не в лимите, и запускает её. На сервере также работает автоматический таймер каждые 60 секунд, а кнопка «Проверить очередь» позволяет запустить проверку немедленно вручную.
              </p>
            </div>

            <div className="help-section">
              <h4>Чем отличается «Запустить задачу» (ранее Watch) и статус очереди?</h4>
              <p className="small muted">
                <strong>Очередь: свободна / занята</strong> показывает, удерживается ли сейчас глобальная блокировка выполнения (<code>execution.lock</code>) одной из работающих задач. Кнопка <strong>«Запустить задачу»</strong> внутри карточки запускает цикл наблюдения именно для этой конкретной задачи (<code>supervisor.py watch</code>).
              </p>
            </div>

            <div className="help-section">
              <h4>Где смотреть выполненное, план и итоговый отчёт?</h4>
              <p className="small muted">
                На главном экране <strong>«Обзор задач»</strong> у каждой задачи сразу показаны блоки <strong>«Сделано»</strong>, <strong>«Предстоит сделать»</strong> и кнопка <strong>«Итоговый отчёт»</strong>. Внутри самой задачи вкладка <strong>«Прогресс и итог»</strong> показывает полную историю шагов и встроенный итоговый отчёт, а вкладка <strong>«Итоговый отчёт и Diff»</strong> — подробные отчёты из workspace и все изменения Git.
              </p>
            </div>

            <div className="help-section">
              <h4>Статусы задач</h4>
              <div className="stack-sm mt-xs">
                {Object.entries(STATUS_META).map(([key, info]) => (
                  <div key={key} className="row gap-sm align-center small">
                    <span className={info.badgeClass} style={{ minWidth: 180, textAlign: "center" }}>
                      {info.label}
                    </span>
                    <span className="muted">{info.description}</span>
                  </div>
                ))}
              </div>
            </div>

            <div className="row justify-end">
              <button className="btn btn-primary" onClick={() => setHelpOpen(false)}>
                Понятно
              </button>
            </div>
          </div>
        </div>
      )}

      {confirmStopOpen && (
        <div className="modal-backdrop">
          <div className="modal">
            <h3>Подтвердите остановку</h3>
            <p className="mt-sm muted">
              Отправить SIGTERM активному процессу задачи{" "}
              <strong>{taskDetail?.id}</strong> (PID{" "}
              {taskDetail?.pids.join(", ") || "active"})?
            </p>
            <div className="row gap-xs mt-md justify-end">
              <button className="btn" onClick={() => setConfirmStopOpen(false)}>
                Отмена
              </button>
              <button className="btn btn-danger" onClick={handleStopConfirmed}>
                Остановить процесс
              </button>
            </div>
          </div>
        </div>
      )}

      {createOpen && (
        <div className="modal-backdrop">
          <form className="modal modal-lg stack" onSubmit={handleCreateTask}>
            <div className="row space-between align-center">
              <h3>Создать новую задачу</h3>
              <button
                type="button"
                className="btn btn-sm btn-ghost"
                onClick={() => setCreateOpen(false)}
              >
                ✕
              </button>
            </div>

            <label className="stack-sm">
              <span className="small">Task ID (латиница, цифры, `-`, `_`)</span>
              <input
                value={newTaskId}
                onChange={(e) => setNewTaskId(e.target.value)}
                placeholder="feature-name-20261215"
                pattern="[a-z0-9][a-z0-9_-]{0,63}"
                required
              />
            </label>

            <label className="stack-sm">
              <span className="small">Workspace исполнителя (voxspire-agent)</span>
              <select
                value={newTaskMode}
                onChange={(e) =>
                  setNewTaskMode(e.target.value as "clone_from" | "existing")
                }
              >
                <option value="clone_from">
                  Клонировать из существующего workspace (без remote)
                </option>
                <option value="existing">
                  Использовать уже подготовленный /var/lib/voxspire-agent/workspace/&lt;task-id&gt;
                </option>
              </select>
            </label>

            {newTaskMode === "clone_from" && (
              <label className="stack-sm">
                <span className="small">Исходный workspace для клонирования</span>
                <select
                  value={sourceWorkspace}
                  onChange={(e) => setSourceWorkspace(e.target.value)}
                  required
                >
                  {workspaces.map((ws) => (
                    <option key={ws} value={ws}>
                      {ws}
                    </option>
                  ))}
                </select>
              </label>
            )}

            <label className="stack-sm">
              <span className="small">ИИ исполнитель</span>
              <select
                value={newTaskRunner}
                onChange={(e) => setNewTaskRunner(e.target.value as "" | RunnerId)}
              >
                <option value="">
                  По умолчанию ({runnerLabel(runnersStatus?.default_runner ?? "codex")})
                </option>
                <option value="codex">Codex</option>
                <option value="claude">Claude Code</option>
              </select>
            </label>

            <div className="stack-sm">
              <div className="row space-between align-center">
                <span className="small">Постановка задачи (Markdown)</span>
                <label className="btn btn-sm" style={{ cursor: "pointer" }}>
                  Загрузить .md
                  <input
                    type="file"
                    accept=".md,.txt,text/markdown"
                    style={{ display: "none" }}
                    onChange={(e) => {
                      const file = e.target.files?.[0];
                      if (!file) return;
                      file.text().then((txt) => setNewTaskMarkdown(txt));
                    }}
                  />
                </label>
              </div>
              <textarea
                rows={10}
                value={newTaskMarkdown}
                onChange={(e) => setNewTaskMarkdown(e.target.value)}
                placeholder="# Задача&#10;&#10;Опишите цель, ограничения и критерии приёмки…"
                required
              />
            </div>

            <div className="row gap-xs justify-end">
              <button
                type="button"
                className="btn"
                onClick={() => setCreateOpen(false)}
                disabled={creatingTask}
              >
                Отмена
              </button>
              <button
                type="submit"
                className="btn btn-primary"
                disabled={creatingTask}
              >
                {creatingTask ? "Создание…" : "Создать задачу"}
              </button>
            </div>
          </form>
        </div>
      )}
    </div>
  );
}
