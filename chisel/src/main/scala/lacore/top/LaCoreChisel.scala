package lacore.top

import chisel3._
import _root_.circt.stage.ChiselStage
import java.nio.file.{Files, Paths}
import lacore.cfg.LaConfig
import lacore.bpu.LaBpu
import lacore.exu.LaExu
import lacore.mmu.LaMmuPlv
import lacore.ras.LaRasWatchdog

class LaCoreChisel(val cfg: LaConfig = LaConfig.la64) extends Module {
  val io = IO(new Bundle {
    val start      = Input(Bool())
    val op         = Input(UInt(4.W))
    val a          = Input(UInt(cfg.xlen.W))
    val b          = Input(UInt(cfg.xlen.W))
    val ctMode     = Input(Bool())
    val fetchPc    = Input(UInt(cfg.xlen.W))
    val isExec     = Input(Bool())
    val busPending = Input(Bool())
    val busRsp     = Input(Bool())
    val busy       = Output(Bool())
    val done       = Output(Bool())
    val result     = Output(UInt(cfg.xlen.W))
    val predTaken  = Output(Bool())
    val wxFault    = Output(Bool())
    val busTimeout = Output(Bool())
    val customHit  = Output(UInt(3.W))
  })
  val bpu = Module(new LaBpu(cfg))
  val exu = Module(new LaExu(cfg))
  val mmu = Module(new LaMmuPlv(cfg))
  val ras = Module(new LaRasWatchdog(cfg))
  bpu.io.fetchPc := io.fetchPc; bpu.io.updValid := false.B; bpu.io.updPc := 0.U; bpu.io.updTaken := false.B; bpu.io.updTgt := 0.U
  exu.io.start := io.start; exu.io.op := io.op; exu.io.a := io.a; exu.io.b := io.b; exu.io.ctMode := io.ctMode
  mmu.io.plv := 0.U; mmu.io.reqVaddr := io.fetchPc; mmu.io.isExec := io.isExec
  mmu.io.tlbWrValid := false.B; mmu.io.tlbWrIdx := 0.U; mmu.io.tlbWrVppn := 0.U; mmu.io.tlbWrPp := 0.U; mmu.io.tlbWrNx := false.B
  ras.io.busPending := io.busPending; ras.io.busRsp := io.busRsp; ras.io.dataIn := io.a(31, 0)

  io.busy := exu.io.busy; io.done := exu.io.done; io.result := exu.io.result
  io.predTaken := bpu.io.predTaken; io.wxFault := mmu.io.wxFault; io.busTimeout := ras.io.busTimeout
  io.customHit := chisel3.util.Cat(io.op === 15.U, io.op === 14.U, io.op === 13.U)
}

object GenLaCore extends App {
  val outDir = if (args.nonEmpty) args(0) else "../rtl"
  Files.createDirectories(Paths.get(outDir))
  val sv = ChiselStage.emitSystemVerilog(
    new LaCoreChisel(LaConfig.la64),
    firtoolOpts = Array("-disable-all-randomization", "-strip-debug-info", "--lowering-options=disallowLocalVariables,disallowPackedArrays", "-disable-layers=Verification")
  )
  val clean = "/* verilator lint_off DECLFILENAME */\n/* verilator lint_off UNUSEDSIGNAL */\n" +
    sv.linesIterator.filterNot(_.contains("layers-")).mkString("\n") +
    "\n/* verilator lint_on UNUSEDSIGNAL */\n/* verilator lint_on DECLFILENAME */\n"
  Files.writeString(Paths.get(outDir, "LaCoreChisel.sv"), clean)
}
