# spec-maker

Design behaviour, routing and permissions together with an AI. You write the design in
Alloy 6, the solver finds the cases, and a browser view that the AI can drive shows them.
See [Supported models](#supported-models).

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

The path can be left out (`"args": ["mcp"]`). The server then starts with no model, and the AI
opens one. This suits registering it once for all your projects:

    claude mcp add --scope user spec-maker -- /path/to/spec-maker/spec-maker.sh mcp

## Use without an AI

    ./spec-maker.sh view  examples/order.als
    ./spec-maker.sh check examples/order.als   # exit 1 if problems

`spec-maker.sh` uses the JDK in `.tools/` if present, otherwise `java` on your PATH.

Options: `--steps N` (trace length, default 10), `--scope N` (size bound for other
signatures, default 3), `--port N` (default 4517). For the AI, add them to `args` in `.mcp.json`.

## Supported models

| Model | Question it answers | Shown as | Test data | Example |
|---|---|---|---|---|
| [State machine](#state-machine) | Which inputs lead to which state? | State diagram | Yes | `examples/order.als` |
| [Routing](#routing) | Which path handles an input with these properties? | Flow diagram | Yes | `examples/order_routing.als` |
| [Routing with loops](#routing-with-loops) | By what path, when work can be sent back? | Flow diagram | Yes | `examples/order_review.als` |
| [Permissions](#permissions) | Who may do what, and in which state? | Matrix | Yes | `examples/order_authz.als` |
| [Any other model](#any-other-model) | What satisfies it, and what breaks its rules? | Objects and links | No | `src/test/fixtures/order_authz.als` |

The kind is chosen from the signatures the model declares. In all of them `check` commands
are rules, shown as holding or broken. The easiest way to start a model is to copy the example.

### State machine

Chosen when the model has `sig Machine`. It needs:

- `abstract sig State` and `abstract sig Event`, each extended only by `one sig`s
- `one sig Machine` with `var state: one State` and `var input: lone Event`;
  no input means an idle step, which the facts must allow
- optionally `sig Final in State`, for states where it is fine to stay
- any other `var` fields of `Machine` are shown as data during playback

`run` commands are example scenarios. It reports broken rules, dead ends, unreachable
states, unused inputs, ambiguous inputs and changes without an input.

### Routing

Chosen when the model has `sig Route` and `sig Step`. It needs:

- `one sig Input` with a field for each property; the values of a property are `one sig`s
  extending the same signature
- `abstract sig Step`, with a step extending `Start` and steps extending `End`
- `abstract sig Arrow` with `from`, `to` and `when`, the values an input needs to take it
- `one sig Route` with `used: set Arrow`, and the facts that say which arrows an input uses

Every input the facts allow is listed. Choosing one highlights its path, and choosing a box
or arrow lists the inputs that pass it. It reports broken rules, inputs no arrow takes,
inputs two arrows take and arrows no input takes. It covers branching only: no loops,
parallel work or waiting. If work can be sent back, use the next kind.

### Routing with loops

Chosen when the model has `sig Visit`, `sig Step` and `sig Arrow`. It needs `Input`, `Step`
and `Arrow` as above, and:

- `writes` on `Step`: the values the step gives the input. With several values of one
  property, such as approved and rejected, any one can come out each time
- an ordered `sig Visit` (`open util/ordering[Visit]`) with `at`, `has` and `took`, and the
  facts that say how an input moves; copy them from the example

Each path of each input is listed and can be played step by step. It also reports loops that
nothing can end. A loop that can turn out differently is followed twice and then cut. Paths
are up to 20 steps, or `--steps` if that is more.

### Permissions

Chosen when the model has `sig Grant` and `sig Request`. It needs:

- `one sig Request` with `relation`, `roles`, `action` and `state`, whose values are
  `one sig`s extending `Relation`, `Role`, `Action` and `State`
- `abstract sig Grant` with `when`, the values a request needs to be allowed by it;
  a request no grant matches is denied
- `one sig Decision` with `by: set Grant`, and the facts that say which grants match

The matrix shows who may do which action, and in which states. Every request is decided, so
roles can also be combined to see what they allow together. Choosing a cell shows which grant
allows each state. It reports broken rules, grants that allow nothing and actions nobody can do.

### Any other model

Each instance or counterexample of the model's `run` and `check` commands is drawn as objects
and links, with the objects that satisfy the command or break the rule marked.

## The view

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
- Permissions: every request, with whether it is allowed.
- Routing: every input, with the path it takes.

## Limits

State machines:

- The diagram and `find_scenarios` search traces of up to `--steps` steps with
  `--scope`. A state that needs a longer trace or more data is reported as not reached.
- `check` and `run` commands use the bounds written on them; the view shows the
  step limit next to each rule that holds.
- Only transitions caused by an input are drawn. A change without one is reported.
- One state machine per model.

Routing and permissions:

- Up to 2000 inputs or requests are listed.
- A condition says what an input or request has, not what it lacks.
- Rules look at one input or request at a time, not at a sequence of them.

All models:

- Notes and highlights live in memory and are lost when the server stops.

## License

MIT. See [LICENSE](LICENSE).
