package specmaker

import edu.mit.csail.sdg.ast.Sig
import edu.mit.csail.sdg.translator.A4Solution

import java.nio.file.Path
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

private def strings(xs: Vector[String]): ujson.Arr = ujson.Arr.from(xs.map(ujson.Str(_)))

/** A model whose instances are cases: one combination of properties each, which the solver can list. */
abstract class CaseModel(file: Path, source: String, scope: Option[Int], imported: (Path, String) => Unit)
    extends AlloyFile(file, source, imported):
  protected val MaxCases = 2000

  protected def sigs: Vector[Sig] = world.getAllReachableSigs.asScala.toVector

  protected def short(name: String): String = name.stripPrefix("this/").stripSuffix("$0")

  /** The `one sig`s below `root`, in declaration order. */
  protected def singletons(root: String): Vector[Sig.PrimSig] =
    def children(parent: Sig) = sigs.collect { case s: Sig.PrimSig if s.parent == parent => s }
    def below(s: Sig.PrimSig): Vector[Sig.PrimSig] = if s.isOne != null then Vector(s) else children(s).flatMap(below)
    val top = sigs.find(_.label == s"this/$root").getOrElse(throw ModelError(s"the model needs `abstract sig $root`"))
    children(top).flatMap(below)

  /** The values in declaration order, each with the sig it extends, which names its property. */
  protected lazy val values: Vector[(String, String)] =
    sigs.collect { case s: Sig.PrimSig if s.isOne != null && s.parent != null => short(s.label) -> short(s.parent.label) }

  protected def position(value: String): Int = values.indexWhere(_._1 == value)

  /** A condition as text: values of one property joined by `/`, properties by `&`. */
  protected def describe(conditions: Vector[String]): String =
    val sorted = conditions.sortBy(position)
    sorted
      .flatMap(v => values.find(_._1 == v).map(_._2))
      .distinct
      .map(property => sorted.filter(v => values.contains(v -> property)).mkString(" / "))
      .mkString(" & ")

  protected def solve(formula: String): A4Solution = query(formula, scope.fold("")(n => s"for $n"))

  /** The tuples of `owner.field`, as names. */
  protected def tuples(solution: A4Solution, owner: String, field: String): Vector[Vector[String]] =
    val sig = solution.getAllReachableSigs.asScala
      .find(_.label == s"this/$owner")
      .getOrElse(throw ModelError(s"the model needs `sig $owner`"))
    val relation = sig.getFields.asScala
      .find(_.label == field)
      .getOrElse(throw ModelError(s"`sig $owner` needs a field `$field`"))
    solution.eval(relation, 0).asScala.toVector.map(t => (0 until t.arity).toVector.map(c => short(t.atom(c))))

  /** The values of `owner.field`, in declaration order. */
  protected def set(solution: A4Solution, owner: String, field: String): Vector[String] =
    tuples(solution, owner, field).map(_.last).sortBy(position)

  /** A solution of the facts alone. */
  protected def anySolution(formula: String): A4Solution =
    val solution = solve(formula)
    if !solution.satisfiable then throw ModelError("no case satisfies the facts: they may contradict each other")
    solution

  /** The different cases among the instances of `first`, as `read` sees them, up to `limit`. */
  protected def enumerate[K, V](first: A4Solution, limit: Int)(read: A4Solution => (K, V)): Vector[(K, V)] =
    val found = mutable.LinkedHashMap[K, V]()
    var solution = first
    var attempts = 0
    while solution.satisfiable && found.size < limit && attempts < MaxCases * 2 do
      val (key, value) = read(solution)
      found.getOrElseUpdate(key, value)
      attempts += 1
      if found.size < limit then solution = solution.next()
    found.toVector
