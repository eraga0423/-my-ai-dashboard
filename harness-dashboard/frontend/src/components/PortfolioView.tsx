import { useMemo, useState } from "react";
import type { TaskSummary, UsageDashboardResponse } from "../types";
import {
  formatShortDate,
  formatTokens,
  formatUsd,
  getStatusMeta,
  runnerBadgeClass,
  runnerLabel,
} from "../utils";

type FilterKey = "all" | "attention" | "done" | "paused";

interface PortfolioViewProps {
  tasks: TaskSummary[];
  usage: UsageDashboardResponse | null;
  onSelectTask: (taskId: string, tab?: "overview" | "questions" | "reports") => void;
  onOpenUsage: () => void;
  onOpenCreate: () => void;
}

export function PortfolioView({
  tasks,
  usage,
  onSelectTask,
  onOpenUsage,
  onOpenCreate,
}: PortfolioViewProps) {
  const [filter, setFilter] = useState<FilterKey>("all");

  const stats = useMemo(() => {
    let attention = 0;
    let done = 0;
    let active = 0;
    let totalTokens = 0;
    for (const t of tasks) {
      const grp = getStatusMeta(t.status).group;
      if (grp === "attention") attention++;
      else if (grp === "done") done++;
      else if (grp === "active") active++;
      totalTokens += t.usage_summary?.total_tokens ?? 0;
    }
    return {
      total: tasks.length,
      attention,
      done,
      active,
      totalTokens: usage?.totals.total_tokens ?? totalTokens,
    };
  }, [tasks, usage]);

  const filteredTasks = useMemo(() => {
    if (filter === "all") return tasks;
    return tasks.filter((t) => {
      const grp = getStatusMeta(t.status).group;
      if (filter === "attention") return grp === "attention" || t.questions_count > 0;
      if (filter === "done") return grp === "done";
      return grp === "paused" || grp === "active";
    });
  }, [tasks, filter]);

  return (
    <div className="page-body stack">
      <header className="page-header">
        <div>
          <h1>Обзор задач: что сделано и что предстоит</h1>
          <p className="muted small mt-xs">
            Сводка прогресса по всем задачам Harness — выполненные шаги, остаток плана, итоговые отчёты и следующие действия.
          </p>
        </div>
        <div className="row gap-xs wrap">
          <button className="btn" onClick={onOpenUsage}>
            Лимиты и токены ИИ
          </button>
          <button className="btn btn-primary" onClick={onOpenCreate}>
            + Новая задача
          </button>
        </div>
      </header>

      <div className="kpi-grid">
        <div className="kpi-card">
          <div className="kpi-label">Всего задач</div>
          <div className="kpi-value">{stats.total}</div>
          <div className="kpi-sub">
            {stats.active > 0 ? `${stats.active} в работе` : "активных запусков сейчас нет"}
          </div>
        </div>
        <div className="kpi-card">
          <div className="kpi-label">Требуют вашего решения</div>
          <div className="kpi-value text-amber">{stats.attention}</div>
          <div className="kpi-sub">вопросы, согласования или лимит</div>
        </div>
        <div className="kpi-card">
          <div className="kpi-label">Готово / к проверке</div>
          <div className="kpi-value text-green">{stats.done}</div>
          <div className="kpi-sub">можно проверять отчёт и изменения</div>
        </div>
        <button className="kpi-card kpi-card-btn" onClick={onOpenUsage}>
          <div className="kpi-label">Токенов израсходовано</div>
          <div className="kpi-value">{formatTokens(stats.totalTokens)}</div>
          <div className="kpi-sub">нажмите для деталей и квот →</div>
        </button>
      </div>

      <div className="row gap-xs wrap">
        <button
          className={`btn btn-sm ${filter === "all" ? "btn-primary" : ""}`}
          onClick={() => setFilter("all")}
        >
          Все ({tasks.length})
        </button>
        <button
          className={`btn btn-sm ${filter === "attention" ? "btn-primary" : ""}`}
          onClick={() => setFilter("attention")}
        >
          Требуют внимания ({stats.attention})
        </button>
        <button
          className={`btn btn-sm ${filter === "done" ? "btn-primary" : ""}`}
          onClick={() => setFilter("done")}
        >
          Готово / К проверке ({stats.done})
        </button>
        <button
          className={`btn btn-sm ${filter === "paused" ? "btn-primary" : ""}`}
          onClick={() => setFilter("paused")}
        >
          На паузе / В очереди
        </button>
      </div>

      {filteredTasks.length === 0 ? (
        <div className="card muted">Нет задач в выбранной категории.</div>
      ) : (
        <div className="stack">
          {filteredTasks.map((t) => {
            const meta = getStatusMeta(t.status);
            const completedList = t.latest_completed ?? [];
            const remainingList = t.latest_remaining ?? [];
            const totalDone = t.total_completed_count ?? completedList.length;
            const totalRem = t.remaining_count ?? remainingList.length;
            const totalSteps = totalDone + totalRem;
            const progressPct = totalSteps > 0 ? Math.round((totalDone / totalSteps) * 100) : 0;
            const ts = t.tests_summary;

            return (
              <section key={t.id} className="card portfolio-card">
                <div className="row space-between align-start gap-sm wrap">
                  <div>
                    <div className="row gap-xs align-center wrap">
                      <h2 className="portfolio-title">{t.title || t.id}</h2>
                      <code className="chip">{t.id}</code>
                    </div>
                    <div className="row gap-xs align-center wrap mt-xs">
                      <span className={meta.badgeClass} title={t.status}>
                        {meta.label}
                      </span>
                      <span className={runnerBadgeClass(t.runner)}>
                        {runnerLabel(t.runner)}
                        {t.model || t.effort
                          ? ` (${[t.model, t.effort].filter(Boolean).join(", ")})`
                          : ""}
                      </span>
                      <span className="muted small">
                        Итераций: {t.iteration} · Обновлено: {formatShortDate(t.updated_at)}
                      </span>
                      {t.active_process && (
                        <span className="badge badge-blue">Работает сейчас</span>
                      )}
                    </div>
                  </div>
                  <div className="row gap-xs wrap">
                    {t.questions_count > 0 && (
                      <button
                        className="btn btn-sm btn-primary"
                        onClick={() => onSelectTask(t.id, "questions")}
                      >
                        Ответить ({t.questions_count})
                      </button>
                    )}
                    <button
                      className="btn btn-sm"
                      onClick={() => onSelectTask(t.id, "reports")}
                    >
                      Итоговый отчёт
                    </button>
                    <button
                      className="btn btn-sm"
                      onClick={() => onSelectTask(t.id, "overview")}
                    >
                      Открыть задачу →
                    </button>
                  </div>
                </div>

                {totalSteps > 0 && (
                  <div className="mt-sm">
                    <div className="row space-between small muted">
                      <span>
                        Прогресс: {totalDone} выполнено · {totalRem} осталось
                      </span>
                      <span>{progressPct}%</span>
                    </div>
                    <div className="progress-track mt-xs">
                      <div
                        className={`progress-fill ${totalRem === 0 ? "progress-green" : "progress-blue"}`}
                        style={{ width: `${Math.max(4, progressPct)}%` }}
                      />
                    </div>
                  </div>
                )}

                {t.latest_summary && (
                  <p className="portfolio-summary mt-sm">{t.latest_summary}</p>
                )}

                {t.merge_requests && t.merge_requests.length > 0 && (
                  <div className="mr-strip mt-sm">
                    <span className="small muted">Merge Requests:</span>
                    <div className="row gap-xs wrap">
                      {t.merge_requests.map((mr, idx) =>
                        mr.url ? (
                          <a
                            key={`${mr.repo}-${idx}`}
                            href={mr.url}
                            target="_blank"
                            rel="noopener noreferrer"
                            className="mr-link"
                            title={`${mr.source_branch} → ${mr.target_branch}`}
                          >
                            {mr.draft ? "Draft " : ""}
                            {mr.iid ? `!${mr.iid} · ` : ""}
                            {mr.repo} ↗
                          </a>
                        ) : (
                          <span
                            key={`${mr.repo}-${idx}`}
                            className={`badge ${mr.status === "error" ? "badge-red" : "badge-muted"}`}
                            title={mr.error || mr.status}
                          >
                            {mr.repo}: {mr.status === "error" ? "ошибка MR" : mr.status}
                          </span>
                        )
                      )}
                    </div>
                  </div>
                )}

                <div className="two-col mt-md">
                  <div className="roadmap-box roadmap-done">
                    <div className="roadmap-head">
                      <span>Сделано</span>
                      <span className="badge badge-green">{totalDone}</span>
                    </div>
                    {completedList.length === 0 ? (
                      <p className="muted small mt-xs">Зафиксированных пунктов пока нет.</p>
                    ) : (
                      <>
                        <ul className="list small mt-xs">
                          {completedList.map((item, idx) => (
                            <li key={idx}>{item}</li>
                          ))}
                        </ul>
                        {totalDone > completedList.length && (
                          <button
                            className="link-btn small mt-xs"
                            onClick={() => onSelectTask(t.id, "overview")}
                          >
                            + ещё {totalDone - completedList.length} пунктов — посмотреть все
                          </button>
                        )}
                      </>
                    )}
                  </div>

                  <div className="roadmap-box roadmap-plan">
                    <div className="roadmap-head">
                      <span>Предстоит сделать</span>
                      <span className="badge badge-blue">{totalRem}</span>
                    </div>
                    {remainingList.length === 0 ? (
                      <p className="muted small mt-xs">
                        {t.status === "COMPLETED"
                          ? "Все запланированные пункты выполнены."
                          : "Незакрытых пунктов не указано."}
                      </p>
                    ) : (
                      <>
                        <ul className="list small mt-xs">
                          {remainingList.map((item, idx) => (
                            <li key={idx}>{item}</li>
                          ))}
                        </ul>
                        {totalRem > remainingList.length && (
                          <button
                            className="link-btn small mt-xs"
                            onClick={() => onSelectTask(t.id, "overview")}
                          >
                            + ещё {totalRem - remainingList.length} пунктов — посмотреть все
                          </button>
                        )}
                      </>
                    )}
                  </div>
                </div>

                {t.latest_next_step && (
                  <div className="rec-box mt-sm">
                    <strong>Следующий шаг:</strong> {t.latest_next_step}
                  </div>
                )}

                <div className="row space-between align-center wrap gap-xs mt-sm muted small">
                  <div className="row gap-sm wrap">
                    {ts && (
                      <span>
                        Проверки ({ts.iteration}):{" "}
                        <strong className="text-green">{ts.pass} пройдено</strong>
                        {ts.fail > 0 && (
                          <>
                            {" · "}
                            <strong className="text-red">{ts.fail} упало</strong>
                          </>
                        )}
                        {ts.not_run + ts.skip > 0 && ` · ${ts.not_run + ts.skip} не запускались`}
                      </span>
                    )}
                  </div>
                  <div className="row gap-sm">
                    <span>Токенов: {formatTokens(t.usage_summary?.total_tokens ?? 0)}</span>
                    {t.usage_summary?.cost_usd !== null &&
                      t.usage_summary?.cost_usd !== undefined && (
                        <span>Claude: {formatUsd(t.usage_summary.cost_usd)}</span>
                      )}
                  </div>
                </div>
              </section>
            );
          })}
        </div>
      )}
    </div>
  );
}
