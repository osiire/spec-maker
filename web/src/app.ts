import cytoscape, { type ElementDefinition } from "cytoscape";
import dagre from "cytoscape-dagre";
import type { Arrow, Edge, FlowScenario, Instance, ObjectScenario, Scenario, Selection, View } from "./types";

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

// Marks starting with "=" name witnesses; the others are subset signatures.
const isWitness = (mark: string) => mark.startsWith("=");

const linkId = (l: Instance["links"][number]) => `link|${l.from}|${l.label}|${l.to}`;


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
    { selector: "node.witness", style: { "border-color": colour("--mark"), "border-width": 4, height: 58 } },
    { selector: ".absent", style: { display: "none" } },
    // Process flow: the shape tells the kind of step.
    { selector: "node.Choice", style: { shape: "diamond", height: 70, width: 140 } },
    { selector: "node.Fork, node.Join", style: { shape: "hexagon", "border-width": 4 } },
    { selector: "node.Start", style: { shape: "ellipse", width: 80 } },
    { selector: "node.End", style: { shape: "ellipse", "border-style": "double", "border-width": 6 } },
    { selector: "node.waiting", style: { "border-color": colour("--mark"), "border-width": 5 } },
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

const isMachine = () => view?.analysis?.type === "machine";

graph.on("tap", "node", (event) => {
  const id: string = event.target.id();
  select(isMachine() ? { kind: "state", state: id } : { kind: "object", object: id });
});
graph.on("tap", "edge", (event) => {
  if (!isMachine()) return;
  const { from, input, to } = event.target.data();
  select({ kind: "edge", from, input, to });
});
graph.on("tap", (event) => {
  if (event.target === graph) select(null);
});

const shownScenario = (): Scenario | undefined => {
  const s = view?.scenarios.find((x) => x.id === view?.shown?.id);
  return s && "steps" in s ? s : undefined;
};

const arrowId = (a: Arrow) => `${a.from}|${a.to}`;

/** The flow run being played. */
function flowRun(current: View): FlowScenario | undefined {
  const s = current.scenarios.find((x) => x.id === current.shown?.id);
  return s && "frames" in s ? s : undefined;
}

/** The object scenario being played, else the first counterexample or example. */
function playing(current: View): { scenario: ObjectScenario; step: number } | undefined {
  const all = current.scenarios.filter((s): s is ObjectScenario => "instances" in s);
  const chosen = all.find((s) => s.id === current.shown?.id);
  const scenario = chosen ?? all.find((s) => s.kind === "counterexample") ?? all[0];
  return scenario && { scenario, step: chosen ? (current.shown?.step ?? 0) : 0 };
}

/** Every object and link of any step, so that one layout serves the whole trace. */
function allElements(instances: Instance[]): ElementDefinition[] {
  const nodes = new Set(instances.flatMap((i) => i.nodes).map((n) => n.id));
  const links = new Map(instances.flatMap((i) => i.links).map((l) => [linkId(l), l]));
  return [
    ...[...nodes].map((id): ElementDefinition => ({ group: "nodes", data: { id, label: id } })),
    ...[...links].map(([id, l]): ElementDefinition => ({
      group: "edges",
      data: { id, source: l.from, target: l.to, label: l.label },
    })),
  ];
}

/** `rankSep` is the gap between columns; arrows with labels need room for them. */
function layout(rankSep = 110): void {
  const options = { name: "dagre", rankDir: "LR", nodeSep: 50, edgeSep: 40, rankSep, useDagreEdgeControlPoints: true };
  graph.layout(options as cytoscape.LayoutOptions).run();
  // A link back to the same object keeps its loop shape.
  graph.edges().filter((e) => !e.isLoop()).addClass("routed");
  graph.fit(undefined, 30);
}



function show(id: string, step: number): void {
  if (!view) return;
  view.shown = { id, step };
  post("/show", view.shown);
  render();
}

/** Redraws only when states or transitions change, so the layout stays put. */
function renderGraph(current: View): void {
  const a = current.analysis;
  // Objects are laid out once per scenario, so that they stay put between steps.
  const instances = a?.type === "objects" ? playing(current)?.scenario.instances : undefined;
  const shape =
    a?.type === "machine" ? [a.states, a.initial, a.finals, a.edges] : a?.type === "flow" ? [a.steps, a.arrows] : instances;
  const signature = JSON.stringify(shape ?? null);
  if (signature === drawn) return;
  drawn = signature;
  graph.elements().remove();
  if (instances) {
    graph.add(allElements(instances));
    layout();
  }
  if (a?.type === "flow") {
    graph.add([
      ...a.steps.map((s): ElementDefinition => ({ group: "nodes", data: { id: s.id, label: s.id }, classes: s.kind })),
      ...a.arrows.map((x): ElementDefinition => ({ group: "edges", data: { id: arrowId(x), source: x.from, target: x.to, label: "" } })),
    ]);
    layout(40);
  }
  if (a?.type !== "machine") return;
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
  layout();
}

/** Shows the objects and links of the current step, with highlights and notes. */
function renderObjects(current: View): void {
  const shown = playing(current);
  const instance = shown?.scenario.instances[shown.step];
  if (!instance) return;
  const links = new Set(instance.links.map(linkId));
  graph.batch(() => {
    graph.edges().forEach((edge) => void edge.toggleClass("absent", !links.has(edge.id())));
    graph.nodes().forEach((node) => {
      const present = instance.nodes.find((n) => n.id === node.id());
      const marks = present?.marks ?? [];
      const notes = current.notes.filter((n) => n.state === node.id()).map((n) => n.text);
      node.data("label", [node.id(), ...marks, ...notes].join("\n"));
      node.toggleClass("absent", !present);
      node.toggleClass("witness", marks.some(isWitness));
      node.toggleClass("highlight", current.highlight.states.includes(node.id()));
    });
  });
}

/** Highlights where work is waiting, and the step about to run. */
function renderFlowMarks(current: View): void {
  const frame = flowRun(current)?.frames[current.shown?.step ?? 0];
  graph.batch(() => {
    graph.elements().removeClass("highlight current waiting");
    current.highlight.states.forEach((s) => graph.getElementById(s).addClass("highlight"));
    graph.nodes().forEach((node) => {
      const notes = current.notes.filter((n) => n.state === node.id()).map((n) => n.text);
      node.data("label", [node.id(), ...notes].join("\n"));
    });
    frame?.tokens.forEach((t) => {
      graph.getElementById(arrowId(t)).addClass("highlight");
      graph.getElementById(t.to).addClass("waiting");
    });
    if (frame?.ran) graph.getElementById(frame.ran).removeClass("waiting").addClass("current");
  });
}

function renderMarks(current: View): void {
  if (current.analysis?.type === "flow") {
    renderFlowMarks(current);
    return;
  }
  if (current.analysis?.type !== "machine") {
    renderObjects(current);
    return;
  }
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
      const verdict = r.holds ? `holds (checked ${r.bound})` : "broken";
      return el("li", `${r.name}: ${verdict}`, r.holds ? "" : "problem");
    }),
  );
  const none = current.analysis ? "None found" : "Not checked";
  byId("problems").replaceChildren(...(problems.length ? problems : [el("li", none, "muted")]));

  byId("scenarios").replaceChildren(
    ...current.scenarios.map((s) => {
      const item = el("li", "", "clickable");
      if (s.id === current.shown?.id) item.classList.add("active");
      const summary =
        "steps" in s
          ? s.steps.flatMap((x) => x.input ?? []).join(" → ") || "no input"
          : "frames" in s
            ? s.frames.flatMap((f) => f.ran ?? []).join(" → ") || "nothing runs"
            : (s.instances[0]?.nodes.flatMap((n) => n.marks.filter(isWitness).map((m) => `${n.id} ${m}`)).join(", ") ?? "");
      item.append(el("strong", s.title), el("div", summary, "muted"));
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
  if (current.analysis?.type === "flow") {
    renderFlowPlayer(current, player);
    return;
  }
  if (current.analysis?.type === "objects") {
    renderObjectPlayer(current, player);
    return;
  }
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

function renderFlowPlayer(current: View, player: HTMLElement): void {
  const run = flowRun(current);
  if (!run || !current.shown) {
    player.replaceChildren(el("span", "Choose a problem or scenario to play it.", "muted"));
    return;
  }
  const { id, step } = current.shown;
  const button = (label: string, to: number, title: string) => {
    const b = el("button", label);
    b.title = title;
    b.disabled = to < 0 || to >= run.frames.length;
    b.onclick = () => show(id, to);
    return b;
  };
  const chips = run.frames.map((f, i) => {
    const chip = el("button", f.ran ?? "(waiting)", i === step ? "chip active" : "chip");
    chip.onclick = () => show(id, i);
    return chip;
  });
  player.replaceChildren(button("◀", step - 1, "Previous step"), button("▶", step + 1, "Next step"), ...chips);
}

function renderObjectPlayer(current: View, player: HTMLElement): void {
  const shown = playing(current);
  if (!shown) {
    player.replaceChildren(el("span", "No instance to show.", "muted"));
    return;
  }
  const { scenario, step } = shown;
  const parts: HTMLElement[] = [el("strong", scenario.title)];
  if (scenario.instances.length > 1) {
    scenario.instances.forEach((_, i) => {
      const chip = el("button", `Step ${i}`, i === step ? "chip active" : "chip");
      chip.onclick = () => show(scenario.id, i);
      parts.push(chip);
    });
    if (scenario.loopsTo !== null) parts.push(el("span", `(then back to step ${scenario.loopsTo})`, "muted"));
  }
  player.replaceChildren(...parts);
}

function renderSelection(): void {
  const s = view?.selection;
  const text = !s
    ? ""
    : s.kind === "state"
      ? `Selected state ${s.state}`
      : s.kind === "object"
        ? `Selected ${s.object}`
        : `Selected ${s.from} — ${s.input} → ${s.to}`;
  byId("selection").textContent = text;
}

function render(): void {
  if (!view) return;
  byId("model").textContent = view.model;
  const a = view.analysis;
  byId("bound").textContent =
    a?.type === "machine"
      ? `Diagram searched up to ${a.steps} steps, scope ${a.scope ?? "default"}`
      : a?.type === "flow"
        ? `Process flow, ${a.states} reachable states checked`
        : a
          ? "Object view"
          : "";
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
