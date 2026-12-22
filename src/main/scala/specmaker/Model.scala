package specmaker

/** One moment of a trace: the state, and the input applied from it (none on the last step). */
case class Step(state: String, input: Option[String], vars: Map[String, String]):
  def json: ujson.Obj = ujson.Obj(
    "state" -> state,
    "input" -> input.fold[ujson.Value](ujson.Null)(ujson.Str(_)),
    "vars" -> ujson.Obj.from(vars.map((k, v) => k -> ujson.Str(v)))
  )

/** Something the solver found that the view can play. */
sealed trait Found:
  def id: String
  def kind: String
  def length: Int
  def json: ujson.Obj

/** The result of analyzing a model. */
sealed trait Report:
  def problems: Vector[Problem]
  def scenarios: Vector[Found]
  def json: ujson.Obj

/** An object of an instance. `marks` name its witnesses and subset signatures. */
case class Node(id: String, sig: String, marks: Vector[String]):
  def json: ujson.Obj = ujson.Obj("id" -> id, "sig" -> sig, "marks" -> ujson.Arr.from(marks.map(ujson.Str(_))))

case class Link(from: String, to: String, label: String):
  def json: ujson.Obj = ujson.Obj("from" -> from, "to" -> to, "label" -> label)

case class Instance(nodes: Vector[Node], links: Vector[Link]):
  def json: ujson.Obj =
    ujson.Obj("nodes" -> ujson.Arr.from(nodes.map(_.json)), "links" -> ujson.Arr.from(links.map(_.json)))

/** An instance of any model, or a trace of them if it changes over time. */
case class ObjectScenario(id: String, title: String, kind: String, instances: Vector[Instance], loopsTo: Option[Int])
    extends Found:
  def length: Int = instances.size

  def json: ujson.Obj = ujson.Obj(
    "id" -> id,
    "title" -> title,
    "kind" -> kind,
    "instances" -> ujson.Arr.from(instances.map(_.json)),
    "loopsTo" -> loopsTo.fold[ujson.Value](ujson.Null)(ujson.Num(_))
  )

case class ObjectAnalysis(rules: Vector[Rule], problems: Vector[Problem], scenarios: Vector[ObjectScenario])
    extends Report:
  def json: ujson.Obj = ujson.Obj(
    "type" -> "objects",
    "rules" -> ujson.Arr.from(rules.map(_.json)),
    "problems" -> ujson.Arr.from(problems.map(_.json))
  )

/** A concrete run of the machine found by the solver. `loopsTo` is set when it repeats forever. */
case class Scenario(id: String, title: String, kind: String, steps: Vector[Step], loopsTo: Option[Int])
    extends Found:
  def length: Int = steps.size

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

/** A `check` command of the model, with how far it was checked. */
case class Rule(name: String, holds: Boolean, bound: String):
  def json: ujson.Obj = ujson.Obj("name" -> name, "holds" -> holds, "bound" -> bound)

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
) extends Report:
  def json: ujson.Obj =
    def strings(xs: Vector[String]) = ujson.Arr.from(xs.map(ujson.Str(_)))
    ujson.Obj(
      "type" -> "machine",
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
