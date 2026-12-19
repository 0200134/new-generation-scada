package com.snoak.py.scalaapi

import com.snoak.py.{Limits, PythonEngine}
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

/** A failed script run; `line` is 0 when unknown. */
final case class ScriptError(kind: String, message: String, line: Int)

/** A successful run: captured output plus final globals converted to Scala collections. */
final case class ScriptResult(output: String, globals: Map[String, Any]):
  def get(name: String): Option[Any] = globals.get(name)

/** Scala-friendly, never-throwing facade over [[com.snoak.py.PythonEngine]]. */
final class Snoak(engine: PythonEngine):
  def this(limits: Limits = Limits.defaults()) = this(new PythonEngine(limits))

  /** Runs `source`; every failure (script, limit or internal) becomes a `Left`. */
  def run(source: String, variables: Map[String, Any] = Map.empty): Either[ScriptError, ScriptResult] =
    try
      val o = engine.runSafe(source, variables.view.mapValues(Snoak.toJava).toMap.asJava)
      if o.ok then Right(ScriptResult(o.output, o.globals.asScala.view.mapValues(Snoak.fromJava).toMap))
      else Left(ScriptError(o.errorKind, o.errorMessage, o.line))
    catch case NonFatal(e) => Left(ScriptError("ConversionError", Option(e.getMessage).getOrElse("invalid variable"), 0))

  /** Like `run`, but refuses to run when a contract is violated within the verification bound. */
  def runVerified(source: String, variables: Map[String, Any] = Map.empty): Either[ScriptError, ScriptResult] =
    try
      engine.verify(source).asScala
        .find(v => v.status == com.snoak.py.Verifier.Status.VIOLATED || v.status == com.snoak.py.Verifier.Status.FAILS) match
        case Some(v) => Left(ScriptError("VerificationError", s"${v.function}: ${v.detail}", 0))
        case None => run(source, variables)
    catch case NonFatal(e) => Left(ScriptError("VerificationError", "verification failed", 0))

object Snoak:
  def apply(limits: Limits = Limits.defaults()): Snoak = new Snoak(limits)

  private def toJava(v: Any): Any = v match
    case null | None => null
    case Some(x) => toJava(x)
    case i: Int => i.toLong
    case m: scala.collection.Map[?, ?] => m.map((k, x) => toJava(k) -> toJava(x)).asJava
    case it: Iterable[?] => it.map(toJava).toList.asJava
    case other => other

  private def fromJava(v: Any): Any = v match
    case l: java.util.List[?] => l.asScala.map(fromJava).toVector
    case m: java.util.Map[?, ?] => m.asScala.map((k, x) => fromJava(k) -> fromJava(x)).toMap
    case other => other
