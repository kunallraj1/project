import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { api } from './api';
import type { Agent, BusyAgent, Order, Suggestion, SuggestionStatus } from './types';
import { AgentList } from './components/AgentList';
import { SuggestionCard } from './components/SuggestionCard';
import { LogsPanel } from './components/LogsPanel';

const POLL_IDLE_MS = 4000;
const POLL_BUSY_MS = 1500; // tighter cadence while the agentic loop is running

export default function App() {
  const [agents, setAgents] = useState<Agent[]>([]);
  const [orders, setOrders] = useState<Order[]>([]);
  const [suggestions, setSuggestions] = useState<Suggestion[]>([]);
  const [strategies, setStrategies] = useState<{ active: string; known: string[] }>({ active: '', known: [] });
  const [loopBusy, setLoopBusy] = useState<BusyAgent[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [busyIds, setBusyIds] = useState<Set<string>>(new Set());

  // Optimistic local flag: the listener registers as busy ~100-500ms after the PATCH
  // response, so without this the UI's first poll can miss the busy window entirely.
  // When the server confirms the agent is busy, or 12s elapses, we let it expire.
  const [recentOfflineFlips, setRecentOfflineFlips] = useState<Map<string, number>>(new Map());
  const [logsOpen, setLogsOpen] = useState(false);

  // refresh ticks; track latest ref to avoid stale closure issues during polling
  const refreshRef = useRef<() => Promise<void>>();
  refreshRef.current = useCallback(async () => {
    try {
      const [a, o, s, st, lp] = await Promise.all([
        api.agents(),
        api.orders(),
        api.suggestions(),
        api.strategy(),
        api.loopStatus(),
      ]);
      setAgents(a);
      setOrders(o);
      setSuggestions(s);
      setStrategies(st);
      setLoopBusy(lp.busy);
      setError(null);
    } catch (e: unknown) {
      setError(e instanceof Error ? e.message : 'Failed to refresh');
    } finally {
      setLoading(false);
    }
  }, []);

  // Adaptive cadence — 1.5s while the loop is running (or optimistically marked
  // busy from a recent click), 4s otherwise.
  const busyForCadence = loopBusy.length > 0 || recentOfflineFlips.size > 0;
  useEffect(() => {
    refreshRef.current?.();
    let stop = false;
    let timer: ReturnType<typeof setTimeout>;
    const tick = async () => {
      if (stop) return;
      await refreshRef.current?.();
      if (stop) return;
      timer = setTimeout(tick, busyForCadence ? POLL_BUSY_MS : POLL_IDLE_MS);
    };
    timer = setTimeout(tick, busyForCadence ? POLL_BUSY_MS : POLL_IDLE_MS);
    return () => {
      stop = true;
      clearTimeout(timer);
    };
  }, [busyForCadence]);

  const agentLookup = useMemo(() => new Map(agents.map((a) => [a.id, a])), [agents]);
  const orderLookup = useMemo(() => new Map(orders.map((o) => [o.id, o])), [orders]);

  // Effective busy set = server-reported + recent optimistic flips.
  // The optimistic side falls off after 12s; meanwhile a tick-cleaner sweeps stale entries.
  const busyAgentIds = useMemo(() => {
    const s = new Set<string>(loopBusy.map((b) => b.agentId));
    for (const id of recentOfflineFlips.keys()) s.add(id);
    return s;
  }, [loopBusy, recentOfflineFlips]);

  useEffect(() => {
    if (recentOfflineFlips.size === 0) return;
    const t = setInterval(() => {
      setRecentOfflineFlips((m) => {
        const now = Date.now();
        let changed = false;
        const next = new Map(m);
        for (const [id, ts] of next) {
          if (now - ts > 12000) {
            next.delete(id);
            changed = true;
          }
        }
        return changed ? next : m;
      });
    }, 1000);
    return () => clearInterval(t);
  }, [recentOfflineFlips.size]);
  const pendingSuggestions = useMemo(
    () =>
      suggestions
        .filter((s) => s.status === 'PENDING')
        // newest first
        .sort((a, b) => b.createdAt.localeCompare(a.createdAt)),
    [suggestions],
  );

  function markBusy(id: string, busy: boolean) {
    setBusyIds((prev) => {
      const next = new Set(prev);
      if (busy) next.add(id);
      else next.delete(id);
      return next;
    });
  }

  async function takeOffline(id: string) {
    markBusy(id, true);
    // Immediately mark this agent as "re-plan in flight" so the banner shows on the
    // first frame after the click, not on the first server poll that catches the loop.
    setRecentOfflineFlips((m) => {
      const next = new Map(m);
      next.set(id, Date.now());
      return next;
    });
    try {
      await api.setAgentStatus(id, 'OFFLINE');
      await refreshRef.current?.();
    } catch (e: unknown) {
      setError(e instanceof Error ? e.message : 'Failed to take agent offline');
      // PATCH failed — pull the optimistic flag back.
      setRecentOfflineFlips((m) => {
        const next = new Map(m);
        next.delete(id);
        return next;
      });
    } finally {
      markBusy(id, false);
    }
  }

  async function bringOnline(id: string) {
    markBusy(id, true);
    try {
      await api.setAgentStatus(id, 'AVAILABLE');
      await refreshRef.current?.();
    } catch (e: unknown) {
      setError(e instanceof Error ? e.message : 'Failed to bring agent online');
    } finally {
      markBusy(id, false);
    }
  }

  async function decide(id: string, status: SuggestionStatus) {
    markBusy(id, true);
    try {
      await api.decideSuggestion(id, status);
      await refreshRef.current?.();
    } catch (e: unknown) {
      setError(e instanceof Error ? e.message : 'Decision failed');
    } finally {
      markBusy(id, false);
    }
  }

  async function switchStrategy(name: string) {
    try {
      await api.setStrategy(name);
      await refreshRef.current?.();
    } catch (e: unknown) {
      setError(e instanceof Error ? e.message : 'Strategy switch failed');
    }
  }

  return (
    <>
      <header>
        <h1>ZipRun Ops</h1>
        <div className="meta">
          Strategy:{' '}
          <select
            value={strategies.active || ''}
            onChange={(e) => switchStrategy(e.target.value)}
          >
            {strategies.known.length === 0 && <option value="">…</option>}
            {strategies.known.map((s) => (
              <option key={s} value={s}>
                {s}
              </option>
            ))}
          </select>
        </div>
        <div className="meta">
          <span className="refresh-indicator" />
          {busyForCadence
            ? ` polling every ${POLL_BUSY_MS / 1000}s (loop active)`
            : ` polling every ${POLL_IDLE_MS / 1000}s`}
        </div>
        <button onClick={() => setLogsOpen((o) => !o)} title="Toggle backend logs">
          {logsOpen ? '✕ Logs' : '☰ Logs'}
        </button>
      </header>

      {error && <div className="error">{error}</div>}

      {busyAgentIds.size > 0 && (
        <div className="loop-banner">
          <span className="loop-spinner" />
          {strategies.active === 'ai' ? '🤖 AI reasoning' : 'Re-planning'}
          {' '}
          stranded orders for {Array.from(busyAgentIds)
            .map((id) => agentLookup.get(id)?.name ?? id)
            .join(', ')}…
          <span className="loop-hint">
            {strategies.active === 'ai'
              ? 'LLM calls take a few seconds each; suggestions land as they complete.'
              : 'Suggestions will appear in a moment.'}
          </span>
        </div>
      )}

      <main>
        <section>
          <h2>Agents</h2>
          {loading && agents.length === 0 ? (
            <div className="empty">Loading…</div>
          ) : (
            <AgentList
              agents={agents}
              onTakeOffline={takeOffline}
              onBringOnline={bringOnline}
              busyIds={busyIds}
              loopBusyIds={busyAgentIds}
            />
          )}
        </section>

        <section>
          <h2>
            Pending suggestions ({pendingSuggestions.length})
            {pendingSuggestions.some((s) => s.triggerReason === 'AGENT_OFFLINE') && (
              <span style={{ marginLeft: 10, fontWeight: 400, color: '#6b7280' }}>
                — agentic re-plans appear here automatically
              </span>
            )}
          </h2>
          {loading && pendingSuggestions.length === 0 ? (
            <div className="empty">Loading…</div>
          ) : pendingSuggestions.length === 0 ? (
            <div className="empty">
              No pending suggestions. Take an agent offline to trigger the agentic loop.
            </div>
          ) : (
            pendingSuggestions.map((s) => (
              <SuggestionCard
                key={s.id}
                suggestion={s}
                order={orderLookup.get(s.orderId)}
                agentLookup={agentLookup}
                decide={decide}
                busy={busyIds.has(s.id)}
              />
            ))
          )}
        </section>
      </main>

      <LogsPanel open={logsOpen} onClose={() => setLogsOpen(false)} />
    </>
  );
}
