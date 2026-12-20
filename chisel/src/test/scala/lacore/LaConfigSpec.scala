package lacore

import org.scalatest.funsuite.AnyFunSuite
import _root_.circt.stage.ChiselStage
import lacore.cfg.LaConfig
import lacore.top.LaCoreChisel

class LaConfigSpec extends AnyFunSuite {
  test("LA32R and LA64 elaborate cleanly") {
    assert(ChiselStage.emitSystemVerilog(new LaCoreChisel(LaConfig.la32r)).contains("module LaCoreChisel"))
    assert(ChiselStage.emitSystemVerilog(new LaCoreChisel(LaConfig.la64)).contains("module LaCoreChisel"))
  }
  test("dual-barrier rejects illegal LA32R+LAM") {
    assertThrows[IllegalArgumentException] { LaConfig(xlen = 32, extLam = true) }
  }
}
