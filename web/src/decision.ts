import type { DecisionAnalysis, DecisionCase, View } from "./types";

function el<K extends keyof HTMLElementTagNameMap>(tag: K, text = "", className = ""): HTMLElementTagNameMap[K] {
  const element = document.createElement(tag);
  element.textContent = text;
  element.className = className;
  return element;
}

export const decisionCases = (view: View): DecisionCase[] =>
  view.scenarios.filter((s): s is DecisionCase => "outcomes" in s);

const valueOf = (c: DecisionCase, property: string) => c.values.find((v) => v.property === property)?.value ?? "";

const outcomeText = (c: DecisionCase) => c.outcomes.map((o) => o.value).join(", ") || "—";

const sameInput = (a: DecisionCase, b: DecisionCase) => a.values.every((v) => valueOf(b, v.property) === v.value);

/** The row of the table that the shown scenario, possibly a query result, stands for. */
function shownRow(view: View): DecisionCase | undefined {
  const all = decisionCases(view);
  const shown = all.find((c) => c.id === view.shown?.id);
  return shown && all.find((c) => c.kind === "case" && sameInput(c, shown));
}

/** One row for each input: its properties, what is decided for it, and what is wrong with that. */
export function renderTable(view: View, a: DecisionAnalysis, choose: (id: string) => void): HTMLElement[] {
  const active = shownRow(view)?.id;
  const table = el("table", "", "matrix decision");
  const head = el("tr");
  head.append(
    ...a.properties.map((p) => el("th", p, "input")),
    ...a.outcomes.map((o) => el("th", o, "output")),
    el("th", "problem"),
  );
  table.append(head);
  decisionCases(view)
    .filter((c) => c.kind === "case")
    .forEach((c) => {
      const row = el("tr", "", "clickable");
      if (c.issues.length) row.classList.add("bad");
      if (c.id === active) row.classList.add("active");
      // A highlighted rule marks every row it applies to.
      if (c.rules.some((r) => view.highlight.states.includes(r))) row.classList.add("marked");
      row.append(
        ...a.properties.map((p) => el("td", valueOf(c, p), "input")),
        ...a.outcomes.map((o) => {
          const decided = c.outcomes.filter((x) => x.property === o).map((x) => x.value);
          return el("td", decided.join(", ") || "—", "output");
        }),
        el("td", c.issues.join(", ")),
      );
      row.onclick = () => choose(c.id);
      table.append(row);
    });
  return [table];
}

/** The chosen row: what is decided, by which rules, and what is wrong with it. */
export function caseDetail(view: View, a: DecisionAnalysis): HTMLElement[] {
  const found = shownRow(view);
  if (!found) return [el("span", "Choose a row to see which rules decide it.", "muted")];
  const table = el("table");
  found.rules.forEach((id) => {
    const rule = a.tableRules.find((r) => r.id === id);
    const row = el("tr");
    row.append(el("td", id), el("td", rule?.when || "always"), el("td", `→ ${rule?.then ?? ""}`));
    table.append(row);
  });
  const title = found.values.map((v) => `${v.property}: ${v.value}`).join("   ");
  return [
    el("strong", `${title} → ${outcomeText(found)}`),
    ...(found.issues.length ? [el("div", found.issues.join(", "), "problem")] : []),
    table,
  ];
}
