package lacore.ras

import chisel3._
import lacore.cfg.LaConfig

class LaRasWatchdog(cfg: LaConfig) extends Module {
  val io = IO(new Bundle {
    val busPending = Input(Bool())
    val busRsp     = Input(Bool())
    val busTimeout = Output(Bool())
    val dataIn     = Input(UInt(32.W))
    val parityBit  = Output(Bool())
  })
  val wd = RegInit(0.U(16.W))
  val err = RegInit(false.B)
  when(io.busPending && !io.busRsp) {
    when(wd >= cfg.busTimeoutCycles.U) { err := true.B; wd := 0.U }
    .otherwise { wd := wd + 1.U }
  }.otherwise { wd := 0.U; when(io.busRsp) { err := false.B } }
  io.busTimeout := err
  io.parityBit := io.dataIn.xorR
}
