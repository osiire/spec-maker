# spec-maker

An MCP server and browser view for designing with Alloy 6: Scala 3 backend, TypeScript view.
See README.md for the model formats and usage.

## Commands

    ./build.sh                 # build the view, run the tests, package the jar
    sbt test                   # Scala tests only
    (cd web && npm run build)  # type-check and bundle the view only

`build.sh` sources `.tools/env.sh` if present. Do the same (`. .tools/env.sh`) before running
`sbt` or `npm` directly.

The view is bundled into the jar, so after any change run `./build.sh`. A running MCP server
keeps the old jar until it is reconnected (`/mcp` in Claude Code).

## Layout

- `src/main/scala/specmaker/`
  - `AlloyFile.scala`: `Engine.load` chooses the analyzer from the signatures a model declares
  - `Analyzer.scala` (state machine), `Flow.scala`, `Decision.scala`, `Authz.scala`,
    `ObjectAnalyzer.scala` (any other model)
  - `Cases.scala`: `CaseModel`, shared by the analyzers that list every case
  - `Session.scala`: what the user and the AI are both looking at
  - `Mcp.scala` (tools and instructions), `Web.scala` (HTTP), `Main.scala` (CLI)
- `web/src/`: `types.ts` mirrors the JSON of the Scala reports; keep the two in step
- `examples/`: one model per type, also used by the tests
- `src/test/fixtures/`: models used only by tests

## Adding or changing a model type

Update together: the analyzer and its `testData`, the choice in `Engine.load`, `Mcp.scala`
(instructions, tool descriptions, shortened replies), the known ids in `Session.unknown`,
the view (`types.ts`, `app.ts`), an example, tests and README.md.

## Conventions

- Model names and notes are inserted into the page as text, never as markup.
- Alloy is not thread safe: reach it only through `Session`, which is synchronized.
- In `mcp` mode stdout carries the protocol, so log to stderr.
