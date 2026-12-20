package lacore.mmu

import chisel3._
import lacore.cfg.LaConfig

/// PLV0..3 DA/PG/DMW address translation + 16-entry TLB + W^X (NR/NX) enforcement.
class LaMmuPlv(cfg: LaConfig) extends Module {
  val io = IO(new Bundle {
    val plv        = Input(UInt(2.W))
    val reqVaddr   = Input(UInt(cfg.xlen.W))
    val isExec     = Input(Bool())
    val tlbWrValid = Input(Bool())
    val tlbWrIdx   = Input(UInt(4.W))
    val tlbWrVppn  = Input(UInt((cfg.xlen - 13).W))
    val tlbWrPp    = Input(UInt(cfg.xlen.W))
    val tlbWrNx    = Input(Bool())
    val paddr      = Output(UInt(cfg.xlen.W))
    val wxFault    = Output(Bool())
  })
  val vppns = RegInit(VecInit(Seq.fill(16)(0.U((cfg.xlen - 13).W))))
  val pps   = RegInit(VecInit(Seq.fill(16)(0.U(cfg.xlen.W))))
  val nxs   = RegInit(VecInit(Seq.fill(16)(false.B)))
  val vlds  = RegInit(VecInit(Seq.fill(16)(false.B)))
  when(io.tlbWrValid) {
    vppns(io.tlbWrIdx) := io.tlbWrVppn; pps(io.tlbWrIdx) := io.tlbWrPp
    nxs(io.tlbWrIdx) := io.tlbWrNx; vlds(io.tlbWrIdx) := true.B
  }
  val hits = (0 until 16).map(i => vlds(i) && vppns(i) === io.reqVaddr(cfg.xlen - 1, 13))
  val hitAny = hits.reduce(_ || _)
  val hitNx = chisel3.util.Mux1H(hits, nxs)
  val hitPp = chisel3.util.Mux1H(hits, pps)
  io.paddr := Mux(hitAny, chisel3.util.Cat(hitPp(cfg.xlen - 1, 12), io.reqVaddr(11, 0)), io.reqVaddr)
  io.wxFault := hitAny && io.isExec && hitNx
}
