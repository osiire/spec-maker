package specmaker

import java.nio.file.{Files, Path}

class AnalyzerSuite extends munit.FunSuite:
  private val file = Path.of("src/test/fixtures/order.als")
  private val order = Files.readString(file)

  private def analyzer(source: String) = Analyzer(file, source, 10)

  test("finds every transition of the order lifecycle") {
    val found = analyzer(order).analyze().edges.toSet
    assertEquals(
      found,
      Set(
        Edge("Created", "Pay", "Paid"),
        Edge("Paid", "Ship", "Shipped"),
        Edge("Shipped", "Deliver", "Delivered"),
        Edge("Created", "Cancel", "Cancelled"),
        Edge("Paid", "Cancel", "Cancelled")
      )
    )
  }

  test("reports the broken rule with the shortest inputs that break it") {
    val analysis = analyzer(order).analyze()
    assertEquals(analysis.problems.map(_.kind), Vector("rule-broken"))
    val counterexample = analysis.scenarios.find(_.kind == "counterexample").get
    assertEquals(counterexample.inputs, Vector("Pay", "Cancel"))
    assertEquals(counterexample.steps.last.vars("money"), "Held")
  }

  test("finds distinct scenarios for a goal") {
    val found = analyzer(order).find("eventually Machine.state = Cancelled", 2, "q1")
    assertEquals(found.map(_.steps).distinct.size, 2)
    assert(found.forall(_.steps.exists(_.state == "Cancelled")))
  }

  test("reports dead ends, unreachable states and unused inputs") {
    val broken = order.replace("always (pay or ship or deliver or cancel or idle)", "always (pay or ship or cancel or idle)")
    val problems = analyzer(broken).analyze().problems
    assert(problems.exists(p => p.kind == "dead-end" && p.message.contains("Shipped")), problems)
    assert(problems.exists(p => p.kind == "unreachable" && p.message.contains("Delivered")), problems)
    assert(problems.exists(p => p.kind == "unused-input" && p.message.contains("Deliver")), problems)
  }

  test("explains a model that breaks the conventions") {
    val error = intercept[ModelError](analyzer("sig A {}"))
    assert(error.getMessage.contains("Machine"))
  }

  private val IdleRule = "pred idle    { no Machine.input and Machine.state' = Machine.state and Machine.money' = Machine.money }"

  test("finds a starting state that has no transitions") {
    val source = order
      .replace("Delivered, Cancelled extends", "Delivered, Cancelled, Archived extends")
      .replace("Final = Delivered + Cancelled", "Final = Delivered + Cancelled + Archived")
      .replace("Machine.state = Created and Machine.money", "Machine.state in Created + Archived and Machine.money")
    val analysis = analyzer(source).analyze()
    assertEquals(analysis.initial.toSet, Set("Created", "Archived"))
    assert(!analysis.problems.exists(_.kind == "unreachable"), analysis.problems)
  }

  test("reports the bound each rule was checked at") {
    val source = order.replace("check cancelledOrderHoldsNoMoney for 10 steps", "check cancelledOrderHoldsNoMoney for 2 steps")
    val analysis = Analyzer(file, source, 10).analyze()
    assertEquals(analysis.rules, Vector(Rule("cancelledOrderHoldsNoMoney", true, "2 steps")))
  }

  test("says which bound a state was not reached within") {
    val problems = Analyzer(file, order, 3).analyze().problems
    assert(problems.exists(p => p.kind == "unreachable" && p.message.contains("within 3 steps")), problems)
  }

  test("uses the given scope for its own queries") {
    val source = order + "\nsig Item {}\nfact { #Item = 4 }\n"
    assert(analyzer(source).analyze().problems.exists(_.kind == "no-behaviour"))
    assertEquals(Analyzer(file, source, 10, Some(5)).analyze().edges.size, 5)
  }

  test("reports a change that no input causes") {
    val timeout = "pred idle    { no Machine.input and Machine.money' = Machine.money and " +
      "(Machine.state' = Machine.state or (Machine.state = Paid and Machine.state' = Cancelled)) }"
    val analysis = analyzer(order.replace(IdleRule, timeout)).analyze()
    val problem = analysis.problems.find(_.kind == "silent-change").get
    val shown = analysis.scenarios.find(s => problem.scenario.contains(s.id)).get
    assertEquals(shown.steps.last.state, "Cancelled")
  }

  test("marks a repeating trace even when the loop contains an idle step") {
    val found = analyzer(toggle).find("(always eventually Machine.input = Flip) and (always eventually no Machine.input)", 1, "q")
    assert(found.head.loopsTo.isDefined, found)
  }

  test("keeps every column of a data field") {
    val source = toggle
      .replace("var input: lone Event", "var input: lone Event, var qty: Item -> one Box") +
      "abstract sig Item {} one sig Apple, Pear extends Item {}\nabstract sig Box {} one sig Left, Right extends Box {}\n" +
      "fact { always (Machine.qty = Apple -> Left + Pear -> Right) }\n"
    val vars = analyzer(source).find("some Machine", 1, "q").head.steps.head.vars("qty")
    assertEquals(vars.split(", ").toSet, Set("Apple->Left", "Pear->Right"))
  }

  test("accepts a comment in a goal") {
    assertEquals(analyzer(order).find("eventually Machine.state = Paid -- after paying", 1, "q").size, 1)
  }

  private def toggle = """
    abstract sig State {} one sig On, Off extends State {}
    abstract sig Event {} one sig Flip extends Event {}
    one sig Machine { var state: one State, var input: lone Event }
    fact { Machine.state = On }
    fact { always ((Machine.input = Flip and Machine.state' = State - Machine.state)
                   or (no Machine.input and Machine.state' = Machine.state)) }
  """
