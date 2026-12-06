/**
 * Flowloom 工作流（ExecutionEngine）前端类型声明。
 */

export type WorkflowTriggerType = 'MANUAL' | 'INTERVAL' | 'CRON' | 'EVENT';

export type OverlapPolicy = 'SKIP' | 'ALLOW_PARALLEL';

export type TriggerSource = 'MANUAL' | 'SCHEDULE' | 'EVENT' | 'TASK_CALL';

export type ExecutionStatus =
  | 'PENDING'
  | 'RUNNING'
  | 'SUCCEEDED'
  | 'FAILED'
  | 'TIMEOUT'
  | 'CANCELLED';

export type StepStatus =
  | 'RUNNING'
  | 'SUCCEEDED'
  | 'FAILED'
  | 'SKIPPED'
  | 'CANCELLED';

export interface StepTrace {
  index: number;
  name: string;
  status: StepStatus;
  startedAt: string;
  finishedAt?: string | null;
  durationMs?: number | null;
  attempts: number;
  output?: string | null;
  errorMessage?: string | null;
}

export type ScriptLogLevel = 'DEBUG' | 'INFO' | 'WARN' | 'ERROR';

export interface ScriptLogEntry {
  level: ScriptLogLevel;
  message: string;
  timestamp: string;
}

export interface ExecutionEvent {
  eventType: string;
  payload: Record<string, unknown>;
  emittedAt: string;
  sourceTaskId?: string | null;
  sourceRunId?: string | null;
}

export interface WorkflowTriggerDto {
  type: WorkflowTriggerType;
  everyMs?: number | null;
  initialDelayMs?: number | null;
  cronExpression?: string | null;
  zoneId?: string | null;
  eventType?: string | null;
}

export interface WorkflowDslMetadataDto {
  id?: string | null;
  name?: string | null;
  trigger?: WorkflowTriggerDto | null;
  overlapPolicy?: OverlapPolicy | null;
  maxConcurrentRuns?: number | null;
  enabled?: boolean | null;
  timeoutMs?: number | null;
  maxInstructions?: number | null;
  defaultBindings: Record<string, unknown>;
  steps: string[];
}

export interface WorkflowDtsLibraryDto {
  filePath: string;
  content: string;
}

export interface WorkflowRuntimeDtsResponse {
  version: string;
  libs: WorkflowDtsLibraryDto[];
}

export interface WorkflowSecretItem {
  name: string;
  updatedAt?: string | null;
}

export interface WorkflowSecretListResponse {
  items: WorkflowSecretItem[];
}

export interface PutWorkflowSecretRequest {
  value: string;
}

export interface WorkflowDefinition {
  id: string;
  name: string;
  script: string;
  sourceCode: string;
  trigger: WorkflowTriggerDto;
  overlapPolicy: OverlapPolicy;
  maxConcurrentRuns: number | null;
  enabled: boolean;
  timeoutMs: number | null;
  maxInstructions: number | null;
  defaultBindings: Record<string, unknown>;
  updatedAt?: string | null;
  hasDsl?: boolean;
  steps?: string[];
}

export interface ExecutionRun {
  runId: string;
  taskId: string;
  triggerSource: TriggerSource;
  status: ExecutionStatus;
  startedAt: string;
  finishedAt?: string | null;
  durationMs?: number | null;
  instructionsExecuted?: number | null;
  output?: unknown;
  outputChanged: boolean;
  logs: ScriptLogEntry[];
  steps?: StepTrace[];
  errorCode?: string | null;
  errorMessage?: string | null;
  chainDepth: number;
  triggerEvent?: ExecutionEvent | null;
}

export interface TaskSnapshot {
  taskId: string;
  enabled: boolean;
  activeRuns: number;
  totalRuns: number;
  succeededRuns: number;
  failedRuns: number;
  cancelledRuns: number;
  skippedRuns: number;
  lastRun?: ExecutionRun | null;
  lastSucceededOutput?: unknown;
  lastChangedOutput?: unknown;
  lastChangedAt?: string | null;
}

export interface WorkflowSummary {
  definition: WorkflowDefinition;
  snapshot: TaskSnapshot;
}

export interface WorkflowListResponse {
  items: WorkflowSummary[];
}

export interface WorkflowHistoryResponse {
  items: ExecutionRun[];
}

export interface SaveWorkflowRequest {
  id?: string;
  name: string;
  script: string;
  sourceCode?: string;
  trigger: WorkflowTriggerDto;
  overlapPolicy?: OverlapPolicy;
  maxConcurrentRuns?: number | null;
  enabled?: boolean;
  timeoutMs?: number | null;
  maxInstructions?: number | null;
  defaultBindings?: Record<string, unknown>;
}

export interface RunWorkflowRequest {
  bindings?: Record<string, unknown>;
  async?: boolean;
}

export interface ValidateWorkflowScriptResponse {
  valid: boolean;
  errorMessage?: string | null;
  line?: number | null;
  column?: number | null;
  hasDsl?: boolean;
  dsl?: WorkflowDslMetadataDto | null;
}

export interface PublishWorkflowEventResponse {
  launches: Array<{runId: string; taskId: string}>;
}

export interface CancelWorkflowRunResponse {
  runId: string;
  cancelled: boolean;
}
