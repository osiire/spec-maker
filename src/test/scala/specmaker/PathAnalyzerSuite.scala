package specmaker

import java.nio.file.{Files, Path}

class PathAnalyzerSuite extends munit.FunSuite:
  private val file = Path.of("examples/order_review.als")
  private val model = Files.readString(file)

  private def load(source: String) = Engine.load(file, source, 10, None, (_, _) => ())

  private def analyze(source: String) = load(source).analyze() match
    case a: RoutingAnalysis => a
    case other => fail(s"expected routing, got $other")

  private def changed(from: String, to: String): String =
    assert(model.contains(from), from)
    model.replace(from, to)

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
