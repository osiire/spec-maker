package specmaker

import edu.mit.csail.sdg.ast.Command
import edu.mit.csail.sdg.parser.CompModule
import edu.mit.csail.sdg.translator.A4Solution

import java.nio.file.Path
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** `writes` describes the values the step can give the input. */
case class FlowStep(id: String, kind: String, writes: String = ""):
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

/** One path of one input, and what is wrong with it. `arrows` are those it takes, `visits`
  * give their order, and `looping` says the path was cut while going round.
  */
case class FlowCase(
    id: String,
    kind: String,
    values: Vector[(String, String)],
    arrows: Vector[Arrow],
    issues: Vector[String],
    visits: Vector[PathVisit],
    looping: Boolean
) extends Found:
  def title: String = values.map(_._2).mkString(", ")
  def length: Int = visits.size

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

case class FlowAnalysis(
    steps: Vector[FlowStep],
    arrows: Vector[Arrow],
    properties: Vector[String],
    rules: Vector[Rule],
    problems: Vector[Problem],
    scenarios: Vector[FlowCase]
) extends Report:
  def json: ujson.Obj = ujson.Obj(
    "type" -> "flow",
    "steps" -> ujson.Arr.from(steps.map(_.json)),
    "arrows" -> ujson.Arr.from(arrows.map(_.json)),
    "properties" -> strings(properties),
    "rules" -> ujson.Arr.from(rules.map(_.json)),
    "problems" -> ujson.Arr.from(problems.map(_.json))
  )

/** A flow of data: `one sig Input` whose fields are its properties, `sig Step` (with `writes`, and
  * `Start` and `End` below it), `sig Arrow` with `from`, `to` and `when`, and an ordered
  * `sig Visit` with `at`, `has` and `took`. The model itself defines how an input moves.
  *
  * The solver lists every path the facts allow, up to a number of visits.
  */
class FlowAnalyzer(
    file: Path,
    source: String,
    steps: Int,
    scope: Option[Int] = None,
    imported: (Path, String) => Unit = (_, _) => ()
) extends CaseModel(file, source, scope, imported)
    with Engine:
  /** How long a path can be. A longer one is reported. */
  private val Visits = steps.max(20)

  private val properties: Vector[String] =
    sigs.find(_.label == "this/Input")
      .getOrElse(throw ModelError("the model needs `one sig Input`, with a field for each property"))
      .getFields.asScala.toVector.map(_.label)

  override protected def solve(formula: String, facts: Vector[String]): A4Solution =
    query(formula, s"for ${scope.getOrElse(3)} but exactly $Visits Visit", facts)

  private lazy val any: A4Solution = anySolution("some Input")

  private lazy val writes: Map[String, Vector[String]] =
    tuples(any, "Step", "writes").groupMap(_(0))(_(1)).map((step, vs) => step -> vs.sortBy(position))

  private lazy val flowSteps: Vector[FlowStep] =
    singletons("Step").map { s =>
      val kind = if s.parent.label == "this/Step" then s else s.parent
      val id = short(s.label)
      FlowStep(id, short(kind.label), describe(writes.getOrElse(id, Vector.empty)))
    }

  private lazy val arrows: Map[String, Arrow] =
    def ends(field: String) = tuples(any, "Arrow", field).map(t => t(0) -> t(1)).toMap
    val to = ends("to")
    val when = tuples(any, "Arrow", "when").groupMap(_(0))(_(1))
    ends("from").map((name, from) => name -> Arrow(from, to(name), describe(when.getOrElse(name, Vector.empty))))

  /** One visit of a path as the solver gives it. */
  private case class Stop(step: String, has: Vector[String], took: Option[String])

  private type Key = (Vector[(String, String)], Vector[Stop])

  private def read(solution: A4Solution): (Key, Unit) =
    val input = properties.map(p => p -> set(solution, "Input", p).mkString(" / "))
    def byVisit(field: String) = tuples(solution, "Visit", field).groupMap(_(0))(_(1))
    val at = byVisit("at")
    val has = byVisit("has")
    val took = byVisit("took")
    // Atoms of an ordered sig are named in order: Visit$0, Visit$1, ...
    val path = at.keys.toVector.sortBy(name => name.reverse.takeWhile(_.isDigit).reverse.toIntOption.getOrElse(0))
      .map(v => Stop(at(v).head, has.getOrElse(v, Vector.empty).sortBy(position), took.get(v).map(_.head)))
    ((input, path), ())

  /** Says that the path is not this one, using `first` and `next` of `util/ordering[Visit]`. */
  private def exclude(key: Key): String =
    val (input, path) = key
    def visit(i: Int) = "first" + ".next" * i
    val values = input.map((p, v) => holds(s"Input.$p", v.split(" / ").toVector.filter(_.nonEmpty)))
    val visits = path.zipWithIndex.flatMap { (stop, i) =>
      Vector(
        holds(s"${visit(i)}.at", Vector(stop.step)),
        holds(s"${visit(i)}.has", stop.has),
        holds(s"${visit(i)}.took", stop.took.toVector)
      )
    }
    (values ++ visits :+ s"no ${visit(path.size)}.at").mkString("not (", " and ", ")")

  private def paths(run: Vector[String] => A4Solution, limit: Int): (Vector[Key], Boolean) =
    val (found, complete) = enumerate(run, limit)(read)(exclude)
    (found.map(_._1), complete)

  private def state(stop: Stop) = (stop.step, stop.has)

  private def repeats(path: Vector[Stop]): Boolean = path.count(state(_) == state(path.last)) >= 3

  /** Whether a step can go more than one way: it writes one of several values. */
  private def chooses(step: String): Boolean =
    writes.getOrElse(step, Vector.empty).groupBy(v => values.find(_._1 == v).map(_._2)).exists(_._2.size > 1)

  private def toCase(id: String, kind: String, key: Key, issues: Vector[String]): FlowCase =
    val (input, path) = key
    val visits = path.map { stop =>
      PathVisit(stop.step, writes.getOrElse(stop.step, Vector.empty).filter(stop.has.contains), stop.took.map(arrows))
    }
    FlowCase(id, kind, input, visits.flatMap(_.arrow).distinct, issues, visits, repeats(path))

  def find(goal: String, count: Int, idPrefix: String): Vector[FlowCase] =
    paths(solve(goal, _), count)._1.zipWithIndex.map((key, i) => toCase(s"$idPrefix-${i + 1}", "query", key, Vector.empty))

  private def bounded(command: Command, module: CompModule = world): Command =
    val visit = module.getAllReachableSigs.asScala.find(_.label == "this/Visit").get
    command.change(visit, true, Visits)

  override def testData(report: Report): Either[String, TestData] = report match
    case a: FlowAnalysis =>
      val cases = a.scenarios.map { c =>
        val input = ujson.Obj.from(c.values.map((property, value) => property -> ujson.Str(value)))
        // What a step decides is part of what a test has to set up.
        val results = c.visits.filter(v => chooses(v.step))
        if results.nonEmpty then
          input("results") = ujson.Arr.from(results.map(v => ujson.Obj("step" -> v.step, "value" -> v.wrote.mkString(" / "))))
        val expected = ujson.Obj("path" -> strings(c.visits.map(_.step)))
        if c.looping then expected("continues") = true
        TestCase("input", input, expected, c.issues)
      }
      Right(TestData("flow", TestData.warnings(a.problems), cases))
    case _ => Left("not the report of a flow")

  def analyze(): FlowAnalysis =
    if !flowSteps.exists(_.kind == "Start") then throw ModelError("the model needs a step that extends `Start`")
    val (found, listed) = paths(solve("some Input", _), MaxCases)
    val all = found.sortBy { (input, path) =>
      (input.map((_, v) => position(v)).mkString(","), path.size, path.map(s => s.step + s.has.mkString).mkString(","))
    }
    var complete = listed
    val ids = all.zipWithIndex.map((key, i) => key -> s"case-${i + 1}").toMap

    val rules = Vector.newBuilder[Rule]
    val broken = mutable.LinkedHashMap[String, Set[String]]()
    val problems = Vector.newBuilder[Problem]
    world.getAllCommands.asScala.zipWithIndex.foreach { (command, index) =>
      val solution = execute(world, bounded(command))
      val name = command.label
      if command.check then
        rules += Rule(name, !solution.satisfiable, s"all ${all.size} paths")
        if solution.satisfiable then
          def run(facts: Vector[String]) =
            if facts.isEmpty then solution
            else
              val module = restricted(facts)
              execute(module, bounded(module.getAllCommands.get(index), module))
          val (cases, listed) = paths(run, MaxCases)
          complete &&= listed
          broken(name) = cases.flatMap(ids.get).toSet
      else if !solution.satisfiable then problems += Problem("impossible", s"No path satisfies $name", None)
    }

    // The same step with the same values leaving two ways means two arrows match there.
    val twoWays = all.flatMap(_._2).filter(_.took.isDefined).groupMap(state)(_.took.get)
      .filter((_, taken) => taken.distinct.size > 1).keySet
    val ends = flowSteps.filter(_.kind == "End").map(_.id).toSet

    def issues(path: Vector[Stop]): Vector[String] =
      val last = path.last
      val stop =
        if ends(last.step) then None
        else if repeats(path) then
          // Nothing between the last two passes can turn out differently: it goes round for ever.
          val from = path.dropRight(1).lastIndexWhere(state(_) == state(last))
          val fixed = path.drop(from).forall(s => !chooses(s.step) && !twoWays(state(s)))
          Option.when(fixed)(s"never leaves the loop at ${last.step}")
        else if path.size >= Visits then Some(s"longer than $Visits steps")
        else Some(s"no arrow out of ${last.step}")
      path.filter(s => twoWays(state(s))).map(s => s"two ways out of ${s.step}").distinct ++ stop

    val cases = all.map { key =>
      val id = ids(key)
      toCase(id, "case", key, issues(key._2) ++ broken.collect { case (rule, ids) if ids(id) => s"breaks $rule" })
    }

    def report(kind: String, issue: String, message: String => String): Unit =
      val found = cases.filter(_.issues.contains(issue))
      if found.nonEmpty then
        problems += Problem(kind, message(s"${found.size} of ${cases.size} paths"), Some(found.head.id))
    broken.keys.foreach(rule => report("rule-broken", s"breaks $rule", n => s"Rule $rule does not hold for $n"))
    flowSteps.foreach { s =>
      report("gap", s"no arrow out of ${s.id}", n => s"No arrow out of ${s.id} is taken on $n")
      report("endless", s"never leaves the loop at ${s.id}", n => s"$n go round through ${s.id} for ever")
      report("overlap", s"two ways out of ${s.id}", n => s"Two arrows out of ${s.id} both match on $n")
    }
    report("incomplete", s"longer than $Visits steps", n => s"$n are longer than $Visits steps")
    if !complete then problems += Problem("incomplete", s"Not every path could be listed; stopped after ${cases.size}", None)
    else
      arrows.values.toVector.distinct.filterNot(a => cases.exists(_.arrows.contains(a))).foreach { a =>
        problems += Problem("unused", s"No input takes the arrow ${a.from} → ${a.to}", None)
      }

    FlowAnalysis(flowSteps, arrows.values.toVector.distinct, properties, rules.result(), problems.result(), cases)
