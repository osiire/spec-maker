package specmaker

import java.nio.file.{Files, Path}
import scala.collection.mutable
import scala.util.control.NonFatal

case class Note(state: Option[String], edge: Option[Edge], text: String):
  def json: ujson.Obj = ujson.Obj(
    "state" -> state.fold[ujson.Value](ujson.Null)(ujson.Str(_)),
    "edge" -> edge.fold[ujson.Value](ujson.Null)(_.json),
    "text" -> text
  )

object Session:
  val NoModel = "no model loaded; open one with check_model and its path"

/** What the human and the AI are both looking at. All access is synchronized,
  * which also keeps Alloy, which is not thread safe, on one thread at a time.
  * There may be no model yet; `open` gives it one.
  */
class Session(initialFile: Option[Path], steps: Int, scope: Option[Int] = None):
  private var file = initialFile
  /** The imported files of the loaded model and what they contained. */
  private var imports = Map.empty[Path, String]
  private var loadedSource: Option[String] = None
  private var analyzer: Option[Engine] = None
  private var analysis: Option[Report] = None
  private var error: Option[String] = None

  private val queries = mutable.LinkedHashMap[String, Found]()
  private var queryCount = 0
  private var shown: Option[(String, Int)] = None
  private var highlightStates = Vector.empty[String]
  private var highlightEdges = Vector.empty[Edge]
  private var notes = Vector.empty[Note]
  private var selection: ujson.Value = ujson.Null
  private var listeners = Vector.empty[String => Unit]

  var url: String = ""

  def subscribe(listener: String => Unit): Unit = synchronized {
    listeners :+= listener
    listener(view.render())
  }

  def unsubscribe(listener: String => Unit): Unit = synchronized {
    listeners = listeners.filterNot(_ eq listener)
  }

  private def publish(): Unit =
    val message = view.render()
    listeners.foreach(_(message))

  def open(path: Path): Unit = synchronized {
    if !file.exists(_.toAbsolutePath.normalize == path.toAbsolutePath.normalize) then
      file = Some(path)
      loadedSource = None
      imports = Map.empty
      analyzer = None
      analysis = None
      error = None
      queries.clear()
      highlightStates = Vector.empty
      highlightEdges = Vector.empty
      notes = Vector.empty
      shown = None
      selection = ujson.Null
    refresh()
  }

  private def read(path: Path): Option[String] =
    try Some(Files.readString(path))
    catch case _: java.io.IOException => None

  /** Re-analyzes if the model or one of its imports changed. A model with errors keeps the last good diagram. */
  def refresh(): Unit = synchronized {
    file.foreach(reload)
  }

  private def reload(file: Path): Unit =
    read(file) match
      case None =>
        val message = s"cannot read $file"
        if !error.contains(message) then
          error = Some(message)
          loadedSource = None
          publish()
      case Some(text) if !loadedSource.contains(text) || imports.exists((p, old) => !read(p).contains(old)) =>
        loadedSource = Some(text)
        imports = Map.empty
        try
          val next = Engine.load(file, text, steps, scope, (path, content) => imports += path -> content)
          analysis = Some(next.analyze())
          analyzer = Some(next)
          error = None
          // Scenarios and highlights belong to the previous version of the model.
          queries.clear()
          highlightStates = Vector.empty
          highlightEdges = Vector.empty
          shown = shown.collect { case (id, _) if scenario(id).isDefined => (id, 0) }
          selection = ujson.Null
        catch
          case e: ModelError => error = Some(e.getMessage)
          case e: edu.mit.csail.sdg.alloy4.Err => error = Some(e.toString)
          case e @ (NonFatal(_) | _: StackOverflowError) =>
            e.printStackTrace()
            error = Some(s"analysis failed: $e")
        publish()
      case _ => ()

  private def scenarios: Vector[Found] =
    analysis.toVector.flatMap(_.scenarios) ++ queries.values

  private def scenario(id: String): Option[Found] = scenarios.find(_.id == id)

  def view: ujson.Obj = synchronized {
    ujson.Obj(
      "model" -> file.fold[ujson.Value](ujson.Null)(f => ujson.Str(f.toString)),
      "url" -> url,
      // The text last read, so a model with errors can still be inspected.
      "source" -> loadedSource.fold[ujson.Value](ujson.Null)(ujson.Str(_)),
      "error" -> error.fold[ujson.Value](ujson.Null)(ujson.Str(_)),
      "analysis" -> analysis.fold[ujson.Value](ujson.Null)(_.json),
      "scenarios" -> ujson.Arr.from(scenarios.map(_.json)),
      "shown" -> shown.fold[ujson.Value](ujson.Null)((id, step) => ujson.Obj("id" -> id, "step" -> step)),
      "highlight" -> ujson.Obj(
        "states" -> ujson.Arr.from(highlightStates.map(ujson.Str(_))),
        "edges" -> ujson.Arr.from(highlightEdges.map(_.json))
      ),
      "notes" -> ujson.Arr.from(notes.map(_.json)),
      "selection" -> selection
    )
  }

  /** Right(scenarios) or Left(reason). */
  def find(goal: String, count: Int): Either[String, Vector[Found]] = synchronized {
    refresh()
    (error, analyzer) match
      case (Some(message), _) => Left(message)
      case (None, None) => Left(Session.NoModel)
      case (None, Some(current)) =>
        try
          queryCount += 1
          val found = current.find(goal, count, s"q$queryCount")
          found.foreach(s => queries(s.id) = s)
          found.headOption.foreach(s => shown = Some((s.id, 0)))
          publish()
          Right(found)
        catch
          case e: edu.mit.csail.sdg.alloy4.Err => Left(e.toString)
          case e @ (NonFatal(_) | _: StackOverflowError) => Left(s"the query failed: $e")
  }

  /** Tests derived from the model as it is now. */
  def testData(): Either[String, TestData] = synchronized {
    refresh()
    (error, analyzer, analysis) match
      case (Some(message), _, _) => Left(message)
      case (None, Some(current), Some(report)) =>
        try current.testData(report)
        catch
          case e: edu.mit.csail.sdg.alloy4.Err => Left(e.toString)
          case e @ (NonFatal(_) | _: StackOverflowError) => Left(s"making test data failed: $e")
      case _ => Left(Session.NoModel)
  }

  def show(id: String, step: Int): Either[String, Found] = synchronized {
    scenario(id) match
      case None => Left(s"no scenario $id; available: ${scenarios.map(_.id).mkString(", ")}")
      case Some(s) =>
        shown = Some((id, step.max(0).min(s.length - 1)))
        publish()
        Right(s)
  }

  private def unknown(states: Seq[String], edges: Seq[Edge]): Option[String] =
    val machine = analysis.collect { case a: Analysis => a }
    // Objects of other models can be highlighted and annotated like states.
    val objects = scenarios.collect { case s: ObjectScenario => s.instances.flatMap(_.nodes.map(_.id)) }.flatten
    val flowSteps = analysis.toVector.flatMap { case a: FlowAnalysis => a.steps.map(_.id); case _ => Nil }
    val grants = analysis.toVector.flatMap { case a: AuthzAnalysis => a.grants.map(_.id); case _ => Nil }
    val tableRules = analysis.toVector.flatMap { case a: DecisionAnalysis => a.tableRules.map(_.id); case _ => Nil }
    val known = machine.toVector.flatMap(_.states) ++ flowSteps ++ grants ++ tableRules ++ objects
    val knownEdges = machine.toVector.flatMap(_.edges)
    val bad = states.filterNot(known.contains) ++
      edges.filterNot(knownEdges.contains).map(e => s"${e.from} -${e.input}-> ${e.to}")
    Option.when(bad.nonEmpty)(s"not in the diagram: ${bad.mkString(", ")}")

  def highlight(states: Vector[String], edges: Vector[Edge]): Either[String, Unit] = synchronized {
    unknown(states, edges).toLeft {
      highlightStates = states
      highlightEdges = edges
      shown = None
      publish()
    }
  }

  def annotate(note: Note): Either[String, Unit] = synchronized {
    unknown(note.state.toSeq, note.edge.toSeq).toLeft {
      notes :+= note
      publish()
    }
  }

  def clear(): Unit = synchronized {
    highlightStates = Vector.empty
    highlightEdges = Vector.empty
    notes = Vector.empty
    shown = None
    publish()
  }

  /** Set from the browser. Not published back, to avoid an echo. */
  def select(value: ujson.Value): Unit = synchronized { selection = value }

  /** The browser stepping through a scenario. */
  def browserShow(id: Option[String], step: Int): Unit = synchronized {
    shown = id.filter(scenario(_).isDefined).map((_, step))
  }
