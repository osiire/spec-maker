package specmaker

import java.nio.file.{Files, Path}

class ObjectAnalyzerSuite extends munit.FunSuite:
  private val file = Path.of("src/test/fixtures/order_authz.als")
  private val policy = Files.readString(file)
  private val order = Files.readString(Path.of("src/test/fixtures/order.als"))
  private val selfRefund = policy.replace("Finance in u.roles and u != o.owner and", "Finance in u.roles and")

  private def analyzer(source: String, scope: Option[Int] = None) = ObjectAnalyzer(file, source, 10, scope)

  private def linksOf(instance: Instance, from: String, label: String) =
    instance.links.filter(l => l.from == from && l.label == label).map(_.to)

  test("reports which rules hold, and how far they were checked") {
    assertEquals(
      analyzer(policy).analyze().rules,
      Vector(
        Rule("strangersCanDoNothing", true, "up to 4 of each"),
        Rule("nobodyRefundsTheirOwnOrder", true, "up to 4 of each")
      )
    )
  }

  test("shows the objects that break a rule") {
    val analysis = analyzer(selfRefund).analyze()
    val instance = analysis.scenarios.find(_.kind == "counterexample").get.instances.head
    val broken = instance.nodes.find(_.marks.contains("= o")).get.id
    val owner = linksOf(instance, broken, "owner").head
    assert(instance.links.contains(Link(owner, "Finance", "roles")), instance)
    assert(!instance.nodes.exists(_.id == "Pay"), "unused fixed values are left out")
  }

  test("shows a counterexample that takes several steps") {
    val scenario = analyzer(order).analyze().scenarios.find(_.kind == "counterexample").get
    val states = scenario.instances.map(linksOf(_, "Machine", "state").head)
    assertEquals(states.take(3), Vector("Created", "Paid", "Cancelled"))
    assert(scenario.loopsTo.isDefined)
  }

  test("finds distinct instances for a goal") {
    val found = analyzer(policy).find("some u: User | Support in u.roles", 2, "q")
    assertEquals(found.map(_.instances).distinct.size, 2)
  }

  test("accepts a comment in a goal") {
    assertEquals(analyzer(order).find("eventually Machine.state = Paid -- after paying", 1, "q").size, 1)
  }

  test("uses the given scope for its own queries") {
    val source = "sig Item {}\nfact { #Item = 4 }\n"
    assertEquals(analyzer(source).find("some Item", 1, "q").size, 0)
    assertEquals(analyzer(source, Some(5)).find("some Item", 1, "q").size, 1)
  }

  test("shows a model that has no commands") {
    assertEquals(analyzer("sig A { next: lone A }").analyze().scenarios.map(_.id), Vector("run-Default"))
  }

  test("keeps the middle columns of a relation in its label") {
    val source = "one sig Shop { qty: Item -> one Box }\nabstract sig Item {} one sig Apple extends Item {}\n" +
      "abstract sig Box {} one sig Left extends Box {}\n"
    assertEquals(analyzer(source).find("some Shop", 1, "q").head.instances.head.links,
      Vector(Link("Shop", "Left", "qty[Apple]")))
  }

  test("does not keep an unused fixed value just because it is in a subset") {
    val source = "abstract sig S {} one sig A, B extends S {} sig Final in S {} fact { Final = B }\n" +
      "one sig M { at: one S } fact { M.at = A }\n"
    assertEquals(analyzer(source).find("some M", 1, "q").head.instances.head.nodes.map(_.id).toSet, Set("M", "A"))
  }
