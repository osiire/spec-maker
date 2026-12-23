package specmaker

import java.nio.file.{Files, Path}

class DecisionAnalyzerSuite extends munit.FunSuite:
  private val file = Path.of("examples/shipping_decision.als")
  private val model = Files.readString(file)

  private def load(source: String) = Engine.load(file, source, 10, None, (_, _) => ())

  private def analyze(source: String) = load(source).analyze() match
    case a: DecisionAnalysis => a
    case other => fail(s"expected a decision table, got $other")

  private def changed(from: String, to: String): String =
    assert(model.contains(from), from)
    model.replace(from, to)

  test("decides every input") {
    val analysis = analyze(model)
    assertEquals(analysis.properties, Vector("member", "total", "destination"))
    assertEquals(analysis.outcomes, Vector("Fee", "Delivery"))
    assertEquals(analysis.scenarios.size, 8)
    val large = analysis.scenarios.find(_.title == "Regular, Large, Domestic").get
    assertEquals(large.outcomes, Vector("Fee" -> "Free", "Delivery" -> "Normal"))
    assertEquals(large.rules, Vector("LargeAtHome", "RegularDelivery"))
  }

  test("finds the inputs that break a rule") {
    val analysis = analyze(model)
    assertEquals(analysis.rules.map(r => r.name -> r.holds),
      Vector("premiumAtHomeGoesExpress" -> true, "largeOrdersShipFree" -> false))
    assertEquals(analysis.scenarios.filter(_.issues.nonEmpty).map(_.title),
      Vector("Regular, Large, Overseas", "Premium, Large, Overseas"))
    assertEquals(analysis.problems.map(_.kind), Vector("rule-broken"))
  }

  test("reports gaps, conflicts and rules that never apply") {
    val gap = analyze(changed("when = Regular                       then = Normal", "when = Regular + Small  then = Normal"))
    assert(gap.problems.exists(p => p.kind == "gap" && p.message.startsWith("No Delivery")), gap.problems)
    val conflict = analyze(changed("then = Surcharge + Normal", "then = Surcharge + Express"))
    assert(conflict.problems.exists(p => p.kind == "overlap" && p.message.contains("Delivery")), conflict.problems)
    val unused = analyze(changed("abstract sig Value {}", "abstract sig Value {}\nfact { Input.destination = Domestic }"))
    assert(unused.problems.exists(p => p.kind == "unused" && p.message.contains("Abroad")), unused.problems)
  }

  test("finds inputs for a goal") {
    assertEquals(load(model).find("Free in Decision.by.then", 10, "q1").size, 3)
  }

  test("gives one test for each input") {
    val engine = load(model)
    val data = engine.testData(engine.analyze()).fold(fail(_), identity)
    assertEquals(data.cases.size, 8)
    assertEquals(data.cases.head.expected("Fee").str, "Standard")
    assertEquals(data.cases.count(_.undecided), 2)
  }

  // An unrelated relation gives far more instances than there are inputs.
  test("lists every input when many instances show the same one") {
    val noisy = analyze(model + "\nabstract sig Extra {}\none sig E1, E2, E3, E4, E5, E6 extends Extra {}\none sig Noise { extra: Extra -> Extra }\n")
    assertEquals(noisy.scenarios, analyze(model).scenarios)
    assertEquals(noisy.problems, analyze(model).problems)
    assertEquals(load(model + "\nabstract sig Extra {}\none sig E1, E2, E3, E4, E5, E6 extends Extra {}\none sig Noise { extra: Extra -> Extra }\n").find("some Input", 10, "q1").size, 8)
  }
