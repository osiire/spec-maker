package specmaker

import java.nio.file.{Files, Path}

class RoutingAnalyzerSuite extends munit.FunSuite:
  private val file = Path.of("examples/order_routing.als")
  private val routing = Files.readString(file)

  private def load(source: String) = Engine.load(file, source, 10, None, (_, _) => ())

  private def analyze(source: String) = load(source).analyze() match
    case a: RoutingAnalysis => a
    case other => fail(s"expected routing, got $other")

  private def changed(from: String, to: String): String =
    assert(routing.contains(from), from)
    routing.replace(from, to)

  test("lists every input with the path that handles it") {
    val analysis = analyze(routing)
    assertEquals(analysis.properties, Vector("amount", "destination", "member"))
    assertEquals(analysis.scenarios.size, 8)
    val reviewed = analysis.scenarios.find(_.title == "High, Domestic, Regular").get
    assertEquals(reviewed.arrows.map(_.to).toSet, Set("Review", "StandardShipping"))
    assert(analysis.arrows.contains(Arrow("Receive", "Review", "High & Regular")), analysis.arrows)
  }

  test("finds the input that skips review") {
    val analysis = analyze(routing)
    assertEquals(analysis.rules.map(r => r.name -> r.holds),
      Vector("highOverseasIsReviewed" -> false, "premiumGoesExpress" -> true))
    assertEquals(analysis.scenarios.filter(_.issues.nonEmpty).map(_.title), Vector("High, Overseas, Premium"))
    assertEquals(analysis.problems.map(_.kind), Vector("rule-broken"))
  }

  test("reports inputs no arrow takes, and arrows no input takes") {
    val analysis = analyze(changed("when = Regular + Normal", "when = Premium + Regular + Normal + High"))
    assert(analysis.problems.exists(_.kind == "overlap"), analysis.problems)
    val gap = analyze(changed("when = Regular + Normal", "when = Regular + Normal + Domestic"))
    assert(gap.problems.exists(p => p.kind == "gap" && p.message.startsWith("No arrow out of Receive")), gap.problems)
    val unused = analyze(changed("Value {}\nabstract sig Amount", "Value {}\nfact { Input.member = Regular }\nabstract sig Amount"))
    assert(unused.problems.exists(p => p.kind == "unused" && p.message.contains("ExpressShipping")), unused.problems)
  }

  test("finds inputs for a goal") {
    val found = load(routing).find("Review in Route.used.to", 10, "q1")
    assertEquals(found.size, 2)
  }
