package specmaker

import java.nio.file.{Files, Path}

class TestDataSuite extends munit.FunSuite:
  private def generate(path: String, change: String => String = identity): TestData =
    val file = Path.of(path)
    val engine = Engine.load(file, change(Files.readString(file)), 10, None, (_, _) => ())
    engine.testData(engine.analyze()).fold(fail(_), identity)

  private def inputs(c: TestCase) = c.input("inputs").arr.map(_.str).toVector

  private lazy val order = generate("src/test/fixtures/order.als")

  test("covers every transition with runs that can happen") {
    val runs = order.cases.filter(_.kind == "sequence")
    val steps = runs.flatMap { c =>
      val states = c.input("initialState").str +: c.expected("states").arr.map(_.str).toVector
      inputs(c).zipWithIndex.map((input, i) => (states(i), input, states(i + 1)))
    }
    assertEquals(steps.toSet.size, 5)
    val paid = runs.find(c => inputs(c) == Vector("Pay", "Cancel")).get
    assertEquals(paid.expected("data").arr.map(_("money").str).toVector, Vector("Held", "Held"))
  }

  test("leaves a transition that breaks a rule undecided, and no other") {
    val runs = order.cases.filter(_.kind == "sequence")
    assertEquals(runs.filter(_.undecided).map(inputs), Vector(Vector("Pay", "Cancel")))
  }

  test("lists the inputs each state does not accept") {
    val rejected = order.cases.filter(_.kind == "rejected")
    assert(rejected.exists(c => c.expected("state").str == "Created" && inputs(c) == Vector("Ship")), rejected)
    // 5 states, 4 inputs, 5 transitions.
    assertEquals(rejected.size, 5 * 4 - 5)
  }

  test("gives one test for each request of a policy") {
    val data = generate("examples/order_authz.als")
    assertEquals(data.cases.size, 400)
    assertEquals(data.cases.count(_.undecided), 4)
  }

  test("gives the path of each input of a routing") {
    val data = generate("examples/order_routing.als")
    assertEquals(data.cases.size, 8)
    val reviewed = data.cases.find(c => c.input("amount").str == "High" && c.input("member").str == "Regular").get
    assertEquals(reviewed.expected("path").arr.map(_.str).toVector, Vector("Receive", "Review", "StandardShipping"))
    assertEquals(data.cases.count(_.undecided), 1)
  }

  test("has no tests for a model of objects") {
    val file = Path.of("src/test/fixtures/order_authz.als")
    val engine = Engine.load(file, Files.readString(file), 10, None, (_, _) => ())
    assert(engine.testData(engine.analyze()).isLeft)
  }
