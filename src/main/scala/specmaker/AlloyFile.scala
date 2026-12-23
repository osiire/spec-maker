package specmaker

import edu.mit.csail.sdg.alloy4.A4Reporter
import edu.mit.csail.sdg.ast.{Command, Sig}
import edu.mit.csail.sdg.parser.{CompModule, CompUtil}
import edu.mit.csail.sdg.translator.{A4Options, A4Solution, TranslateAlloyToKodkod}

import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

/** A model that cannot be analyzed, for a reason Alloy does not report itself. */
class ModelError(message: String) extends RuntimeException(message)

/** One snapshot of a model on disk that can be analyzed.
  * Alloy is not thread safe, so callers must not use instances concurrently.
  */
trait Engine:
  def analyze(): Report

  /** Up to `count` different scenarios satisfying the Alloy formula `goal`. */
  def find(goal: String, count: Int, idPrefix: String): Vector[Found]

  /** Tests for an implementation of the model, from the `report` this engine made. */
  def testData(report: Report): Either[String, TestData] =
    Left("test data is made for state machines, flows, decision tables and authorization policies only")

object Engine:
  /** `sig Grant` an authorization matrix, `sig Visit` a flow diagram, `sig Rule` a decision table, `sig Machine` a state machine; any other model is shown as objects. */
  def load(file: Path, source: String, steps: Int, scope: Option[Int], imported: (Path, String) => Unit): Engine =
    val model = AlloyFile(file, source, imported)
    if model.hasSig("Grant") && model.hasSig("Request") then AuthzAnalyzer(file, source, scope, imported)
    else if model.hasSig("Rule") && model.hasSig("Decision") && model.hasSig("Input") then
      DecisionAnalyzer(file, source, scope, imported)
    else if model.hasSig("Visit") && model.hasSig("Arrow") && model.hasSig("Step") then
      FlowAnalyzer(file, source, steps, scope, imported)
    else if model.hasSig("Machine") then Analyzer(file, source, steps, scope, imported)
    else ObjectAnalyzer(file, source, steps, scope, imported)

/** Parses a model and runs commands on it.
  *
  * `imported` is told the content of every other file the model reads, even if parsing fails.
  */
class AlloyFile(file: Path, val source: String, imported: (Path, String) => Unit = (_, _) => ()):
  protected val QueryName = "sm__query"

  private val mainPath = file.toAbsolutePath.toString
  /** File contents as first read, so that later queries see the same snapshot. */
  private val files = java.util.HashMap[String, String]()
  files.put(mainPath, source)

  protected val world: CompModule =
    try CompUtil.parseEverything_fromFile(A4Reporter.NOP, files, mainPath)
    finally
      files.asScala.foreach { (name, content) =>
        val path = Path.of(name)
        if name != mainPath && Files.isRegularFile(path) then imported(path, content)
      }

  def hasSig(name: String): Boolean = world.getAllReachableSigs.asScala.exists(_.label == s"this/$name")

  protected def execute(module: CompModule, command: Command): A4Solution =
    TranslateAlloyToKodkod.execute_command(A4Reporter.NOP, module.getAllReachableSigs, command, A4Options())

  /** The model with `extra` appended to it. */
  private def extended(extra: String): CompModule =
    val loaded = java.util.HashMap[String, String](files)
    loaded.put(mainPath, s"$source\n$extra\n")
    CompUtil.parseEverything_fromFile(A4Reporter.NOP, loaded, mainPath)

  private def fact(formulas: Vector[String]): String =
    if formulas.isEmpty then "" else formulas.mkString("fact {\n", "\n", "\n}")

  /** The model with `facts` added to it, for running its own commands under them. */
  protected def restricted(facts: Vector[String]): CompModule =
    if facts.isEmpty then world else extended(fact(facts))

  /** Runs `formula` as a command of its own; `bound` is its `for ...` clause, if any. */
  protected def query(formula: String, bound: String, facts: Vector[String] = Vector.empty): A4Solution =
    // The formula gets its own lines so that a comment in it cannot swallow the braces.
    val module = extended(s"${fact(facts)}\n$QueryName: run {\n$formula\n} $bound")
    val command = module.getAllCommands.asScala
      .find(_.label == QueryName)
      .getOrElse(throw ModelError("could not build the query"))
    execute(module, command)
