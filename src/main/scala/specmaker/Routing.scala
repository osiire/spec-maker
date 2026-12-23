package specmaker

import edu.mit.csail.sdg.translator.A4Solution

import java.nio.file.Path
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** `writes` describes the values the step can give the input. */
case class RouteStep(id: String, kind: String, writes: String = ""):
  def json: ujson.Obj = ujson.Obj("id" -> id, "kind" -> kind, "writes" -> writes)

/** `when` describes the inputs that take the arrow; empty means all of them. */
case class Arrow(from: String, to: String, when: String):
  def json: ujson.Obj = ujson.Obj("from" -> from, "to" -> to, "when" -> when)

/** One step of an ordered path: what it wrote, and the arrow the input left by. */
case class PathVisit(step: String, wrote: Vector[String], arrow: Option[Arrow]):
  def json: ujson.Obj = ujson.Obj(
    "step" -> step,
    "wrote" -> strings(wrote),
    "arrow" -> arrow.fold[ujson.Value](ujson.Null)(_.json)
  )

/** One input, the arrows that handle it, and what is wrong with that. `visits` give the
  * order when work can go back; `looping` says the path was cut while going round.
  */
case class RouteCase(
    id: String,
    kind: String,
    values: Vector[(String, String)],
    arrows: Vector[Arrow],
    issues: Vector[String],
    visits: Vector[PathVisit] = Vector.empty,
    looping: Boolean = false
) extends Found:
  def title: String = values.map(_._2).mkString(", ")
  def length: Int = visits.size.max(1)

  def json: ujson.Obj = ujson.Obj(
    "id" -> id,
    "title" -> title,
    "kind" -> kind,
    "values" -> ujson.Arr.from(values.map((property, value) => ujson.Obj("property" -> property, "value" -> value))),
    "arrows" -> ujson.Arr.from(arrows.map(_.json)),
    "issues" -> strings(issues),
    "visits" -> ujson.Arr.from(visits.map(_.json)),
    "looping" -> looping
  )

case class RoutingAnalysis(
    steps: Vector[RouteStep],
    arrows: Vector[Arrow],
    properties: Vector[String],
    rules: Vector[Rule],
    problems: Vector[Problem],
    scenarios: Vector[RouteCase]
) extends Report:
  def json: ujson.Obj = ujson.Obj(
    "type" -> "routing",
    "steps" -> ujson.Arr.from(steps.map(_.json)),
    "arrows" -> ujson.Arr.from(arrows.map(_.json)),
    "properties" -> strings(properties),
    "rules" -> ujson.Arr.from(rules.map(_.json)),
    "problems" -> ujson.Arr.from(problems.map(_.json))
  )

/** Routing of data: `one sig Input` whose fields are its properties, `sig Step` (with `Start` and
  * `End`), `sig Arrow` with `from`, `to` and `when`, and `one sig Route` with `used: set Arrow`.
  * Which arrows an input uses is defined by the model itself.
  *
  * The solver lists every input the facts allow, so the checks cover all of them.
  */
class RoutingAnalyzer(
    file: Path,
    source: String,
    scope: Option[Int] = None,
    imported: (Path, String) => Unit = (_, _) => ()
) extends CaseModel(file, source, scope, imported)
    with Engine:

  val routeSteps: Vector[RouteStep] =
    singletons("Step").map { s =>
      // The kind is the sig it extends, or its own name if it extends Step directly.
      val kind = if s.parent.label == "this/Step" then s else s.parent
      RouteStep(short(s.label), short(kind.label))
    }

  private lazy val any: A4Solution = anySolution("some Input")

  val properties: Vector[String] =
    sigs.find(_.label == "this/Input")
      .getOrElse(throw ModelError("the model needs `one sig Input`, with a field for each property"))
      .getFields.asScala.toVector.map(_.label)

  /** Arrow atoms by name. */
  private lazy val arrows: Map[String, Arrow] =
    def ends(field: String) = tuples(any, "Arrow", field).map(t => t(0) -> t(1)).toMap
    val to = ends("to")
    val when = tuples(any, "Arrow", "when").groupMap(_(0))(_(1))
    ends("from").map((name, from) => name -> Arrow(from, to(name), describe(when.getOrElse(name, Vector.empty))))

  private type Values = Vector[(String, String)]

  private def read(solution: A4Solution): (Values, Vector[Arrow]) =
    val input = properties.map(p => p -> tuples(solution, "Input", p).map(_.last).sortBy(position).mkString(" / "))
    val used = tuples(solution, "Route", "used").map(_.last).sorted.map(arrows)
    (input, used)

  private def inputs(first: A4Solution, limit: Int): Vector[(Values, Vector[Arrow])] = enumerate(first, limit)(read)

  /** Steps where the input stops short of an end, and where it goes two ways. */
  private def stops(used: Vector[Arrow]): (Vector[String], Vector[String]) =
    val starts = routeSteps.filter(_.kind == "Start").map(_.id)
    val visited = (starts ++ used.map(_.to)).distinct
    val ends = routeSteps.filter(_.kind == "End").map(_.id).toSet
    val gaps = visited.filter(step => !ends(step) && !used.exists(_.from == step))
    val overlaps = visited.filter(step => used.count(_.from == step) > 1)
    (gaps, overlaps)

  def find(goal: String, count: Int, idPrefix: String): Vector[RouteCase] =
    inputs(solve(goal), count).zipWithIndex.map { case ((input, used), i) =>
      RouteCase(s"$idPrefix-${i + 1}", "query", input, used, Vector.empty)
    }

  /** The steps an input passes, from the start, each after one that leads to it. */
  private def path(used: Vector[Arrow]): Vector[String] =
    var found = routeSteps.filter(_.kind == "Start").map(_.id)
    var next = 0
    while next < found.size do
      found = (found ++ used.filter(_.from == found(next)).map(_.to)).distinct
      next += 1
    found

  override def testData(report: Report): Either[String, TestData] = report match
    case a: RoutingAnalysis =>
      val cases = a.scenarios.map { c =>
        val input = ujson.Obj.from(c.values.map((property, value) => property -> ujson.Str(value)))
        TestCase("input", input, ujson.Obj("path" -> strings(path(c.arrows))), c.issues)
      }
      Right(TestData("routing", TestData.warnings(a.problems), cases))
    case _ => Left("not the report of a routing")

  def analyze(): RoutingAnalysis =
    if !routeSteps.exists(_.kind == "Start") then throw ModelError("the model needs a step that extends `Start`")
    val all = inputs(any, MaxCases)
      .sortBy((input, _) => input.map((_, v) => position(v)))(using Ordering.Implicits.seqOrdering)
    val complete = all.size < MaxCases
    val ids = all.zipWithIndex.map { case ((input, _), i) => input -> s"case-${i + 1}" }.toMap

    val rules = Vector.newBuilder[Rule]
    val broken = mutable.LinkedHashMap[String, Set[String]]()
    val problems = Vector.newBuilder[Problem]
    world.getAllCommands.asScala.foreach { command =>
      val solution = execute(world, command)
      val name = command.label
      if command.check then
        val cases = inputs(solution, MaxCases).flatMap((input, _) => ids.get(input)).toSet
        rules += Rule(name, !solution.satisfiable, s"all ${all.size} inputs")
        if solution.satisfiable then broken(name) = cases
      else if !solution.satisfiable then problems += Problem("impossible", s"No input satisfies $name", None)
    }

    val cases = all.map { (input, used) =>
      val id = ids(input)
      val (gaps, overlaps) = stops(used)
      val issues = gaps.map(s => s"no arrow out of $s") ++ overlaps.map(s => s"two ways out of $s") ++
        broken.collect { case (rule, ids) if ids(id) => s"breaks $rule" }
      RouteCase(id, "case", input, used, issues)
    }

    def count(found: Vector[RouteCase]) = s"${found.size} of ${cases.size} inputs"
    def report(kind: String, issue: String, message: String => String): Unit =
      val found = cases.filter(_.issues.contains(issue))
      if found.nonEmpty then problems += Problem(kind, message(count(found)), Some(found.head.id))
    broken.keys.foreach(rule => report("rule-broken", s"breaks $rule", n => s"Rule $rule does not hold for $n"))
    routeSteps.foreach { s =>
      report("gap", s"no arrow out of ${s.id}", n => s"No arrow out of ${s.id} takes $n")
      report("overlap", s"two ways out of ${s.id}", n => s"Two arrows out of ${s.id} both take $n")
    }
    if !complete then problems += Problem("incomplete", s"Stopped after $MaxCases inputs", None)
    else
      arrows.values.toVector.distinct.filterNot(a => cases.exists(_.arrows.contains(a))).foreach { a =>
        problems += Problem("unused", s"No input takes the arrow ${a.from} → ${a.to}", None)
      }

    RoutingAnalysis(routeSteps, arrows.values.toVector.distinct, properties, rules.result(), problems.result(), cases)
