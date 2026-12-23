import type { AccessCase, AuthzAnalysis, View } from "./types";

/** A row of the matrix: whose order it is, and the roles held. */
export interface Who {
  relation: string;
  roles: string[];
}

export interface Cell extends Who {
  action: string;
}

const sameWho = (a: Who, b: Who) => a.relation === b.relation && a.roles.join() === b.roles.join();

const whoName = (who: Who) =>
  who.roles.length
    ? `${who.roles.join(" + ")}${who.relation === "Owner" ? ", own order" : ""}`
    : who.relation === "Owner"
      ? "Owner"
      : "Other customer";

export const accessCases = (view: View): AccessCase[] => view.scenarios.filter((s): s is AccessCase => "grants" in s);

const inCell = (c: AccessCase, cell: Cell) => sameWho(c, cell) && c.action === cell.action;

function el<K extends keyof HTMLElementTagNameMap>(tag: K, text = "", className = ""): HTMLElementTagNameMap[K] {
  const element = document.createElement(tag);
  element.textContent = text;
  element.className = className;
  return element;
}

/** The customer rows, then each role by itself on someone else's order. */
function fixedRows(a: AuthzAnalysis): Who[] {
  const owner = a.relations.includes("Owner") ? "Owner" : a.relations[0]!;
  const other = a.relations.find((r) => r !== owner) ?? owner;
  return [
    { relation: owner, roles: [] },
    { relation: other, roles: [] },
    ...a.roles.map((role) => ({ relation: other, roles: [role] })),
  ];
}

/** The authorization matrix, with one more row for the combination the user picked. */
export function renderMatrix(
  view: View,
  a: AuthzAnalysis,
  custom: Who,
  chosen: Cell | null,
  pick: (who: Who) => void,
  choose: (cell: Cell) => void,
): HTMLElement[] {
  const cases = accessCases(view).filter((c) => c.kind === "case");
  const rows = fixedRows(a);
  const extra = !rows.some((row) => sameWho(row, custom));

  const toggle = (label: string, on: boolean, change: () => void) => {
    const box = el("input");
    box.type = "checkbox";
    box.checked = on;
    box.onchange = change;
    const wrapper = el("label");
    wrapper.append(box, ` ${label}`);
    return wrapper;
  };
  const picker = el("div", "", "picker");
  picker.append(
    el("span", "Try a combination:", "muted"),
    ...a.roles.map((role) =>
      toggle(role, custom.roles.includes(role), () => {
        const roles = a.roles.filter((r) => (r === role ? !custom.roles.includes(r) : custom.roles.includes(r)));
        pick({ relation: custom.relation, roles });
      }),
    ),
    toggle("own order", custom.relation === "Owner", () => {
      const relation = a.relations.find((r) => r !== custom.relation) ?? custom.relation;
      pick({ relation, roles: custom.roles });
    }),
  );

  const table = el("table", "", "matrix");
  const head = el("tr");
  head.append(el("th", "who"), ...a.actions.map((action) => el("th", action)));
  table.append(head);
  [...rows, ...(extra ? [custom] : [])].forEach((who, i) => {
    const row = el("tr", "", i >= rows.length ? "custom" : "");
    row.append(el("th", whoName(who)));
    a.actions.forEach((action) => {
      const cell: Cell = { ...who, action };
      const here = cases.filter((c) => inCell(c, cell));
      const allowed = here.filter((c) => c.grants.length);
      const text = !allowed.length
        ? "×"
        : allowed.length === here.length
          ? "○"
          : a.states.filter((s) => allowed.some((c) => c.state === s)).join(", ");
      const extent = !allowed.length ? "denied" : allowed.length === here.length ? "full" : "partial";
      const td = el("td", text, `clickable ${extent}`);
      if (here.some((c) => c.issues.length)) td.classList.add("bad");
      if (chosen && inCell({ ...chosen } as AccessCase, cell)) td.classList.add("active");
      // A highlighted or annotated grant marks every cell it allows something in.
      if (allowed.some((c) => c.grants.some((g) => view.highlight.states.includes(g)))) td.classList.add("marked");
      td.onclick = () => choose(cell);
      row.append(td);
    });
    table.append(row);
  });
  return [picker, table];
}

/** The chosen cell, state by state. */
export function cellDetail(view: View, a: AuthzAnalysis, cell: Cell | null): HTMLElement[] {
  if (!cell) return [el("span", "Choose a cell to see why it is allowed or denied.", "muted")];
  const here = accessCases(view).filter((c) => c.kind === "case" && inCell(c, cell));
  const table = el("table");
  a.states.forEach((state) => {
    const found = here.find((c) => c.state === state);
    if (!found) return;
    const row = el("tr", "", found.issues.length ? "bad" : "");
    row.append(
      el("td", state),
      el("td", found.grants.length ? "allowed" : "denied"),
      el("td", found.grants.join(", ")),
      el("td", found.issues.join(", ")),
    );
    table.append(row);
  });
  return [el("strong", `${whoName(cell)}: ${cell.action}`), table];
}
