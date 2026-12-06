/**
 * 轻量级无依赖、XSS 安全的 ANSI SGR 终端日志解析与行组装工具。
 * 保留原始标准 8 色、高亮 8 色、256 色与 24-bit TrueColor 以及粗体/斜体/下划线/删除线/反色样式，
 * 并将流式分片（StepLogChunk）按换行与回车（\r）规范组装为可逐行渲染的结构化行数据。
 */

import type {LogStreamType, StepLogChunk} from '@/api/workflow/types';

export interface AnsiTextStyle {
  fg?: string;
  bg?: string;
  bold?: boolean;
  dim?: boolean;
  italic?: boolean;
  underline?: boolean;
  strike?: boolean;
}

export interface AnsiSegment {
  text: string;
  style: AnsiTextStyle;
}

export interface TerminalLogLine {
  lineNo: number;
  seq: number;
  timestamp: string;
  stream: LogStreamType;
  segments: AnsiSegment[];
  rawText: string;
}

const ANSI_STANDARD_COLORS: readonly string[] = [
  '#484f58', // 0 black (readable dark gray on dark bg)
  '#f85149', // 1 red
  '#3fb950', // 2 green
  '#d29922', // 3 yellow
  '#58a6ff', // 4 blue
  '#bc8cff', // 5 magenta
  '#39c5cf', // 6 cyan
  '#d0d7de', // 7 white
];

const ANSI_BRIGHT_COLORS: readonly string[] = [
  '#8b949e', // 8 bright black
  '#ff7b72', // 9 bright red
  '#56d364', // 10 bright green
  '#e3b341', // 11 bright yellow
  '#79c0ff', // 12 bright blue
  '#d2a8ff', // 13 bright magenta
  '#56d4dd', // 14 bright cyan
  '#f0f6fc', // 15 bright white
];

function color256ToCss(code: number): string | undefined {
  if (code < 0 || code > 255) {
    return undefined;
  }
  if (code < 8) {
    return ANSI_STANDARD_COLORS[code];
  }
  if (code < 16) {
    return ANSI_BRIGHT_COLORS[code - 8];
  }
  if (code < 232) {
    const idx = code - 16;
    const r = Math.floor(idx / 36);
    const g = Math.floor((idx % 36) / 6);
    const b = idx % 6;
    const toByte = (v: number) => (v === 0 ? 0 : 55 + v * 40);
    return `rgb(${toByte(r)}, ${toByte(g)}, ${toByte(b)})`;
  }
  const gray = 8 + (code - 232) * 10;
  return `rgb(${gray}, ${gray}, ${gray})`;
}

// 匹配 CSI 序列（含 SGR ...m 与光标控制序列）以及 OSC 序列
const ANSI_TOKEN_RE =
  // eslint-disable-next-line no-control-regex
  /\x1b(?:\[([0-9;?]*)([A-Za-z])|\][^\x07\x1b]*(?:\x07|\x1b\\))/g;

interface ParserState {
  fg?: string;
  bg?: string;
  bold: boolean;
  dim: boolean;
  italic: boolean;
  underline: boolean;
  inverse: boolean;
  strike: boolean;
}

function createInitialState(): ParserState {
  return {
    bold: false,
    dim: false,
    italic: false,
    underline: false,
    inverse: false,
    strike: false,
  };
}

function applySgrParams(state: ParserState, rawParams: string): void {
  const parts = rawParams.length === 0 ? [0] : rawParams.split(';').map((p) => {
    const n = Number.parseInt(p, 10);
    return Number.isNaN(n) ? 0 : n;
  });

  for (let i = 0; i < parts.length; i += 1) {
    const code = parts[i] ?? 0;
    if (code === 0) {
      state.fg = undefined;
      state.bg = undefined;
      state.bold = false;
      state.dim = false;
      state.italic = false;
      state.underline = false;
      state.inverse = false;
      state.strike = false;
    } else if (code === 1) {
      state.bold = true;
    } else if (code === 2) {
      state.dim = true;
    } else if (code === 3) {
      state.italic = true;
    } else if (code === 4) {
      state.underline = true;
    } else if (code === 7) {
      state.inverse = true;
    } else if (code === 9) {
      state.strike = true;
    } else if (code === 22) {
      state.bold = false;
      state.dim = false;
    } else if (code === 23) {
      state.italic = false;
    } else if (code === 24) {
      state.underline = false;
    } else if (code === 27) {
      state.inverse = false;
    } else if (code === 29) {
      state.strike = false;
    } else if (code >= 30 && code <= 37) {
      state.fg = ANSI_STANDARD_COLORS[code - 30];
    } else if (code === 39) {
      state.fg = undefined;
    } else if (code >= 40 && code <= 47) {
      state.bg = ANSI_STANDARD_COLORS[code - 40];
    } else if (code === 49) {
      state.bg = undefined;
    } else if (code >= 90 && code <= 97) {
      state.fg = ANSI_BRIGHT_COLORS[code - 90];
    } else if (code >= 100 && code <= 107) {
      state.bg = ANSI_BRIGHT_COLORS[code - 100];
    } else if (code === 38 || code === 48) {
      const isFg = code === 38;
      const mode = parts[i + 1];
      if (mode === 5 && i + 2 < parts.length) {
        const css = color256ToCss(parts[i + 2] ?? 0);
        if (isFg) state.fg = css;
        else state.bg = css;
        i += 2;
      } else if (mode === 2 && i + 4 < parts.length) {
        const r = Math.min(255, Math.max(0, parts[i + 2] ?? 0));
        const g = Math.min(255, Math.max(0, parts[i + 3] ?? 0));
        const b = Math.min(255, Math.max(0, parts[i + 4] ?? 0));
        const css = `rgb(${r}, ${g}, ${b})`;
        if (isFg) state.fg = css;
        else state.bg = css;
        i += 4;
      }
    }
  }
}

function snapshotStyle(state: ParserState): AnsiTextStyle {
  const style: AnsiTextStyle = {};
  if (state.inverse) {
    style.fg = state.bg || '#0d1117';
    style.bg = state.fg || '#e6edf3';
  } else {
    if (state.fg) style.fg = state.fg;
    if (state.bg) style.bg = state.bg;
  }
  if (state.bold) style.bold = true;
  if (state.dim) style.dim = true;
  if (state.italic) style.italic = true;
  if (state.underline) style.underline = true;
  if (state.strike) style.strike = true;
  return style;
}

export function stripAnsi(input: string): string {
  return input.replace(ANSI_TOKEN_RE, '');
}

/**
 * 将单行包含 ANSI SGR 转义序列的文本解析为结构化样式分片。
 */
export function parseAnsiLine(
  input: string,
  carryState?: ParserState,
): AnsiSegment[] {
  const state = carryState ?? createInitialState();
  const segments: AnsiSegment[] = [];
  ANSI_TOKEN_RE.lastIndex = 0;

  let lastIndex = 0;
  let match: RegExpExecArray | null;
  while ((match = ANSI_TOKEN_RE.exec(input)) !== null) {
    if (match.index > lastIndex) {
      const text = input.slice(lastIndex, match.index);
      if (text.length > 0) {
        segments.push({text, style: snapshotStyle(state)});
      }
    }
    const params = match[1];
    const finalByte = match[2];
    if (finalByte === 'm' && params !== undefined) {
      applySgrParams(state, params);
    }
    lastIndex = ANSI_TOKEN_RE.lastIndex;
  }

  if (lastIndex < input.length) {
    segments.push({
      text: input.slice(lastIndex),
      style: snapshotStyle(state),
    });
  }

  return segments;
}

/**
 * 将同一步骤内按 `seq` 排序的流式分片组装为逐行渲染数据。
 * 处理跨分片截断行、CRLF、以及进度条常用的孤立 `\r` 覆盖行为。
 */
export function assembleLogLines(chunks: StepLogChunk[]): TerminalLogLine[] {
  if (chunks.length === 0) {
    return [];
  }

  const lines: TerminalLogLine[] = [];
  const state = createInitialState();

  let currentBuffer = '';
  let currentStream: LogStreamType = chunks[0]!.stream;
  let currentTimestamp = chunks[0]!.timestamp;
  let currentSeq = chunks[0]!.seq;

  const flushLine = () => {
    const normalized = applyCarriageReturnOverwrite(currentBuffer);
    const segments = parseAnsiLine(normalized, state);
    const rawText = stripAnsi(normalized);
    lines.push({
      lineNo: lines.length + 1,
      seq: currentSeq,
      timestamp: currentTimestamp,
      stream: currentStream,
      segments,
      rawText,
    });
    currentBuffer = '';
  };

  for (const chunk of chunks) {
    // 不同流切换时若缓冲仍有未换行内容，先落行避免 stdout/stderr/system 串行
    if (currentBuffer.length > 0 && chunk.stream !== currentStream) {
      flushLine();
    }

    if (currentBuffer.length === 0) {
      currentStream = chunk.stream;
      currentTimestamp = chunk.timestamp;
      currentSeq = chunk.seq;
    }

    const normalizedChunk = chunk.text.replace(/\r\n/g, '\n');
    let start = 0;
    let nlIdx = normalizedChunk.indexOf('\n', start);
    while (nlIdx !== -1) {
      currentBuffer += normalizedChunk.slice(start, nlIdx);
      flushLine();
      start = nlIdx + 1;
      currentStream = chunk.stream;
      currentTimestamp = chunk.timestamp;
      currentSeq = chunk.seq;
      nlIdx = normalizedChunk.indexOf('\n', start);
    }

    if (start < normalizedChunk.length) {
      currentBuffer += normalizedChunk.slice(start);
    }
  }

  if (currentBuffer.length > 0) {
    flushLine();
  }

  return lines;
}

function applyCarriageReturnOverwrite(line: string): string {
  if (!line.includes('\r')) {
    return line;
  }
  const parts = line.split('\r');
  for (let i = parts.length - 1; i >= 0; i -= 1) {
    const candidate = parts[i];
    if (candidate && candidate.length > 0) {
      return candidate;
    }
  }
  return '';
}

export function formatAnsiStyleObject(
  style: AnsiTextStyle,
): Record<string, string> {
  const css: Record<string, string> = {};
  if (style.fg) css.color = style.fg;
  if (style.bg) css.backgroundColor = style.bg;
  if (style.bold) css.fontWeight = '600';
  if (style.dim) css.opacity = '0.68';
  if (style.italic) css.fontStyle = 'italic';
  if (style.underline && style.strike) {
    css.textDecoration = 'underline line-through';
  } else if (style.underline) {
    css.textDecoration = 'underline';
  } else if (style.strike) {
    css.textDecoration = 'line-through';
  }
  return css;
}
