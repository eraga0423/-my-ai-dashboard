import type { ApprovalRequest, RunnerId } from "./types";

export interface StatusMeta {
  label: string;
  description: string;
  badgeClass: string;
  group: "attention" | "active" | "done" | "paused";
}

export const STATUS_META: Record<string, StatusMeta> = {
  RUNNING: {
    label: "Выполняется",
    description: "ИИ сейчас работает над этой задачей в фоновом процессе.",
    badgeClass: "badge badge-blue",
    group: "active",
  },
  CONTINUE: {
    label: "Продолжается",
    description: "Задача готова к следующей итерации и ждёт запуска.",
    badgeClass: "badge badge-blue",
    group: "active",
  },
  QUEUED: {
    label: "В очереди",
    description: "Задача поставлена в очередь и ещё не запускалась.",
    badgeClass: "badge badge-gray",
    group: "paused",
  },
  WAITING_FOR_ANSWERS: {
    label: "Ждёт ваших ответов",
    description: "ИИ остановился, чтобы уточнить у вас решение по открытым вопросам.",
    badgeClass: "badge badge-amber",
    group: "attention",
  },
  WAITING_FOR_APPROVAL: {
    label: "Нужно согласование / среда",
    description: "ИИ запросил действие или окружение, которое недоступно внутри песочницы.",
    badgeClass: "badge badge-amber",
    group: "attention",
  },
  RATE_LIMITED: {
    label: "Лимит ИИ",
    description: "Достигнута квота выбранного ИИ — можно переключить ИИ или дождаться сброса.",
    badgeClass: "badge badge-amber",
    group: "attention",
  },
  NO_PROGRESS: {
    label: "Остановлена (готова к проверке)",
    description: "Агент завершил код и больше не видит изменений без проверки или развёртывания со стороны владельца.",
    badgeClass: "badge badge-amber",
    group: "done",
  },
  READY_FOR_REVIEW: {
    label: "Готова к проверке",
    description: "Агент считает задачу готовой к просмотру отчёта, изменений в Git и слиянию.",
    badgeClass: "badge badge-green",
    group: "done",
  },
  COMPLETED: {
    label: "Завершено",
    description: "Задача полностью выполнена и принята.",
    badgeClass: "badge badge-green",
    group: "done",
  },
  ITERATION_LIMIT: {
    label: "Достигнут лимит итераций",
    description: "Закончился лимит итераций запуска; часть работы уже сделана, остаток ждёт продолжения.",
    badgeClass: "badge badge-red",
    group: "paused",
  },
  RETRY_LIMIT: {
    label: "Превышен лимит повторов",
    description: "Несколько попыток подряд завершились ошибкой или лимитом.",
    badgeClass: "badge badge-red",
    group: "attention",
  },
  ERROR: {
    label: "Ошибка",
    description: "Последний запуск завершился со сбоем — проверьте итерацию и логи.",
    badgeClass: "badge badge-red",
    group: "attention",
  },
};

export function getStatusMeta(status: string | null | undefined): StatusMeta {
  const key = String(status || "QUEUED");
  return (
    STATUS_META[key] ?? {
      label: key,
      description: "Текущее состояние задачи.",
      badgeClass: "badge badge-gray",
      group: "paused",
    }
  );
}

export function statusClass(status: string): string {
  if (status === "PASS") return "badge badge-green";
  if (status === "FAIL") return "badge badge-red";
  if (status === "SKIP") return "badge badge-amber";
  if (status === "NOT_RUN") return "badge badge-gray";
  return getStatusMeta(status).badgeClass;
}

export function formatDate(iso: string | null | undefined): string {
  if (!iso) return "—";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleString("ru-RU", {
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
  });
}

export function formatShortDate(iso: string | null | undefined): string {
  if (!iso) return "—";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleString("ru-RU", {
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
  });
}

export function formatCountdown(iso: string | null | undefined): string {
  if (!iso) return "—";
  const target = new Date(iso).getTime();
  if (Number.isNaN(target)) return "—";
  const diffSec = Math.floor((target - Date.now()) / 1000);
  if (diffSec <= 0) return "сброшено";
  const days = Math.floor(diffSec / 86400);
  const hours = Math.floor((diffSec % 86400) / 3600);
  const mins = Math.floor((diffSec % 3600) / 60);
  if (days > 0) return `через ${days} д ${hours} ч`;
  if (hours > 0) return `через ${hours} ч ${mins} мин`;
  return `через ${Math.max(1, mins)} мин`;
}

export function formatTokens(n: number | null | undefined): string {
  const val = Number(n ?? 0);
  if (!Number.isFinite(val) || val <= 0) return "0";
  if (val >= 1_000_000_000) return `${(val / 1_000_000_000).toFixed(2)}B`;
  if (val >= 1_000_000) return `${(val / 1_000_000).toFixed(2)}M`;
  if (val >= 10_000) return `${Math.round(val / 1000)}K`;
  if (val >= 1_000) return `${(val / 1_000).toFixed(1)}K`;
  return val.toLocaleString("ru-RU");
}

export function formatTokensExact(n: number | null | undefined): string {
  const val = Number(n ?? 0);
  if (!Number.isFinite(val)) return "0";
  return Math.round(val).toLocaleString("ru-RU");
}

export function formatUsd(n: number | null | undefined): string {
  if (n === null || n === undefined || !Number.isFinite(n)) return "—";
  if (n === 0) return "$0.00";
  if (n < 0.01) return `$${n.toFixed(4)}`;
  return `$${n.toFixed(2)}`;
}

export function formatDuration(ms: number | null | undefined): string {
  if (!ms || !Number.isFinite(ms)) return "—";
  const sec = Math.round(ms / 1000);
  if (sec < 60) return `${sec} с`;
  const min = Math.floor(sec / 60);
  const rem = sec % 60;
  return `${min} мин ${rem} с`;
}

export function runnerLabel(runner: RunnerId | string | null | undefined): string {
  return runner === "claude" ? "Claude Code" : "Codex";
}

export function runnerBadgeClass(runner: RunnerId | string | null | undefined): string {
  return runner === "claude" ? "badge badge-purple" : "badge badge-blue";
}

/** Поля шаблона «Среда предоставлена»; те же строки проверяет бэкенд (APPROVAL_TEMPLATE_PLACEHOLDERS). */
export const APPROVAL_TEMPLATE_PLACEHOLDERS = ["<что именно>", "<путь или доступ>", "<команды или порядок>"];

export const APPROVAL_PROVIDED_TEMPLATE =
  "Предоставлено: <что именно>.\nГде: <путь или доступ>.\nКак использовать: <команды или порядок>.\n" +
  "Продолжай выполнение и проверки; если чего-то ещё не хватает — запиши точную причину в отчёт и продолжай остальную работу.";

export function unfilledApprovalPlaceholders(note: string): string[] {
  return APPROVAL_TEMPLATE_PLACEHOLDERS.filter((ph) => note.includes(ph));
}

export function normalizeApproval(item: ApprovalRequest): {
  title: string;
  details?: string;
  command?: string;
} {
  if (typeof item === "string") {
    return { title: item };
  }
  const title =
    String(item.action ?? item.reason ?? item.summary ?? item.id ?? "Запрос на одобрение");
  const details =
    item.action && item.reason ? String(item.reason) : undefined;
  const command = item.command ? String(item.command) : undefined;
  return { title, details, command };
}

export function getTestStatusMeta(status: string | null | undefined): {
  label: string;
  badgeClass: string;
} {
  const key = String(status || "").toUpperCase();
  if (key === "PASS") return { label: "Пройдено", badgeClass: "badge badge-green" };
  if (key === "FAIL") return { label: "Упало", badgeClass: "badge badge-red" };
  if (key === "SKIP") return { label: "Пропущено", badgeClass: "badge badge-amber" };
  if (key === "NOT_RUN") return { label: "Не запускалось", badgeClass: "badge badge-gray" };
  return { label: String(status || "Неизвестно"), badgeClass: "badge badge-gray" };
}

export function getQuotaWindowStatusLabel(status: string | null | undefined): string {
  const key = String(status || "").toLowerCase();
  if (key === "allowed") return "Доступно";
  if (key === "allowed_warning" || key === "warning") return "Близко к лимиту";
  if (key === "rejected") return "Лимит исчерпан";
  if (key === "cooldown") return "Охлаждение (лимит)";
  if (key === "expired") return "Окно обнулилось";
  return status ? String(status) : "Неизвестно";
}

export function getOverageLabel(
  status: string | null | undefined,
  reason: string | null | undefined,
  isUsing: boolean | null | undefined
): string {
  if (isUsing) return "Используется сверхлимит";
  const r = String(reason || "").toLowerCase();
  if (r === "org_level_disabled") return "Отключён на уровне организации";
  if (r === "disabled") return "Отключён";
  const s = String(status || "").toLowerCase();
  if (s === "rejected") return reason ? `Недоступен (${reason})` : "Недоступен";
  if (s === "allowed") return "Разрешён";
  return status ? String(status) : "—";
}

export function getPlanLabel(plan: string | null | undefined): string {
  if (!plan) return "";
  const p = plan.trim().toLowerCase();
  if (p === "plus") return "ChatGPT Plus";
  if (p === "pro") return "ChatGPT Pro";
  if (p === "team") return "Claude Team";
  if (p === "max") return "Claude Max";
  if (p === "enterprise") return "Claude Enterprise";
  return plan;
}

export function getEffortLabel(effort: string | null | undefined): string {
  if (!effort) return "По умолчанию";
  const e = effort.trim().toLowerCase();
  if (e === "low") return "Низкая (low)";
  if (e === "medium") return "Средняя (medium)";
  if (e === "high") return "Высокая (high)";
  if (e === "xhigh") return "Очень высокая (xhigh)";
  if (e === "max") return "Максимум (max)";
  return effort;
}

export function getRateLimitSourceLabel(source: string | null | undefined): string {
  if (source === "rate-limit.json") return "Остановка по лимиту";
  if (source === "rate_limit_event") return "Событие лимита Claude";
  return source || "—";
}

export function getWindowShortLabel(key: string): string {
  if (key === "five_hour") return "5ч";
  if (key === "seven_day") return "7д";
  if (key === "seven_day_opus") return "7д Opus";
  if (key === "seven_day_sonnet") return "7д Sonnet";
  if (key === "seven_day_oauth_apps") return "7д OAuth";
  if (key === "seven_day_cowork") return "7д Cowork";
  if (key === "overage") return "Сверхлимит";
  if (key === "cooldown") return "Лимит";
  return key;
}
