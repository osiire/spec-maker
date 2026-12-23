# spec-maker

Design behaviour, flows, decisions and authorization together with an AI. You write the design in
Alloy 6, the solver finds the cases, and a browser view that the AI can drive shows them.
See [Supported models](#supported-models).

![The spec-maker view playing a counterexample on the order lifecycle: the state diagram, the rules and scenarios, and the Alloy source](docs/screenshot.jpg)

## Build

    ./build.sh

This uses the JDK, sbt and Node.js in `.tools/` if present, otherwise those on your PATH.

## Use with an AI

spec-maker is an [MCP](https://modelcontextprotocol.io) server over stdio, for any AI client
that supports MCP. Register this command in your client:

    /path/to/spec-maker/spec-maker.sh mcp [model.als]

Many clients take it as JSON like this (check yours for the file name and format):

```json
{
  "mcpServers": {
    "spec-maker": {
      "command": "/path/to/spec-maker/spec-maker.sh",
      "args": ["mcp"]
    }
  }
}
```

Without a model path the server starts with no model, and the AI opens one. This suits
registering it once for all your projects. This folder's `.mcp.json`, which some clients such
as Claude Code read from the project, opens `examples/order_state.als`.

Ask the AI to check the model; the reply includes the view's address
(normally http://127.0.0.1:4517/). The view shows the diagram next to the model's source,
which follows your edits (the **Code** button hides it). Then try:

- "How does a paid order get cancelled? Show me."
- "What other ways can an order reach Cancelled?"
- Click an arrow in the view and ask "should this be allowed?"

To work on another model, ask the AI to open it, or change the path in the server's arguments.

## Use without an AI

    ./spec-maker.sh view  examples/order_state.als
    ./spec-maker.sh check examples/order_state.als   # exit 1 if problems

`spec-maker.sh` uses the JDK in `.tools/` if present, otherwise `java` on your PATH.

Options: `--steps N` (trace length, default 10), `--scope N` (size bound for other
signatures, default 3), `--port N` (default 4517). For the AI, add them to the server's arguments.

## Supported models

| Model | Question it answers | Shown as | Test data | Example |
|---|---|---|---|---|
| [State machine](#state-machine) | Which inputs lead to which state? | State diagram | Yes | `examples/order_state.als` |
| [Flow](#flow) | By what path is an input with these properties handled? | Flow diagram | Yes | `examples/order_flow.als` |
| [Decision table](#decision-table) | What is decided for an input with these properties? | Table | Yes | `examples/shipping_decision.als` |
| [Authorization](#authorization) | Who may do what, and in which state? | Matrix | Yes | `examples/order_authz.als` |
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

### Flow

Chosen when the model has `sig Visit`, `sig Step` and `sig Arrow`. It needs:

- `one sig Input` with a field for each property; the values of a property are `one sig`s
  extending the same signature
- `abstract sig Step`, with a step extending `Start` and steps extending `End`
- `writes` on `Step`: the values the step gives the input. With several values of one
  property, such as approved and rejected, any one can come out each time
- `abstract sig Arrow` with `from`, `to` and `when`, the values an input needs to take it
- an ordered `sig Visit` (`open util/ordering[Visit]`) with `at`, `has` and `took`, and the
  facts that say how an input moves; copy them from the example

Each path of each input the facts allow is listed and can be played step by step. Choosing a
box or arrow lists the paths through it. It reports broken rules, inputs no arrow takes,
inputs two arrows take, loops that nothing can end and arrows no input takes. A loop that can
turn out differently is followed twice and then cut. Paths are up to 20 steps, or `--steps`
if that is more. It does not cover parallel work or waiting.

### Decision table

Chosen when the model has `sig Rule`, `sig Decision` and `sig Input`. It needs:

- `one sig Input` with a field for each property; the values of a property are `one sig`s
  extending the same signature
- `abstract sig Rule` with `when`, the values an input needs for the rule to apply, and `then`,
  the values it decides, such as a fee or a delivery speed
- `one sig Decision` with `by: set Rule`, and the facts that say which rules match

The table has one row for each input: its properties, then what is decided, in columns of
different colors. Choosing a row shows the rules that decide it. It reports broken rules, inputs no rule matches,
inputs left without one of the outcomes, rules that disagree and rules that never apply.

### Authorization

Chosen when the model has `sig Grant` and `sig Request`. It needs:

- `one sig Request` with `relation`, `roles`, `action` and `state`, whose values are
  `one sig`s extending `Relation`, `Role`, `Action` and `State`
- `abstract sig Grant` with `when`, the values a request needs to be allowed by it;
  a request no grant matches is denied
- `one sig Decision` with `by: set Grant`, and the facts that say which grants match

The matrix shows who may do which action, and in which states. Every request is decided, so
roles can also be combined to see what they allow together. A role is shown for the last
declared relation, so declare the unrelated one (such as `Other`) last. Choosing a cell shows which grant
allows each state. It reports broken rules, grants that allow nothing and actions nobody can do.

### Any other model

Each instance or counterexample of the model's `run` and `check` commands is drawn as objects
and links, with the objects that satisfy the command or break the rule marked.

## The view

Drag the lines beside the code and below the diagram to resize the panels (double-click to reset).

## Test data

```
./spec-maker.sh testdata examples/order_state.als > tests.json
```

The AI can also ask for it with the `test_data` tool. Each case has an `input`, the `expected`
result and a `status`. A case is `undecided`, with `reasons`, when a broken rule or an
ambiguity puts its expected result in doubt: confirm it before writing it as a test.

- State machine: input sequences that together take every transition, and for each state
  the inputs it does not accept. The transition taken to break a rule is the last one of
  its counterexample.
- Authorization: every request, with whether it is allowed.
- Decision table: every input, with what is decided and by which rules.
- Flow: every path of every input, with what its steps decide.

## Limits

State machines:

- The diagram and `find_scenarios` search traces of up to `--steps` steps with
  `--scope`. A state that needs a longer trace or more data is reported as not reached.
- `check` and `run` commands use the bounds written on them; the view shows the
  step limit next to each rule that holds.
- Only transitions caused by an input are drawn. A change without one is reported.
- One state machine per model.

Flows, decision tables and authorization:

- Up to 2000 paths, inputs or requests are listed.
- A condition says what an input or request has, not what it lacks.
- Rules look at one input or request at a time, not at a sequence of them.

All models:

- Notes and highlights live in memory and are lost when the server stops.

## License

MIT. See [LICENSE](LICENSE).
