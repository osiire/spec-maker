package specmaker

/** One test derived from a model. `reasons` say why its expected result is in doubt:
  * a test with reasons should be confirmed by a person before it is written.
  */
case class TestCase(kind: String, input: ujson.Obj, expected: ujson.Obj, reasons: Vector[String]):
  def undecided: Boolean = reasons.nonEmpty
  def status: String = if undecided then "undecided" else "confirmed"

  def json(id: String): ujson.Obj =
    val fields = ujson.Obj("id" -> id, "kind" -> kind, "status" -> status, "input" -> input, "expected" -> expected)
    if undecided then fields("reasons") = strings(reasons)
    fields

/** `warnings` say what the tests as a whole do not cover or assume. */
case class TestData(modelType: String, warnings: Vector[String], cases: Vector[TestCase])

object TestData:
  /** What holds for every kind of model: a broken rule or a search cut short affects the tests. */
  def warnings(problems: Vector[Problem]): Vector[String] =
    problems.map(p => s"The model has a problem: ${p.message}")
