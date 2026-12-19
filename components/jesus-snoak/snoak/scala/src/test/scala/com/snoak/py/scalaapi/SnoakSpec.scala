package com.snoak.py.scalaapi

import com.snoak.py.Limits
import org.scalatest.funsuite.AnyFunSuite

class SnoakSpec extends AnyFunSuite:
  private val snoak = Snoak(Limits.defaults().withMaxMillis(2000))

  test("successful run returns output and converted globals") {
    val r = snoak.run("total = sum(xs)\nprint(total)", Map("xs" -> List(1, 2, 3))).toOption.get
    assert(r.output == "6\n")
    assert(r.get("total").contains(6L))
  }

  test("script and limit errors are Left, never thrown") {
    assert(snoak.run("1 / 0").left.exists(_.kind == "ZeroDivisionError"))
    assert(snoak.run("while True:\n    pass").left.exists(_.kind == "LimitError"))
  }

  test("unsupported variable types become Left") {
    assert(snoak.run("print(1)", Map("x" -> new Object)).isLeft)
  }

  test("collections convert back to Scala") {
    val r = snoak.run("d = {'a': [1, 2]}").toOption.get
    assert(r.get("d").contains(Map("a" -> Vector(1L, 2L))))
  }
