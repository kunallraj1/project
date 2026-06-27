import type { Agent, Order, Suggestion, SuggestionStatus } from '../types';

interface Props {
  suggestion: Suggestion;
  order?: Order;
  agentLookup: Map<string, Agent>;
  decide: (id: string, status: SuggestionStatus) => void;
  busy: boolean;
}

export function SuggestionCard({ suggestion, order, agentLookup, decide, busy }: Props) {
  const recAgent = suggestion.recommendedAgentId ? agentLookup.get(suggestion.recommendedAgentId) : null;
  const fromAgent = order ? agentLookup.get(order.assignedAgentId) : null;
  const isEscalation = suggestion.recommendedAgentId == null;

  const badgeClass = isEscalation
    ? 'badge badge-escalation'
    : suggestion.triggerReason === 'AGENT_OFFLINE'
    ? 'badge badge-agentic'
    : 'badge badge-manual';
  const badgeText = isEscalation
    ? 'Escalation'
    : suggestion.triggerReason === 'AGENT_OFFLINE'
    ? 'Agentic'
    : 'Manual';

  return (
    <div className="card">
      <div className="card-head">
        <span className="order-id">{suggestion.orderId}</span>
        <span className="desc">{order?.description ?? '(order not in current view)'}</span>
        <span className={badgeClass}>{badgeText}</span>
      </div>
      <div className="card-body">
        {fromAgent && (
          <div className="card-row">
            <span className="label">Was held by</span>
            {fromAgent.name} <span className="id">({fromAgent.id})</span>
          </div>
        )}
        <div className="card-row">
          <span className="label">Recommended</span>
          {recAgent ? (
            <>
              {recAgent.name} <span className="id">({recAgent.id})</span>
            </>
          ) : (
            <em>None — manual escalation required</em>
          )}
          {!isEscalation && (
            <>
              <span className="confidence-bar">
                <span
                  className="confidence-bar-fill"
                  style={{ width: `${Math.round(suggestion.confidence * 100)}%` }}
                />
              </span>
              {(suggestion.confidence * 100).toFixed(0)}%
            </>
          )}
        </div>
        {/* Reasoning verbatim — never paraphrase. */}
        <div className={isEscalation ? 'reasoning escalation' : 'reasoning'}>
          {suggestion.reasoning}
        </div>
        <div className="actions">
          <button
            className="primary"
            disabled={busy || isEscalation}
            onClick={() => decide(suggestion.id, 'ACCEPTED')}
            title={isEscalation ? 'No recommendation to accept' : 'Reassign order to recommended agent'}
          >
            Accept
          </button>
          <button
            className="danger"
            disabled={busy}
            onClick={() => decide(suggestion.id, 'REJECTED')}
          >
            Reject
          </button>
        </div>
      </div>
    </div>
  );
}
