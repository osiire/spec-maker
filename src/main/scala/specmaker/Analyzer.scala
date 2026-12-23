package specmaker

import edu.mit.csail.sdg.ast.Sig
import edu.mit.csail.sdg.translator.A4Solution

import java.nio.file.Path
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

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
    source: String,
    steps: Int,
    scope: Option[Int] = None,
    imported: (Path, String) => Unit = (_, _) => ()
) extends AlloyFile(file, source, imported)
    with Engine:
  private val DefaultSteps = 10
  private val MaxEdges = 500
  private val MaxAttempts = 200

  private val machine = sig(world.getAllReachableSigs.asScala, "Machine")
    .getOrElse(throw ModelError("the model needs `one sig Machine`"))
  private val dataFields = machine.getFields.asScala.toVector.map(_.label).filterNot(Set("state", "input"))
  Seq("state", "input").foreach(field(machine, _))

  val states: Vector[String] = members("State")
  val events: Vector[String] = members("Event")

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

  private def solve(formula: String): A4Solution =
    query(formula, scope.fold(s"for $steps steps")(n => s"for $n but $steps steps"))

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

  /** A run from a start that takes `edge` last, without the steps where nothing happens. */
  private def runThrough(edge: Edge): Option[Vector[Step]] =
    val solution = solve(
      s"eventually (Machine.state = ${edge.from} and Machine.input = ${edge.input} and Machine.state' = ${edge.to})"
    )
    Option.when(solution.satisfiable)(solution).flatMap { s =>
      val all = trace(s)
      all.indices
        .find(i => all(i).state == edge.from && all(i).input.contains(edge.input) && all(after(s, i)).state == edge.to)
        .map { i =>
          val upTo = all.take(i + 1) :+ all(after(s, i)).copy(input = None)
          upTo.zipWithIndex.collect {
            case (now, k) if k == upTo.size - 1 || now.input.isDefined ||
                  now.state != upTo(k + 1).state || now.vars != upTo(k + 1).vars => now
          }
        }
    }

  private def taken(run: Vector[Step]): Vector[Edge] =
    run.zip(run.drop(1)).flatMap((now, next) => now.input.map(Edge(now.state, _, next.state)))

  override def testData(report: Report): Either[String, TestData] = report match
    case a: Analysis => Right(machineTests(a))
    case _ => Left("not the report of a state machine")

  private def machineTests(analysis: Analysis): TestData =
    val warnings = Vector.newBuilder[String]
    warnings ++= TestData.warnings(analysis.problems)
    warnings += "A rejected input means the model has no transition for it: check how the system should respond"
    warnings += s"Runs and accepted inputs are searched up to $steps steps"

    var runs = Vector.empty[Vector[Step]]
    var covered = Set.empty[Edge]
    analysis.edges.foreach { edge =>
      if !covered(edge) then
        runThrough(edge) match
          case Some(run) =>
            runs :+= run
            covered ++= taken(run)
          case None => warnings += s"No run found for ${edge.from} -${edge.input}-> ${edge.to}"
    }
    // Starting states that nothing leads out of still have inputs to reject.
    analysis.initial.filterNot(s => runs.exists(_.head.state == s)).foreach { s =>
      val solution = solve(s"Machine.state = $s")
      if solution.satisfiable then runs :+= Vector(snapshot(solution, 0).copy(input = None))
    }
    // A run that another one begins with adds nothing.
    def key(run: Vector[Step]) = (run.head.state, taken(run))
    runs = runs.filterNot { run =>
      runs.exists(other => other.size > run.size && key(other)._1 == key(run)._1 && key(other)._2.startsWith(key(run)._2))
    }

    // The last transition of a counterexample is taken to be the one that breaks the rule.
    val suspect: Map[Edge, String] = analysis.scenarios
      .filter(_.id.startsWith("check-"))
      .flatMap(s => taken(s.steps).lastOption.map(_ -> s"${s.title.stripPrefix("Counterexample to ")} is broken"))
      .toMap
    val ambiguous = analysis.edges.groupBy(e => (e.from, e.input)).filter(_._2.size > 1).keySet

    def doubts(run: Vector[Step]): Vector[String] =
      taken(run).flatMap { e =>
        suspect.get(e).map(why => s"$why at ${e.input} from ${e.from}") ++
          Option.when(ambiguous(e.from -> e.input))(s"${e.input} in ${e.from} has more than one result")
      }.distinct

    def start(run: Vector[Step], more: Option[String] = None): ujson.Obj =
      val input = ujson.Obj("initialState" -> run.head.state)
      if run.head.vars.nonEmpty then input("initialData") = data(run.head)
      input("inputs") = strings(run.flatMap(_.input) ++ more)
      input
    def data(step: Step) = ujson.Obj.from(step.vars.map((k, v) => k -> ujson.Str(v)))

    val sequences = runs.filter(_.size > 1).map { run =>
      val expected = ujson.Obj("states" -> strings(run.tail.map(_.state)))
      if run.head.vars.nonEmpty then expected("data") = ujson.Arr.from(run.tail.map(data))
      TestCase("sequence", start(run), expected, doubts(run))
    }

    // The shortest way found to each state, to try the inputs it does not accept.
    val reach = runs.flatMap(run => run.indices.map(i => run.take(i + 1))).groupBy(_.last.state)
    val rejected = states.filter(reach.contains).flatMap { state =>
      val way = reach(state).minBy(_.size)
      val prefix = way.init :+ way.last.copy(input = None)
      events.filterNot(e => analysis.edges.exists(edge => edge.from == state && edge.input == e)).map { event =>
        TestCase("rejected", start(prefix, Some(event)), ujson.Obj("rejected" -> event, "state" -> state), doubts(prefix))
      }
    }
    TestData("machine", warnings.result(), sequences ++ rejected)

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
        rules += Rule(name, !solution.satisfiable, s"$bound steps")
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
