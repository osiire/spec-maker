ThisBuild / scalaVersion := "3.10.1"

lazy val root = (project in file("."))
  .settings(
    name := "spec-maker",
    version := "0.1.0",
    scalacOptions ++= Seq("-deprecation", "-feature"),
    libraryDependencies ++= Seq(
      "org.alloytools" % "org.alloytools.alloy.dist" % "6.2.0",
      "io.modelcontextprotocol.sdk" % "mcp" % "2.2.1",
      "com.lihaoyi" %% "ujson" % "4.4.3",
      "org.scalameta" %% "munit" % "1.3.7" % Test
    ),
    Test / fork := true,
    Test / javaOptions += "-Dorg.slf4j.simpleLogger.defaultLogLevel=warn",
    // The browser view, built by `npm run build` in web/.
    Compile / unmanagedResourceDirectories += baseDirectory.value / "web" / "dist",
    assembly / assemblyMergeStrategy := {
      case PathList("META-INF", "services", _*) => MergeStrategy.concat
      case PathList("META-INF", _*) => MergeStrategy.discard
      case _ => MergeStrategy.first
    },
    assembly / assemblyJarName := "spec-maker.jar",
    assembly / test := {}
  )
