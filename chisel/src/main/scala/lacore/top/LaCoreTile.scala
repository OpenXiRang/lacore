package lacore.top

import chisel3._
import _root_.circt.stage.ChiselStage
import java.nio.file.{Files, Paths}
import lacore.cfg.LaConfig
import lacore.bus.CoreSocketIO
import lacore.cache.CohL1Cache
import lacore.mmu.LaPtw
import lacore.pipe.LaTilePipe

/// Modular LoongArch64 coherent tile combining 5-stage LaTilePipe + CohL1Cache + LaPtw + CoreSocketIO.
class LaCoreTile(val cfg: LaConfig = LaConfig.la64) extends Module {
  val io = IO(new Bundle {
    val resetVec    = Input(UInt(64.W))
    val runEn       = Input(Bool())
    val socket      = new CoreSocketIO
    val halted      = Output(Bool())
    val pcOut       = Output(UInt(64.W))
    val commitCount = Output(UInt(64.W))
    val dualCount   = Output(UInt(64.W))
    val trapCount   = Output(UInt(32.W))
    val ptwWalks    = Output(UInt(32.W))
    val r4Out       = Output(UInt(64.W))
  })

  val pipe = Module(new LaTilePipe(cfg))
  val l1   = Module(new CohL1Cache(cfg))
  val ptw  = Module(new LaPtw(8))

  pipe.io.resetVec := io.resetVec
  pipe.io.runEn    := io.runEn
  pipe.io.extIrq   := io.socket.extIrq

  val dNeedsPtw = pipe.io.memValid
  ptw.io.mmuEn    := pipe.io.mmuEn
  ptw.io.pgdl     := pipe.io.pgdl
  ptw.io.dmw0     := pipe.io.dmw0
  ptw.io.tlbi     := pipe.io.tlbi
  ptw.io.reqValid := dNeedsPtw || pipe.io.ifValid
  ptw.io.reqWrite := dNeedsPtw && pipe.io.memWrite
  ptw.io.reqVa    := Mux(dNeedsPtw, pipe.io.memVa, pipe.io.ifVa)

  l1.io.ptwReqValid := ptw.io.ptwValid
  l1.io.ptwReqAddr  := ptw.io.ptwAddr
  ptw.io.ptwHit     := l1.io.ptwHit
  ptw.io.ptwRdata   := l1.io.ptwRdata
  l1.io.iflush      := pipe.io.tlbi

  val dPa     = ptw.io.respPa
  val dIsMmio = dPa < 0x40000000L.U(64.W)

  val amoWdata = Mux(pipe.io.memAmoOp === 1.U, l1.io.dRdata + pipe.io.memWdata, pipe.io.memWdata)
  val l1Wdata  = Mux(pipe.io.memAmo, amoWdata, pipe.io.memWdata)

  val dXlatOk = dNeedsPtw && ptw.io.respHit && !ptw.io.respFault
  l1.io.dReqValid := dXlatOk && !dIsMmio
  l1.io.dReqWrite := pipe.io.memWrite
  l1.io.dReqAddr  := dPa
  l1.io.dReqWdata := l1Wdata
  l1.io.dReqWstrb := pipe.io.memWstrb

  val mmioIssued = RegInit(false.B)
  val mmioReqGo  = dXlatOk && dIsMmio && !mmioIssued
  when(mmioReqGo && io.socket.mmio.ready) { mmioIssued := true.B }
  when(io.socket.mmio.rspValid) { mmioIssued := false.B }
  io.socket.mmio.valid := mmioReqGo
  io.socket.mmio.write := pipe.io.memWrite
  io.socket.mmio.addr  := dPa
  io.socket.mmio.wdata := pipe.io.memWdata
  io.socket.mmio.wstrb := pipe.io.memWstrb

  pipe.io.memReady := dXlatOk && Mux(dIsMmio, io.socket.mmio.rspValid, l1.io.dHit)
  pipe.io.memRdata := Mux(dIsMmio, io.socket.mmio.rdata, l1.io.dRdata)
  pipe.io.memFault := dNeedsPtw && ptw.io.respFault
  pipe.io.memEcode := ptw.io.respEcode

  val iXlatOk = !dNeedsPtw && pipe.io.ifValid && ptw.io.respHit && !ptw.io.respFault
  val iPa     = ptw.io.respPa
  l1.io.ifReqValid := iXlatOk
  l1.io.ifReqAddr  := iPa
  pipe.io.ifReady  := iXlatOk && l1.io.ifHit
  pipe.io.ifInsn   := Mux(iPa(2), l1.io.ifRdata(63, 32), l1.io.ifRdata(31, 0))
  pipe.io.ifInsn2  := l1.io.ifRdata(63, 32)

  io.socket.coh <> l1.io.coh

  io.halted      := pipe.io.halted
  io.pcOut       := pipe.io.pcOut
  io.commitCount := pipe.io.commitCount
  io.dualCount   := pipe.io.dualCount
  io.trapCount   := pipe.io.trapCount
  io.ptwWalks    := ptw.io.walkCount
  io.r4Out       := pipe.io.r4Out
}

object GenLaCoreTile extends App {
  val outDir = if (args.nonEmpty) args(0) else "../rtl"
  Files.createDirectories(Paths.get(outDir))
  val sv = ChiselStage.emitSystemVerilog(
    new LaCoreTile(LaConfig.la64),
    firtoolOpts = Array(
      "-disable-all-randomization",
      "-strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays",
      "-disable-layers=Verification"
    )
  )
  val clean = "/* verilator lint_off DECLFILENAME */\n/* verilator lint_off UNUSEDSIGNAL */\n" +
    sv.linesIterator.filterNot(_.contains("layers-")).mkString("\n") +
    "\n/* verilator lint_on UNUSEDSIGNAL */\n/* verilator lint_on DECLFILENAME */\n"
  Files.writeString(Paths.get(outDir, "LaCoreTile.sv"), clean)
}
