import cytoscape, { type ElementDefinition } from "cytoscape";
import dagre from "cytoscape-dagre";
import { accessCases, cellDetail, renderMatrix, type Cell, type Who } from "./matrix";
import type { Arrow, Edge, Instance, ObjectScenario, RouteCase, Scenario, Selection, View } from "./types";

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
        "text-valign": "center", "text-wrap": "wrap", "font-size": 13, "font-weight": 500,
        "font-family": "Inter, system-ui, sans-serif",
        "background-color": colour("--panel"), color: colour("--text"),
        "border-width": 1.5, "border-color": colour("--line"),
        // A soft shadow that lifts the box off the dotted canvas.
        "underlay-color": colour("--text"), "underlay-opacity": 0.06, "underlay-padding": 3, "underlay-shape": "round-rectangle",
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
        "font-size": 12, "font-family": "Inter, system-ui, sans-serif", "text-wrap": "wrap", "text-background-shape": "roundrectangle", "text-background-padding": "3px", "text-background-color": colour("--bg"), "text-background-opacity": 1,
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
    // Room for the values the step writes.
    { selector: "node[?writes]", style: { width: 175, height: 56 } },
    { selector: "node.witness", style: { "border-color": colour("--mark"), "border-width": 4, height: 58 } },
    { selector: ".absent", style: { display: "none" } },
    // Routing: the shape tells the kind of step.
    { selector: "node.Start", style: { shape: "ellipse", width: 100, "underlay-shape": "ellipse" } },
    { selector: "node.End", style: { shape: "round-rectangle", "border-style": "double", "border-width": 6, width: 150 } },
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

// The permission matrix: the combination of roles being tried, and the cell being looked at.
let combination: Who = { relation: "Other", roles: [] };
let chosenCell: Cell | null = null;
let followed: string | null = null;

/** A scenario opened from the problem list or by the AI moves the matrix to its cell. */
function followShownCase(current: View): void {
  const id = current.shown?.id ?? null;
  if (id === followed) return;
  followed = id;
  const found = accessCases(current).find((c) => c.id === id);
  if (!found) return;
  chosenCell = { relation: found.relation, roles: found.roles, action: found.action };
  combination = { relation: found.relation, roles: found.roles };
}

function renderAuthz(current: View): void {
  if (current.analysis?.type !== "authz") return;
  followShownCase(current);
  const pick = (who: Who) => {
    combination = who;
    render();
  };
  const choose = (cell: Cell) => {
    chosenCell = cell;
    select({ kind: "cell", ...cell });
    render();
  };
  byId("matrix").replaceChildren(...renderMatrix(current, current.analysis, combination, chosenCell, pick, choose));
  byId("player").replaceChildren(...cellDetail(current, current.analysis, chosenCell));
}

/** The grants of a policy, each highlighting the cells it allows when clicked. */
function renderGrants(current: View): void {
  if (current.analysis?.type !== "authz") return;
  byId("scenarios").replaceChildren(
    ...current.analysis.grants.map((g) => {
      const on = current.highlight.states.includes(g.id);
      const item = el("li", "", on ? "clickable active" : "clickable");
      const notes = current.notes.filter((n) => n.state === g.id).map((n) => n.text);
      item.append(el("strong", g.id), el("div", [g.when, ...notes].join(" · "), "muted"));
      item.onclick = () => {
        current.highlight.states = on ? [] : [g.id];
        render();
      };
      return item;
    }),
  );
}

graph.on("tap", "node", (event) => {
  const id: string = event.target.id();
  select(isMachine() ? { kind: "state", state: id } : { kind: "object", object: id });
  if (view?.analysis?.type === "routing") render();
});
graph.on("tap", "edge", (event) => {
  const type = view?.analysis?.type;
  if (type !== "machine" && type !== "routing") return;
  const { from, input, to } = event.target.data();
  select({ kind: "edge", from, input, to });
  if (type === "routing") render();
});
graph.on("tap", (event) => {
  if (event.target !== graph) return;
  select(null);
  if (view?.analysis?.type === "routing") render();
});

const shownScenario = (): Scenario | undefined => {
  const s = view?.scenarios.find((x) => x.id === view?.shown?.id);
  return s && "steps" in s ? s : undefined;
};

const arrowId = (a: Arrow) => `${a.from}|${a.when}|${a.to}`;

const routeCases = (current: View): RouteCase[] => current.scenarios.filter((s): s is RouteCase => "values" in s);

const shownCase = (current: View): RouteCase | undefined => routeCases(current).find((c) => c.id === current.shown?.id);

/** The inputs that pass through the selected box or arrow; all of them if nothing is selected. */
function passing(current: View): RouteCase[] {
  const s = current.selection;
  const starts = current.analysis?.type === "routing" ? current.analysis.steps.filter((x) => x.kind === "Start") : [];
  return routeCases(current).filter((c) =>
    s?.kind === "object"
      ? starts.some((x) => x.id === s.object) || c.arrows.some((a) => a.to === s.object)
      : s?.kind === "edge"
        ? c.arrows.some((a) => a.from === s.from && a.when === s.input && a.to === s.to)
        : true,
  );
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
    a?.type === "machine" ? [a.states, a.initial, a.finals, a.edges] : a?.type === "routing" ? [a.steps, a.arrows] : instances;
  const signature = JSON.stringify(shape ?? null);
  if (signature === drawn) return;
  drawn = signature;
  graph.elements().remove();
  if (instances) {
    graph.add(allElements(instances));
    layout();
  }
  if (a?.type === "routing") {
    graph.add([
      ...a.steps.map((s): ElementDefinition => ({ group: "nodes", data: { id: s.id, label: s.id, writes: s.writes }, classes: s.kind })),
      ...a.arrows.map((x): ElementDefinition => ({
        group: "edges",
        data: { id: arrowId(x), source: x.from, target: x.to, label: x.when, from: x.from, input: x.when, to: x.to },
      })),
    ]);
    layout(150);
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

/** Highlights the path of the input on screen. */
function renderRouteMarks(current: View): void {
  const shown = shownCase(current);
  const starts = current.analysis?.type === "routing" ? current.analysis.steps.filter((s) => s.kind === "Start") : [];
  graph.batch(() => {
    graph.elements().removeClass("highlight current");
    current.highlight.states.forEach((s) => graph.getElementById(s).addClass("highlight"));
    graph.nodes().forEach((node) => {
      const notes = current.notes.filter((n) => n.state === node.id()).map((n) => n.text);
      const writes = node.data("writes") ? [`→ ${node.data("writes")}`] : [];
      node.data("label", [node.id(), ...writes, ...notes].join("\n"));
    });
    if (!shown) return;
    if (shown.visits.length) {
      // An ordered path: what has been passed is outlined, and where the input is now is filled.
      const at = current.shown?.step ?? 0;
      shown.visits.slice(0, at).forEach((v) => {
        graph.getElementById(v.step).addClass("highlight");
        if (v.arrow) graph.getElementById(arrowId(v.arrow)).addClass("highlight");
      });
      const here = shown.visits[at];
      if (here) graph.getElementById(here.step).addClass("current");
      return;
    }
    starts.forEach((s) => graph.getElementById(s.id).addClass("current"));
    shown.arrows.forEach((a) => {
      graph.getElementById(arrowId(a)).addClass("current");
      graph.getElementById(a.to).addClass("current");
    });
  });
}

function renderMarks(current: View): void {
  if (current.analysis?.type === "routing") {
    renderRouteMarks(current);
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

  const routing = current.analysis?.type === "routing";
  const authz = current.analysis?.type === "authz";
  byId("scenarios-title").textContent = routing ? "Inputs" : authz ? "Grants" : "Scenarios";
  if (authz) {
    renderGrants(current);
    return;
  }
  if (routing) {
    renderCases(current);
    return;
  }
  byId("scenarios").replaceChildren(
    ...current.scenarios.filter((s): s is Scenario | ObjectScenario => "steps" in s || "instances" in s).map((s) => {
      const item = el("li", "", "clickable");
      if (s.id === current.shown?.id) item.classList.add("active");
      const summary =
        "steps" in s
          ? s.steps.flatMap((x) => x.input ?? []).join(" → ") || "no input"
          : (s.instances[0]?.nodes.flatMap((n) => n.marks.filter(isWitness).map((m) => `${n.id} ${m}`)).join(", ") ?? "");
      item.append(el("strong", s.title), el("div", summary, "muted"));
      item.onclick = () => show(s.id, 0);
      return item;
    }),
  );
}

/** A table of inputs, one column per property, with what is wrong with each. */
function renderCases(current: View): void {
  if (current.analysis?.type !== "routing") return;
  const all = routeCases(current);
  const cases = passing(current);
  const head = el("tr");
  const ordered = all.some((c) => c.visits.length);
  document.body.classList.toggle("ordered", ordered);
  head.append(...current.analysis.properties.map((p) => el("th", p)), ...(ordered ? [el("th", "path")] : []), el("th", "problem"));
  const rows = cases.map((c) => {
    const row = el("tr", "", "clickable");
    if (c.id === current.shown?.id) row.classList.add("active");
    if (c.issues.length) row.classList.add("bad");
    row.append(...c.values.map((v) => el("td", v.value)));
    if (ordered) row.append(el("td", pathText(c)));
    row.append(el("td", c.issues.join(", ") || (c.kind === "query" ? "(query result)" : "")));
    row.onclick = () => show(c.id, 0);
    return row;
  });
  const table = el("table");
  table.append(head, ...rows);
  const s = current.selection;
  const where = s?.kind === "object" ? s.object : s?.kind === "edge" ? `${s.from} → ${s.to}` : "";
  const count = where ? `${cases.length} of ${all.length} ${ordered ? "paths" : "inputs"} pass ${where}. Click the background to show all.` : "";
  byId("scenarios").replaceChildren(...(count ? [el("li", count, "muted")] : []), table);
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

/** Makes `handle` drag one panel's size, which is kept in a CSS variable and remembered. */
function resizer(handle: HTMLElement, variable: string, size: (event: PointerEvent) => number): void {
  const key = `spec-maker.${variable.slice(2)}`;
  const apply = (value: string | null) => {
    if (value) document.body.style.setProperty(variable, value);
    else document.body.style.removeProperty(variable);
    graph.resize();
  };
  // Fits the diagram to its new space and remembers the size for the next visit.
  const done = () => {
    graph.fit(undefined, 30);
    const value = document.body.style.getPropertyValue(variable);
    if (value) localStorage.setItem(key, value);
    else localStorage.removeItem(key);
  };
  handle.onpointerdown = (event) => {
    event.preventDefault();
    handle.setPointerCapture(event.pointerId);
    handle.classList.add("dragging");
  };
  handle.onpointermove = (event) => {
    if (handle.hasPointerCapture(event.pointerId)) apply(`${Math.round(size(event))}px`);
  };
  handle.onlostpointercapture = () => {
    handle.classList.remove("dragging");
    done();
  };
  handle.ondblclick = () => {
    apply(null);
    done();
  };
  apply(localStorage.getItem(key));
}

const between = (value: number, min: number, max: number) => Math.max(min, Math.min(value, max));

// The code panel keeps at least 200px, and leaves 320px for the diagram.
resizer(byId("splitter"), "--code-width", (e) => between(innerWidth - e.clientX - 17, 200, innerWidth - 340));
// The handle sits above the player, so the panel below gets what is left under the two.
resizer(byId("row-splitter"), "--panel-height", (e) =>
  between(innerHeight - e.clientY - byId("player").offsetHeight - 23, 80, innerHeight - 280),
);

function renderPlayer(current: View): void {
  const player = byId("player");
  if (current.analysis?.type === "authz") return; // the matrix shows the chosen cell there
  if (current.analysis?.type === "routing") {
    renderRoutePlayer(current, player);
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

function renderRoutePlayer(current: View, player: HTMLElement): void {
  const shown = shownCase(current);
  if (!shown) {
    player.replaceChildren(el("span", "Choose an input below to see its path, or a box or arrow to see its inputs.", "muted"));
    return;
  }
  const cases = passing(current);
  const index = cases.findIndex((c) => c.id === shown.id);
  const button = (label: string, to: number, title: string) => {
    const b = el("button", label);
    b.title = title;
    const next = cases[to];
    b.disabled = !next;
    if (next) b.onclick = () => show(next.id, 0);
    return b;
  };
  if (shown.visits.length) {
    renderPath(current, player, shown);
    return;
  }
  const path = [shown.arrows[0]?.from, ...shown.arrows.map((a) => a.to)].filter(Boolean);
  player.replaceChildren(
    button("◀", index - 1, "Previous input"),
    button("▶", index + 1, "Next input"),
    el("strong", shown.values.map((v) => `${v.property}: ${v.value}`).join("   ")),
    el("span", `passes ${[...new Set(path)].join(", ")}`, "muted"),
  );
}

const visitName = (v: RouteCase["visits"][number]) => (v.wrote.length ? `${v.step}: ${v.wrote.join(" / ")}` : v.step);

const pathText = (c: RouteCase) => c.visits.map(visitName).join(" → ") + (c.looping ? " → …" : "");

/** The visits of one path, to step through. */
function renderPath(current: View, player: HTMLElement, shown: RouteCase): void {
  const at = current.shown?.step ?? 0;
  const button = (label: string, to: number, title: string) => {
    const b = el("button", label);
    b.title = title;
    b.disabled = to < 0 || to >= shown.visits.length;
    b.onclick = () => show(shown.id, to);
    return b;
  };
  const chips: HTMLElement[] = shown.visits.map((v, i) => {
    const chip = el("button", visitName(v), i === at ? "chip active" : "chip");
    chip.onclick = () => show(shown.id, i);
    return chip;
  });
  if (shown.looping) chips.push(el("span", "… goes round again", "muted"));
  player.replaceChildren(
    el("strong", shown.values.map((v) => `${v.property}: ${v.value}`).join("   "), "vars"),
    button("◀", at - 1, "Previous step"),
    button("▶", at + 1, "Next step"),
    ...chips,
  );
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
  const text = !s || s.kind === "cell"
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
  byId("model").textContent = view.model ?? "no model open: ask the AI to open one";
  const a = view.analysis;
  byId("bound").textContent =
    a?.type === "machine"
      ? `Diagram searched up to ${a.steps} steps, scope ${a.scope ?? "default"}`
      : a?.type === "routing"
        ? `Routing: ${routeCases(view).length} cases`
        : a?.type === "authz"
          ? `Permissions, ${accessCases(view).filter((c) => c.kind === "case").length} requests checked`
          : a
          ? "Object view"
          : "";
  byId("error").textContent = view.error ? view.error + (view.analysis ? "\n(showing the last version that worked)" : "") : "";
  renderCode(view);
  const legend = byId("legend");
  if (legend.hidden === (a?.type === "routing")) {
    legend.hidden = a?.type !== "routing";
    document.body.classList.toggle("routing", a?.type === "routing");
    graph.resize(); // before renderGraph, which fits the diagram to the space left
  }
  document.body.classList.toggle("authz", a?.type === "authz");
  graph.resize();
  renderGraph(view);
  renderMarks(view);
  renderAuthz(view);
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
