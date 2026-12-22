// The JSON sent by the server; mirrors Model.scala and Session.scala.

export interface Step {
  state: string;
  input: string | null;
  vars: Record<string, string>;
}

export interface Scenario {
  id: string;
  title: string;
  kind: "counterexample" | "example" | "query";
  steps: Step[];
  loopsTo: number | null;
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

export interface Rule {
  name: string;
  holds: boolean;
  steps: number;
}

export interface Analysis {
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

export type Selection = { kind: "state"; state: string } | ({ kind: "edge" } & Edge) | null;

export interface View {
  model: string;
  source: string | null;
  error: string | null;
  analysis: Analysis | null;
  scenarios: Scenario[];
  shown: { id: string; step: number } | null;
  highlight: { states: string[]; edges: Edge[] };
  notes: Note[];
  selection: Selection;
}
