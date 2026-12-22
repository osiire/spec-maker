package specmaker

/** One moment of a trace: the state, and the input applied from it (none on the last step). */
case class Step(state: String, input: Option[String], vars: Map[String, String]):
  def json: ujson.Obj = ujson.Obj(
    "state" -> state,
    "input" -> input.fold[ujson.Value](ujson.Null)(ujson.Str(_)),
    "vars" -> ujson.Obj.from(vars.map((k, v) => k -> ujson.Str(v)))
  )

/** A concrete run of the machine found by the solver. `loopsTo` is set when it repeats forever. */
case class Scenario(id: String, title: String, kind: String, steps: Vector[Step], loopsTo: Option[Int]):
  def inputs: Vector[String] = steps.flatMap(_.input)

  def json: ujson.Obj = ujson.Obj(
    "id" -> id,
    "title" -> title,
    "kind" -> kind,
    "steps" -> ujson.Arr.from(steps.map(_.json)),
    "loopsTo" -> loopsTo.fold[ujson.Value](ujson.Null)(ujson.Num(_))
  )

case class Edge(from: String, input: String, to: String):
  def json: ujson.Obj = ujson.Obj("from" -> from, "input" -> input, "to" -> to)

case class Problem(kind: String, message: String, scenario: Option[String]):
  def json: ujson.Obj = ujson.Obj(
    "kind" -> kind,
    "message" -> message,
    "scenario" -> scenario.fold[ujson.Value](ujson.Null)(ujson.Str(_))
  )

/** A `check` command of the model, with the trace length it was checked at. */
case class Rule(name: String, holds: Boolean, steps: Int):
  def json: ujson.Obj = ujson.Obj("name" -> name, "holds" -> holds, "steps" -> steps)

case class Analysis(
    states: Vector[String],
    events: Vector[String],
    initial: Vector[String],
    finals: Vector[String],
    edges: Vector[Edge],
    rules: Vector[Rule],
    problems: Vector[Problem],
    scenarios: Vector[Scenario],
    steps: Int,
    scope: Option[Int]
):
  def json: ujson.Obj =
    def strings(xs: Vector[String]) = ujson.Arr.from(xs.map(ujson.Str(_)))
    ujson.Obj(
      "states" -> strings(states),
      "events" -> strings(events),
      "initial" -> strings(initial),
      "finals" -> strings(finals),
      "edges" -> ujson.Arr.from(edges.map(_.json)),
      "problems" -> ujson.Arr.from(problems.map(_.json)),
      "rules" -> ujson.Arr.from(rules.map(_.json)),
      "steps" -> steps,
      "scope" -> scope.fold[ujson.Value](ujson.Null)(ujson.Num(_))
    )
