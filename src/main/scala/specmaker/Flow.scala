package specmaker

import edu.mit.csail.sdg.ast.Sig
import edu.mit.csail.sdg.translator.{A4Solution, A4TupleSet}

import java.nio.file.Path
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

case class FlowStep(id: String, kind: String):
  def json: ujson.Obj = ujson.Obj("id" -> id, "kind" -> kind)

case class Arrow(from: String, to: String):
  def json: ujson.Obj = ujson.Obj("from" -> from, "to" -> to)

/** One moment of a run: where work is waiting, and the step that runs next. */
case class Frame(ran: Option[String], tokens: Vector[Arrow]):
  def json: ujson.Obj = ujson.Obj(
    "ran" -> ran.fold[ujson.Value](ujson.Null)(ujson.Str(_)),
    "tokens" -> ujson.Arr.from(tokens.map(_.json))
  )

case class FlowScenario(id: String, title: String, kind: String, frames: Vector[Frame], loopsTo: Option[Int])
    extends Found:
  def length: Int = frames.size

  def json: ujson.Obj = ujson.Obj(
    "id" -> id,
    "title" -> title,
    "kind" -> kind,
    "frames" -> ujson.Arr.from(frames.map(_.json)),
    "loopsTo" -> loopsTo.fold[ujson.Value](ujson.Null)(ujson.Num(_))
  )

case class FlowAnalysis(
    steps: Vector[FlowStep],
    arrows: Vector[Arrow],
    rules: Vector[Rule],
    problems: Vector[Problem],
    scenarios: Vector[FlowScenario],
    states: Int
) extends Report:
  def json: ujson.Obj = ujson.Obj(
    "type" -> "flow",
    "steps" -> ujson.Arr.from(steps.map(_.json)),
    "arrows" -> ujson.Arr.from(arrows.map(_.json)),
    "rules" -> ujson.Arr.from(rules.map(_.json)),
    "problems" -> ujson.Arr.from(problems.map(_.json)),
    "states" -> states
  )

/** A process flow: `sig Step`, `sig Arrow` with `from` and `to`, `one sig Process` with
  * `var token: set Arrow` and `var ran: lone Step`, and `pred moves[s, now, later]`.
  * How work moves is defined by the model itself.
  *
  * Stuck work and steps that never run are found by following `moves` one step at a time
  * from the start, which covers every reachable state whatever the length of the run.
  */
class FlowAnalyzer(
    file: Path,
    source: String,
    steps: Int,
    scope: Option[Int] = None,
    imported: (Path, String) => Unit = (_, _) => ()
) extends AlloyFile(file, source, imported)
    with Engine:
  private val MaxAttempts = 200
  private val DefaultSteps = 10
  private val MaxStates = 500

  private def sigs: Vector[Sig] = world.getAllReachableSigs.asScala.toVector

  private def short(name: String): String = name.stripPrefix("this/").stripSuffix("$0")

  val flowSteps: Vector[FlowStep] =
    val root = sigs.find(_.label == "this/Step").getOrElse(throw ModelError("the model needs `abstract sig Step`"))
    def leaves(parent: Sig): Vector[Sig.PrimSig] =
      sigs.collect { case s: Sig.PrimSig if s.parent == parent => s }
    def below(s: Sig.PrimSig): Vector[FlowStep] =
      if s.isOne != null then
        // The kind is the sig it extends, or its own name if it extends Step directly.
        val kind = if s.parent == root then s else s.parent
        Vector(FlowStep(short(s.label), short(kind.label)))
      else leaves(s).flatMap(below)
    leaves(root).flatMap(below)

  /** Long enough for every step to run once. */
  private val length = steps.max(flowSteps.size + 1)

  private def solve(formula: String): A4Solution =
    query(formula, scope.fold(s"for $length steps")(n => s"for $n but $length steps"))

  /** The tuples of `owner.field` at step `i`, as names. */
  private def tuples(solution: A4Solution, owner: String, field: String, i: Int): Vector[Vector[String]] =
    val sig = solution.getAllReachableSigs.asScala
      .find(_.label == s"this/$owner")
      .getOrElse(throw ModelError(s"the model needs `sig $owner`"))
    val relation = sig.getFields.asScala
      .find(_.label == field)
      .getOrElse(throw ModelError(s"`sig $owner` needs a field `$field`"))
    solution.eval(relation, i).asScala.toVector.map(t => (0 until t.arity).toVector.map(c => short(t.atom(c))))

  /** Arrow atoms by name, with the steps they join. */
  private lazy val arrows: Map[String, Arrow] =
    val any = query("some Process", "for 1 steps")
    if !any.satisfiable then
      throw ModelError("no run satisfies the facts: they may contradict each other or forbid waiting")
    def ends(field: String) = tuples(any, "Arrow", field, 0).map(t => t(0) -> t(1)).toMap
    val to = ends("to")
    ends("from").map((name, from) => name -> Arrow(from, to(name)))

  private def tokenNames(solution: A4Solution, i: Int): Vector[String] =
    tuples(solution, "Process", "token", i).map(_.last).sorted

  private def frame(solution: A4Solution, i: Int): Frame =
    Frame(tuples(solution, "Process", "ran", i).headOption.map(_.last), tokenNames(solution, i).map(arrows))

  /** Every (step, resulting tokens) that `moves` allows from `tokens`. */
  private def successors(tokens: Vector[String]): Vector[(String, Vector[String])] =
    def set(names: Vector[String]) = if names.isEmpty then "none" else names.mkString("(", " + ", ")")
    val found = mutable.ArrayBuffer[(String, Vector[String])]()
    var more = true
    while more && found.size < MaxStates do
      val unseen = found.map((s, t) => s" and not (s = $s and t = ${set(t)})").mkString
      val solution = query(s"some s: Step, t: set Arrow | moves[s, ${set(tokens)}, t]$unseen", "for 1 steps")
      more = solution.satisfiable
      if more then
        def skolem(name: String) =
          val variable = solution.getAllSkolems.asScala.find(_.label == s"$$${QueryName}_$name").get
          solution.eval(variable, 0) match
            case atoms: A4TupleSet => atoms.asScala.toVector.map(t => short(t.atom(0))).sorted
            case other => throw ModelError(s"unexpected value $other")
        found += ((skolem("s").head, skolem("t")))
    found.toVector

  /** The reachable states, breadth first, each with the shortest run that leads to it. */
  private case class Explored(runs: Map[Vector[String], Vector[Frame]], stuck: Vector[Vector[String]], ran: Set[String], complete: Boolean)

  private def explore(start: Vector[String]): Explored =
    def frameOf(tokens: Vector[String]) = Frame(None, tokens.map(arrows))
    val runs = mutable.LinkedHashMap(start -> Vector(frameOf(start)))
    val queue = mutable.Queue(start)
    val stuck = Vector.newBuilder[Vector[String]]
    val ran = mutable.Set[String]()
    val ends = flowSteps.filter(_.kind == "End").map(_.id).toSet
    while queue.nonEmpty && runs.size < MaxStates do
      val tokens = queue.dequeue()
      val next = successors(tokens)
      if next.isEmpty && tokens.exists(t => !ends(arrows(t).to)) then stuck += tokens
      next.foreach { (step, after) =>
        ran += step
        if !runs.contains(after) then
          val before = runs(tokens)
          runs(after) = before.init :+ before.last.copy(ran = Some(step)) :+ frameOf(after)
          queue.enqueue(after)
      }
    Explored(runs.toMap, stuck.result(), ran.toSet, queue.isEmpty)

  /** The run up to the last moment something happened. */
  private def scenario(id: String, title: String, kind: String, solution: A4Solution): FlowScenario =
    val all = Vector.tabulate(solution.getTraceLength)(frame(solution, _))
    val loop = solution.getLoopState
    val last = all.lastIndexWhere(_.ran.isDefined)
    val shown =
      if last < 0 then Vector(all.head)
      else
        val next = if last + 1 < all.size then all(last + 1) else all(loop)
        all.take(last + 1) :+ next.copy(ran = None)
    FlowScenario(id, title, kind, shown, Option.when(last >= 0 && loop <= last)(loop))

  def find(goal: String, count: Int, idPrefix: String): Vector[FlowScenario] =
    var solution = solve(goal)
    val found = mutable.LinkedHashMap[(Vector[Frame], Option[Int]), FlowScenario]()
    var attempts = 0
    while solution.satisfiable && found.size < count && attempts < MaxAttempts do
      val s = scenario(s"$idPrefix-${found.size + 1}", goal, "query", solution)
      found.getOrElseUpdate((s.frames, s.loopsTo), s)
      attempts += 1
      if found.size < count then solution = solution.next()
    found.values.toVector

  def analyze(): FlowAnalysis =
    val rules = Vector.newBuilder[Rule]
    val problems = Vector.newBuilder[Problem]
    val scenarios = Vector.newBuilder[FlowScenario]

    val start = tokenNames(solve("some Process"), 0)
    val explored = explore(start)
    if !explored.complete then problems += Problem("incomplete", s"Stopped after $MaxStates states", None)

    explored.stuck.headOption.foreach { tokens =>
      val run = FlowScenario("stuck", "How the flow gets stuck", "counterexample", explored.runs(tokens), None)
      scenarios += run
      val waiting = tokens.map(arrows).filterNot(a => flowSteps.exists(s => s.id == a.to && s.kind == "End"))
      val where = waiting.map(a => s"${a.from} → ${a.to}").mkString(", ")
      problems += Problem("stuck", s"The flow can get stuck with work left at $where", Some(run.id))
    }

    val reached = explored.runs.keys.flatten.map(t => arrows(t).to).toSet
    flowSteps.filterNot(_.kind == "Start").foreach { step =>
      val runs = if step.kind == "End" then reached(step.id) else explored.ran(step.id)
      if !runs && explored.complete then problems += Problem("never-runs", s"${step.id} is never reached", None)
    }

    world.getAllCommands.asScala.foreach { command =>
      val solution = execute(world, command)
      val name = command.label
      val checked = s"${if command.maxprefix > 0 then command.maxprefix else DefaultSteps} steps"
      if command.check then
        rules += Rule(name, !solution.satisfiable, checked)
        if solution.satisfiable then
          val id = s"check-$name"
          scenarios += scenario(id, s"Counterexample to $name", "counterexample", solution)
          problems += Problem("rule-broken", s"Rule $name does not hold", Some(id))
      else if solution.satisfiable then scenarios += scenario(s"run-$name", name, "example", solution)
      else problems += Problem("impossible", s"Scenario $name cannot happen within $checked", None)
    }
    FlowAnalysis(flowSteps, arrows.values.toVector, rules.result(), problems.result(), scenarios.result(), explored.runs.size)
