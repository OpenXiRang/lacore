package lacore

import org.scalatest.funsuite.AnyFunSuite
import _root_.circt.stage.ChiselStage
import lacore.cfg.{CoreTier, LaConfig}
import lacore.top.{LaCoreChisel, LaCoreTile}

class LaConfigSpec extends AnyFunSuite {
  test("presets and composed tiers elaborate cleanly") {
    assert(ChiselStage.emitSystemVerilog(new LaCoreChisel(LaConfig.la32r)).contains("module LaCoreChisel"))
    assert(ChiselStage.emitSystemVerilog(new LaCoreChisel(LaConfig.la64)).contains("module LaCoreChisel"))
    val huge = (LaConfig.WithTier(CoreTier.Huge) ++ LaConfig.WithTargetMhz(1000))(LaConfig())
    assert(huge.tier == CoreTier.Huge && huge.l1dWays == 8 && huge.mshrs == 4 && huge.pipeCuts)
    assert(ChiselStage.emitSystemVerilog(new LaCoreChisel(huge)).contains("module LaCoreChisel"))
    assert(ChiselStage.emitSystemVerilog(new LaCoreTile(LaConfig.la64)).contains("module LaCoreTile"))
    assert(ChiselStage.emitSystemVerilog(new LaCoreTile(huge)).contains("module LaCoreTile"))
  }
  test("dual-barrier rejects illegal tier and frequency combinations") {
    assertThrows[IllegalArgumentException] { LaConfig(xlen = 32, extLam = true) }
    assertThrows[IllegalArgumentException] { LaConfig(tier = CoreTier.Tiny, issueWidth = 2) }
    assertThrows[IllegalArgumentException] { LaConfig(targetMhz = 400, pipeCuts = false) }
  }
}
