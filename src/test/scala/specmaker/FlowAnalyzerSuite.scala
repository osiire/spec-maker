package specmaker

import java.nio.file.{Files, Path}

class FlowAnalyzerSuite extends munit.FunSuite:
  private val file = Path.of("examples/order_flow.als")
  private val flow = Files.readString(file)
  // Out of stock now waits for stock and continues, so the join gets both branches.
  private val fixed = flow.replace("{ from = Backorder  to = Cancel }", "{ from = Backorder  to = Pick }")

  private def analyze(source: String) = Engine.load(file, source, 10, None, (_, _) => ()).analyze() match
    case a: FlowAnalysis => a
    case other => fail(s"expected a flow, got $other")

  test("reads the steps and arrows") {
    val analysis = analyze(flow)
    assert(analysis.steps.contains(FlowStep("Ready", "Join")), analysis.steps)
    assert(analysis.steps.contains(FlowStep("Start", "Start")), analysis.steps)
    assert(analysis.arrows.contains(Arrow("Split", "Invoice")), analysis.arrows)
  }

  test("finds work left waiting at a join") {
    val analysis = analyze(flow)
    assertEquals(analysis.problems.map(_.kind), Vector("stuck"))
    val run = analysis.scenarios.find(_.id == "stuck").get
    assert(run.frames.flatMap(_.ran).contains("Backorder"), run)
    assert(run.frames.last.tokens.contains(Arrow("Invoice", "Ready")), run)
  }

  test("finds nothing stuck once out of stock waits and retries") {
    assert(fixed != flow)
    assertEquals(analyze(fixed).problems, Vector.empty)
  }

  test("reports a step nothing leads to") {
    val orphan = fixed.replace("Invoice, Ship extends Task", "Invoice, Ship, Survey extends Task")
    assert(analyze(orphan).problems.exists(p => p.kind == "never-runs" && p.message.startsWith("Survey")))
  }
