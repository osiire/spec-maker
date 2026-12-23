package specmaker

import io.modelcontextprotocol.json.McpJsonDefaults
import io.modelcontextprotocol.server.{McpServer, McpSyncServer}
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider
import io.modelcontextprotocol.spec.McpSchema

import java.io.{InputStream, OutputStream}
import java.nio.file.Path
import scala.jdk.CollectionConverters.*

/** The tools through which the AI checks the model and drives the view. */
object Mcp:
  private val Instructions =
    """spec-maker shows an Alloy 6 state machine to the user in a browser and verifies it.
      |Edit the .als file with your normal file tools; it is re-analyzed when it changes.
      |If no model is loaded, open one by calling check_model with its path.
      |Any model can be opened: its check and run commands are executed and their instances shown.
      |A model with `sig Machine` is shown as a state diagram instead. A model with `sig Step` (`writes`),
      |`sig Arrow` (fields `from`, `to`, `when`), `one sig Input` (a field per property) and an ordered
      |`sig Visit` (`at`, `has`, `took`) is shown as a flow: the paths each input takes; see
      |examples/order_flow.als.
      |A model with `one sig Request` (`relation`, `roles`, `action`, `state`), `sig Grant` (`when`) and
      |`one sig Decision` (`by`) is shown as an authorization matrix; see examples/order_authz.als.
      |A model with `one sig Input`, `sig Rule` (`when`, `then`) and `one sig Decision` (`by`) is shown as
      |a decision table; see examples/shipping_decision.als.
      |For models other than state machines, highlight and annotate take step, grant, rule or object ids
      |in place of state names.
      |State machine conventions: `abstract sig State` and `abstract sig Event` extended only by `one sig`s;
      |`one sig Machine` with `var state: one State` and `var input: lone Event`;
      |optional `sig Final in State` for states that may be terminal.
      |After editing call check_model. To discuss a behaviour, show it with find_scenarios,
      |show_scenario, highlight or annotate, and tell the user what to look at.
      |Call get_view to learn what the user has selected. All searches are bounded in trace length.""".stripMargin

  private def string(description: String) = ujson.Obj("type" -> "string", "description" -> description)
  private def integer(description: String) = ujson.Obj("type" -> "integer", "description" -> description)
  private def strings(description: String) =
    ujson.Obj("type" -> "array", "items" -> ujson.Obj("type" -> "string"), "description" -> description)

  private val transition = ujson.Obj(
    "type" -> "object",
    "properties" -> ujson.Obj("from" -> string("state"), "input" -> string("event"), "to" -> string("state")),
    "required" -> ujson.Arr("from", "input", "to")
  )

  /** ujson to the plain Java collections the SDK takes as a schema. */
  private def plain(value: ujson.Value): Object = value match
    case ujson.Obj(fields) => fields.map((k, v) => k -> plain(v)).asJava
    case ujson.Arr(items) => items.map(plain).asJava
    case ujson.Str(s) => s
    case ujson.Num(n) => Double.box(n)
    case ujson.Bool(b) => Boolean.box(b)
    case ujson.Null => null

  private def edge(value: ujson.Value): Edge = Edge(value("from").str, value("input").str, value("to").str)

  private val MaxListed = 20

  /** Flows, decision tables and policies have a case for every input, far too many for one reply.
    * The reply keeps those a problem points to, then others with something wrong.
    */
  private def shorten(report: ujson.Obj): Unit =
    if Set("flow", "decision", "authz")(report("type").str) then
      val all = report("scenarios").arr.toVector
      val pointedTo = report("problems").arr.flatMap(_("scenario").strOpt).toSet
      val (first, rest) = all.partition(c => pointedTo(c("id").str))
      val wrong = rest.filter(c => c("kind").str == "case" && c("issues").arr.nonEmpty)
      report("scenarios") = ujson.Arr.from(first ++ wrong.take(MaxListed - first.size))
      report("totalCases") = all.count(_("kind").str == "case")
      report("casesWithIssues") = all.count(c => c("kind").str == "case" && c("issues").arr.nonEmpty)

  private[specmaker] def analysisReport(session: Session): Either[String, ujson.Value] =
    session.refresh()
    val view = session.view
    view("error").strOpt match
      case Some(error) => Left(error)
      case None if view("analysis").isNull => Left(Session.NoModel)
      case None =>
        val report = view("analysis").obj
        report("scenarios") = view("scenarios")
        report("url") = view("url")
        val result = ujson.Obj(report)
        shorten(result)
        Right(result)

  private case class Tool(
      name: String,
      description: String,
      properties: ujson.Obj,
      required: Seq[String],
      run: ujson.Obj => Either[String, ujson.Value]
  )

  private def tools(session: Session): Seq[Tool] = Seq(
    Tool(
      "check_model",
      "Analyze the model: broken rules (check commands) and example scenarios, plus transitions, dead ends and unreachable states for a state machine. For a flow, decision table or authorization policy, only up to 20 cases with something wrong are listed; test_data gives all of them. Pass path to switch to another model file.",
      ujson.Obj("path" -> string("optional .als file to open")),
      Nil,
      args =>
        args.value.get("path").foreach(p => session.open(Path.of(p.str)))
        analysisReport(session)
    ),
    Tool(
      "test_data",
      "Tests derived from the model, for writing tests of an implementation. Cases marked `undecided` have a doubtful expected result: ask the user before writing them. For all cases at once, run `spec-maker testdata <model>`.",
      ujson.Obj(
        "status" -> string("only `confirmed` or only `undecided` cases; both if left out"),
        "offset" -> integer("how many cases to skip, default 0"),
        "limit" -> integer("how many cases to return, 1 to 200, default 50")
      ),
      Nil,
      args =>
        val status = args.value.get("status").map(_.str)
        val offset = args.value.get("offset").fold(0)(_.num.toInt).max(0)
        val limit = args.value.get("limit").fold(50)(_.num.toInt).max(1).min(200)
        session.testData().map { data =>
          val numbered = data.cases.zipWithIndex.map((c, i) => (s"test-${i + 1}", c))
          val matching = numbered.filter((_, c) => status.forall(_ == c.status))
          ujson.Obj(
            "type" -> data.modelType,
            "total" -> data.cases.size,
            "undecided" -> data.cases.count(_.undecided),
            "matching" -> matching.size,
            "warnings" -> ujson.Arr.from(data.warnings.map(ujson.Str(_))),
            "cases" -> ujson.Arr.from(matching.slice(offset, offset + limit).map((id, c) => c.json(id)))
          )
        }
    ),
    Tool(
      "find_scenarios",
      """Ask the solver for cases satisfying an Alloy formula over the model's own names. The first one is shown to the user.
        |State machine, input sequences: `eventually Machine.state = Cancelled`.
        |Flow, paths: `Input.amount = High and #{v: Visit | v.at = Fix} = 1`.
        |Decision table, inputs: `Input.total = Large and Free not in Decision.by.then`.
        |Authorization, requests: `some Decision.by and Request.action = Refund`.""".stripMargin,
      ujson.Obj("goal" -> string("Alloy 6 formula"), "count" -> integer("how many, 1 to 10, default 3")),
      Seq("goal"),
      args =>
        val count = args.value.get("count").fold(3)(_.num.toInt).max(1).min(10)
        session.find(args("goal").str, count).map(found => ujson.Arr.from(found.map(_.json)))
    ),
    Tool(
      "show_scenario",
      "Play a scenario in the user's browser.",
      ujson.Obj("id" -> string("scenario id"), "step" -> integer("step to show, from 0")),
      Seq("id"),
      args => session.show(args("id").str, args.value.get("step").fold(0)(_.num.toInt)).map(_.json)
    ),
    Tool(
      "highlight",
      "Highlight states and transitions in the diagram, replacing any earlier highlight.",
      ujson.Obj("states" -> strings("state names, or object ids"), "transitions" -> ujson.Obj("type" -> "array", "items" -> transition)),
      Nil,
      args =>
        val states = args.value.get("states").toVector.flatMap(_.arr.map(_.str))
        val edges = args.value.get("transitions").toVector.flatMap(_.arr.map(edge))
        session.highlight(states, edges).map(_ => ujson.Str("highlighted"))
    ),
    Tool(
      "annotate",
      "Pin a short note on a state or a transition in the user's diagram. Give either state or transition.",
      ujson.Obj("text" -> string("the note"), "state" -> string("state name"), "transition" -> transition),
      Seq("text"),
      args =>
        val note = Note(args.value.get("state").map(_.str), args.value.get("transition").map(edge), args("text").str)
        if note.state.isDefined == note.edge.isDefined then Left("give exactly one of state or transition")
        else session.annotate(note).map(_ => ujson.Str("noted"))
    ),
    Tool(
      "clear_view",
      "Remove highlights, notes and the shown scenario.",
      ujson.Obj(),
      Nil,
      _ =>
        session.clear()
        Right(ujson.Str("cleared"))
    ),
    Tool(
      "get_view",
      "The browser URL, what the user has selected, the scenario and step on screen, and the notes.",
      ujson.Obj(),
      Nil,
      _ =>
        val view = session.view
        Right(ujson.Obj.from(Seq("url", "model", "error", "selection", "shown", "notes").map(k => k -> view(k))))
    )
  )

  def start(session: Session, in: InputStream, out: OutputStream): McpSyncServer =
    val server = McpServer
      .sync(StdioServerTransportProvider(McpJsonDefaults.getMapper, in, out))
      .serverInfo("spec-maker", "0.1.0")
      .instructions(Instructions)
      .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())

    tools(session).foreach { tool =>
      val schema = ujson.Obj(
        "type" -> "object",
        "properties" -> tool.properties,
        "required" -> ujson.Arr.from(tool.required.map(ujson.Str(_)))
      )
      val declared = McpSchema.Tool
        .builder(tool.name, plain(schema).asInstanceOf[java.util.Map[String, Object]])
        .description(tool.description)
        .build()
      server.toolCall(declared, (_, request) =>
        val result =
          try tool.run(ujson.Obj.from(request.arguments.asScala.map((k, v) => k -> toJson(v))))
          catch
            case e @ (_: ujson.Value.InvalidData | _: NoSuchElementException) => Left(s"bad arguments: ${e.getMessage}")
            case e: ModelError => Left(e.getMessage)
        McpSchema.CallToolResult
          .builder()
          .addTextContent(result.fold(identity, _.render(indent = 1)))
          .isError(result.isLeft)
          .build()
      )
    }
    server.build()

  private def toJson(value: Any): ujson.Value = value match
    case m: java.util.Map[?, ?] => ujson.Obj.from(m.asScala.map((k, v) => k.toString -> toJson(v)))
    case l: java.util.List[?] => ujson.Arr.from(l.asScala.map(toJson))
    case s: String => ujson.Str(s)
    case n: java.lang.Number => ujson.Num(n.doubleValue)
    case b: java.lang.Boolean => ujson.Bool(b)
    case _ => ujson.Null
