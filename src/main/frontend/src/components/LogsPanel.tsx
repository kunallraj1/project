import { useEffect, useMemo, useRef, useState } from 'react';
import { api } from '../api';
import type { LogEntry, LogLevel } from '../types';

const LEVEL_ORDER: LogLevel[] = ['DEBUG', 'INFO', 'WARN', 'ERROR'];

interface Props {
  open: boolean;
  onClose: () => void;
}

export function LogsPanel({ open, onClose }: Props) {
  const [entries, setEntries] = useState<LogEntry[]>([]);
  const [minLevel, setMinLevel] = useState<LogLevel>('INFO');
  const [filter, setFilter] = useState('');
  const [paused, setPaused] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const sinceRef = useRef(0);
  const logEndRef = useRef<HTMLDivElement | null>(null);
  const wrapRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    if (!open || paused) return;
    let stop = false;
    let timer: ReturnType<typeof setTimeout>;
    const tick = async () => {
      if (stop) return;
      try {
        const res = await api.logs(sinceRef.current);
        sinceRef.current = res.since;
        if (res.entries.length > 0) {
          setEntries((prev) => {
            const next = [...prev, ...res.entries];
            // bound memory at ~1500 entries client-side
            return next.length > 1500 ? next.slice(next.length - 1500) : next;
          });
        }
        setError(null);
      } catch (e) {
        setError(e instanceof Error ? e.message : 'log fetch failed');
      }
      if (stop) return;
      timer = setTimeout(tick, 1500);
    };
    tick();
    return () => {
      stop = true;
      clearTimeout(timer);
    };
  }, [open, paused]);

  // Auto-scroll to bottom on new entries when at-or-near the bottom.
  useEffect(() => {
    if (!open) return;
    const wrap = wrapRef.current;
    if (!wrap) return;
    const atBottom = wrap.scrollHeight - wrap.scrollTop - wrap.clientHeight < 80;
    if (atBottom) logEndRef.current?.scrollIntoView();
  }, [entries, open]);

  const filtered = useMemo(() => {
    const minIdx = LEVEL_ORDER.indexOf(minLevel);
    const needle = filter.trim().toLowerCase();
    return entries.filter((e) => {
      if (LEVEL_ORDER.indexOf(e.level) < minIdx) return false;
      if (needle && !`${e.logger} ${e.message}`.toLowerCase().includes(needle)) return false;
      return true;
    });
  }, [entries, minLevel, filter]);

  const counts = useMemo(() => {
    const c: Record<LogLevel, number> = { TRACE: 0, DEBUG: 0, INFO: 0, WARN: 0, ERROR: 0 };
    for (const e of entries) c[e.level] = (c[e.level] ?? 0) + 1;
    return c;
  }, [entries]);

  if (!open) return null;

  return (
    <div className="logs-panel">
      <div className="logs-head">
        <span className="logs-title">Backend logs</span>
        <span className="logs-count">
          {entries.length} entries
          {entries.length > 0 && (
            <>
              {' · '}
              <span className="lvl lvl-ERROR">ERR {counts.ERROR}</span>
              {' · '}
              <span className="lvl lvl-WARN">WARN {counts.WARN}</span>
              {' · '}
              <span className="lvl lvl-INFO">INFO {counts.INFO}</span>
            </>
          )}
        </span>
        <label className="logs-filter">
          Level:{' '}
          <select value={minLevel} onChange={(e) => setMinLevel(e.target.value as LogLevel)}>
            {LEVEL_ORDER.map((l) => (
              <option key={l} value={l}>
                {l}+
              </option>
            ))}
          </select>
        </label>
        <input
          className="logs-search"
          placeholder="filter…"
          value={filter}
          onChange={(e) => setFilter(e.target.value)}
        />
        <button onClick={() => setPaused((p) => !p)} title={paused ? 'Resume polling' : 'Pause polling'}>
          {paused ? '▶ Resume' : '⏸ Pause'}
        </button>
        <button onClick={() => setEntries([])} title="Clear local log buffer">
          Clear
        </button>
        <button onClick={onClose} title="Close">
          ✕
        </button>
      </div>
      {error && <div className="error" style={{ borderBottom: '1px solid #fecaca' }}>logs: {error}</div>}
      <div className="logs-body" ref={wrapRef}>
        {filtered.length === 0 ? (
          <div className="empty">No log entries match the current filter.</div>
        ) : (
          filtered.map((e) => (
            <div key={e.seq} className="log-line">
              <span className="log-ts">{e.ts.slice(11, 19)}</span>
              <span className={`log-level lvl-${e.level}`}>{e.level}</span>
              <span className="log-logger">{e.logger}</span>
              <span className="log-msg">{e.message}</span>
            </div>
          ))
        )}
        <div ref={logEndRef} />
      </div>
    </div>
  );
}
