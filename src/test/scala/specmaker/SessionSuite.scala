package specmaker

import java.nio.file.{Files, Path}

class SessionSuite extends munit.FunSuite:
  private val order = Files.readString(Path.of("src/test/fixtures/order.als"))

  private val workspace = FunFixture[Path](
    setup = _ => Files.createTempDirectory("spec-maker"),
    teardown = dir =>
      Files.list(dir).forEach(Files.delete(_))
      Files.delete(dir)
  )

  private def write(dir: Path, name: String, text: String): Path = Files.writeString(dir.resolve(name), text)

  workspace.test("opening a broken model drops the previous model's results") { dir =>
    val session = Session(Some(write(dir, "order.als", order)), 10)
    session.refresh()
    assert(session.find("eventually Machine.state = Paid", 1).isRight)
    session.open(write(dir, "broken.als", "pred broken {"))
    assert(session.view("error").strOpt.isDefined)
    assert(session.view("analysis").isNull)
    assertEquals(session.view("scenarios").arr.size, 0)
    assert(session.view("shown").isNull)
  }

  workspace.test("notices an edit to an imported file") { dir =>
    val rules = "module rules\nassert fine { some univ }\n"
    write(dir, "rules.als", rules)
    val main = write(dir, "order.als", order.replace("abstract sig State {}", "open rules\nabstract sig State {}"))
    val session = Session(Some(main), 10)
    session.refresh()
    assert(session.view("error").isNull, session.view("error"))
    write(dir, "rules.als", "module rules\npred broken {")
    session.refresh()
    assert(session.view("error").strOpt.isDefined)
    write(dir, "rules.als", rules)
    session.refresh()
    assert(session.view("error").isNull, session.view("error"))
  }
