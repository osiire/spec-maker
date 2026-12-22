package specmaker

import edu.mit.csail.sdg.ast.{Command, Sig}
import edu.mit.csail.sdg.translator.{A4Solution, A4TupleSet}

import java.nio.file.Path
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** The view for any Alloy model: the model's commands, with their instances as objects and links. */
class ObjectAnalyzer(
    file: Path,
    source: String,
    steps: Int,
    scope: Option[Int] = None,
    imported: (Path, String) => Unit = (_, _) => ()
) extends AlloyFile(file, source, imported)
    with Engine:
  private val MaxAttempts = 200
  private val DefaultSteps = 10

  private val temporal = world.getAllReachableSigs.asScala.exists { s =>
    !s.builtin && (s.isVariable != null || s.getFields.asScala.exists(_.isVariable != null))
  }

  private def bound: String = (scope, temporal) match
    case (Some(n), true) => s"for $n but $steps steps"
    case (Some(n), false) => s"for $n"
    case (None, true) => s"for $steps steps"
    case (None, false) => ""

  private def clean(name: String): String = name.stripPrefix("this/")

  /** The objects and links at step `i`. `command` names the run, to shorten witness names. */
  private def instance(solution: A4Solution, i: Int, command: String): Instance =
    val sigs = solution.getAllReachableSigs.asScala.toVector.filter(s => !s.builtin && s.isPrivate == null)
    val singletons = mutable.Set[String]()
    val atoms = mutable.LinkedHashSet[String]()
    val marks = mutable.Map[String, Vector[String]]()

    def mark(atom: String, text: String): Unit = marks(atom) = marks.getOrElse(atom, Vector.empty) :+ text

    sigs.foreach { s =>
      val members = solution.eval(s, i).asScala.map(_.atom(0)).toVector
      s match
        case prim: Sig.PrimSig =>
          atoms ++= members
          if prim.isOne != null then singletons ++= members
        case _ => members.foreach(mark(_, clean(s.label)))
    }

    val links = for
      s <- sigs
      field <- s.getFields.asScala.toVector
      tuple <- solution.eval(field, i).asScala.toVector
    yield
      val columns = (0 until tuple.arity).toVector.map(tuple.atom)
      atoms ++= columns
      (columns.head, columns.last, field.label, columns.drop(1).dropRight(1))

    val witnesses = mutable.Set[String]()
    // Witnesses are the particular objects that satisfy the command, or break the rule.
    solution.getAllSkolems.asScala.foreach { skolem =>
      solution.eval(skolem, i) match
        case tuples: A4TupleSet if tuples.arity == 1 =>
          val name = skolem.label.stripPrefix("$").stripPrefix(s"${command}_")
          tuples.asScala.foreach { t =>
            witnesses += t.atom(0)
            mark(t.atom(0), s"= $name")
          }
        case _ => ()
    }

    def name(atom: String): String =
      val short = clean(atom)
      if singletons(atom) then short.stripSuffix("$0") else short.replace("$", "")

    // A fixed value such as an unused enum member only adds clutter.
    val used = links.flatMap((from, to, _, middle) => from +: to +: middle).toSet ++ witnesses
    val nodes = atoms.toVector.filter(a => !singletons(a) || used(a)).map { a =>
      Node(name(a), clean(a).takeWhile(_ != '$'), marks.getOrElse(a, Vector.empty))
    }
    Instance(
      nodes,
      links.map { (from, to, label, middle) =>
        val via = if middle.isEmpty then "" else middle.map(name).mkString("[", ", ", "]")
        Link(name(from), name(to), label + via)
      }
    )

  private def example(id: String, title: String, kind: String, solution: A4Solution, command: String): ObjectScenario =
    val instances = Vector.tabulate(solution.getTraceLength)(instance(solution, _, command))
    ObjectScenario(id, title, kind, instances, Option.when(temporal)(solution.getLoopState))

  /** How far a command searched, in words. */
  private def describe(command: Command): String =
    val size = if command.overall >= 0 then s"up to ${command.overall} of each" else "the default scope"
    if !temporal then size
    else s"$size, ${if command.maxprefix > 0 then command.maxprefix else DefaultSteps} steps"

  /** Runs the model's commands, each with the bounds it declares. */
  def analyze(): ObjectAnalysis =
    val rules = Vector.newBuilder[Rule]
    val problems = Vector.newBuilder[Problem]
    val scenarios = Vector.newBuilder[ObjectScenario]
    world.getAllCommands.asScala.foreach { command =>
      val solution = execute(world, command)
      val name = command.label
      if command.check then
        rules += Rule(name, !solution.satisfiable, describe(command))
        if solution.satisfiable then
          val id = s"check-$name"
          scenarios += example(id, s"Counterexample to $name", "counterexample", solution, name)
          problems += Problem("rule-broken", s"Rule $name does not hold", Some(id))
      else if solution.satisfiable then scenarios += example(s"run-$name", name, "example", solution, name)
      else problems += Problem("impossible", s"Scenario $name cannot happen with ${describe(command)}", None)
    }
    ObjectAnalysis(rules.result(), problems.result(), scenarios.result())

  /** Up to `count` different scenarios satisfying the Alloy formula `goal`. */
  def find(goal: String, count: Int, idPrefix: String): Vector[ObjectScenario] =
    var solution = query(goal, bound)
    val found = mutable.LinkedHashMap[(Vector[Instance], Option[Int]), ObjectScenario]()
    var attempts = 0
    while solution.satisfiable && found.size < count && attempts < MaxAttempts do
      val s = example(s"$idPrefix-${found.size + 1}", goal, "query", solution, QueryName)
      found.getOrElseUpdate((s.instances, s.loopsTo), s)
      attempts += 1
      if found.size < count then solution = solution.next()
    found.values.toVector
