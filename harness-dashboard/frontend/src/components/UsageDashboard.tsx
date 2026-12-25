import type { QuotaWindow, RunnerId, RunnerUsageCard, UsageDashboardResponse } from "../types";
import {
  formatCountdown,
  formatDate,
  formatDuration,
  formatShortDate,
  formatTokens,
  formatTokensExact,
  formatUsd,
  getOverageLabel,
  getPlanLabel,
  getQuotaWindowStatusLabel,
  getRateLimitSourceLabel,
  getStatusMeta,
  runnerBadgeClass,
  runnerLabel,
} from "../utils";

interface UsageDashboardProps {
  usage: UsageDashboardResponse | null;
  loading: boolean;
  probingClaude: boolean;
  switchingRunner: boolean;
  onRefresh: () => void;
  onProbeClaude: () => void;
  onSetDefaultRunner: (runner: RunnerId) => void;
  onSelectTask: (taskId: string) => void;
}

function windowBarColor(w: QuotaWindow): string {
  if (w.status === "cooldown" || w.status === "rejected" || w.used_percent >= 85) {
    return "progress-fill progress-red";
  }
  if (w.is_expired) return "progress-fill progress-muted";
  if (w.used_percent >= 60 || w.status === "warning" || w.status === "allowed_warning") {
    return "progress-fill progress-amber";
  }
  return "progress-fill progress-green";
}

function fastModeLabel(state: string | null | undefined, reason: string | null | undefined): string {
  if (!state) return "—";
  if (state === "on") return "Включён";
  if (state === "off") {
    if (reason === "sdk_opt_in_required") return "Выкл (не включён в SDK)";
    return reason ? `Выкл (${reason})` : "Выкл";
  }
  return state;
}

function RunnerQuotaCard({
  card,
  isDefault,
  switchingRunner,
  onSetDefault,
}: {
  card: RunnerUsageCard;
  isDefault: boolean;
  switchingRunner: boolean;
  onSetDefault: () => void;
}) {
  const statusText = !card.installed
    ? "не установлен"
    : !card.authenticated
    ? "нет авторизации"
    : card.cooldown_active
    ? "в охлаждении (лимит)"
    : "доступен";
  const statusBadge =
    !card.installed || !card.authenticated
      ? "badge badge-red"
      : card.cooldown_active
      ? "badge badge-amber"
      : "badge badge-green";

  const tel = card.telemetry;
  const acc = card.account;
  const planLabel = getPlanLabel(card.plan_type || acc?.subscription_type);

  return (
    <section className={`card quota-card ${isDefault ? "quota-card-active" : ""}`}>
      <div className="row space-between align-center wrap gap-xs">
        <div className="row gap-xs align-center wrap">
          <h3>{card.label}</h3>
          <span className={statusBadge}>{statusText}</span>
          {planLabel && <span className="chip">{planLabel}</span>}
          {acc?.org_name && <span className="chip">{acc.org_name}</span>}
          {acc?.auth_method && <span className="chip">{acc.auth_method}</span>}
        </div>
        {isDefault ? (
          <span className="badge badge-blue">По умолчанию</span>
        ) : (
          <button
            className="btn btn-sm"
            disabled={switchingRunner || !card.installed || !card.authenticated}
            onClick={onSetDefault}
          >
            Сделать по умолчанию
          </button>
        )}
      </div>

      {card.auth_error && <div className="alert-err mt-sm">{card.auth_error}</div>}

      {card.cooldown_active && card.cooldown_until && (
        <div className="cooldown-alert mt-sm">
          <div>
            <strong>Лимит активен</strong> — переключение/повтор до{" "}
            <strong>{formatDate(card.cooldown_until)}</strong> (
            {formatCountdown(card.cooldown_until)})
          </div>
          {card.cooldown_task_id && (
            <div className="small muted mt-xs">Задача-триггер: {card.cooldown_task_id}</div>
          )}
        </div>
      )}

      <div className="stack-sm mt-md">
        {card.windows.length === 0 ? (
          <div className="muted small">
            Данных о квотах пока нет — нажмите «Живой замер Claude» или дождитесь запуска.
          </div>
        ) : (
          card.windows.map((w) => {
            const expiredIdle = w.is_expired && w.status !== "cooldown";
            const fillPct = expiredIdle ? 0 : Math.min(100, Math.max(2, w.used_percent));
            return (
              <div key={w.key} className="quota-window">
                <div className="row space-between align-center small wrap gap-xs">
                  <span>
                    <strong>{w.label}</strong>
                    {expiredIdle && (
                      <span className="badge badge-gray" style={{ marginLeft: 6 }}>
                        Окно обнулилось
                      </span>
                    )}
                  </span>
                  <span>
                    {expiredIdle ? (
                      <span className="text-green">
                        <strong>100% свободно</strong>{" "}
                        <span className="muted">(в прошлом окне было {w.used_percent}%)</span>
                      </span>
                    ) : (
                      <>
                        Осталось{" "}
                        <strong className={w.remaining_percent <= 15 ? "text-red" : "text-green"}>
                          {w.remaining_percent}%
                        </strong>{" "}
                        · использовано <strong>{w.used_percent}%</strong>
                      </>
                    )}
                  </span>
                </div>
                <div className="progress-track mt-xs">
                  <div className={windowBarColor(w)} style={{ width: `${fillPct}%` }} />
                </div>
                <div className="row space-between muted small mt-xs wrap gap-xs">
                  <span>Статус: {getQuotaWindowStatusLabel(w.status)}</span>
                  <span>
                    {w.resets_at
                      ? expiredIdle
                        ? `Прошлый сброс: ${formatShortDate(w.resets_at)}`
                        : `Сброс: ${formatShortDate(w.resets_at)} (${formatCountdown(w.resets_at)})`
                      : "Сброс: —"}
                  </span>
                </div>
              </div>
            );
          })
        )}
      </div>

      <div className="kpi-grid-3 mt-md">
        <div className="kpi-mini">
          <span className="muted small">За 24 часа</span>
          <strong>{formatTokens(card.last_24h.total_tokens)}</strong>
          <span className="muted small">
            {card.last_24h.iterations} итер.
            {card.last_24h.cost_usd !== null ? ` · ${formatUsd(card.last_24h.cost_usd)}` : ""}
          </span>
        </div>
        <div className="kpi-mini">
          <span className="muted small">За 7 дней</span>
          <strong>{formatTokens(card.last_7d.total_tokens)}</strong>
          <span className="muted small">
            {card.last_7d.iterations} итер.
            {card.last_7d.cost_usd !== null ? ` · ${formatUsd(card.last_7d.cost_usd)}` : ""}
          </span>
        </div>
        <div className="kpi-mini">
          <span className="muted small">Всего ({card.totals.iterations} итер.)</span>
          <strong>{formatTokens(card.totals.total_tokens)}</strong>
          <span className="muted small">
            {card.totals.turns} ходов
            {card.totals.cost_usd !== null ? ` · ${formatUsd(card.totals.cost_usd)}` : ""}
          </span>
        </div>
      </div>

      <div className="token-chips mt-sm">
        <span className="chip">
          Без кэша: <strong>{formatTokens(card.totals.uncached_input_tokens)}</strong>
        </span>
        <span className="chip">
          Кэш чтения: <strong>{formatTokens(card.totals.cached_tokens)}</strong>
        </span>
        {card.totals.cache_write_tokens > 0 && (
          <span className="chip">
            Запись кэша: <strong>{formatTokens(card.totals.cache_write_tokens)}</strong>
            {(tel?.cache_creation_5m_tokens || tel?.cache_creation_1h_tokens)
              ? ` (5м: ${formatTokens(tel?.cache_creation_5m_tokens ?? 0)} / 1ч: ${formatTokens(tel?.cache_creation_1h_tokens ?? 0)})`
              : ""}
          </span>
        )}
        <span className="chip">
          Выход: <strong>{formatTokens(card.totals.output_tokens)}</strong>
        </span>
        {card.totals.reasoning_tokens > 0 && (
          <span className="chip">
            Рассуждения: <strong>{formatTokens(card.totals.reasoning_tokens)}</strong>
          </span>
        )}
      </div>

      {(tel || card.overage_status || card.context_window || card.credential_expires_at) && (
        <div className="spec-grid mt-md">
          {(card.overage_status || card.overage_disabled_reason) && (
            <div className="spec-item">
              <span className="muted small">Сверхлимит (Overage)</span>
              <strong className="small">
                {getOverageLabel(
                  card.overage_status,
                  card.overage_disabled_reason,
                  card.is_using_overage
                )}
              </strong>
            </div>
          )}
          {(tel?.context_window || card.context_window) && (
            <div className="spec-item">
              <span className="muted small">Контекст / Макс. выход</span>
              <strong className="small">
                {formatTokens(tel?.context_window ?? card.context_window)}
                {tel?.max_output_tokens ? ` / ${formatTokens(tel.max_output_tokens)}` : ""}
              </strong>
            </div>
          )}
          {tel?.service_tier && (
            <div className="spec-item">
              <span className="muted small">Уровень сервиса / Регион</span>
              <strong className="small">
                {tel.service_tier}
                {tel.inference_geo ? ` · ${tel.inference_geo}` : ""}
              </strong>
            </div>
          )}
          {(tel?.fast_mode_state || tel?.speed) && (
            <div className="spec-item">
              <span className="muted small">Быстрый режим / Скорость</span>
              <strong className="small">
                {tel.fast_mode_state
                  ? fastModeLabel(tel.fast_mode_state, tel.fast_mode_disabled_reason)
                  : tel.speed}
              </strong>
            </div>
          )}
          {tel?.ttft_ms !== undefined && tel?.ttft_ms !== null && (
            <div className="spec-item">
              <span className="muted small">Задержка (TTFT / API)</span>
              <strong className="small">
                {tel.ttft_ms} мс
                {tel.duration_api_ms ? ` / ${formatDuration(tel.duration_api_ms)}` : ""}
              </strong>
            </div>
          )}
          {card.credential_expires_at && (
            <div className="spec-item">
              <span className="muted small">Токен действует до</span>
              <strong className="small">
                {formatShortDate(card.credential_expires_at)} ({formatCountdown(card.credential_expires_at)})
              </strong>
            </div>
          )}
        </div>
      )}

      <div className="row space-between wrap gap-xs mt-sm muted small">
        <span>
          Последний замер: {card.measured_at ? formatDate(card.measured_at) : "—"}
        </span>
        {acc?.api_provider && <span>Провайдер: {acc.api_provider}</span>}
      </div>
    </section>
  );
}

export function UsageDashboard({
  usage,
  loading,
  probingClaude,
  switchingRunner,
  onRefresh,
  onProbeClaude,
  onSetDefaultRunner,
  onSelectTask,
}: UsageDashboardProps) {
  if (!usage) {
    return (
      <div className="page-body">
        <div className="card muted">
          {loading ? "Загрузка данных о лимитах и токенах…" : "Нет данных о расходе."}
        </div>
      </div>
    );
  }

  const models = [...usage.runners.codex.models, ...usage.runners.claude.models].sort(
    (a, b) => b.total_tokens - a.total_tokens
  );
  const maxModelTokens = Math.max(1, ...models.map((m) => m.total_tokens));
  const maxTaskTokens = Math.max(1, ...usage.by_task.map((t) => t.total_tokens));
  const cachePct = Math.round((usage.totals.cache_hit_ratio ?? 0) * 100);

  return (
    <div className="page-body stack">
      <header className="page-header">
        <div>
          <h1>Лимиты и токены ИИ</h1>
          <p className="muted small mt-xs">
            Окна квот Codex и Claude Code, статус подписки, телеметрия кэша и рассуждений, расход по моделям и задачам.
            Обновлено: {formatDate(usage.generated_at)}
          </p>
        </div>
        <div className="row gap-xs wrap">
          <button
            className="btn btn-primary"
            onClick={onProbeClaude}
            disabled={probingClaude || loading}
            title="Выполнить лёгкий одиночный запрос к Claude Code (Haiku, 1 ход), чтобы получить актуальные окна лимитов прямо сейчас"
          >
            {probingClaude ? "Запрашиваем Claude…" : "Живой замер Claude"}
          </button>
          <button className="btn" onClick={onRefresh} disabled={loading || probingClaude}>
            {loading ? "Обновляем…" : "Обновить"}
          </button>
        </div>
      </header>

      <div className="two-col">
        <RunnerQuotaCard
          card={usage.runners.codex}
          isDefault={usage.default_runner === "codex"}
          switchingRunner={switchingRunner}
          onSetDefault={() => onSetDefaultRunner("codex")}
        />
        <RunnerQuotaCard
          card={usage.runners.claude}
          isDefault={usage.default_runner === "claude"}
          switchingRunner={switchingRunner}
          onSetDefault={() => onSetDefaultRunner("claude")}
        />
      </div>

      <div className="kpi-grid">
        <div className="kpi-card">
          <div className="kpi-label">Всего токенов</div>
          <div className="kpi-value">{formatTokens(usage.totals.total_tokens)}</div>
          <div className="kpi-sub">
            {formatTokensExact(usage.totals.total_tokens)} · {usage.totals.iterations} итераций
          </div>
        </div>
        <div className="kpi-card">
          <div className="kpi-label">Кэш чтения (экономия)</div>
          <div className="kpi-value text-green">{cachePct}%</div>
          <div className="kpi-sub">
            {formatTokens(usage.totals.cached_tokens)} из {formatTokens(usage.totals.input_tokens)} входа
          </div>
        </div>
        <div className="kpi-card">
          <div className="kpi-label">Выход (генерация)</div>
          <div className="kpi-value">{formatTokens(usage.totals.output_tokens)}</div>
          <div className="kpi-sub">
            За 24ч: {formatTokens(usage.totals.last_24h_tokens)} · 7д:{" "}
            {formatTokens(usage.totals.last_7d_tokens)}
          </div>
        </div>
        <div className="kpi-card">
          <div className="kpi-label">Оценка стоимости (Claude)</div>
          <div className="kpi-value">
            {formatUsd(usage.runners.claude.totals.cost_usd)}
          </div>
          <div className="kpi-sub">
            По подписке {getPlanLabel(usage.runners.claude.plan_type) || "Claude"} (API-эквивалент)
          </div>
        </div>
      </div>

      <div className="two-col">
        <section className="card">
          <h3>Расход по ИИ и моделям</h3>
          {models.length === 0 ? (
            <p className="muted small mt-sm">Запусков с телеметрией пока нет.</p>
          ) : (
            <div className="stack-sm mt-sm">
              {models.map((m) => (
                <div key={`${m.runner}-${m.model}`} className="bar-item">
                  <div className="row space-between align-center small">
                    <div className="row gap-xs align-center wrap">
                      <span className={runnerBadgeClass(m.runner)}>
                        {runnerLabel(m.runner)}
                      </span>
                      <strong>{m.model}</strong>
                      {m.context_window && (
                        <span className="muted">({formatTokens(m.context_window)} конт.)</span>
                      )}
                    </div>
                    <span>
                      <strong>{formatTokens(m.total_tokens)}</strong>
                      {m.cost_usd !== null ? ` · ${formatUsd(m.cost_usd)}` : ""}
                    </span>
                  </div>
                  <div className="progress-track mt-xs">
                    <div
                      className={`progress-fill ${
                        m.runner === "claude" ? "progress-purple" : "progress-blue"
                      }`}
                      style={{
                        width: `${Math.max(2, (m.total_tokens / maxModelTokens) * 100)}%`,
                      }}
                    />
                  </div>
                  <div className="muted small mt-xs">
                    Вход: {formatTokens(m.input_tokens)} (кэш {formatTokens(m.cached_tokens)}
                    {m.cache_write_tokens > 0 ? `, запись ${formatTokens(m.cache_write_tokens)}` : ""}
                    ) · Выход: {formatTokens(m.output_tokens)}
                    {m.reasoning_tokens > 0 ? ` · Рассуждения: ${formatTokens(m.reasoning_tokens)}` : ""}
                  </div>
                </div>
              ))}
            </div>
          )}
        </section>

        <section className="card">
          <h3>Расход по задачам</h3>
          {usage.by_task.length === 0 ? (
            <p className="muted small mt-sm">Задач пока нет.</p>
          ) : (
            <div className="stack-sm mt-sm">
              {usage.by_task.map((row) => (
                <button
                  key={row.task_id}
                  className="bar-item bar-item-btn"
                  onClick={() => onSelectTask(row.task_id)}
                >
                  <div className="row space-between align-center small gap-xs">
                    <div className="row gap-xs align-center wrap">
                      <strong>{row.title}</strong>
                      <code className="muted">{row.task_id}</code>
                    </div>
                    <span>
                      <strong>{formatTokens(row.total_tokens)}</strong>
                      {row.cost_usd !== null ? ` · ${formatUsd(row.cost_usd)}` : ""}
                    </span>
                  </div>
                  <div className="progress-track mt-xs">
                    <div
                      className="progress-fill progress-blue"
                      style={{
                        width: `${Math.max(2, (row.total_tokens / maxTaskTokens) * 100)}%`,
                      }}
                    />
                  </div>
                  <div className="row space-between muted small mt-xs">
                    <span>{row.iterations} итераций · {row.turns} ходов</span>
                    <span>
                      Вход {formatTokens(row.input_tokens)} · Выход {formatTokens(row.output_tokens)}
                    </span>
                  </div>
                </button>
              ))}
            </div>
          )}
        </section>
      </div>

      <section className="card">
        <h3>Последние итерации</h3>
        {usage.recent_runs.length === 0 ? (
          <p className="muted small mt-sm">Итераций пока нет.</p>
        ) : (
          <div className="table-wrap mt-sm">
            <table className="table small">
              <thead>
                <tr>
                  <th>Время</th>
                  <th>Задача</th>
                  <th>Итерация</th>
                  <th>ИИ / Модель</th>
                  <th>Статус</th>
                  <th>Вход (кэш)</th>
                  <th>Выход</th>
                  <th>Всего</th>
                  <th>Время / USD</th>
                </tr>
              </thead>
              <tbody>
                {usage.recent_runs.map((r, idx) => {
                  const stMeta = r.status ? getStatusMeta(r.status) : null;
                  return (
                    <tr key={`${r.task_id}-${r.iteration}-${idx}`}>
                      <td>{formatShortDate(r.updated_at)}</td>
                      <td>
                        <button
                          className="link-btn"
                          onClick={() => onSelectTask(r.task_id)}
                        >
                          {r.task_id}
                        </button>
                      </td>
                      <td>
                        <code>{r.iteration}</code>
                      </td>
                      <td>
                        <span className={runnerBadgeClass(r.runner)}>
                          {runnerLabel(r.runner)}
                        </span>
                        {(r.model || r.effort) && (
                          <span className="muted" style={{ marginLeft: 6 }}>
                            {[r.model, r.effort].filter(Boolean).join(", ")}
                          </span>
                        )}
                      </td>
                      <td>
                        {stMeta ? (
                          <span className={stMeta.badgeClass} title={r.status ?? undefined}>
                            {stMeta.label}
                          </span>
                        ) : (
                          "—"
                        )}
                      </td>
                      <td>
                        {formatTokens(r.input_tokens)}{" "}
                        <span className="muted">({formatTokens(r.cached_tokens)})</span>
                      </td>
                      <td>{formatTokens(r.output_tokens)}</td>
                      <td>
                        <strong>{formatTokens(r.total_tokens)}</strong>
                      </td>
                      <td>
                        {r.cost_usd !== null ? `${formatUsd(r.cost_usd)} · ` : ""}
                        {formatDuration(r.duration_ms)}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </section>

      {usage.rate_limit_history.length > 0 && (
        <section className="card">
          <h3>История срабатываний лимитов ({usage.rate_limit_history.length})</h3>
          <div className="table-wrap mt-sm">
            <table className="table small">
              <thead>
                <tr>
                  <th>Когда</th>
                  <th>Задача</th>
                  <th>Итерация</th>
                  <th>ИИ</th>
                  <th>Сброс</th>
                  <th>Источник</th>
                </tr>
              </thead>
              <tbody>
                {usage.rate_limit_history.map((h, i) => (
                  <tr key={i}>
                    <td>{formatShortDate(h.at)}</td>
                    <td>
                      <button
                        className="link-btn"
                        onClick={() => onSelectTask(h.task_id)}
                      >
                        {h.task_id}
                      </button>
                    </td>
                    <td>
                      <code>{h.iteration}</code>
                    </td>
                    <td>
                      <span className={runnerBadgeClass(h.runner)}>
                        {runnerLabel(h.runner)}
                      </span>
                    </td>
                    <td>{formatShortDate(h.resets_at)}</td>
                    <td className="muted">{getRateLimitSourceLabel(h.source)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}
    </div>
  );
}
