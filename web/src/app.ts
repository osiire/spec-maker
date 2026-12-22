import cytoscape, { type ElementDefinition } from "cytoscape";
import dagre from "cytoscape-dagre";
import type { Edge, Scenario, Selection, View } from "./types";

cytoscape.use(dagre);

let view: View | null = null;
let drawn = "";

function byId(id: string): HTMLElement {
  const element = document.getElementById(id);
  if (!element) throw new Error(`missing #${id}`);
  return element;
}

// Model names and notes are only ever inserted as text, never as markup.
function el<K extends keyof HTMLElementTagNameMap>(tag: K, text = "", className = ""): HTMLElementTagNameMap[K] {
  const element = document.createElement(tag);
  element.textContent = text;
  element.className = className;
  return element;
}

const edgeId = (e: Edge) => `${e.from}|${e.input}|${e.to}`;

const colour = (name: string) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();

const graph = cytoscape({
  container: byId("graph"),
  style: [
    {
      selector: "node",
      style: {
        label: "data(label)", shape: "round-rectangle", width: 120, height: 44,
        "text-valign": "center", "text-wrap": "wrap", "font-size": 13,
        "background-color": colour("--panel"), color: colour("--text"),
        "border-width": 1.5, "border-color": colour("--line"),
      },
    },
    { selector: "node.initial", style: { "border-width": 4 } },
    { selector: "node.final", style: { "border-style": "double", "border-width": 6 } },
    { selector: "node.unreachable", style: { "border-style": "dashed", opacity: 0.5 } },
    {
      selector: "edge",
      style: {
        label: "data(label)", "curve-style": "bezier", "target-arrow-shape": "triangle", width: 1.5,
        "line-color": colour("--line"), "target-arrow-color": colour("--line"), color: colour("--text"),
        "font-size": 12, "text-background-color": colour("--bg"), "text-background-opacity": 1,
        "control-point-step-size": 60,
      },
    },
    // Bend around the boxes, along the route the layout computed (see renderGraph).
    {
      selector: "edge.routed",
      style: {
        "curve-style": "unbundled-bezier",
        "control-point-weights": (edge: cytoscape.EdgeSingular) => edge.scratch("controlPointWeights"),
        "control-point-distances": (edge: cytoscape.EdgeSingular) => edge.scratch("controlPointDistances"),
        "edge-distances": "intersection",
      },
    },
    { selector: ".highlight", style: { "border-color": colour("--mark"), "line-color": colour("--mark"), "target-arrow-color": colour("--mark"), width: 4 } },
    { selector: "node.highlight", style: { "border-width": 5, width: 120 } },
    { selector: ".current", style: { "background-color": colour("--mark"), "line-color": colour("--mark"), "target-arrow-color": colour("--mark"), color: colour("--on-mark") } },
    { selector: "edge.current", style: { color: colour("--text"), width: 5 } },
    { selector: ":selected", style: { "overlay-color": colour("--mark"), "overlay-opacity": 0.2 } },
  ],
});

function post(path: string, body: unknown): void {
  void fetch(path, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
}

function select(selection: Selection): void {
  if (!view) return;
  view.selection = selection;
  post("/selection", selection);
  renderSelection();
}

graph.on("tap", "node", (event) => select({ kind: "state", state: event.target.id() }));
graph.on("tap", "edge", (event) => {
  const { from, input, to } = event.target.data();
  select({ kind: "edge", from, input, to });
});
graph.on("tap", (event) => {
  if (event.target === graph) select(null);
});

const shownScenario = (): Scenario | undefined => view?.scenarios.find((s) => s.id === view?.shown?.id);

function show(id: string, step: number): void {
  if (!view) return;
  view.shown = { id, step };
  post("/show", view.shown);
  render();
}

/** Redraws only when states or transitions change, so the layout stays put. */
function renderGraph(current: View): void {
  const a = current.analysis;
  const signature = JSON.stringify(a && [a.states, a.initial, a.finals, a.edges]);
  if (signature === drawn) return;
  drawn = signature;
  graph.elements().remove();
  if (!a) return;
  const reached = new Set([...a.initial, ...a.edges.flatMap((e) => [e.from, e.to])]);
  const nodes: ElementDefinition[] = a.states.map((s) => ({
    group: "nodes",
    data: { id: s, label: s },
    classes: [a.initial.includes(s) && "initial", a.finals.includes(s) && "final", !reached.has(s) && "unreachable"]
      .filter(Boolean)
      .join(" "),
  }));
  const edges: ElementDefinition[] = a.edges.map((e) => ({
    group: "edges",
    data: { id: edgeId(e), source: e.from, target: e.to, label: e.input, ...e },
  }));
  graph.add([...nodes, ...edges]);
  const options = { name: "dagre", rankDir: "LR", nodeSep: 50, edgeSep: 40, rankSep: 110, useDagreEdgeControlPoints: true };
  graph.layout(options as cytoscape.LayoutOptions).run();
  // A transition back to the same state keeps its loop shape.
  graph.edges().filter((e) => !e.isLoop()).addClass("routed");
  graph.fit(undefined, 30);
}

function renderMarks(current: View): void {
  graph.batch(() => {
    graph.elements().removeClass("highlight current");
    current.highlight.states.forEach((s) => graph.getElementById(s).addClass("highlight"));
    current.highlight.edges.forEach((e) => graph.getElementById(edgeId(e)).addClass("highlight"));

    graph.nodes().forEach((node) => {
      const notes = current.notes.filter((n) => n.state === node.id()).map((n) => n.text);
      node.data("label", [node.id(), ...notes].join("\n"));
    });
    graph.edges().forEach((edge) => {
      const notes = current.notes.filter((n) => n.edge && edgeId(n.edge) === edge.id()).map((n) => n.text);
      edge.data("label", [edge.data("input"), ...notes].join(" · "));
    });

    const scenario = shownScenario();
    const index = current.shown?.step ?? 0;
    if (!scenario) return;
    scenario.steps.forEach((step, i) => {
      const next = scenario.steps[i + 1];
      if (i >= index || !step.input || !next) return;
      graph.getElementById(edgeId({ from: step.state, input: step.input, to: next.state })).addClass("highlight");
    });
    const state = scenario.steps[index]?.state;
    if (state) graph.getElementById(state).addClass("current");
  });
}

function renderLists(current: View): void {
  const problems = (current.analysis?.problems ?? []).map((p) => {
    const item = el("li", p.message, "problem");
    const id = p.scenario;
    if (id) {
      item.classList.add("clickable");
      item.onclick = () => show(id, 0);
    }
    return item;
  });
  byId("rules").replaceChildren(
    ...(current.analysis?.rules ?? []).map((r) => {
      const verdict = r.holds ? `holds up to ${r.steps} steps` : "broken";
      return el("li", `${r.name}: ${verdict}`, r.holds ? "" : "problem");
    }),
  );
  byId("problems").replaceChildren(...(problems.length ? problems : [el("li", "None found", "muted")]));

  byId("scenarios").replaceChildren(
    ...current.scenarios.map((s) => {
      const item = el("li", "", "clickable");
      if (s.id === current.shown?.id) item.classList.add("active");
      item.append(el("strong", s.title), el("div", s.steps.flatMap((x) => x.input ?? []).join(" → ") || "no input", "muted"));
      item.onclick = () => show(s.id, 0);
      return item;
    }),
  );
}

// Comments come first so that keywords inside them are left alone.
const tokens =
  /(\/\*[\s\S]*?\*\/|(?:\/\/|--)[^\n]*)|\b(?:abstract|all|always|and|after|as|assert|before|but|check|disj|else|enum|eventually|exactly|extends|fact|for|fun|historically|iden|iff|implies|in|let|lone|module|no|none|not|once|one|open|or|pred|releases|run|seq|set|sig|since|some|steps|sum|triggered|univ|until|var)\b/g;

/** One row per line, with comments and keywords marked up. */
function codeLines(source: string): HTMLElement[] {
  const lines: HTMLElement[] = [];
  let line: HTMLElement;
  const newLine = () => {
    line = el("span", "", "text");
    const row = el("div", "", "line");
    row.append(el("span", String(lines.length + 1), "number"), line);
    lines.push(row);
  };
  const add = (text: string, className = "") => {
    text.split("\n").forEach((part, i) => {
      if (i > 0) newLine();
      if (part) line.append(el("span", part, className));
    });
  };
  newLine();
  let done = 0;
  for (const match of source.matchAll(tokens)) {
    add(source.slice(done, match.index));
    add(match[0], match[1] ? "comment" : "keyword");
    done = match.index + match[0].length;
  }
  add(source.slice(done));
  return lines;
}

let shownSource: string | null = null;

/** Rebuilt only when the text changes, so that scrolling is not lost. */
function renderCode(current: View): void {
  if (current.source === shownSource) return;
  shownSource = current.source;
  byId("code").replaceChildren(...codeLines(current.source ?? ""));
}

byId("toggle-code").onclick = (event) => {
  const hidden = document.body.classList.toggle("no-code");
  (event.currentTarget as HTMLElement).setAttribute("aria-pressed", String(!hidden));
  graph.resize();
  graph.fit(undefined, 30);
};

function renderPlayer(current: View): void {
  const player = byId("player");
  const scenario = shownScenario();
  if (!scenario || !current.shown) {
    player.replaceChildren(el("span", "Choose a problem or scenario to play it.", "muted"));
    return;
  }
  const { id, step } = current.shown;
  const button = (label: string, to: number, title: string) => {
    const b = el("button", label);
    b.title = title;
    b.disabled = to < 0 || to >= scenario.steps.length;
    b.onclick = () => show(id, to);
    return b;
  };
  const trace = el("span", "", "trace");
  scenario.steps.forEach((s, i) => {
    const chip = el("button", s.state, i === step ? "chip active" : "chip");
    chip.onclick = () => show(id, i);
    trace.append(chip);
    if (s.input) trace.append(el("span", ` ${s.input} → `, "muted"));
  });
  if (scenario.loopsTo !== null) trace.append(el("span", ` (repeats from step ${scenario.loopsTo})`, "muted"));
  const vars = Object.entries(scenario.steps[step]?.vars ?? {}).map(([k, v]) => `${k}: ${v}`);
  player.replaceChildren(
    button("◀", step - 1, "Previous step"),
    button("▶", step + 1, "Next step"),
    trace,
    el("div", vars.join("   "), "vars"),
  );
}

function renderSelection(): void {
  const s = view?.selection;
  const text = !s ? "" : s.kind === "state" ? `Selected state ${s.state}` : `Selected ${s.from} — ${s.input} → ${s.to}`;
  byId("selection").textContent = text;
}

function render(): void {
  if (!view) return;
  byId("model").textContent = view.model;
  const a = view.analysis;
  byId("bound").textContent = a ? `Diagram searched up to ${a.steps} steps, scope ${a.scope ?? "default"}` : "";
  byId("error").textContent = view.error ? view.error + (view.analysis ? "\n(showing the last version that worked)" : "") : "";
  renderCode(view);
  renderGraph(view);
  renderMarks(view);
  renderLists(view);
  renderPlayer(view);
  renderSelection();
}

const events = new EventSource("/events");
events.onmessage = (event) => {
  view = JSON.parse(event.data) as View;
  if (!view.selection) graph.elements().unselect();
  render();
};
events.onopen = () => byId("status").replaceChildren();
events.onerror = () => byId("status").replaceChildren("Disconnected from spec-maker, retrying…");
