package lacore.mmu

import chisel3._
import chisel3.util._

/// Architectural LoongArch64 4KB 3-level hardware Page-Table Walker (PGDL + PWCL + CRMD.PG) + 8-entry TLB.
/// Enforces V (bit 0) valid and D (bit 1) writable/dirty permissions, raising PME (Ecode=0x04) on RO store.
class LaPtw(val tlbEntries: Int = 8) extends Module {
  val io = IO(new Bundle {
    val mmuEn     = Input(Bool())       // CRMD.PG (bit 4)
    val pgdl      = Input(UInt(64.W))   // PGDL (CSR 0x19) root PA
    val dmw0      = Input(UInt(64.W))   // DMW0 (CSR 0x180)
    val tlbi      = Input(Bool())       // INVTLB flush
    val reqValid  = Input(Bool())
    val reqWrite  = Input(Bool())
    val reqVa     = Input(UInt(64.W))
    val respHit   = Output(Bool())
    val respPa    = Output(UInt(64.W))
    val respFault = Output(Bool())
    val respEcode = Output(UInt(6.W))   // 0x01=PIL, 0x02=PIS, 0x04=PME
    val ptwValid  = Output(Bool())
    val ptwAddr   = Output(UInt(64.W))
    val ptwHit    = Input(Bool())
    val ptwRdata  = Input(UInt(64.W))
    val walkCount = Output(UInt(32.W))
  })

  val tlbV   = RegInit(VecInit(Seq.fill(tlbEntries)(false.B)))
  val tlbVpn = RegInit(VecInit(Seq.fill(tlbEntries)(0.U(36.W))))
  val tlbPpn = RegInit(VecInit(Seq.fill(tlbEntries)(0.U(36.W))))
  val tlbRo  = RegInit(VecInit(Seq.fill(tlbEntries)(false.B)))
  val repl   = RegInit(0.U(log2Ceil(tlbEntries).W))
  val walks  = RegInit(0.U(32.W))

  val sIdle :: sWalk :: sFault :: Nil = Enum(3)
  val st        = RegInit(sIdle)
  val lvl       = RegInit(1.U(2.W))
  val walkAdr   = RegInit(0.U(64.W))
  val walkVpn   = RegInit(0.U(36.W))
  val faultCode = RegInit(0.U(6.W))

  // Direct-mapping window DMW0 match (PLV0 enabled when dmw0(0) == 1)
  val dmwHit = io.mmuEn && io.dmw0(0) && (io.reqVa(63, 60) === io.dmw0(63, 60))
  val dmwPa  = Cat(0.U(4.W), io.reqVa(59, 0))

  val vpn    = io.reqVa(47, 12)
  val hits   = (0 until tlbEntries).map(i => tlbV(i) && tlbVpn(i) === vpn)
  val hitAny = hits.reduce(_ || _)
  val hitPpn = Mux1H(hits, tlbPpn)
  val hitRo  = Mux1H(hits, tlbRo)
  val permFail = io.mmuEn && !dmwHit && io.reqValid && hitAny && io.reqWrite && hitRo

  when(io.tlbi) {
    for (i <- 0 until tlbEntries) { tlbV(i) := false.B }
    st := sIdle
  }.otherwise {
    switch(st) {
      is(sIdle) {
        when(io.mmuEn && !dmwHit && io.reqValid && !hitAny) {
          walkVpn := io.reqVa(47, 12)
          lvl     := 1.U
          walkAdr := Cat(0.U(16.W), io.pgdl(47, 12), 0.U(12.W)) + Cat(0.U(52.W), io.reqVa(38, 30), 0.U(3.W))
          st      := sWalk
        }
      }
      is(sWalk) {
        when(io.ptwHit) {
          walks := walks + 1.U
          val desc = io.ptwRdata
          val vBit = desc(0)
          val dBit = desc(1)
          val hBit = desc(6) // Huge page indicator at L1/L2
          when(lvl === 3.U) {
            when(vBit) {
              tlbV(repl)   := true.B
              tlbVpn(repl) := walkVpn
              tlbPpn(repl) := desc(47, 12)
              tlbRo(repl)  := !dBit
              repl := repl + 1.U
              st   := sIdle
            }.otherwise {
              faultCode := Mux(io.reqWrite, 0x02.U, 0x01.U)
              st := sFault
            }
          }.elsewhen(hBit && vBit) {
            val ppnHuge = Mux(lvl === 1.U,
              Cat(desc(47, 30), walkVpn(17, 0)),
              Cat(desc(47, 21), walkVpn(8, 0))
            )
            tlbV(repl)   := true.B
            tlbVpn(repl) := walkVpn
            tlbPpn(repl) := ppnHuge
            tlbRo(repl)  := !dBit
            repl := repl + 1.U
            st   := sIdle
          }.elsewhen(desc(47, 12) =/= 0.U) {
            val nextIdx = Mux(lvl === 1.U, walkVpn(17, 9), walkVpn(8, 0))
            lvl     := lvl + 1.U
            walkAdr := Cat(0.U(16.W), desc(47, 12), 0.U(12.W)) + Cat(0.U(52.W), nextIdx, 0.U(3.W))
          }.otherwise {
            faultCode := Mux(io.reqWrite, 0x02.U, 0x01.U)
            st := sFault
          }
        }
      }
      is(sFault) {
        st := sIdle
      }
    }
  }

  io.respHit   := !io.mmuEn || dmwHit || (hitAny && !permFail && st === sIdle)
  io.respPa    := Mux(!io.mmuEn, io.reqVa, Mux(dmwHit, dmwPa, Cat(0.U(16.W), hitPpn, io.reqVa(11, 0))))
  io.respFault := permFail || (st === sFault)
  io.respEcode := Mux(permFail, 0x04.U, faultCode) // 0x04 = PME (Page Modify Exception)
  io.ptwValid  := (st === sWalk)
  io.ptwAddr   := walkAdr
  io.walkCount := walks
}
