/** The trip-ai function's wire and data types (API_CONTRACT §2.16, §3.22, §3.30). Types only. */

import type { AVOID, BUDGETS, INTERESTS, PACES, TRANSPORT } from "./limits.ts";

export type Interest = typeof INTERESTS[number];
export type Avoid = typeof AVOID[number];
export type Transport = typeof TRANSPORT[number];
export type TravelMode = "walk" | "drive" | "transit";

/** A place in a snapshot: never a maps id. tz is a zone the sender knows by name, else null. */
export interface SnapshotPlace {
  name: string;
  address: string | null;
  lat: number;
  lng: number;
  tz: string | null;
}

/** A trip, stop or sub-stop (API_CONTRACT §2.16's snapshot). */
export interface SnapshotNode {
  id: string;
  parentId: string | null;
  name: string;
  zone: string | null;
  startDate: string | null;
  endDate: string | null;
  place: SnapshotPlace | null;
}

export interface SnapshotPlan {
  id: string;
  listId: string;
  name: string;
  dayDate: string | null;
  startAt: string | null;
  endAt: string | null;
  durationMinutes: number | null;
  place: SnapshotPlace | null;
  travelMode: TravelMode | null;
  booked: boolean;
}

/** What a generation or a decision may know about a trip: the server's for a shared trip, the app's upload for a
 *  local one (validated by validate.ts, never stored). Nodes and plans in id order. */
export interface Snapshot {
  nodes: SnapshotNode[];
  plans: SnapshotPlan[];
}

/** A run's scope: 1-10 stops and 1-7 days (sorted, as SQL stores it). */
export interface Scope {
  listIds: string[];
  days: string[];
}

/** The questionnaire's answers (API_CONTRACT §3.30). Lists in taxonomy order, no repeats. */
export interface Preferences {
  interests: Interest[];
  transport: Transport[];
  pace: typeof PACES[number];
  budget: typeof BUDGETS[number];
  startHour: number;
  endHour: number;
  maxWalkMinutes: number;
  avoid: Avoid[];
  needs: { children: boolean; stepFree: boolean; meals: boolean };
}

/** The server-ordered taxonomy ids the questionnaire shows. */
export interface Questions {
  interests: Interest[];
  avoid: Avoid[];
}

export interface DraftPlace {
  name: string;
  address: string | null;
  lat: number;
  lng: number;
  tz: string | null;
  mapsId: string | null;
}

/** One draft as clearlist_trip_ai_publish takes it. */
export interface DraftRow {
  listId: string;
  name: string;
  category: Interest;
  zone: string;
  reason: string;
  travelMode: TravelMode;
  transport: Transport;
  validation: "current" | "needs_checking";
  dayDate: string | null;
  startAt: string | null;
  endAt: string | null;
  place: DraftPlace | null;
  travelMinutes: number | null;
  routeSource: "apple" | null;
  routeCheckedAt: string | null;
}

/** What a run records about its cost: never content. */
export interface Usage {
  model?: string;
  inputTokens?: number;
  outputTokens?: number;
  latencyMs?: number;
  appleCalls?: number;
}

/** run.error (API_CONTRACT §3.22): why a run ended without drafts. */
export type RunErrorCode =
  | "provider_unavailable" | "provider_timeout" | "provider_refused" | "provider_truncated" | "invalid_provider_response"
  | "no_candidates" | "trip_changed" | "cancelled" | "consent_revoked" | "forbidden" | "interrupted" | "deadline" | "too_many";

export type Stage = "model" | "places" | "schedule" | "publish";

/** The run object of the state (API_CONTRACT §3.22). */
export interface RunJson {
  id: string;
  status: "questions" | "generating" | "ready" | "failed" | "cancelled" | "expired";
  stage: Stage | null;
  mine: boolean;
  requestedBy: string;
  scope: Scope | null;
  error: string | null;
  consentExpiresAt: string | null;
  createdAt: string;
  updatedAt: string;
}

/** The state object every op answers with (API_CONTRACT §3.22); the handler passes it through as SQL built it. */
export type State = Record<string, unknown> & { tripId: string; mode: "shared" | "local"; run: RunJson | null };

/** accept's items. */
export interface AcceptItem {
  suggestionId: string;
  revision: number;
}

/** edit's changes: the time group (dayDate, startAt, endAt) is all present or all absent. */
export interface Changes {
  name?: string;
  listId?: string;
  travelMode?: TravelMode;
  dayDate?: string | null;
  startAt?: string | null;
  endAt?: string | null;
}

/** The Edge function's check of an edited draft's placement (clearlist_trip_ai_edit's p_checks). */
export interface PlacementChecks {
  validation: "current" | "needs_checking";
  travelMinutes: number | null;
  routeSource: "apple" | null;
  routeCheckedAt: string | null;
}

/** A conflict of an accept or edit (API_CONTRACT §3.30). */
export interface Conflict {
  suggestionId: string;
  reason: "overlap" | "travel" | "outside_stop" | "stop_gone" | "revision_changed" | "not_suggested";
}
