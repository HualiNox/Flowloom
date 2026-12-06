/** Agent Shell 命令执行选项 */
interface WorkflowShellOptions {
  /** 指定工作目录（默认使用 Agent 当前工作目录） */
  cwd?: string;
  /** 附加环境变量（与目标设备基础环境合并） */
  env?: Record<string, string>;
  /** 传入子进程标准输入（stdin）的文本内容 */
  stdin?: string;
  /** 单次命令超时时间（毫秒，默认 30000，且受当前运行总超时预算约束） */
  timeoutMs?: number;
  /** 可选指定 Shell 解释器（例如 'sh' | 'bash' | 'zsh' | 'powershell' | 'pwsh' | 'cmd'） */
  shell?: string;
  /** 若为 true，命令退出码非 0 时直接抛出异常；默认 false 返回结果对象 */
  throwOnError?: boolean;
}

/** Agent Shell 命令执行结果 */
interface WorkflowShellResult {
  /** 退出码为 0 时为 true */
  readonly ok: boolean;
  /** 进程退出码（被信号中断或无法获取时为 -1） */
  readonly exitCode: number;
  /** 标准输出文本（UTF-8，超出体积上限时自动截断） */
  readonly stdout: string;
  /** 标准错误文本（UTF-8，超出体积上限时自动截断） */
  readonly stderr: string;
  /** 命令执行耗时（毫秒） */
  readonly durationMs: number;
}

/**
 * 在目标执行 Agent 设备本地运行 Shell 命令的能力（支持 Linux / macOS / Windows）。
 */
declare const shell: {
  /**
   * 通过目标设备 Shell 解释器执行完整命令字符串（Unix 默认 `sh -c`，Windows 默认 `cmd /C`）。
   */
  exec(command: string, options?: WorkflowShellOptions): WorkflowShellResult;

  /**
   * 直接按可执行程序与参数列表启动子进程（不经过 Shell 字符串解析，避免参数注入）。
   */
  run(
    program: string,
    args?: readonly string[],
    options?: Omit<WorkflowShellOptions, 'shell'>,
  ): WorkflowShellResult;
};
