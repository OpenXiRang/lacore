package lacore.bpu

import chisel3._
import lacore.cfg.LaConfig

class LaBpu(cfg: LaConfig) extends Module {
  val io = IO(new Bundle {
    val fetchPc   = Input(UInt(cfg.xlen.W))
    val predTaken = Output(Bool())
    val predTgt   = Output(UInt(cfg.xlen.W))
    val updValid  = Input(Bool())
    val updPc     = Input(UInt(cfg.xlen.W))
    val updTaken  = Input(Bool())
    val updTgt    = Input(UInt(cfg.xlen.W))
  })
  val bht = RegInit(VecInit(Seq.fill(16)(1.U(2.W))))
  val tag = RegInit(VecInit(Seq.fill(16)(0.U(16.W))))
  val tgt = RegInit(VecInit(Seq.fill(16)(0.U(cfg.xlen.W))))
  val ghr = RegInit(0.U(4.W))
  val fi = io.fetchPc(5, 2) ^ ghr
  val hit = tag(fi) === io.fetchPc(21, 6)
  io.predTaken := hit && bht(fi)(1)
  io.predTgt := Mux(hit, tgt(fi), io.fetchPc + 4.U)
  val ui = io.updPc(5, 2) ^ ghr
  when(io.updValid) {
    ghr := chisel3.util.Cat(ghr(2, 0), io.updTaken)
    tag(ui) := io.updPc(21, 6); tgt(ui) := io.updTgt
    when(io.updTaken && bht(ui) =/= 3.U) { bht(ui) := bht(ui) + 1.U }
    when(!io.updTaken && bht(ui) =/= 0.U) { bht(ui) := bht(ui) - 1.U }
  }
}
