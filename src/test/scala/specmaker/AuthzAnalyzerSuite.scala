package specmaker

import java.nio.file.{Files, Path}

class AuthzAnalyzerSuite extends munit.FunSuite:
  private val file = Path.of("examples/order_authz.als")
  private val policy = Files.readString(file)

  private def load(source: String) = Engine.load(file, source, 10, None, (_, _) => ())

  private def analyze(source: String) = load(source).analyze() match
    case a: AuthzAnalysis => a
    case other => fail(s"expected a policy, got $other")

  private def changed(from: String, to: String): String =
    assert(policy.contains(from), from)
    policy.replace(from, to)

  private lazy val analysis = analyze(policy)

  private def decision(relation: String, roles: Vector[String], action: String, state: String) =
    analysis.scenarios.find(_.request == AccessRequest(relation, roles, action, state)).get.grants

  test("decides every request") {
    assertEquals(analysis.scenarios.size, 2 * 8 * 5 * 5)
    assertEquals(decision("Owner", Vector.empty, "Pay", "Created"), Vector("OwnerPays"))
    assertEquals(decision("Owner", Vector.empty, "Pay", "Paid"), Vector.empty)
    assertEquals(decision("Other", Vector("Support", "Finance"), "Cancel", "Paid"), Vector("SupportCancels"))
    assert(analysis.grants.contains(Grant("OwnerCancels", "Owner & Cancel & Created / Paid")), analysis.grants)
  }

  test("finds that two roles together can cancel and refund") {
    assertEquals(analysis.rules.map(_.holds), Vector(true, true, false))
    assertEquals(analysis.problems.map(_.kind), Vector("rule-broken"))
    val first = analysis.scenarios.find(_.id == analysis.problems.head.scenario.get).get
    assertEquals(first.request.roles, Vector("Support", "Finance"))
  }

  test("reports a self-refund once the grant allows it") {
    val rules = analyze(changed("Finance + Other + Refund", "Finance + Refund")).rules
    assert(rules.contains(Rule("nobodyRefundsTheirOwnOrder", false, "all 400 requests")), rules)
  }

  test("reports grants that allow nothing and actions nobody can do") {
    val problems = analyze(changed("Warehouse + Ship + Paid", "Owner + Other + Warehouse + Ship + Paid + Created")
      .replace("fact deciding", "fact { Request.action = Ship implies Request.state = Delivered }\nfact deciding")).problems
    assert(problems.exists(_.message == "Grant WarehouseShips never allows anything"), problems)
    assert(problems.exists(_.message == "Nobody can ever Ship"), problems)
  }

  test("finds requests for a goal") {
    val found = load(policy).find("some Decision.by and Request.action = Refund", 3, "q1")
    assertEquals(found.size, 3)
  }

  test("lists every request when many instances show the same one") {
    val noisy = analyze(policy + "\nabstract sig Extra {}\none sig E1, E2, E3, E4, E5, E6 extends Extra {}\none sig Noise { extra: Extra -> Extra }\n")
    assertEquals(noisy.scenarios, analysis.scenarios)
    assertEquals(noisy.problems, analysis.problems)
  }
