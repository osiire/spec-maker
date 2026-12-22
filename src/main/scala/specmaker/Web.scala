package specmaker

import com.sun.net.httpserver.{HttpExchange, HttpServer}

import java.io.IOException
import java.net.{BindException, InetAddress, InetSocketAddress}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.{Executors, LinkedBlockingQueue, TimeUnit}
import scala.util.control.NonFatal

/** Serves the browser view on the loopback interface only. */
object Web:
  private val MaxBody = 64 * 1024

  private val assets = Map(
    "/" -> ("index.html", "text/html; charset=utf-8"),
    "/app.js" -> ("app.js", "text/javascript; charset=utf-8"),
    "/style.css" -> ("style.css", "text/css; charset=utf-8")
  )

  /** Starts the server, on another free port if `preferred` is taken. */
  def start(session: Session, preferred: Int): HttpServer =
    def bind(port: Int) = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress, port), 0)
    val server =
      try bind(preferred)
      catch case _: BindException => bind(0)
    val port = server.getAddress.getPort
    // Checking Host stops other web pages from reaching us through DNS rebinding.
    val hosts = Set(s"127.0.0.1:$port", s"localhost:$port")

    server.createContext("/", exchange =>
      try
        if !hosts.contains(exchange.getRequestHeaders.getFirst("Host")) then respond(exchange, 403)
        else handle(session, exchange)
      catch
        case _: IOException => ()
        case NonFatal(_) => respond(exchange, 400)
      finally exchange.close()
    )
    server.setExecutor(Executors.newCachedThreadPool())
    server.start()
    session.url = s"http://127.0.0.1:$port/"
    server

  private def respond(exchange: HttpExchange, status: Int): Unit =
    exchange.sendResponseHeaders(status, -1)

  private def handle(session: Session, exchange: HttpExchange): Unit =
    val path = exchange.getRequestURI.getPath
    (exchange.getRequestMethod, path) match
      case ("GET", "/events") => stream(session, exchange)
      case ("GET", _) if assets.contains(path) =>
        val (name, contentType) = assets(path)
        Option(getClass.getResourceAsStream(s"/web/$name")) match
          case None => respond(exchange, 404)
          case Some(in) =>
            val bytes = try in.readAllBytes() finally in.close()
            exchange.getResponseHeaders.set("Content-Type", contentType)
            exchange.sendResponseHeaders(200, bytes.length)
            exchange.getResponseBody.write(bytes)
      case ("POST", "/selection" | "/show") =>
        // Requiring JSON forces a preflight for cross-origin requests, which we never allow.
        if exchange.getRequestHeaders.getFirst("Content-Type") != "application/json" then respond(exchange, 415)
        else
          val bytes = exchange.getRequestBody.readNBytes(MaxBody)
          val body = ujson.read(String(bytes, UTF_8))
          if path == "/selection" then session.select(body)
          else session.browserShow(body("id").strOpt, body("step").num.toInt)
          respond(exchange, 204)
      case _ => respond(exchange, 404)

  /** Server-sent events: the whole view each time it changes. */
  private def stream(session: Session, exchange: HttpExchange): Unit =
    val messages = LinkedBlockingQueue[String]()
    val listener: String => Unit = message => messages.offer(message)
    exchange.getResponseHeaders.set("Content-Type", "text/event-stream")
    exchange.getResponseHeaders.set("Cache-Control", "no-store")
    exchange.sendResponseHeaders(200, 0)
    val out = exchange.getResponseBody
    session.subscribe(listener)
    try
      while true do
        // The periodic comment line detects browsers that have gone away.
        val text = Option(messages.poll(15, TimeUnit.SECONDS)).fold(": alive\n\n")(m => s"data: $m\n\n")
        out.write(text.getBytes(UTF_8))
        out.flush()
    finally session.unsubscribe(listener)
