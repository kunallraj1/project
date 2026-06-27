export type AgentStatus = 'AVAILABLE' | 'BUSY' | 'OFFLINE';
export type OrderStatus = 'ASSIGNED' | 'REASSIGNMENT_PENDING' | 'REASSIGNED' | 'DELIVERED';
export type SuggestionStatus = 'PENDING' | 'ACCEPTED' | 'REJECTED';
export type TriggerReason = 'INITIAL' | 'AGENT_OFFLINE';

export interface Agent {
  id: string;
  name: string;
  activeOrderCount: number;
  status: AgentStatus;
  zone: string | null;
  maxCapacity: number | null;
}

export interface Order {
  id: string;
  description: string;
  assignedAgentId: string;
  status: OrderStatus;
  createdAt: string;
  zone: string | null;
  weightClass: string | null;
  slaDeadline: string | null;
}

export interface BusyAgent {
  agentId: string;
  startedAt: string;
}

export interface LoopStatus {
  busy: BusyAgent[];
}

export type LogLevel = 'TRACE' | 'DEBUG' | 'INFO' | 'WARN' | 'ERROR';

export interface LogEntry {
  seq: number;
  ts: string;
  level: LogLevel;
  logger: string;
  message: string;
}

export interface LogTail {
  entries: LogEntry[];
  since: number;
  latest: number;
}

export interface Suggestion {
  id: string;
  orderId: string;
  recommendedAgentId: string | null;
  confidence: number;
  reasoning: string;
  status: SuggestionStatus;
  triggerReason: TriggerReason;
  createdAt: string;
}
