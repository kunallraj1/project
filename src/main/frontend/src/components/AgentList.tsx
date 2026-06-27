import type { Agent } from '../types';

interface Props {
  agents: Agent[];
  onTakeOffline: (id: string) => void;
  onBringOnline: (id: string) => void;
  busyIds: Set<string>;
  loopBusyIds: Set<string>;
}

export function AgentList({ agents, onTakeOffline, onBringOnline, busyIds, loopBusyIds }: Props) {
  if (agents.length === 0) {
    return <div className="empty">No agents.</div>;
  }
  return (
    <div>
      {agents.map((a) => (
        <div key={a.id} className={loopBusyIds.has(a.id) ? 'agent-row loop-busy' : 'agent-row'}>
          <div>
            <div className="name">
              {a.name}
              {loopBusyIds.has(a.id) && (
                <span className="loop-tag">
                  <span className="loop-spinner" /> reasoning…
                </span>
              )}
            </div>
            <div className="id">
              {a.id} <span className="load">load {a.activeOrderCount}</span>
            </div>
          </div>
          <span className={`pill pill-${a.status.toLowerCase()}`}>{a.status}</span>
          {a.status === 'OFFLINE' ? (
            <button
              onClick={() => onBringOnline(a.id)}
              disabled={busyIds.has(a.id)}
              title="Set to AVAILABLE"
            >
              Online
            </button>
          ) : (
            <button
              className="danger"
              onClick={() => onTakeOffline(a.id)}
              disabled={busyIds.has(a.id)}
              title="Trigger the agentic re-plan loop"
            >
              Offline
            </button>
          )}
        </div>
      ))}
    </div>
  );
}
