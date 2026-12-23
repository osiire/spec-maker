package specmaker

import java.nio.file.{Files, Path}

class FlowAnalyzerSuite extends munit.FunSuite:
  private val file = Path.of("examples/order_flow.als")
  private val model = Files.readString(file)

  private def load(source: String) = Engine.load(file, source, 10, None, (_, _) => ())

  private def analyze(source: String) = load(source).analyze() match
    case a: FlowAnalysis => a
    case other => fail(s"expected a flow, got $other")

  private def changed(from: String, to: String): String =
    assert(model.contains(from), from)
    model.replace(from, to)

  private val branching = Files.readString(Path.of("src/test/fixtures/branching.als"))

  private def changedBranching(from: String, to: String): String =
    assert(branching.contains(from), from)
    branching.replace(from, to)

  private lazy val analysis = analyze(model)

  private def paths(documents: String, amount: String) =
    analysis.scenarios.filter(_.title == s"$documents, $amount").map(_.visits.map(_.step))

  test("lists each path of each input, in order") {
    assertEquals(paths("Complete", "Normal"), Vector(Vector("Receive", "CheckDocuments", "Ship")))
    assertEquals(
      paths("Incomplete", "Normal"),
      Vector(Vector("Receive", "CheckDocuments", "Fix", "CheckDocuments", "Ship"))
    )
    // Approved at once, after one rejection, after two, or still rejected.
    assertEquals(paths("Complete", "High").size, 4)
    assertEquals(analysis.scenarios.size, 10)
    assertEquals(analysis.scenarios.count(_.looping), 2)
  }

  test("finds paths that need more fixes than the rule allows") {
    assertEquals(analysis.rules.map(r => r.name -> r.holds),
      Vector("highAmountIsReviewed" -> true, "atMostTwoFixes" -> false))
    assertEquals(analysis.problems.map(_.kind), Vector("rule-broken"))
  }

  test("reports a loop that nothing can end") {
    val endless = analyze(changed("Fix -> Complete +", "Fix -> Incomplete +"))
    assert(endless.problems.exists(p => p.kind == "endless" && p.message.contains("Fix")), endless.problems)
  }

  test("tells a test what the steps decide") {
    val engine = load(model)
    val data = engine.testData(engine.analyze()).fold(fail(_), identity)
    val rejectedOnce = data.cases.find { c =>
      c.input("documents").str == "Complete" && c.expected("path").arr.count(_.str == "Review") == 2 &&
      c.expected("path").arr.last.str == "Ship"
    }.get
    assertEquals(rejectedOnce.input("results").arr.map(_("value").str).toVector, Vector("Rejected", "Approved"))
  }

  test("lists every input of a flow that only branches") {
    val branched = analyze(branching)
    assertEquals(branched.properties, Vector("amount", "destination", "member"))
    assertEquals(branched.scenarios.size, 8)
    val reviewed = branched.scenarios.find(_.title == "High, Domestic, Regular").get
    assertEquals(reviewed.arrows.map(_.to).toSet, Set("Review", "StandardShipping"))
    assert(branched.arrows.contains(Arrow("Receive", "Review", "High & Regular")), branched.arrows)
  }

  test("finds the input that skips review") {
    val branched = analyze(branching)
    assertEquals(branched.rules.map(r => r.name -> r.holds),
      Vector("highOverseasIsReviewed" -> false, "premiumGoesExpress" -> true))
    assertEquals(branched.scenarios.filter(_.issues.nonEmpty).map(_.title), Vector("High, Overseas, Premium"))
    assertEquals(branched.problems.map(_.kind), Vector("rule-broken"))
  }

  test("reports inputs no arrow takes, and arrows no input takes") {
    val branched = analyze(changedBranching("when = Regular + Normal", "when = Premium + Regular + Normal + High"))
    assert(branched.problems.exists(_.kind == "overlap"), branched.problems)
    val gap = analyze(changedBranching("when = Regular + Normal", "when = Regular + Normal + Domestic"))
    assert(gap.problems.exists(p => p.kind == "gap" && p.message.startsWith("No arrow out of Receive")), gap.problems)
    val unused = analyze(changedBranching("Value {}\nabstract sig Amount", "Value {}\nfact { Input.member = Regular }\nabstract sig Amount"))
    assert(unused.problems.exists(p => p.kind == "unused" && p.message.contains("ExpressShipping")), unused.problems)
  }

  test("finds inputs for a goal") {
    val found = load(branching).find("Review in Visit.at", 10, "q1")
    assertEquals(found.size, 2)
  }

  test("lists every path when many instances show the same one") {
    val noisy = analyze(model + "\nabstract sig Extra {}\none sig E1, E2, E3, E4, E5, E6 extends Extra {}\none sig Noise { extra: Extra -> Extra }\n")
    assertEquals(noisy.scenarios, analysis.scenarios)
    assertEquals(noisy.problems, analysis.problems)
  }
