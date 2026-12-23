package specmaker

import java.io.{FilterInputStream, FileDescriptor, FileInputStream, FileOutputStream, InputStream}
import java.nio.file.{Files, Path}

private val Usage =
  """usage: spec-maker <command> <model.als> [--steps N] [--scope N] [--port N]
    |       spec-maker mcp [<model.als>] [--steps N] [--scope N] [--port N]
    |  check   analyze the model once and print the result
    |  testdata  print tests for an implementation of the model, one per line
    |  view    serve the browser view
    |  mcp     serve the browser view and an MCP server on stdin/stdout""".stripMargin

@main def specMaker(args: String*): Unit =
  System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn")

  def fail(message: String): Nothing =
    System.err.println(message)
    sys.exit(2)

  val (command, model, options) = args.toList match
    case command :: model :: options if !model.startsWith("--") => (command, Some(Path.of(model)), options)
    case "mcp" :: options => ("mcp", None, options)
    case _ => fail(Usage)

  val settings = options.grouped(2).map {
    case List(name @ ("--steps" | "--scope" | "--port"), value) if value.toIntOption.exists(_ > 0) => name -> value.toInt
    case _ => fail(Usage)
  }.toMap
  val steps = settings.getOrElse("--steps", 10)
  val port = settings.getOrElse("--port", 4517)

  model.filterNot(Files.isRegularFile(_)).foreach(missing => fail(s"no such file: $missing"))

  // In mcp mode stdout carries the protocol, so anything a library prints must go elsewhere.
  val protocolOut = FileOutputStream(FileDescriptor.out)
  if command == "mcp" then System.setOut(System.err)

  val session = Session(model, steps, settings.get("--scope"))

  def serve(): Unit =
    Web.start(session, port)
    System.err.println(s"spec-maker view: ${session.url}")
    val watcher = Thread(() =>
      while true do
        try session.refresh()
        catch case e: Exception => e.printStackTrace()
        Thread.sleep(500)
    )
    watcher.setDaemon(true)
    watcher.start()

  command match
    case "check" =>
      session.refresh()
      val view = session.view
      view("error").strOpt.foreach(fail)
      val report = view("analysis").obj
      report("scenarios") = view("scenarios")
      println(ujson.Obj(report).render(indent = 2))
      // The exit status lets scripts tell whether the design has problems.
      sys.exit(if report("problems").arr.isEmpty then 0 else 1)
    case "testdata" =>
      val data = session.testData().fold(fail, identity)
      def line(value: ujson.Value) = ujson.write(value)
      val cases = data.cases.zipWithIndex.map((c, i) => s"    ${line(c.json(s"test-${i + 1}"))}")
      println(s"""{
  "model": ${line(session.view("model"))},
  "type": ${line(ujson.Str(data.modelType))},
  "total": ${data.cases.size},
  "undecided": ${data.cases.count(_.undecided)},
  "warnings": ${line(ujson.Arr.from(data.warnings.map(ujson.Str(_))))},
  "cases": [
${cases.mkString(",\n")}
  ]
}""")
      sys.exit(0)
    case "view" =>
      serve()
      Thread.currentThread.join()
    case "mcp" =>
      // The process should end when the client closes stdin.
      val in: InputStream = new FilterInputStream(FileInputStream(FileDescriptor.in)):
        private def orExit(n: Int) = if n < 0 then sys.exit(0) else n
        override def read(): Int = orExit(super.read())
        override def read(b: Array[Byte], off: Int, len: Int): Int = orExit(super.read(b, off, len))
      serve()
      Mcp.start(session, in, protocolOut)
      Thread.currentThread.join()
    case _ => fail(Usage)
