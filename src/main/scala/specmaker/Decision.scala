package specmaker

import edu.mit.csail.sdg.translator.A4Solution

import java.nio.file.Path
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** `when` describes the inputs the rule applies to (empty means all), `outcome` what it decides. */
case class TableRule(id: String, when: String, outcome: String):
  def json: ujson.Obj = ujson.Obj("id" -> id, "when" -> when, "then" -> outcome)

/** One input, the rules that apply to it, what they decide and what is wrong with that.
  * Both `values` and `outcomes` are pairs of a property and its value.
  */
case class DecisionCase(
    id: String,
    kind: String,
    values: Vector[(String, String)],
    outcomes: Vector[(String, String)],
    rules: Vector[String],
    issues: Vector[String]
) extends Found:
  def title: String = values.map(_._2).mkString(", ")
  def length: Int = 1

  def json: ujson.Obj =
    def pairs(xs: Vector[(String, String)]) =
      ujson.Arr.from(xs.map((property, value) => ujson.Obj("property" -> property, "value" -> value)))
    ujson.Obj(
      "id" -> id,
      "title" -> title,
      "kind" -> kind,
      "values" -> pairs(values),
      "outcomes" -> pairs(outcomes),
      "rules" -> strings(rules),
      "issues" -> strings(issues)
    )

case class DecisionAnalysis(
    properties: Vector[String],
    outcomes: Vector[String],
    tableRules: Vector[TableRule],
    rules: Vector[Rule],
    problems: Vector[Problem],
    scenarios: Vector[DecisionCase]
) extends Report:
  def json: ujson.Obj = ujson.Obj(
    "type" -> "decision",
    "properties" -> strings(properties),
    "outcomes" -> strings(outcomes),
    "tableRules" -> ujson.Arr.from(tableRules.map(_.json)),
    "rules" -> ujson.Arr.from(rules.map(_.json)),
    "problems" -> ujson.Arr.from(problems.map(_.json))
  )

/** A decision table: `one sig Input` whose fields are its properties, named `Rule`s with `when` and
  * `then`, and `one sig Decision` with `by: set Rule`. Which rules match an input is defined by the
  * model itself.
  *
  * The solver lists every input the facts allow, so the checks cover all of them.
  */
class DecisionAnalyzer(
    file: Path,
    source: String,
    scope: Option[Int] = None,
    imported: (Path, String) => Unit = (_, _) => ()
) extends CaseModel(file, source, scope, imported)
    with Engine:

  private val properties: Vector[String] =
    sigs.find(_.label == "this/Input")
      .getOrElse(throw ModelError("the model needs `one sig Input`, with a field for each property"))
      .getFields.asScala.toVector.map(_.label)

  private lazy val any: A4Solution = anySolution("some Input")

  private lazy val names: Vector[String] = singletons("Rule").map(s => short(s.label))

  private def byRule(field: String): Map[String, Vector[String]] =
    tuples(any, "Rule", field).groupMap(_(0))(_(1))

  private lazy val when = byRule("when")
  private lazy val decides = byRule("then")

  private lazy val tableRules: Vector[TableRule] =
    names.map { name =>
      TableRule(name, describe(when.getOrElse(name, Vector.empty)), describe(decides.getOrElse(name, Vector.empty)))
    }

  private def property(value: String): String =
    values.collectFirst { case (`value`, property) => property }
      .getOrElse(throw ModelError(s"`$value` in `then` must be a `one sig`"))

  /** The properties that some rule decides, in declaration order. */
  private lazy val outcomes: Vector[String] =
    decides.values.flatten.toVector.distinct.sortBy(position).map(property).distinct

  private type Values = Vector[(String, String)]

  private def read(solution: A4Solution): (Values, Vector[String]) =
    val input = properties.map(p => p -> set(solution, "Input", p).mkString(" / "))
    val by = tuples(solution, "Decision", "by").map(_.last).sortBy(names.indexOf(_))
    (input, by)

  private def toCase(id: String, kind: String, input: Values, by: Vector[String], broken: Vector[String]): DecisionCase =
    val decided = by.flatMap(decides.getOrElse(_, Vector.empty)).distinct.sortBy(position).map(v => property(v) -> v)
    val wrong =
      if by.isEmpty then Vector("no rule matches")
      else
        outcomes.flatMap { outcome =>
          decided.count(_._1 == outcome) match
            case 0 => Some(s"no $outcome")
            case 1 => None
            case _ => Some(s"conflicting $outcome")
        }
    DecisionCase(id, kind, input, decided, by, wrong ++ broken)

  private def exclude(input: Values): String =
    input.map((p, v) => holds(s"Input.$p", v.split(" / ").toVector.filter(_.nonEmpty))).mkString("not (", " and ", ")")

  def find(goal: String, count: Int, idPrefix: String): Vector[DecisionCase] =
    enumerate(solve(goal, _), count)(read)(exclude)._1.zipWithIndex.map { case ((input, by), i) =>
      toCase(s"$idPrefix-${i + 1}", "query", input, by, Vector.empty)
    }

  override def testData(report: Report): Either[String, TestData] = report match
    case a: DecisionAnalysis =>
      val cases = a.scenarios.map { c =>
        val input = ujson.Obj.from(c.values.map((property, value) => property -> ujson.Str(value)))
        val expected = ujson.Obj.from(a.outcomes.map { outcome =>
          outcome -> ujson.Str(c.outcomes.collect { case (`outcome`, value) => value }.mkString(" / "))
        })
        expected("rules") = strings(c.rules)
        TestCase("input", input, expected, c.issues)
      }
      Right(TestData("decision", TestData.warnings(a.problems), cases))
    case _ => Left("not the report of a decision table")

  def analyze(): DecisionAnalysis =
    val (found, listed) = enumerate(solve("some Input", _), MaxCases)(read)(exclude)
    val all = found.sortBy((input, _) => input.map((_, v) => position(v)))(using Ordering.Implicits.seqOrdering)
    var complete = listed
    val ids = all.zipWithIndex.map { case ((input, _), i) => input -> s"case-${i + 1}" }.toMap

    val rules = Vector.newBuilder[Rule]
    val broken = mutable.LinkedHashMap[String, Set[String]]()
    val problems = Vector.newBuilder[Problem]
    world.getAllCommands.asScala.zipWithIndex.foreach { (command, index) =>
      val solution = execute(world, command)
      val name = command.label
      if command.check then
        rules += Rule(name, !solution.satisfiable, s"all ${all.size} inputs")
        if solution.satisfiable then
          def run(facts: Vector[String]) =
            if facts.isEmpty then solution
            else
              val module = restricted(facts)
              execute(module, module.getAllCommands.get(index))
          val (cases, listed) = enumerate(run, MaxCases)(read)(exclude)
          complete &&= listed
          broken(name) = cases.flatMap((input, _) => ids.get(input)).toSet
      else if !solution.satisfiable then problems += Problem("impossible", s"No input satisfies $name", None)
    }

    val cases = all.map { (input, by) =>
      val id = ids(input)
      toCase(id, "case", input, by, broken.collect { case (rule, ids) if ids(id) => s"breaks $rule" }.toVector)
    }

    def report(kind: String, issue: String, message: String => String): Unit =
      val found = cases.filter(_.issues.contains(issue))
      if found.nonEmpty then
        problems += Problem(kind, message(s"${found.size} of ${cases.size} inputs"), Some(found.head.id))
    broken.keys.foreach(rule => report("rule-broken", s"breaks $rule", n => s"Rule $rule does not hold for $n"))
    report("gap", "no rule matches", n => s"No rule matches $n")
    outcomes.foreach { outcome =>
      report("gap", s"no $outcome", n => s"No $outcome is decided for $n")
      report("overlap", s"conflicting $outcome", n => s"Rules disagree on $outcome for $n")
    }
    if !complete then problems += Problem("incomplete", s"Not every input could be listed; stopped after ${cases.size}", None)
    else
      names.filterNot(name => cases.exists(_.rules.contains(name))).foreach { name =>
        problems += Problem("unused", s"Rule $name never applies", None)
      }

    DecisionAnalysis(properties, outcomes, tableRules, rules.result(), problems.result(), cases)
