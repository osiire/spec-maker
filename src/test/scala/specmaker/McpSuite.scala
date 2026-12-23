package specmaker

import java.nio.file.Path

class McpSuite extends munit.FunSuite:
  private def report(path: String) = Mcp.analysisReport(Session(Path.of(path), 10)).fold(fail(_), identity)

  test("lists only the cases with something wrong, so the reply stays small") {
    val authz = report("examples/order_authz.als")
    assertEquals(authz("totalCases").num.toInt, 400)
    assertEquals(authz("scenarios").arr.size, 4)
    assert(authz.render().length < 10000, authz.render().length)
    val ids = authz("scenarios").arr.map(_("id").str).toSet
    assert(authz("problems").arr.forall(p => ids(p("scenario").str)), ids)
  }

  test("keeps every scenario of a state machine") {
    assertEquals(report("examples/order.als")("scenarios").arr.size, 2)
  }
