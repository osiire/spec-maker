// The JSON sent by the server; mirrors Model.scala and Session.scala.

export interface Step {
  state: string;
  input: string | null;
  vars: Record<string, string>;
}

interface Found {
  id: string;
  title: string;
  kind: "counterexample" | "example" | "query";
  loopsTo: number | null;
}

/** A trace of a state machine. */
export interface Scenario extends Found {
  steps: Step[];
}

export interface Instance {
  nodes: { id: string; sig: string; marks: string[] }[];
  links: { from: string; to: string; label: string }[];
}

/** An instance of any other model, one per step if it changes over time. */
export interface ObjectScenario extends Found {
  instances: Instance[];
}

export interface Edge {
  from: string;
  input: string;
  to: string;
}

export interface Problem {
  kind: string;
  message: string;
  scenario: string | null;
}

export interface Arrow {
  from: string;
  to: string;
  when: string;
}

/** One input and the arrows that handle it. */
export interface RouteCase {
  id: string;
  title: string;
  kind: "case" | "query";
  values: { property: string; value: string }[];
  arrows: Arrow[];
  issues: string[];
  /** The path in order, if work can go back; otherwise empty. */
  visits: { step: string; wrote: string[]; arrow: Arrow | null }[];
  looping: boolean;
}

export interface RoutingAnalysis {
  type: "routing";
  steps: { id: string; kind: string; writes: string }[];
  arrows: Arrow[];
  properties: string[];
  rules: Rule[];
  problems: Problem[];
}

/** Who asks to do what, and the grants that allow it; none means denied. */
export interface AccessCase {
  id: string;
  title: string;
  kind: "case" | "query";
  relation: string;
  roles: string[];
  action: string;
  state: string;
  grants: string[];
  issues: string[];
}

export interface AuthzAnalysis {
  type: "authz";
  relations: string[];
  roles: string[];
  actions: string[];
  states: string[];
  grants: { id: string; when: string }[];
  rules: Rule[];
  problems: Problem[];
}

export interface Rule {
  name: string;
  holds: boolean;
  bound: string;
}

export interface ObjectAnalysis {
  type: "objects";
  rules: Rule[];
  problems: Problem[];
}

export interface Analysis {
  type: "machine";
  states: string[];
  events: string[];
  initial: string[];
  finals: string[];
  edges: Edge[];
  rules: Rule[];
  problems: Problem[];
  steps: number;
  scope: number | null;
}

export interface Note {
  state: string | null;
  edge: Edge | null;
  text: string;
}

export type Selection =
  | { kind: "state"; state: string }
  | ({ kind: "edge" } & Edge)
  | { kind: "object"; object: string }
  | { kind: "cell"; relation: string; roles: string[]; action: string }
  | null;

export interface View {
  model: string | null;
  source: string | null;
  error: string | null;
  analysis: Analysis | ObjectAnalysis | RoutingAnalysis | AuthzAnalysis | null;
  scenarios: (Scenario | ObjectScenario | RouteCase | AccessCase)[];
  shown: { id: string; step: number } | null;
  highlight: { states: string[]; edges: Edge[] };
  notes: Note[];
  selection: Selection;
}
