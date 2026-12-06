/**
 * Flowloom 工作流（ExecutionEngine）前端类型声明。
 */

export type WorkflowTriggerType = 'MANUAL' | 'INTERVAL' | 'CRON' | 'EVENT';

export type OverlapPolicy = 'SKIP' | 'ALLOW_PARALLEL';

export type TriggerSource = 'MANUAL' | 'SCHEDULE' | 'EVENT' | 'TASK_CALL';

export type VariableScopeType = 'GLOBAL' | 'WORKFLOW';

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
  dependsOn?: string[];
}

export interface WorkflowStepSpecDto {
  name: string;
  dependsOn?: string[];
}

export type ScriptLogLevel = 'DEBUG' | 'INFO' | 'WARN' | 'ERROR';

export interface ScriptLogEntry {
  level: ScriptLogLevel;
  message: string;
  timestamp: string;
}

export type LogStreamType = 'STDOUT' | 'STDERR' | 'SYSTEM' | 'CONSOLE';

export interface StepLogChunk {
  seq: number;
  stepIndex?: number | null;
  stream: LogStreamType;
  text: string;
  timestamp: string;
}

export interface WorkflowRunLogsResponse {
  runId: string;
  chunks: StepLogChunk[];
  nextSeq: number;
}

export interface WorkflowRunStreamSnapshotPayload {
  run: ExecutionRun;
  logs: StepLogChunk[];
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
  agentId?: string | null;
  agentTags?: string[];
  trigger?: WorkflowTriggerDto | null;
  overlapPolicy?: OverlapPolicy | null;
  maxConcurrentRuns?: number | null;
  enabled?: boolean | null;
  timeoutMs?: number | null;
  maxInstructions?: number | null;
  defaultBindings: Record<string, unknown>;
  steps: string[];
  stepGraph?: WorkflowStepSpecDto[];
  dagMode?: boolean;
}

export interface WorkflowDtsLibraryDto {
  filePath: string;
  content: string;
}

export interface WorkflowRuntimeDtsResponse {
  version: string;
  libs: WorkflowDtsLibraryDto[];
}

export interface WorkflowDefinition {
  id: string;
  name: string;
  script: string;
  sourceCode: string;
  agentId?: string | null;
  agentTags?: string[];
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
  stepGraph?: WorkflowStepSpecDto[];
  dagMode?: boolean;
}

export interface ExecutionRun {
  runId: string;
  taskId: string;
  runNumber: number;
  message?: string | null;
  agentId?: string | null;
  agentHostname?: string | null;
  agentTags?: string[];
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

export interface RecentRunSummary {
  runId: string;
  runNumber: number;
  status: ExecutionStatus;
  durationMs?: number | null;
  startedAt: string;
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
  recentRuns?: RecentRunSummary[];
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
  agentId?: string | null;
  agentTags?: string[];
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
  env?: Record<string, string>;
  agentId?: string | null;
  agentTags?: string[];
  message?: string | null;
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

export interface CancelWorkflowRunResponse {
  runId: string;
  cancelled: boolean;
}

export interface WorkflowVariableDto {
  id: string;
  scopeType: VariableScopeType;
  scopeId: string;
  name: string;
  value: string;
  description?: string | null;
  createdAt?: string | null;
  updatedAt?: string | null;
}

export interface EffectiveWorkflowVariableDto {
  name: string;
  value: string;
  sourceScope: VariableScopeType;
  overridden: boolean;
  description?: string | null;
}

export interface WorkflowVariableListResponse {
  items: WorkflowVariableDto[];
}

export interface EffectiveWorkflowVariablesResponse {
  workflowId: string;
  items: EffectiveWorkflowVariableDto[];
}

export interface UpsertWorkflowVariableRequest {
  scopeType: VariableScopeType;
  scopeId?: string | null;
  name: string;
  value: string;
  description?: string | null;
}

export interface UpdateWorkflowVariableRequest {
  name?: string | null;
  value: string;
  description?: string | null;
}
