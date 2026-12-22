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
}

/** A run of a process flow. */
export interface FlowScenario extends Found {
  frames: { ran: string | null; tokens: Arrow[] }[];
}

export interface FlowAnalysis {
  type: "flow";
  steps: { id: string; kind: string }[];
  arrows: Arrow[];
  rules: Rule[];
  problems: Problem[];
  states: number;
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
  | null;

export interface View {
  model: string;
  source: string | null;
  error: string | null;
  analysis: Analysis | ObjectAnalysis | FlowAnalysis | null;
  scenarios: (Scenario | ObjectScenario | FlowScenario)[];
  shown: { id: string; step: number } | null;
  highlight: { states: string[]; edges: Edge[] };
  notes: Note[];
  selection: Selection;
}
