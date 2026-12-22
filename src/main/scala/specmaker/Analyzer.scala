package specmaker

import edu.mit.csail.sdg.alloy4.A4Reporter
import edu.mit.csail.sdg.ast.{Command, Sig}
import edu.mit.csail.sdg.parser.{CompModule, CompUtil}
import edu.mit.csail.sdg.translator.{A4Options, A4Solution, TranslateAlloyToKodkod}

import java.nio.file.{Files, Path}
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** A model that parses but does not follow the conventions spec-maker needs. */
class ModelError(message: String) extends RuntimeException(message)

/** Answers questions about one snapshot of an Alloy state machine model.
  *
  * Every search is bounded: traces have at most `steps` steps, and the queries
  * spec-maker builds itself use `scope` (Alloy's default if empty) for other signatures.
  * Alloy is not thread safe, so callers must not use instances concurrently.
  *
  * `imported` is told the content of every other file the model reads, even if parsing fails.
  */
class Analyzer(
    file: Path,
    val source: String,
    steps: Int,
    scope: Option[Int] = None,
    imported: (Path, String) => Unit = (_, _) => ()
):
  private val QueryName = "sm__query"
  private val DefaultSteps = 10
  private val MaxEdges = 500
  private val MaxAttempts = 200

  private val mainPath = file.toAbsolutePath.toString
  /** File contents as first read, so that later queries see the same snapshot. */
  private val files = java.util.HashMap[String, String]()
  files.put(mainPath, source)

  private val world =
    try CompUtil.parseEverything_fromFile(A4Reporter.NOP, files, mainPath)
    finally
      files.asScala.foreach { (name, content) =>
        val path = Path.of(name)
        if name != mainPath && Files.isRegularFile(path) then imported(path, content)
      }

  private val machine = sig(world.getAllReachableSigs.asScala, "Machine")
    .getOrElse(throw ModelError("the model needs `one sig Machine`"))
  private val dataFields = machine.getFields.asScala.toVector.map(_.label).filterNot(Set("state", "input"))
  Seq("state", "input").foreach(field(machine, _))

  val states: Vector[String] = members("State")
  val events: Vector[String] = members("Event")

  private def parse(extra: String): CompModule =
    val loaded = java.util.HashMap[String, String](files)
    loaded.put(mainPath, source + extra)
    CompUtil.parseEverything_fromFile(A4Reporter.NOP, loaded, mainPath)

  private def short(name: String): String = name.stripPrefix("this/").stripSuffix("$0")

  private def sig(sigs: Iterable[Sig], name: String): Option[Sig] =
    sigs.find(_.label == s"this/$name")

  private def field(owner: Sig, name: String): Sig.Field =
    owner.getFields.asScala
      .find(_.label == name)
      .getOrElse(throw ModelError(s"`sig Machine` needs a field `var $name`"))

  private def members(parent: String): Vector[String] =
    val root = sig(world.getAllReachableSigs.asScala, parent)
      .getOrElse(throw ModelError(s"the model needs `abstract sig $parent`"))
    val children = world.getAllReachableSigs.asScala.toVector.collect {
      case s: Sig.PrimSig if s.parent == root => s
    }
    children.find(_.isOne == null).foreach { s =>
      throw ModelError(s"`${short(s.label)}` extends $parent, so it must be declared `one sig`")
    }
    if children.isEmpty then throw ModelError(s"no `one sig` extends $parent")
    children.map(s => short(s.label))

  private def execute(module: CompModule, command: Command): A4Solution =
    TranslateAlloyToKodkod.execute_command(A4Reporter.NOP, module.getAllReachableSigs, command, A4Options())

  private def solve(formula: String): A4Solution =
    val bound = scope.fold(s"for $steps steps")(n => s"for $n but $steps steps")
    // The formula gets its own lines so that a comment in it cannot swallow the braces.
    val module = parse(s"\n$QueryName: run {\n$formula\n} $bound\n")
    val command = module.getAllCommands.asScala
      .find(_.label == QueryName)
      .getOrElse(throw ModelError("could not build the query"))
    execute(module, command)

  /** The values of `Machine.name` at step `i`. Each solution has its own sig objects.
    * A field with several columns gives one `a->b` entry per tuple.
    */
  private def value(solution: A4Solution, name: String, i: Int): Option[String] =
    val owner = sig(solution.getAllReachableSigs.asScala, "Machine").get
    val tuples = solution.eval(field(owner, name), i).asScala.toVector
      .map(t => (1 until t.arity).map(column => short(t.atom(column))).mkString("->"))
    Option.when(tuples.nonEmpty)(tuples.mkString(", "))

  private def snapshot(solution: A4Solution, i: Int): Step =
    Step(
      value(solution, "state", i).getOrElse(throw ModelError("Machine.state is empty")),
      value(solution, "input", i),
      dataFields.map(f => f -> value(solution, f, i).getOrElse("-")).toMap
    )

  private def trace(solution: A4Solution): Vector[Step] =
    Vector.tabulate(solution.getTraceLength)(snapshot(solution, _))

  /** The index following `i`; the last step of a trace leads back to the loop state. */
  private def after(solution: A4Solution, i: Int): Int =
    if i + 1 < solution.getTraceLength then i + 1 else solution.getLoopState

  private def edgesOf(solution: A4Solution, all: Vector[Step]): Vector[Edge] =
    all.zipWithIndex.flatMap((now, i) => now.input.map(e => Edge(now.state, e, all(after(solution, i)).state)))

  /** The trace up to where it last did something; trailing idle steps are dropped. */
  private def scenario(id: String, title: String, kind: String, solution: A4Solution): Scenario =
    val all = trace(solution)
    val last = all.indices.lastIndexWhere { i =>
      val next = all(after(solution, i))
      all(i).input.isDefined || next.state != all(i).state || next.vars != all(i).vars
    }
    val shown =
      if last < 0 then Vector(all.head)
      else all.take(last + 1) :+ all(after(solution, last)).copy(input = None)
    // It repeats forever if something still happens inside the loop.
    val loops = Option.when(last >= 0 && solution.getLoopState <= last)(solution.getLoopState)
    Scenario(id, title, kind, shown, loops)

  /** Up to `count` scenarios satisfying `goal` that differ in their inputs, states or data. */
  def find(goal: String, count: Int, idPrefix: String): Vector[Scenario] =
    var solution = solve(goal)
    val found = mutable.LinkedHashMap[(Vector[Step], Option[Int]), Scenario]()
    var attempts = 0
    while solution.satisfiable && found.size < count && attempts < MaxAttempts do
      val s = scenario(s"$idPrefix-${found.size + 1}", goal, "query", solution)
      found.getOrElseUpdate((s.steps, s.loopsTo), s)
      attempts += 1
      if found.size < count then solution = solution.next()
    found.values.toVector

  /** What the diagram shows: reached by searching for traces that add something new. */
  private case class Graph(initial: Vector[String], finals: Vector[String], edges: Vector[Edge], complete: Boolean)

  private def explore(any: A4Solution): Graph =
    val edges = mutable.LinkedHashSet[Edge]()
    val initial = mutable.LinkedHashSet[String]()
    val finals = sig(any.getAllReachableSigs.asScala, "Final").toVector
      .flatMap(s => any.eval(s, 0).asScala.map(t => short(t.atom(0))))

    def observe(solution: A4Solution): Unit =
      val all = trace(solution)
      initial += all.head.state
      edges ++= edgesOf(solution, all)

    observe(any)

    // Ask for a trace using a transition not seen yet, until there is none.
    var more = true
    while more && edges.size < MaxEdges do
      val unseen = edges.toVector
        .map(e => s"not (Machine.state = ${e.from} and Machine.input = ${e.input} and Machine.state' = ${e.to})")
      val solution = solve(("eventually (some Machine.input" +: unseen).mkString(" and ") + ")")
      more = solution.satisfiable
      if more then observe(solution)
    val complete = !more

    // A state without transitions of its own can only be seen by asking where traces may start.
    var others = true
    while others do
      val solution = solve(s"Machine.state not in (${initial.mkString(" + ")})")
      others = solution.satisfiable
      if others then observe(solution)

    Graph(initial.toVector, finals, edges.toVector, complete)

  private def graphProblems(graph: Graph): (Vector[Problem], Vector[Scenario]) =
    val problems = Vector.newBuilder[Problem]
    val scenarios = Vector.newBuilder[Scenario]
    val Graph(initial, finals, edges, complete) = graph
    val within = s"within $steps steps"

    if !complete then problems += Problem("incomplete", s"Stopped after $MaxEdges transitions", None)

    val changes = ("state" +: dataFields).map(f => s"Machine.$f' != Machine.$f").mkString(" or ")
    val silent = solve(s"eventually (no Machine.input and ($changes))")
    if silent.satisfiable then
      scenarios += scenario("silent-change", "Change without an input", "counterexample", silent)
      problems += Problem(
        "silent-change",
        "The state or data can change without an input; the diagram does not draw such changes",
        Some("silent-change")
      )

    val reachable = initial.toSet ++ edges.flatMap(e => Seq(e.from, e.to))
    states.filterNot(reachable).foreach { s =>
      problems += Problem("unreachable", s"State $s is not reached $within", None)
    }
    states.filter(s => reachable(s) && !finals.contains(s)).foreach { s =>
      if !edges.exists(e => e.from == s && e.to != s) then
        val id = s"deadend-$s"
        val path = solve(s"eventually Machine.state = $s")
        if path.satisfiable then scenarios += scenario(id, s"How to get stuck in $s", "counterexample", path)
        problems += Problem(
          "dead-end",
          s"No input found that leads out of $s $within, and it is not in Final",
          Option.when(path.satisfiable)(id)
        )
    }
    events.filterNot(e => edges.exists(_.input == e)).foreach { e =>
      problems += Problem("unused-input", s"Input $e causes no transition $within", None)
    }
    edges.groupBy(e => (e.from, e.input)).filter(_._2.size > 1).foreach { case ((from, input), es) =>
      problems += Problem("ambiguous", s"$input in $from can lead to ${es.map(_.to).mkString(" or ")}", None)
    }
    (problems.result(), scenarios.result())

  /** Runs the model's own commands, each with the bounds it declares. */
  private def runCommands(): (Vector[Rule], Vector[Problem], Vector[Scenario]) =
    val rules = Vector.newBuilder[Rule]
    val problems = Vector.newBuilder[Problem]
    val scenarios = Vector.newBuilder[Scenario]
    world.getAllCommands.asScala.foreach { command =>
      val solution = execute(world, command)
      val name = command.label
      val bound = if command.maxprefix > 0 then command.maxprefix else DefaultSteps
      if command.check then
        rules += Rule(name, !solution.satisfiable, bound)
        if solution.satisfiable then
          val id = s"check-$name"
          scenarios += scenario(id, s"Counterexample to $name", "counterexample", solution)
          problems += Problem("rule-broken", s"Rule $name does not hold", Some(id))
      else if solution.satisfiable then scenarios += scenario(s"run-$name", name, "example", solution)
      else problems += Problem("impossible", s"Scenario $name cannot happen within $bound steps", None)
    }
    (rules.result(), problems.result(), scenarios.result())

  def analyze(): Analysis =
    val any = solve("some Machine")
    val graph = Option.when(any.satisfiable)(explore(any))
    val (graphIssues, graphScenarios) = graph.fold {
      val message = s"No trace of up to $steps steps satisfies the facts: they may contradict each other, " +
        "forbid an idle step, or need a larger scope"
      (Vector(Problem("no-behaviour", message, None)), Vector.empty[Scenario])
    }(graphProblems)
    val (rules, commandIssues, commandScenarios) = runCommands()

    Analysis(
      states,
      events,
      graph.fold(Vector.empty)(_.initial),
      graph.fold(Vector.empty)(_.finals),
      graph.fold(Vector.empty)(_.edges),
      rules,
      graphIssues ++ commandIssues,
      commandScenarios ++ graphScenarios,
      steps,
      scope
    )
