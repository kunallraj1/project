import type { Agent, AgentStatus, LogTail, LoopStatus, Order, Suggestion, SuggestionStatus } from './types';

async function json<T>(input: RequestInfo, init?: RequestInit): Promise<T> {
  const res = await fetch(input, init);
  if (!res.ok) {
    throw new Error(`${(init?.method ?? 'GET')} ${typeof input === 'string' ? input : ''} → ${res.status}`);
  }
  return res.json() as Promise<T>;
}

export const api = {
  agents: () => json<Agent[]>('/agents'),
  orders: () => json<Order[]>('/orders'),
  suggestions: () => json<Suggestion[]>('/suggestions'),
  strategy: () => json<{ active: string; known: string[] }>('/admin/routing/strategy'),
  loopStatus: () => json<LoopStatus>('/loop/status'),
  logs: (since: number) => json<LogTail>(`/logs?since=${since}&limit=300`),
  setStrategy: (name: string) =>
    json<{ active: string }>('/admin/routing/strategy', {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ name }),
    }),
  setAgentStatus: (id: string, status: AgentStatus) =>
    json<Agent>(`/agents/${id}/status`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ status }),
    }),
  decideSuggestion: (id: string, status: SuggestionStatus) =>
    json<Suggestion>(`/suggestions/${id}`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ status }),
    }),
  suggestForOrder: (orderId: string) =>
    json<Suggestion>(`/orders/${orderId}/suggest`, { method: 'POST' }),
};
