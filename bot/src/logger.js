/**
 * Minimal pino-compatible logger (Baileys only needs trace/debug/info/warn/error + child).
 * No dependency, human readable output, level filter per call.
 */
const LEVELS = { trace: 10, debug: 20, info: 30, warn: 40, error: 50, fatal: 60, silent: 100 };

const COLORS = {
  trace: '\x1b[90m',
  debug: '\x1b[36m',
  info: '\x1b[32m',
  warn: '\x1b[33m',
  error: '\x1b[31m',
  fatal: '\x1b[35m',
};

function format(args) {
  const parts = [];
  for (const arg of args) {
    if (typeof arg === 'string') {
      parts.push(arg);
    } else if (arg instanceof Error) {
      parts.push(`${arg.name}: ${arg.message}${arg.stack ? `\n${arg.stack}` : ''}`);
    } else {
      try {
        parts.push(JSON.stringify(arg));
      } catch {
        parts.push(String(arg));
      }
    }
  }
  return parts.join(' ');
}

export function createLogger({ level = 'info', name = 'wamc-bot' } = {}) {
  const state = { level };

  function write(levelName, args) {
    if ((LEVELS[levelName] ?? 30) < (LEVELS[state.level] ?? 30)) return;
    const time = new Date().toISOString().slice(11, 19);
    const color = COLORS[levelName] ?? '';
    const reset = color ? '\x1b[0m' : '';
    process.stdout.write(
      `${color}[${time}] [${name}] ${levelName.toUpperCase().padEnd(5)}${reset} ${format(args)}\n`,
    );
  }

  const logger = {
    get level() {
      return state.level;
    },
    set level(value) {
      state.level = value;
    },
    child(childName) {
      // Baileys creates child loggers; share the level so /wamc-style global tuning works.
      return createLogger({ level: state.level, name: `${name}/${childName}` });
    },
    trace: (...args) => write('trace', args),
    debug: (...args) => write('debug', args),
    info: (...args) => write('info', args),
    warn: (...args) => write('warn', args),
    error: (...args) => write('error', args),
    fatal: (...args) => write('fatal', args),
  };

  return logger;
}