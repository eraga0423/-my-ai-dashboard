import { useState } from "react";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import type { ReportsResponse, TaskDetail } from "../types";
import {
  formatShortDate,
  formatTokens,
  formatTokensExact,
  formatUsd,
  getStatusMeta,
  getTestStatusMeta,
  normalizeApproval,
  runnerBadgeClass,
  runnerLabel,
} from "../utils";

interface TaskOverviewTabProps {
  task: TaskDetail;
  reports: ReportsResponse | null;
  reportsLoading?: boolean;
  actionBusy?: boolean;
  onResolveApproval?: (note: string) => Promise<void>;
  onResumePaused?: (note?: string) => Promise<void>;
  onPublishMr?: () => Promise<void>;
  onJumpTab: (tab: "questions" | "iterations" | "reports" | "stream", iterIdx?: number) => void;
}

export function TaskOverviewTab({
  task,
  reports,
  reportsLoading,
  actionBusy,
  onResolveApproval,
  onResumePaused,
  onPublishMr,
  onJumpTab,
}: TaskOverviewTabProps) {
  const [showAllHistory, setShowAllHistory] = useState(false);
  const [showPlanMd, setShowPlanMd] = useState(false);
  const [showFiles, setShowFiles] = useState(false);
  const [approvalNote, setApprovalNote] = useState("");
  const [resumeNote, setResumeNote] = useState("");

  const ov = task.overview;
  const meta = getStatusMeta(task.status);
  const isDoneGroup = meta.group === "done";
  const [showReportPreview, setShowReportPreview] = useState(isDoneGroup);

  const openQuestions = task.questions.filter((q) => !q.answered && !q.pending);
  const ts = ov?.tests_summary;
  const usage = ov?.usage_summary;
  const mergeRequests = task.merge_requests ?? [];
  const mrPublish = task.mr_publish ?? null;
  const canPublishMr =
    Boolean(onPublishMr) &&
    task.status !== "RUNNING" &&
    task.status !== "QUEUED";
  const showMrCard =
    mergeRequests.length > 0 ||
    mrPublish !== null ||
    task.status === "READY_FOR_REVIEW" ||
    task.status === "COMPLETED" ||
    task.status === "WAITING_FOR_APPROVAL" ||
    task.status === "NO_PROGRESS" ||
    task.status === "ITERATION_LIMIT";

  const doneCount = ov?.total_completed_count ?? 0;
  const remCount = ov?.remaining.length ?? 0;
  const totalSteps = doneCount + remCount;
  const progressPct = totalSteps > 0 ? Math.round((doneCount / totalSteps) * 100) : 0;

  const latestCompleted = ov?.completed_latest ?? [];
  const historyItems = ov?.completed_history ?? [];
  const inlineHistoryCount = latestCompleted.length < 3 ? Math.min(6, historyItems.length) : 0;
  const inlineHistory = historyItems.slice(0, inlineHistoryCount);
  const extraHistory = historyItems.slice(inlineHistoryCount);

  return (
    <div className="stack">
      <section className="status-banner">
        <div className="row space-between align-center wrap gap-sm">
          <div>
            <div className="row gap-xs align-center wrap">
              <span className={meta.badgeClass} title={task.status}>
                {meta.label}
              </span>
              {ov?.latest_result_iteration && (
                <span className="muted small">
                  · Последний итог: {ov.latest_result_iteration}
                </span>
              )}
            </div>
            <p className="mt-xs">{meta.description}</p>
          </div>
          <div className="row gap-xs wrap">
            {openQuestions.length > 0 && (
              <button
                className="btn btn-sm btn-primary"
                onClick={() => onJumpTab("questions")}
              >
                Ответить на вопросы ({openQuestions.length})
              </button>
            )}
            <button className="btn btn-sm" onClick={() => onJumpTab("reports")}>
              Итоговый отчёт и Diff
            </button>
          </div>
        </div>

        {totalSteps > 0 && (
          <div className="mt-sm">
            <div className="row space-between small muted">
              <span>
                Прогресс плана: <strong className="text-green">выполнено {doneCount}</strong> ·{" "}
                <strong>осталось {remCount}</strong>
              </span>
              <span>
                <strong>{progressPct}%</strong>
              </span>
            </div>
            <div className="progress-track mt-xs">
              <div
                className={`progress-fill ${remCount === 0 ? "progress-green" : "progress-blue"}`}
                style={{ width: `${Math.max(4, progressPct)}%` }}
              />
            </div>
          </div>
        )}

        {ov?.summary && (
          <div className="mt-sm summary-callout">
            <strong>Текущая сводка:</strong> {ov.summary}
          </div>
        )}
      </section>

      {showMrCard && (
        <section className="card">
          <div className="row space-between align-center wrap gap-xs">
            <div>
              <h3>Merge Requests (GitLab)</h3>
              {mrPublish?.updated_at && (
                <div className="muted small mt-xs">
                  Обновлено: {formatShortDate(mrPublish.updated_at)}
                  {mrPublish.trigger === "auto" ? " · автоматически" : " · вручную"}
                </div>
              )}
            </div>
            {canPublishMr && (
              <button
                type="button"
                className="btn btn-sm btn-primary"
                disabled={actionBusy || task.active_process}
                onClick={() => onPublishMr?.()}
              >
                {actionBusy
                  ? "Публикация MR…"
                  : mergeRequests.some((m) => Boolean(m.url))
                  ? "Обновить Draft MR"
                  : "Подготовить Draft MR"}
              </button>
            )}
          </div>

          {mrPublish?.error && (
            <div className="rec-box mt-sm">
              <strong>Статус публикации MR ({mrPublish.status}):</strong> {mrPublish.error}
            </div>
          )}

          {mergeRequests.length === 0 ? (
            <p className="muted small mt-sm">
              {mrPublish?.status === "not_configured"
                ? "Настройте GITLAB_TOKEN в secrets/gitlab.env на сервере Harness, чтобы MR создавались автоматически."
                : "MR ещё не созданы. Они создаются автоматически при переходе в READY_FOR_REVIEW (при 0 упавших тестов) или по кнопке выше."}
            </p>
          ) : (
            <div className="stack-sm mt-sm">
              {mergeRequests.map((mr, idx) => (
                <div key={`${mr.repo}-${idx}`} className="mr-row">
                  <div className="row gap-xs align-center wrap">
                    <strong>{mr.repo}</strong>
                    {mr.draft && <span className="badge badge-blue">Draft</span>}
                    {mr.url ? (
                      <a
                        href={mr.url}
                        target="_blank"
                        rel="noopener noreferrer"
                        className="mr-link"
                      >
                        {mr.iid ? `!${mr.iid}` : "Открыть MR"} ↗
                      </a>
                    ) : (
                      <span
                        className={`badge ${mr.status === "error" ? "badge-red" : "badge-muted"}`}
                      >
                        {mr.status}
                      </span>
                    )}
                  </div>
                  <div className="muted small mt-xs">
                    <code>{mr.source_branch}</code> → <code>{mr.target_branch}</code>
                    {typeof mr.changed_files === "number" && mr.changed_files > 0
                      ? ` · файлов: ${mr.changed_files}`
                      : ""}
                  </div>
                  {mr.error && <div className="text-red small mt-xs">{mr.error}</div>}
                </div>
              ))}
            </div>
          )}
        </section>
      )}

      {(task.status === "ITERATION_LIMIT" || task.status === "NO_PROGRESS") && onResumePaused && (
        <section className="card">
          <h3>
            {task.status === "ITERATION_LIMIT"
              ? "Задача на паузе: достигнут прежний лимит итераций"
              : "Задача на паузе: три итерации без нового прогресса"}
          </h3>
          <p className="muted small mt-xs">
            {task.status === "ITERATION_LIMIT"
              ? "Общий лимит итераций уже снят — можно вернуть задачу в очередь с сохранением всей истории и изменений."
              : "Можно вернуть задачу в очередь (счётчик попыток без прогресса обнулится) и при желании передать подсказку агенту."}
          </p>
          <div className="stack-sm mt-sm">
            <textarea
              rows={2}
              placeholder="Необязательная заметка агенту (например, на чём сфокусироваться)..."
              value={resumeNote}
              onChange={(e) => setResumeNote(e.target.value)}
              disabled={actionBusy || task.active_process}
            />
            <div className="row gap-xs wrap">
              <button
                className="btn btn-primary"
                disabled={actionBusy || task.active_process}
                onClick={async () => {
                  await onResumePaused(resumeNote);
                  setResumeNote("");
                }}
              >
                {actionBusy ? "Возобновление…" : "Возобновить и вернуть в очередь"}
              </button>
            </div>
          </div>
        </section>
      )}

      {(ov?.next_step || task.approval_requests.length > 0) && (
        <section className="card">
          <h3>Что нужно сделать дальше</h3>
          {ov?.next_step && (
            <div className="rec-box mt-sm">
              <strong>Следующий шаг:</strong> {ov.next_step}
            </div>
          )}
          {task.approval_requests.length > 0 && (
            <div className="stack-sm mt-sm">
              <div className="small muted">Запросы согласования / окружения от агента:</div>
              {task.approval_requests.map((req, idx) => {
                const norm = normalizeApproval(req);
                return (
                  <div key={idx} className="approval-card">
                    <div>{norm.title}</div>
                    {norm.details && <div className="muted small mt-xs">{norm.details}</div>}
                    {norm.command && (
                      <code className="small mt-xs" style={{ display: "block" }}>
                        {norm.command}
                      </code>
                    )}
                  </div>
                );
              })}
              {task.status === "WAITING_FOR_APPROVAL" && onResolveApproval && (
                <div className="stack-sm mt-sm">
                  <div className="row gap-xs wrap">
                    <button
                      type="button"
                      className="btn"
                      disabled={actionBusy || task.active_process}
                      onClick={() =>
                        setApprovalNote(
                          "Запрошенная среда/логи сейчас не предоставляются. Продолжай реализацию всех доступных задач по уже данным ответам без этих проверок и фиксируй ограничения в отчёте."
                        )
                      }
                    >
                      Продолжить без этой среды
                    </button>
                    <button
                      type="button"
                      className="btn"
                      disabled={actionBusy || task.active_process}
                      onClick={() =>
                        setApprovalNote(
                          "Запрошенная среда и данные предоставлены. Продолжай выполнение и проверки."
                        )
                      }
                    >
                      Среда предоставлена
                    </button>
                  </div>
                  <textarea
                    rows={3}
                    placeholder="Укажите решение оператора для агента (что предоставлено или что выполнять без этой среды)..."
                    value={approvalNote}
                    onChange={(e) => setApprovalNote(e.target.value)}
                    disabled={actionBusy || task.active_process}
                  />
                  <div className="row gap-xs wrap">
                    <button
                      className="btn btn-primary"
                      disabled={actionBusy || task.active_process || !approvalNote.trim()}
                      onClick={async () => {
                        await onResolveApproval(approvalNote);
                        setApprovalNote("");
                      }}
                    >
                      {actionBusy ? "Применение…" : "Закрыть согласование и продолжить"}
                    </button>
                  </div>
                </div>
              )}
            </div>
          )}
        </section>
      )}

      <div className="two-col">
        <section className="card roadmap-done">
          <div className="row space-between align-center">
            <h3>Что уже сделано</h3>
            <span className="badge badge-green">{doneCount}</span>
          </div>

          {!ov || (latestCompleted.length === 0 && historyItems.length === 0) ? (
            <p className="muted mt-sm">Зафиксированных результатов пока нет.</p>
          ) : (
            <div className="stack-sm mt-sm">
              {latestCompleted.length > 0 && (
                <ul className="list">
                  {latestCompleted.map((item, i) => (
                    <li key={i}>{item}</li>
                  ))}
                </ul>
              )}

              {inlineHistory.length > 0 && (
                <ul className="list small">
                  {inlineHistory.map((h, i) => (
                    <li key={i}>
                      <code className="muted">{h.iteration}</code>: {h.item}
                    </li>
                  ))}
                </ul>
              )}

              {extraHistory.length > 0 && (
                <div>
                  <button
                    className="btn btn-sm btn-ghost"
                    onClick={() => setShowAllHistory((v) => !v)}
                  >
                    {showAllHistory
                      ? "Скрыть ранние итерации"
                      : `Показать все выполненные пункты (ещё ${extraHistory.length})`}
                  </button>
                  {showAllHistory && (
                    <ul className="list small mt-xs">
                      {extraHistory.map((h, i) => (
                        <li key={i}>
                          <code className="muted">{h.iteration}</code>: {h.item}
                        </li>
                      ))}
                    </ul>
                  )}
                </div>
              )}
            </div>
          )}

          {ts && (
            <div className="row gap-xs wrap mt-md pt-sm border-top small align-center">
              <span className="muted">Проверки ({ts.iteration}):</span>
              <span className="badge badge-green">{ts.pass} {getTestStatusMeta("PASS").label.toLowerCase()}</span>
              {ts.fail > 0 && (
                <span className="badge badge-red">{ts.fail} {getTestStatusMeta("FAIL").label.toLowerCase()}</span>
              )}
              {ts.skip > 0 && (
                <span className="badge badge-amber">{ts.skip} {getTestStatusMeta("SKIP").label.toLowerCase()}</span>
              )}
              {ts.not_run > 0 && (
                <span className="badge badge-gray">{ts.not_run} {getTestStatusMeta("NOT_RUN").label.toLowerCase()}</span>
              )}
            </div>
          )}

          {ov && ov.changed_files.length > 0 && (
            <div className="mt-sm">
              <button
                className="btn btn-sm btn-ghost"
                onClick={() => setShowFiles((v) => !v)}
              >
                {showFiles
                  ? "Скрыть список файлов"
                  : `Затронутые файлы (${ov.changed_files.length})`}
              </button>
              {showFiles && (
                <ul className="file-list small mt-xs">
                  {ov.changed_files.map((f) => (
                    <li key={f}>
                      <code>{f}</code>
                    </li>
                  ))}
                </ul>
              )}
            </div>
          )}
        </section>

        <section className="card roadmap-plan">
          <div className="row space-between align-center">
            <h3>Что предстоит сделать</h3>
            <span className="badge badge-blue">{remCount}</span>
          </div>

          {openQuestions.length > 0 && (
            <div className="rec-box mt-sm">
              Есть <strong>{openQuestions.length}</strong> открытых вопросов —{" "}
              <button
                className="link-btn"
                onClick={() => onJumpTab("questions")}
              >
                перейти к ответам
              </button>
              .
            </div>
          )}

          {!ov || ov.remaining.length === 0 ? (
            <p className="muted mt-sm">
              {task.status === "COMPLETED"
                ? "Все запланированные шаги выполнены."
                : "Агент не оставил открытых пунктов к выполнению."}
            </p>
          ) : (
            <ul className="list mt-sm">
              {ov.remaining.map((item, i) => (
                <li key={i}>{item}</li>
              ))}
            </ul>
          )}

          {ov && ov.errors.length > 0 && (
            <div className="mt-md pt-sm border-top">
              <div className="small text-red">
                <strong>Зафиксированные ошибки / блокеры:</strong>
              </div>
              <ul className="list small mt-xs">
                {ov.errors.map((er, i) => (
                  <li key={i} className="text-red">
                    {er}
                  </li>
                ))}
              </ul>
            </div>
          )}
        </section>
      </div>

      {(isDoneGroup || (reports && reports.files.length > 0)) && (
        <section className="card">
          <div className="row space-between align-center wrap gap-xs">
            <div className="row gap-xs align-center wrap">
              <h3>Итоговый отчёт</h3>
              {reports?.selected && <code className="chip">{reports.selected}</code>}
            </div>
            <div className="row gap-xs">
              <button
                className="btn btn-sm btn-ghost"
                onClick={() => setShowReportPreview((v) => !v)}
              >
                {showReportPreview ? "Свернуть" : "Развернуть отчёт"}
              </button>
              <button className="btn btn-sm" onClick={() => onJumpTab("reports")}>
                Полные отчёты и Diff →
              </button>
            </div>
          </div>

          {showReportPreview && (
            <div className="mt-sm">
              {reportsLoading ? (
                <p className="muted small">Загрузка отчёта…</p>
              ) : reports && reports.files.length > 0 ? (
                <div className="report-preview-box markdown-body">
                  <ReactMarkdown remarkPlugins={[remarkGfm]}>
                    {reports.content}
                  </ReactMarkdown>
                </div>
              ) : (
                <div className="stack-sm">
                  <p className="small muted">
                    Отдельный Markdown-файл отчёта в workspace не создан. Автоматическая сводка по итогам итераций:
                  </p>
                  {ov?.summary && <p>{ov.summary}</p>}
                  {ts && (
                    <p className="small">
                      <strong>Проверки ({ts.iteration}):</strong> {ts.pass} пройдено, {ts.fail} упало,{" "}
                      {ts.skip} пропущено, {ts.not_run} не запускались.
                    </p>
                  )}
                  {ov && ov.changed_files.length > 0 && (
                    <p className="small">
                      <strong>Затронуто файлов:</strong> {ov.changed_files.length}
                    </p>
                  )}
                </div>
              )}
            </div>
          )}
        </section>
      )}

      {usage && usage.total_tokens > 0 && (
        <section className="card">
          <div className="row space-between align-center wrap gap-sm">
            <h3>Расход токенов по задаче</h3>
            <span className="muted small">
              Всего: <strong>{formatTokensExact(usage.total_tokens)}</strong>
              {usage.cost_usd !== null && ` · Claude оценка: ${formatUsd(usage.cost_usd)}`}
            </span>
          </div>
          <div className="kpi-grid mt-sm">
            <div className="kpi-mini">
              <span className="muted small">Всего</span>
              <strong>{formatTokens(usage.total_tokens)}</strong>
            </div>
            <div className="kpi-mini">
              <span className="muted small">Вход (всего)</span>
              <strong>{formatTokens(usage.input_tokens)}</strong>
            </div>
            <div className="kpi-mini">
              <span className="muted small">Кэш-хиты</span>
              <strong>{formatTokens(usage.cached_tokens)}</strong>
            </div>
            <div className="kpi-mini">
              <span className="muted small">Выход</span>
              <strong>{formatTokens(usage.output_tokens)}</strong>
            </div>
          </div>
          {usage.by_runner && Object.keys(usage.by_runner).length > 0 && (
            <div className="row gap-sm wrap mt-sm small">
              {Object.entries(usage.by_runner).map(([rName, rb]) => (
                <span key={rName} className="chip">
                  <span className={runnerBadgeClass(rName)} style={{ marginRight: 6 }}>
                    {runnerLabel(rName)}
                  </span>
                  {rb.iterations} итер. · {formatTokens(rb.total_tokens)}
                  {rb.cost_usd !== null ? ` · ${formatUsd(rb.cost_usd)}` : ""}
                </span>
              ))}
            </div>
          )}
        </section>
      )}

      {ov && ov.timeline.length > 0 && (
        <section className="card">
          <div className="row space-between align-center">
            <h3>Хронология итераций ({ov.timeline.length})</h3>
            <span className="muted small">Нажмите на итерацию, чтобы открыть детали</span>
          </div>
          <div className="timeline mt-sm">
            {ov.timeline.map((item) => {
              const iterIdx = task.iterations.findIndex((it) => it.name === item.name);
              const itemStatusMeta = item.status ? getStatusMeta(item.status) : null;
              return (
                <button
                  key={item.name}
                  className="timeline-row"
                  onClick={() =>
                    onJumpTab("iterations", iterIdx >= 0 ? iterIdx : task.iterations.length - 1)
                  }
                >
                  <div className="row space-between align-center wrap gap-xs">
                    <div className="row gap-xs align-center wrap">
                      <strong>{item.name}</strong>
                      {item.runner && (
                        <span className={runnerBadgeClass(item.runner)}>
                          {runnerLabel(item.runner)}
                          {item.model || item.effort
                            ? ` (${[item.model, item.effort].filter(Boolean).join(", ")})`
                            : ""}
                        </span>
                      )}
                      {itemStatusMeta && (
                        <span className={itemStatusMeta.badgeClass} title={item.status ?? undefined}>
                          {itemStatusMeta.label}
                        </span>
                      )}
                      {item.rate_limited && (
                        <span className="badge badge-amber">лимит</span>
                      )}
                    </div>
                    <div className="row gap-sm muted small">
                      {item.total_tokens > 0 && (
                        <span>{formatTokens(item.total_tokens)} ток.</span>
                      )}
                      {item.cost_usd !== null && <span>{formatUsd(item.cost_usd)}</span>}
                      <span>{formatShortDate(item.updated_at)}</span>
                    </div>
                  </div>
                  {item.summary && (
                    <div className="small muted mt-xs timeline-summary">{item.summary}</div>
                  )}
                </button>
              );
            })}
          </div>
        </section>
      )}

      {task.task_markdown && (
        <section className="card">
          <div className="row space-between align-center">
            <h3>Исходное задание / план</h3>
            <button
              className="btn btn-sm"
              onClick={() => setShowPlanMd((v) => !v)}
            >
              {showPlanMd ? "Свернуть" : "Развернуть ТЗ"}
            </button>
          </div>
          {showPlanMd && (
            <div className="markdown-body mt-md">
              <ReactMarkdown remarkPlugins={[remarkGfm]}>{task.task_markdown}</ReactMarkdown>
            </div>
          )}
        </section>
      )}
    </div>
  );
}
