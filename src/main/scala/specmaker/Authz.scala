package specmaker

import edu.mit.csail.sdg.translator.A4Solution

import java.nio.file.Path
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** `when` describes the requests the grant allows. */
case class Grant(id: String, when: String):
  def json: ujson.Obj = ujson.Obj("id" -> id, "when" -> when)

/** Who asks to do what, in which state. */
case class AccessRequest(relation: String, roles: Vector[String], action: String, state: String)

/** One request, the grants that allow it (none means denied), and what is wrong with that. */
case class AccessCase(id: String, kind: String, request: AccessRequest, grants: Vector[String], issues: Vector[String])
    extends Found:
  import request.*
  def title: String = s"$relation${roles.map(" + " + _).mkString}: $action when $state"
  def length: Int = 1

  def json: ujson.Obj = ujson.Obj(
    "id" -> id,
    "title" -> title,
    "kind" -> kind,
    "relation" -> relation,
    "roles" -> strings(roles),
    "action" -> action,
    "state" -> state,
    "grants" -> strings(grants),
    "issues" -> strings(issues)
  )

case class AuthzAnalysis(
    relations: Vector[String],
    roles: Vector[String],
    actions: Vector[String],
    states: Vector[String],
    grants: Vector[Grant],
    rules: Vector[Rule],
    problems: Vector[Problem],
    scenarios: Vector[AccessCase]
) extends Report:
  def json: ujson.Obj = ujson.Obj(
    "type" -> "authz",
    "relations" -> strings(relations),
    "roles" -> strings(roles),
    "actions" -> strings(actions),
    "states" -> strings(states),
    "grants" -> ujson.Arr.from(grants.map(_.json)),
    "rules" -> ujson.Arr.from(rules.map(_.json)),
    "problems" -> ujson.Arr.from(problems.map(_.json))
  )

/** An authorization policy: `one sig Request` with `relation`, `roles`, `action` and `state`,
  * named `Grant`s with `when`, and `one sig Decision` with `by: set Grant`.
  * Which grants match a request is defined by the model itself.
  *
  * The solver lists every request the facts allow, so the checks cover all of them.
  */
class AuthzAnalyzer(
    file: Path,
    source: String,
    scope: Option[Int] = None,
    imported: (Path, String) => Unit = (_, _) => ()
) extends CaseModel(file, source, scope, imported)
    with Engine:

  private val relations = singletons("Relation").map(s => short(s.label))
  private val roles = singletons("Role").map(s => short(s.label))
  private val actions = singletons("Action").map(s => short(s.label))
  private val states = singletons("State").map(s => short(s.label))

  private lazy val any: A4Solution = anySolution("some Request")

  private lazy val grants: Vector[Grant] =
    val atoms = singletons("Grant").map(s => short(s.label))
    val when = tuples(any, "Grant", "when").groupMap(_(0))(_(1))
    atoms.map { name =>
      Grant(name, describe(when.getOrElse(name, Vector.empty)))
    }

  private def read(solution: A4Solution): (AccessRequest, Vector[String]) =
    def one(field: String) = set(solution, "Request", field).headOption
      .getOrElse(throw ModelError(s"`Request.$field` must hold exactly one value"))
    val request = AccessRequest(one("relation"), set(solution, "Request", "roles"), one("action"), one("state"))
    val order = grants.map(_.id)
    (request, tuples(solution, "Decision", "by").map(_.last).sortBy(order.indexOf(_)))

  private def exclude(request: AccessRequest): String =
    Vector(
      "relation" -> Vector(request.relation),
      "roles" -> request.roles,
      "action" -> Vector(request.action),
      "state" -> Vector(request.state)
    )
      .map((field, values) => holds(s"Request.$field", values))
      .mkString("not (", " and ", ")")

  def find(goal: String, count: Int, idPrefix: String): Vector[AccessCase] =
    enumerate(solve(goal, _), count)(read)(exclude)._1.zipWithIndex.map { case ((request, by), i) =>
      AccessCase(s"$idPrefix-${i + 1}", "query", request, by, Vector.empty)
    }

  override def testData(report: Report): Either[String, TestData] = report match
    case a: AuthzAnalysis =>
      val cases = a.scenarios.map { c =>
        val input = ujson.Obj(
          "relation" -> c.request.relation,
          "roles" -> strings(c.request.roles),
          "action" -> c.request.action,
          "state" -> c.request.state
        )
        val expected = ujson.Obj("allowed" -> c.grants.nonEmpty, "grants" -> strings(c.grants))
        TestCase("request", input, expected, c.issues)
      }
      Right(TestData("authz", TestData.warnings(a.problems), cases))
    case _ => Left("not the report of a policy")

  def analyze(): AuthzAnalysis =
    // Requests with few roles come first, so that each problem is shown by its simplest example.
    val (found, listed) = enumerate(solve("some Request", _), MaxCases)(read)(exclude)
    val all = found.sortBy { (r, _) =>
      (r.roles.size, r.roles.map(position).mkString(","), position(r.relation), position(r.action), position(r.state))
    }
    var complete = listed
    val ids = all.zipWithIndex.map { case ((request, _), i) => request -> s"case-${i + 1}" }.toMap

    val rules = Vector.newBuilder[Rule]
    val broken = mutable.LinkedHashMap[String, Set[String]]()
    val problems = Vector.newBuilder[Problem]
    world.getAllCommands.asScala.zipWithIndex.foreach { (command, index) =>
      val solution = execute(world, command)
      val name = command.label
      if command.check then
        rules += Rule(name, !solution.satisfiable, s"all ${all.size} requests")
        if solution.satisfiable then
          def run(facts: Vector[String]) =
            if facts.isEmpty then solution
            else
              val module = restricted(facts)
              execute(module, module.getAllCommands.get(index))
          val (cases, listed) = enumerate(run, MaxCases)(read)(exclude)
          complete &&= listed
          broken(name) = cases.flatMap((request, _) => ids.get(request)).toSet
      else if !solution.satisfiable then problems += Problem("impossible", s"No request satisfies $name", None)
    }

    val cases = all.map { (request, by) =>
      val id = ids(request)
      AccessCase(id, "case", request, by, broken.collect { case (rule, ids) if ids(id) => s"breaks $rule" }.toVector)
    }

    broken.keys.foreach { rule =>
      val found = cases.filter(_.issues.contains(s"breaks $rule"))
      val message = s"Rule $rule does not hold for ${found.size} of ${cases.size} requests"
      problems += Problem("rule-broken", message, found.headOption.map(_.id))
    }
    if !complete then problems += Problem("incomplete", s"Not every request could be listed; stopped after ${cases.size}", None)
    else
      grants.filterNot(g => cases.exists(_.grants.contains(g.id))).foreach { g =>
        problems += Problem("unused", s"Grant ${g.id} never allows anything", None)
      }
      actions.filterNot(a => cases.exists(c => c.request.action == a && c.grants.nonEmpty)).foreach { a =>
        problems += Problem("impossible", s"Nobody can ever $a", None)
      }

    AuthzAnalysis(relations, roles, actions, states, grants, rules.result(), problems.result(), cases)
