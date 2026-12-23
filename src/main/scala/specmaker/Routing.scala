package specmaker

import edu.mit.csail.sdg.ast.Sig
import edu.mit.csail.sdg.translator.A4Solution

import java.nio.file.Path
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

private def strings(xs: Vector[String]): ujson.Arr = ujson.Arr.from(xs.map(ujson.Str(_)))

case class RouteStep(id: String, kind: String):
  def json: ujson.Obj = ujson.Obj("id" -> id, "kind" -> kind)

/** `when` describes the inputs that take the arrow; empty means all of them. */
case class Arrow(from: String, to: String, when: String):
  def json: ujson.Obj = ujson.Obj("from" -> from, "to" -> to, "when" -> when)

/** One input, the arrows that handle it, and what is wrong with that. */
case class RouteCase(
    id: String,
    kind: String,
    values: Vector[(String, String)],
    arrows: Vector[Arrow],
    issues: Vector[String]
) extends Found:
  def title: String = values.map(_._2).mkString(", ")
  def length: Int = 1

  def json: ujson.Obj = ujson.Obj(
    "id" -> id,
    "title" -> title,
    "kind" -> kind,
    "values" -> ujson.Arr.from(values.map((property, value) => ujson.Obj("property" -> property, "value" -> value))),
    "arrows" -> ujson.Arr.from(arrows.map(_.json)),
    "issues" -> strings(issues)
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
) extends AlloyFile(file, source, imported)
    with Engine:
  private val MaxCases = 500

  private def sigs: Vector[Sig] = world.getAllReachableSigs.asScala.toVector

  private def short(name: String): String = name.stripPrefix("this/").stripSuffix("$0")

  val routeSteps: Vector[RouteStep] =
    val root = sigs.find(_.label == "this/Step").getOrElse(throw ModelError("the model needs `abstract sig Step`"))
    def leaves(parent: Sig): Vector[Sig.PrimSig] =
      sigs.collect { case s: Sig.PrimSig if s.parent == parent => s }
    def below(s: Sig.PrimSig): Vector[RouteStep] =
      if s.isOne != null then
        // The kind is the sig it extends, or its own name if it extends Step directly.
        val kind = if s.parent == root then s else s.parent
        Vector(RouteStep(short(s.label), short(kind.label)))
      else leaves(s).flatMap(below)
    leaves(root).flatMap(below)

  private def solve(formula: String): A4Solution = query(formula, scope.fold("")(n => s"for $n"))

  /** The tuples of `owner.field`, as names. */
  private def tuples(solution: A4Solution, owner: String, field: String): Vector[Vector[String]] =
    val sig = solution.getAllReachableSigs.asScala
      .find(_.label == s"this/$owner")
      .getOrElse(throw ModelError(s"the model needs `sig $owner`"))
    val relation = sig.getFields.asScala
      .find(_.label == field)
      .getOrElse(throw ModelError(s"`sig $owner` needs a field `$field`"))
    solution.eval(relation, 0).asScala.toVector.map(t => (0 until t.arity).toVector.map(c => short(t.atom(c))))

  private lazy val any: A4Solution =
    val solution = solve("some Input")
    if !solution.satisfiable then throw ModelError("no input satisfies the facts: they may contradict each other")
    solution

  val properties: Vector[String] =
    sigs.find(_.label == "this/Input")
      .getOrElse(throw ModelError("the model needs `one sig Input`, with a field for each property"))
      .getFields.asScala.toVector.map(_.label)

  /** The values in declaration order, each with the sig it extends, which names its property. */
  private lazy val values: Vector[(String, String)] =
    sigs.collect { case s: Sig.PrimSig if s.isOne != null && s.parent != null => short(s.label) -> short(s.parent.label) }

  private def position(value: String): Int = values.indexWhere(_._1 == value)

  /** Arrow atoms by name. */
  private lazy val arrows: Map[String, Arrow] =
    def ends(field: String) = tuples(any, "Arrow", field).map(t => t(0) -> t(1)).toMap
    val to = ends("to")
    val when = tuples(any, "Arrow", "when").groupMap(_(0))(_(1))
    ends("from").map { (name, from) =>
      val conditions = when.getOrElse(name, Vector.empty).sortBy(position)
      val label = conditions
        .map(v => values.find(_._1 == v).fold(v)(_._2))
        .distinct
        .map(property => conditions.filter(v => values.contains(v -> property)).mkString(" / "))
        .mkString(" & ")
      name -> Arrow(from, to(name), label)
    }

  private type Values = Vector[(String, String)]

  private def read(solution: A4Solution): (Values, Vector[Arrow]) =
    val input = properties.map(p => p -> tuples(solution, "Input", p).map(_.last).sortBy(position).mkString(" / "))
    val used = tuples(solution, "Route", "used").map(_.last).sorted.map(arrows)
    (input, used)

  /** The different inputs among the instances of `first`, up to `limit`. */
  private def inputs(first: A4Solution, limit: Int): Vector[(Values, Vector[Arrow])] =
    val found = mutable.LinkedHashMap[Values, Vector[Arrow]]()
    var solution = first
    var attempts = 0
    while solution.satisfiable && found.size < limit && attempts < MaxCases * 2 do
      val (input, used) = read(solution)
      found.getOrElseUpdate(input, used)
      attempts += 1
      if found.size < limit then solution = solution.next()
    found.toVector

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
