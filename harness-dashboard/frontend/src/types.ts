export type RunnerId = "codex" | "claude";

export interface RunnerInfo {
  id: RunnerId;
  label: string;
  installed: boolean;
  authenticated: boolean;
  auth_error: string | null;
  available_models: Array<string | null>;
  default_model: string | null;
  available_efforts: Array<string | null>;
  default_effort: string | null;
  cooldown_until: string | null;
  cooldown_task_id: string | null;
}

export interface RunnersStatusResponse {
  default_runner: RunnerId;
  default_model: Record<string, string | null>;
  default_effort: Record<string, string | null>;
  runners: RunnerInfo[];
}

export type TaskStatus =
  | "QUEUED"
  | "RUNNING"
  | "CONTINUE"
  | "WAITING_FOR_ANSWERS"
  | "WAITING_FOR_APPROVAL"
  | "RATE_LIMITED"
  | "RETRY_LIMIT"
  | "ITERATION_LIMIT"
  | "NO_PROGRESS"
  | "READY_FOR_REVIEW"
  | "ERROR"
  | "COMPLETED"
  | string;

export interface ActiveProcess {
  pid: number;
  command: string;
  task_id: string | null;
}

export interface TestsSummary {
  pass: number;
  fail: number;
  skip: number;
  not_run: number;
  total: number;
  iteration?: string | null;
}

export interface TaskUsageSummary {
  total_tokens: number;
  input_tokens: number;
  cached_tokens: number;
  output_tokens: number;
  cost_usd: number | null;
}

export interface MergeRequestItem {
  repo: string;
  project_path?: string;
  source_branch: string;
  target_branch: string;
  iid: number | null;
  url: string | null;
  title?: string | null;
  draft?: boolean;
  status: "created" | "updated" | "skipped" | "error" | string;
  changed_files?: number;
  updated_at?: string | null;
  error?: string | null;
}

export interface MrPublishInfo {
  status: "published" | "partial" | "error" | "not_configured" | "no_changes" | string;
  trigger?: "auto" | "manual" | string;
  iteration?: number;
  updated_at?: string | null;
  error?: string | null;
  count?: number;
}

export interface TaskSummary {
  id: string;
  title?: string;
  status: TaskStatus;
  iteration: number;
  questions_count: number;
  total_questions_count: number;
  approval_requests_count: number;
  retry_at: string | null;
  profile: string;
  updated_at: string | null;
  active_process: boolean;
  pids: number[];
  runner: RunnerId;
  configured_runner: RunnerId | null;
  model: string | null;
  effort: string | null;
  last_runner: RunnerId | null;
  last_effort: string | null;
  rate_limited_runner: RunnerId | null;
  latest_summary?: string | null;
  latest_next_step?: string | null;
  completed_count?: number;
  total_completed_count?: number;
  remaining_count?: number;
  latest_completed?: string[];
  latest_remaining?: string[];
  tests_summary?: TestsSummary | null;
  merge_requests?: MergeRequestItem[];
  mr_publish?: MrPublishInfo | null;
  usage_summary?: TaskUsageSummary;
}

export interface SchedulerStatus {
  timer_active: boolean | null;
  interval_seconds: number;
}

export interface TasksResponse {
  tasks: TaskSummary[];
  execution_lock_held: boolean;
  active_processes: ActiveProcess[];
  scheduler?: SchedulerStatus;
}

export interface QuestionItem {
  id: string;
  question: string;
  reason?: string;
  options?: string[] | Record<string, string>;
  recommendation?: string;
  blocked_tasks?: string[];
  answered: boolean;
  pending?: boolean;
  conflict?: { question: string; answer: string } | null;
  answer_data?: {
    answer: string;
    answered_at: string;
  } | null;
}

export interface ApprovalRepeat {
  iteration: number | null;
  at: string | null;
  note: string | null;
}

export type ApprovalRequest =
  | string
  | {
      id?: string;
      action?: string;
      reason?: string;
      command?: string;
      [key: string]: unknown;
    };

export interface TestResult {
  name: string;
  command?: string;
  status: "PASS" | "FAIL" | "SKIP" | "NOT_RUN" | string;
  details?: string;
}

export interface IterationResult {
  status?: string;
  summary?: string;
  completed?: string[];
  remaining?: string[];
  questions?: QuestionItem[];
  approval_requests?: ApprovalRequest[];
  changed_files?: string[];
  tests?: TestResult[];
  errors?: string[];
  next_step?: string;
}

export interface IterationUsage {
  input_tokens: number;
  uncached_input_tokens: number;
  cached_tokens: number;
  cache_write_tokens: number;
  output_tokens: number;
  reasoning_tokens: number;
  total_tokens: number;
  cost_usd: number | null;
  duration_ms: number | null;
  num_turns: number;
}

export interface IterationInfo {
  name: string;
  number: number | null;
  updated_at: string | null;
  exit_code: string | null;
  has_events: boolean;
  events_bytes: number;
  stderr_bytes: number;
  rate_limit: Record<string, unknown> | null;
  runner?: RunnerId | null;
  model?: string | null;
  effort?: string | null;
  result: IterationResult | null;
  usage?: IterationUsage;
}

export interface CompletedHistoryItem {
  iteration: string;
  number: number | null;
  runner?: RunnerId | null;
  item: string;
}

export interface TimelineEntry {
  name: string;
  number: number | null;
  updated_at: string | null;
  runner?: RunnerId | null;
  model?: string | null;
  effort?: string | null;
  status?: string | null;
  summary?: string | null;
  completed_count: number;
  remaining_count: number;
  total_tokens: number;
  cost_usd: number | null;
  rate_limited: boolean;
}

export interface TaskOverview {
  latest_result_iteration: string | null;
  summary: string | null;
  next_step: string | null;
  completed_latest: string[];
  completed_preview?: string[];
  completed_history: CompletedHistoryItem[];
  total_completed_count: number;
  remaining: string[];
  errors: string[];
  changed_files: string[];
  tests_summary: TestsSummary | null;
  usage_summary: TaskUsageSummary & {
    uncached_input_tokens?: number;
    cache_write_tokens?: number;
    reasoning_tokens?: number;
    by_runner?: Record<
      string,
      {
        iterations: number;
        input_tokens: number;
        cached_tokens: number;
        output_tokens: number;
        total_tokens: number;
        cost_usd: number | null;
      }
    >;
  };
  timeline: TimelineEntry[];
}

export interface TaskDetail {
  id: string;
  title?: string;
  profile: string;
  created_at: string | null;
  updated_at: string | null;
  status: TaskStatus;
  iteration: number;
  retry_at: string | null;
  active_process: boolean;
  execution_lock_held: boolean;
  pids: number[];
  runner: RunnerId;
  configured_runner: RunnerId | null;
  model: string | null;
  effort: string | null;
  last_runner: RunnerId | null;
  last_effort: string | null;
  rate_limited_runner: RunnerId | null;
  questions: QuestionItem[];
  answers: Record<string, { answer: string; answered_at: string }>;
  approval_requests: ApprovalRequest[];
  /** Для каждого запроса — прошлое закрытие похожего запроса (агент повторяет его), иначе null. */
  approval_repeats?: (ApprovalRepeat | null)[];
  merge_requests?: MergeRequestItem[];
  mr_publish?: MrPublishInfo | null;
  history: IterationResult[];
  iterations: IterationInfo[];
  overview?: TaskOverview;
  task_markdown: string;
}

export interface ReportsResponse {
  task_id: string;
  files: string[];
  selected: string | null;
  content: string;
  truncated: boolean;
}

export interface GitInfoResponse {
  task_id: string;
  workspace: string;
  status: string;
  recent_commits: string;
  diff_stat: string;
  diff: string;
  truncated: boolean;
  error: string | null;
}

export interface StreamPacket {
  source: "events" | "supervisor_log";
  line: string;
  receivedAt: string;
}

export interface QuotaWindow {
  key: string;
  label: string;
  window_minutes: number | null;
  used_percent: number;
  remaining_percent: number;
  resets_at: string | null;
  is_expired: boolean;
  status: string;
}

export interface TokenBucket {
  iterations: number;
  turns: number;
  input_tokens: number;
  uncached_input_tokens: number;
  cached_tokens: number;
  cache_write_tokens: number;
  output_tokens: number;
  reasoning_tokens: number;
  total_tokens: number;
  cost_usd: number | null;
}

export interface ModelUsageEntry {
  model: string;
  runner: RunnerId;
  input_tokens: number;
  uncached_input_tokens: number;
  cached_tokens: number;
  cache_write_tokens: number;
  output_tokens: number;
  reasoning_tokens: number;
  total_tokens: number;
  cost_usd: number | null;
  context_window: number | null;
  max_output_tokens?: number | null;
  provider?: string | null;
  cost_basis?: string | null;
}

export interface ClaudeAccountInfo {
  logged_in: boolean;
  auth_method?: string | null;
  api_provider?: string | null;
  subscription_type?: string | null;
  org_name?: string | null;
  login_expires_at?: string | null;
}

export interface ClaudeTelemetry {
  service_tier?: string | null;
  speed?: string | null;
  inference_geo?: string | null;
  fast_mode_state?: string | null;
  fast_mode_disabled_reason?: string | null;
  ttft_ms?: number | null;
  duration_api_ms?: number | null;
  cache_creation_5m_tokens?: number;
  cache_creation_1h_tokens?: number;
  web_search_requests?: number;
  web_fetch_requests?: number;
  context_window?: number | null;
  max_output_tokens?: number | null;
  active_rate_limit_type?: string | null;
  rate_limit_status?: string | null;
}

export interface RunnerUsageCard {
  id: RunnerId;
  label: string;
  installed: boolean;
  authenticated: boolean;
  auth_error: string | null;
  plan_type: string | null;
  account?: ClaudeAccountInfo | null;
  credits?: unknown;
  context_window?: number | null;
  overage_status?: string | null;
  overage_disabled_reason?: string | null;
  is_using_overage?: boolean | null;
  credential_expires_at?: string | null;
  measured_at: string | null;
  cooldown_active: boolean;
  cooldown_until: string | null;
  cooldown_task_id: string | null;
  windows: QuotaWindow[];
  telemetry?: ClaudeTelemetry | null;
  totals: TokenBucket;
  last_24h: TokenBucket;
  last_7d: TokenBucket;
  models: ModelUsageEntry[];
}

export interface ProbeClaudeResponse {
  probed: boolean;
  measured_at?: string;
  cooldown_remaining_seconds?: number;
  usage: UsageDashboardResponse;
}

export interface TaskUsageRow extends TokenBucket {
  task_id: string;
  title: string;
  status: TaskStatus;
  by_runner: Record<string, TokenBucket>;
}

export interface RecentRunRow {
  task_id: string;
  task_title: string;
  iteration: string;
  number: number | null;
  updated_at: string | null;
  runner: RunnerId;
  model: string | null;
  effort: string | null;
  status: string | null;
  input_tokens: number;
  cached_tokens: number;
  output_tokens: number;
  total_tokens: number;
  cost_usd: number | null;
  duration_ms: number | null;
}

export interface RateLimitHit {
  task_id: string;
  task_title: string;
  iteration: string;
  runner: RunnerId;
  model: string | null;
  at: string | null;
  resets_at: string | null;
  kind: string;
  source: string;
}

export interface UsageDashboardResponse {
  generated_at: string;
  default_runner: RunnerId;
  runners: {
    codex: RunnerUsageCard;
    claude: RunnerUsageCard;
  };
  totals: TokenBucket & {
    cache_hit_ratio: number;
    last_24h_tokens: number;
    last_7d_tokens: number;
  };
  by_task: TaskUsageRow[];
  recent_runs: RecentRunRow[];
  rate_limit_history: RateLimitHit[];
}
