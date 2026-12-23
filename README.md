# spec-maker

Design state machines together with an AI. You write the design in Alloy 6, the
solver finds input sequences, and a browser view that the AI can drive shows them.

![The spec-maker view playing a counterexample on the order lifecycle: the state diagram, the rules and scenarios, and the Alloy source](docs/screenshot.jpg)

## Build

    ./build.sh

This uses the JDK, sbt and Node.js in `.tools/` if present, otherwise those on your PATH.

## Use with Claude Code

Start `claude` in this folder and approve the `spec-maker` MCP server from `.mcp.json`.
Ask it to check the model; the reply includes the view's address
(normally http://127.0.0.1:4517/). The view shows the diagram next to the model's source,
which follows your edits (the **Code** button hides it). Then try:

- "How does a paid order get cancelled? Show me."
- "What other ways can an order reach Cancelled?"
- Click an arrow in the view and ask "should this be allowed?"

To work on another model, ask the AI to open it, or change the path in `.mcp.json`.

## Use without an AI

    ./spec-maker.sh view  examples/order.als
    ./spec-maker.sh check examples/order.als   # exit 1 if problems

`spec-maker.sh` uses the JDK in `.tools/` if present, otherwise `java` on your PATH.

Options: `--steps N` (trace length, default 10), `--scope N` (size bound for other
signatures, default 3), `--port N` (default 4517). For the AI, add them to `args` in `.mcp.json`.

## Writing a model

Any Alloy 6 model can be opened. Its `check` and `run` commands are executed, and
each instance or counterexample is drawn as objects and links, with the objects that
satisfy the command or break the rule marked.

A model with `sig Step` and `sig Route` shows how data is routed: which path handles an input
with which properties. Every input the facts allow is listed; choosing one highlights its
path, and choosing a box or arrow lists the inputs that pass it. It reports inputs no arrow
takes, inputs two arrows take, arrows no input takes, and broken `check` rules. It needs
`one sig Input` with a field per property, `Arrow` (`from`, `to`, `when`) and
`one sig Route` (`used`); see `examples/order_routing.als`.

Drag the lines beside the code and below the diagram to resize the panels (double-click to reset).

## Test data

```
./spec-maker.sh testdata examples/order.als > tests.json
```

The AI can also ask for it with the `test_data` tool. Each case has an `input`, the `expected`
result and a `status`. A case is `undecided`, with `reasons`, when a broken rule or an
ambiguity puts its expected result in doubt: confirm it before writing it as a test.

- State machine: input sequences that together take every transition, and for each state
  the inputs it does not accept. The transition taken to break a rule is the last one of
  its counterexample.
- Permission matrix: every request, with whether it is allowed.
- Routing: every input, with the path it takes.

A model with `sig Grant` and `sig Request` is shown as a permission matrix: who may do which
action, and in which states. Every request is decided, so roles can also be combined to see
what they allow together. Choosing a cell shows which grant allows each state. It reports
broken `check` rules, grants that allow nothing and actions nobody can do. It needs
`one sig Request` (`relation`, `roles`, `action`, `state`), `Grant` (`when`) and
`one sig Decision` (`by`); see `examples/order_authz.als`.

A model with `sig Machine` is shown as a state diagram. See `examples/order.als`.
It needs:

- `abstract sig State` and `abstract sig Event`, each extended only by `one sig`s
- `one sig Machine` with `var state: one State` and `var input: lone Event`;
  no input means an idle step, which the facts must allow
- optionally `sig Final in State`, for states where it is fine to stay
- any other `var` fields of `Machine` are shown as data during playback

`check` commands are treated as rules and `run` commands as example scenarios.

## Limits

- The diagram and `find_scenarios` search traces of up to `--steps` steps with
  `--scope`. A state that needs a longer trace or more data is reported as not reached.
- `check` and `run` commands use the bounds written on them; the view shows the
  step limit next to each rule that holds.
- Only transitions caused by an input are drawn. A change without one is reported.
- One state machine per model.
- Notes and highlights live in memory and are lost when the server stops.
