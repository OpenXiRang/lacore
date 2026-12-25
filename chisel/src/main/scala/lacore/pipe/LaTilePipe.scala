package lacore.pipe

import chisel3._
import chisel3.util._
import lacore.cfg.LaConfig

/// 5-stage pipelined LoongArch64 execution core (IF -> ID -> EX/AGU -> MEM -> WB)
/// with BTB prediction, EX/MEM/WB forwarding, load-use interlock, 4-cycle MulDiv,
/// hazard-free EX-evaluated dual-ALU issue lane (cfg.issueWidth >= 2), LAM atomics
/// (AMADD_DB.D / AMSWAP_DB.D), and PLV0 CSRs (CRMD, PRMD, ECFG, ESTAT, ERA, BADV, EENTRY, PGDL, PWCL, DMW0).
class LaTilePipe(val cfg: LaConfig) extends Module {
  val io = IO(new Bundle {
    val resetVec    = Input(UInt(64.W))
    val runEn       = Input(Bool())
    val extIrq      = Input(Bool())
    val ifValid     = Output(Bool())
    val ifVa        = Output(UInt(64.W))
    val ifReady     = Input(Bool())
    val ifInsn      = Input(UInt(32.W))
    val ifInsn2     = Input(UInt(32.W))
    val memValid    = Output(Bool())
    val memWrite    = Output(Bool())
    val memAmo      = Output(Bool())
    val memAmoOp    = Output(UInt(2.W)) // 0=none, 1=AMADD, 2=AMSWAP
    val memVa       = Output(UInt(64.W))
    val memWdata    = Output(UInt(64.W))
    val memWstrb    = Output(UInt(8.W))
    val memReady    = Input(Bool())
    val memRdata    = Input(UInt(64.W))
    val memFault    = Input(Bool())
    val memEcode    = Input(UInt(6.W))
    val mmuEn       = Output(Bool())
    val pgdl        = Output(UInt(64.W))
    val dmw0        = Output(UInt(64.W))
    val tlbi        = Output(Bool())
    val halted      = Output(Bool())
    val pcOut       = Output(UInt(64.W))
    val commitCount = Output(UInt(64.W))
    val dualCount   = Output(UInt(64.W))
    val trapCount   = Output(UInt(32.W))
    val r4Out       = Output(UInt(64.W))
  })

  val pc       = RegInit(0x40000000L.U(64.W))
  val booted   = RegInit(false.B)
  val halted   = RegInit(false.B)
  val r        = RegInit(VecInit(Seq.fill(32)(0.U(64.W))))
  val crmd     = RegInit(0x00000008L.U(64.W)) // DA=1, PG=0, IE=0
  val prmd     = RegInit(0.U(64.W))
  val ecfg     = RegInit(0.U(64.W))
  val estat    = RegInit(0.U(64.W))
  val era      = RegInit(0.U(64.W))
  val badv     = RegInit(0.U(64.W))
  val eentry   = RegInit(0.U(64.W))
  val pgdl     = RegInit(0.U(64.W))
  val pwcl     = RegInit(0.U(64.W))
  val dmw0     = RegInit(0.U(64.W))
  val save0    = RegInit(0.U(64.W))
  val inTrap   = RegInit(false.B)

  val cmtCnt   = RegInit(0.U(64.W))
  val dualCnt  = RegInit(0.U(64.W))
  val trapCnt  = RegInit(0.U(32.W))

  // 8-entry BTB
  val btbV   = RegInit(VecInit(Seq.fill(8)(false.B)))
  val btbTag = RegInit(VecInit(Seq.fill(8)(0.U(16.W))))
  val btbTgt = RegInit(VecInit(Seq.fill(8)(0.U(64.W))))
  val btbCtr = RegInit(VecInit(Seq.fill(8)(1.U(2.W))))

  // Pipeline registers
  val idValid  = RegInit(false.B)
  val idPc     = RegInit(0.U(64.W))
  val idInsn   = RegInit(0x03400000L.U(32.W)) // NOP (andi r0, r0, 0)
  val idPredTk = RegInit(false.B)
  val idPredTg = RegInit(0.U(64.W))
  val idDualV  = RegInit(false.B)
  val idInsn2  = RegInit(0x03400000L.U(32.W))

  val exValid  = RegInit(false.B)
  val exPc     = RegInit(0.U(64.W))
  val exInsn   = RegInit(0x03400000L.U(32.W))
  val exPredTk = RegInit(false.B)
  val exPredTg = RegInit(0.U(64.W))
  val exDualV  = RegInit(false.B)
  val exInsn2  = RegInit(0x03400000L.U(32.W))

  val memValidR = RegInit(false.B)
  val memPcR    = RegInit(0.U(64.W))
  val memIsLd   = RegInit(false.B)
  val memIsSt   = RegInit(false.B)
  val memIsAmo  = RegInit(false.B)
  val memAmoOpR = RegInit(0.U(2.W))
  val memSize   = RegInit(3.U(2.W)) // 0=B,1=H,2=W,3=D
  val memSign   = RegInit(false.B)
  val memAddrR  = RegInit(0.U(64.W))
  val memWdatR  = RegInit(0.U(64.W))
  val memWbEn   = RegInit(false.B)
  val memRdR    = RegInit(0.U(5.W))
  val memAluRes = RegInit(0.U(64.W))
  val memWb2En  = RegInit(false.B)
  val memRd2R   = RegInit(0.U(5.W))
  val memVal2R  = RegInit(0.U(64.W))
  val memDualR  = RegInit(false.B)
  val memHaltR  = RegInit(false.B)

  val wbValidR  = RegInit(false.B)
  val wbEnR     = RegInit(false.B)
  val wbRdR     = RegInit(0.U(5.W))
  val wbDataR   = RegInit(0.U(64.W))
  val wb2EnR    = RegInit(false.B)
  val wbRd2R    = RegInit(0.U(5.W))
  val wbData2R  = RegInit(0.U(64.W))
  val wbDualR   = RegInit(false.B)

  val mdBusy = RegInit(false.B)
  val mdCnt  = RegInit(0.U(3.W))
  val mdRes  = RegInit(0.U(64.W))

  when(!booted && io.runEn) {
    pc := io.resetVec
    booted := true.B
  }

  val active = io.runEn && booted && !halted
  val tlbiPulse = WireDefault(false.B)
  io.tlbi := tlbiPulse

  def sext(v: UInt, w: Int): UInt = Cat(Fill(64 - w, v(w - 1)), v(w - 1, 0))
  def sext32(v: UInt): UInt = sext(v(31, 0), 32)
  def zext32(v: UInt): UInt = Cat(0.U(32.W), v(31, 0))

  def readReg(idx: UInt): UInt = {
    val base = Mux(idx === 0.U, 0.U(64.W), r(idx))
    val fromWb = Mux(wbValidR && wbEnR && wbRdR === idx && idx =/= 0.U, wbDataR,
                 Mux(wbValidR && wb2EnR && wbRd2R === idx && idx =/= 0.U, wbData2R, base))
    val fromMem = Mux(memValidR && !memIsLd && !memIsAmo && memWbEn && memRdR === idx && idx =/= 0.U, memAluRes,
                  Mux(memValidR && memWb2En && memRd2R === idx && idx =/= 0.U, memVal2R, fromWb))
    fromMem
  }

  // ---- MEM stage handshake ----
  val memNeedBus  = memValidR && (memIsLd || memIsSt || memIsAmo)
  val memByteOff  = memAddrR(2, 0)
  val memBaseStrb = MuxLookup(memSize, 0xFF.U(8.W))(Seq(0.U -> 0x01.U, 1.U -> 0x03.U, 2.U -> 0x0F.U, 3.U -> 0xFF.U))
  io.memValid := memNeedBus
  io.memWrite := memValidR && (memIsSt || memIsAmo)
  io.memAmo   := memValidR && memIsAmo
  io.memAmoOp := memAmoOpR
  io.memVa    := memAddrR
  io.memWdata := memWdatR << (memByteOff << 3)
  io.memWstrb := (memBaseStrb << memByteOff)(7, 0)

  val memFaultTake = memNeedBus && io.memFault
  val memStall     = memNeedBus && !io.memReady && !io.memFault

  val shiftedRd = io.memRdata >> (memByteOff << 3)
  val ldFinal = MuxLookup(memSize, shiftedRd)(Seq(
    0.U -> Mux(memSign, sext(shiftedRd(7, 0), 8), Cat(0.U(56.W), shiftedRd(7, 0))),
    1.U -> Mux(memSign, sext(shiftedRd(15, 0), 16), Cat(0.U(48.W), shiftedRd(15, 0))),
    2.U -> Mux(memSign, sext(shiftedRd(31, 0), 32), Cat(0.U(32.W), shiftedRd(31, 0))),
    3.U -> shiftedRd
  ))

  // ---- EX stage decode & execute ----
  val ins  = exInsn
  val rd   = ins(4, 0)
  val rj   = ins(9, 5)
  val rk   = ins(14, 10)
  val rjV  = readReg(rj)
  val rkV  = readReg(rk)
  val rdV  = readReg(rd)
  val si12 = sext(ins(21, 10), 12)
  val ui12 = Cat(0.U(52.W), ins(21, 10))
  val si16 = sext(ins(25, 10), 16)
  val si20 = sext(ins(24, 5), 20)
  val si26 = sext(Cat(ins(9, 0), ins(25, 10)), 26)

  val exWbEn     = WireDefault(false.B)
  val exWbRd     = WireDefault(rd)
  val exWbVal    = WireDefault(0.U(64.W))
  val exIsLd     = WireDefault(false.B)
  val exIsSt     = WireDefault(false.B)
  val exIsAmo    = WireDefault(false.B)
  val exAmoOp    = WireDefault(0.U(2.W))
  val exMemSz    = WireDefault(3.U(2.W))
  val exMemSgn   = WireDefault(false.B)
  val exMemAdr   = WireDefault(0.U(64.W))
  val exMemWdat  = WireDefault(rdV)
  val exIsBr     = WireDefault(false.B)
  val exBrTaken  = WireDefault(false.B)
  val exBrTgt    = WireDefault(exPc + 4.U)
  val exDoHalt   = WireDefault(false.B)
  val exIsSys    = WireDefault(false.B)
  val exIsErtn   = WireDefault(false.B)
  val exIsMulDiv = WireDefault(false.B)
  val exMdVal    = WireDefault(0.U(64.W))
  val exSysFlush = WireDefault(false.B)

  def readCsr(id: UInt): UInt = MuxLookup(id, 0.U(64.W))(Seq(
    0x000.U -> crmd,
    0x001.U -> prmd,
    0x004.U -> ecfg,
    0x005.U -> estat,
    0x006.U -> era,
    0x007.U -> badv,
    0x00C.U -> eentry,
    0x019.U -> pgdl,
    0x01C.U -> pwcl,
    0x030.U -> save0,
    0x180.U -> dmw0
  ))

  when(exValid) {
    // 1. Privileged / CSR / ERTN / INVTLB / BREAK / SYSCALL / DBAR / IBAR
    when(ins(31, 15) === 0x00054.U) {
      exDoHalt := true.B // BREAK
    }.elsewhen(ins(31, 15) === 0x00056.U) {
      exIsSys := true.B // SYSCALL
    }.elsewhen(ins === 0x06483800L.U) {
      exIsErtn := true.B // ERTN
    }.elsewhen(ins(31, 15) === 0x00C93.U) {
      tlbiPulse := !memStall && !mdBusy
      exSysFlush := true.B // INVTLB
    }.elsewhen(ins(31, 15) === 0x070E4.U || ins(31, 15) === 0x070E5.U) {
      // DBAR / IBAR
    }.elsewhen(ins(31, 24) === 0x04.U) {
      // CSRRD / CSRWR / CSRXCHG
      val csrId = ins(23, 10)
      val oldV  = readCsr(csrId)
      val newV  = Mux(rj === 1.U, rdV, (oldV & ~rjV) | (rdV & rjV))
      exWbEn  := true.B
      exWbVal := oldV
      when(rj =/= 0.U && !memStall && !mdBusy) {
        switch(csrId) {
          is(0x000.U) { crmd   := newV; exSysFlush := true.B }
          is(0x001.U) { prmd   := newV }
          is(0x004.U) { ecfg   := newV }
          is(0x005.U) { estat  := newV }
          is(0x006.U) { era    := newV }
          is(0x007.U) { badv   := newV }
          is(0x00C.U) { eentry := newV }
          is(0x019.U) { pgdl   := newV; exSysFlush := true.B }
          is(0x01C.U) { pwcl   := newV }
          is(0x030.U) { save0  := newV }
          is(0x180.U) { dmw0   := newV; exSysFlush := true.B }
        }
      }
    // 2. 2R sign-extend (EXT.W.H / EXT.W.B)
    }.elsewhen(ins(31, 10) === 0x000016.U) {
      exWbEn := true.B; exWbVal := sext(rjV(15, 0), 16)
    }.elsewhen(ins(31, 10) === 0x000017.U) {
      exWbEn := true.B; exWbVal := sext(rjV(7, 0), 8)
    // 3. ALSL.W / ALSL.WU / ALSL.D
    }.elsewhen(ins(31, 17) === 0x0002.U) {
      val sa = ins(16, 15) +& 1.U
      exWbEn := true.B; exWbVal := sext32((rjV << sa) + rkV)
    }.elsewhen(ins(31, 17) === 0x0003.U) {
      val sa = ins(16, 15) +& 1.U
      exWbEn := true.B; exWbVal := zext32((rjV << sa) + rkV)
    }.elsewhen(ins(31, 17) === 0x0016.U) {
      val sa = ins(16, 15) +& 1.U
      exWbEn := true.B; exWbVal := (rjV << sa) + rkV
    // 4. 3R ALU / Shifts / MulDiv
    }.elsewhen(ins(31, 20) === 0x001.U || ins(31, 20) === 0x002.U) {
      val op17 = ins(31, 15)
      val wSh  = rkV(4, 0)
      val dSh  = rkV(5, 0)
      when(op17 >= 0x00038.U && op17 <= 0x00047.U) {
        exIsMulDiv := true.B
        exWbEn     := true.B
        val prodW  = (rjV(31, 0) * rkV(31, 0))(31, 0)
        val prodD  = (rjV * rkV)(63, 0)
        val prodHs = (rjV.asSInt * rkV.asSInt).asUInt(127, 64)
        val prodHu = (rjV * rkV)(127, 64)
        val a32u = rjV(31, 0); val b32u = rkV(31, 0)
        val a32s = rjV(31, 0).asSInt; val b32s = rkV(31, 0).asSInt
        val qWs  = Mux(b32u === 0.U, 0.U(32.W), (a32s / b32s).asUInt(31, 0))
        val rWs  = Mux(b32u === 0.U, 0.U(32.W), (a32s % b32s).asUInt(31, 0))
        val qWu  = Mux(b32u === 0.U, 0.U(32.W), (a32u / b32u)(31, 0))
        val rWu  = Mux(b32u === 0.U, 0.U(32.W), (a32u % b32u)(31, 0))
        val qDs  = Mux(rkV === 0.U, 0.U(64.W), (rjV.asSInt / rkV.asSInt).asUInt)
        val rDs  = Mux(rkV === 0.U, 0.U(64.W), (rjV.asSInt % rkV.asSInt).asUInt)
        val qDu  = Mux(rkV === 0.U, 0.U(64.W), rjV / rkV)
        val rDu  = Mux(rkV === 0.U, 0.U(64.W), rjV % rkV)
        exMdVal := MuxLookup(op17, prodD)(Seq(
          0x00038.U -> sext32(prodW),
          0x00039.U -> sext32((a32s * b32s).asUInt(63, 32)),
          0x0003A.U -> sext32((a32u * b32u)(63, 32)),
          0x0003B.U -> prodD,
          0x0003C.U -> prodHs,
          0x0003D.U -> prodHu,
          0x0003E.U -> (a32s * b32s).asUInt,
          0x0003F.U -> (a32u * b32u),
          0x00040.U -> sext32(qWs),
          0x00041.U -> sext32(rWs),
          0x00042.U -> sext32(qWu),
          0x00043.U -> sext32(rWu),
          0x00044.U -> qDs,
          0x00045.U -> rDs,
          0x00046.U -> qDu,
          0x00047.U -> rDu
        ))
        exWbVal := exMdVal
      }.otherwise {
        exWbEn := true.B
        exWbVal := MuxLookup(op17, 0.U(64.W))(Seq(
          0x00020.U -> sext32(rjV(31, 0) + rkV(31, 0)),
          0x00021.U -> (rjV + rkV),
          0x00022.U -> sext32(rjV(31, 0) - rkV(31, 0)),
          0x00023.U -> (rjV - rkV),
          0x00024.U -> Mux(rjV.asSInt < rkV.asSInt, 1.U, 0.U),
          0x00025.U -> Mux(rjV < rkV, 1.U, 0.U),
          0x00026.U -> Mux(rkV === 0.U, 0.U, rjV),
          0x00027.U -> Mux(rkV =/= 0.U, 0.U, rjV),
          0x00028.U -> ~(rjV | rkV),
          0x00029.U -> (rjV & rkV),
          0x0002A.U -> (rjV | rkV),
          0x0002B.U -> (rjV ^ rkV),
          0x0002C.U -> (rjV | ~rkV),
          0x0002D.U -> (rjV & ~rkV),
          0x0002E.U -> sext32((rjV(31, 0) << wSh)(31, 0)),
          0x0002F.U -> sext32(rjV(31, 0) >> wSh),
          0x00030.U -> sext32((rjV(31, 0).asSInt >> wSh).asUInt),
          0x00031.U -> (rjV << dSh),
          0x00032.U -> (rjV >> dSh),
          0x00033.U -> (rjV.asSInt >> dSh).asUInt,
          0x00036.U -> sext32((rjV(31, 0) >> wSh) | (rjV(31, 0) << (32.U - wSh))(31, 0)),
          0x00037.U -> ((rjV >> dSh) | (rjV << (64.U - dSh)))
        ))
      }
    // 5. Shift immediates (SLLI/SRLI/SRAI/ROTRI .W/.D)
    }.elsewhen(ins(31, 15) === 0x00081.U) {
      exWbEn := true.B; exWbVal := sext32((rjV(31, 0) << ins(14, 10))(31, 0))
    }.elsewhen(ins(31, 16) === 0x0041.U) {
      exWbEn := true.B; exWbVal := rjV << ins(15, 10)
    }.elsewhen(ins(31, 15) === 0x00089.U) {
      exWbEn := true.B; exWbVal := sext32(rjV(31, 0) >> ins(14, 10))
    }.elsewhen(ins(31, 16) === 0x0045.U) {
      exWbEn := true.B; exWbVal := rjV >> ins(15, 10)
    }.elsewhen(ins(31, 15) === 0x00091.U) {
      exWbEn := true.B; exWbVal := sext32((rjV(31, 0).asSInt >> ins(14, 10)).asUInt)
    }.elsewhen(ins(31, 16) === 0x0049.U) {
      exWbEn := true.B; exWbVal := (rjV.asSInt >> ins(15, 10)).asUInt
    }.elsewhen(ins(31, 15) === 0x00099.U) {
      val s = ins(14, 10)
      exWbEn := true.B; exWbVal := sext32((rjV(31, 0) >> s) | (rjV(31, 0) << (32.U - s))(31, 0))
    }.elsewhen(ins(31, 16) === 0x004D.U) {
      val s = ins(15, 10)
      exWbEn := true.B; exWbVal := (rjV >> s) | (rjV << (64.U - s))
    // 6. Bitfield BSTRINS/BSTRPICK (.W / .D)
    }.elsewhen(ins(31, 21) === "b00000000011".U) {
      val msb = ins(20, 16); val lsb = ins(14, 10); val len = msb - lsb + 1.U
      val msk = ((1.U(33.W) << len)(31, 0) - 1.U)
      exWbEn := true.B
      when(ins(15)) {
        // BSTRPICK.W
        exWbVal := zext32((rjV(31, 0) >> lsb) & msk)
      }.otherwise {
        // BSTRINS.W
        val clr = ~(msk << lsb)(31, 0)
        val insV = ((rjV(31, 0) & msk) << lsb)(31, 0)
        exWbVal := sext32((rdV(31, 0) & clr) | insV)
      }
    }.elsewhen(ins(31, 22) === "b0000000010".U) {
      // BSTRINS.D
      val msb = ins(21, 16); val lsb = ins(15, 10); val len = msb - lsb + 1.U
      val msk = Mux(len === 64.U, ~0.U(64.W), (1.U(65.W) << len)(63, 0) - 1.U)
      exWbEn := true.B; exWbVal := (rdV & ~(msk << lsb)) | ((rjV & msk) << lsb)
    }.elsewhen(ins(31, 22) === "b0000000011".U) {
      // BSTRPICK.D
      val msb = ins(21, 16); val lsb = ins(15, 10); val len = msb - lsb + 1.U
      val msk = Mux(len === 64.U, ~0.U(64.W), (1.U(65.W) << len)(63, 0) - 1.U)
      exWbEn := true.B; exWbVal := (rjV >> lsb) & msk
    // 7. Immediate ALU & Upper/PC-rel
    }.elsewhen(ins(31, 22) === 0x008.U) {
      exWbEn := true.B; exWbVal := Mux(rjV.asSInt < si12.asSInt, 1.U, 0.U)
    }.elsewhen(ins(31, 22) === 0x009.U) {
      exWbEn := true.B; exWbVal := Mux(rjV < si12, 1.U, 0.U)
    }.elsewhen(ins(31, 22) === 0x00A.U) {
      exWbEn := true.B; exWbVal := sext32(rjV(31, 0) + si12(31, 0))
    }.elsewhen(ins(31, 22) === 0x00B.U) {
      exWbEn := true.B; exWbVal := rjV + si12
    }.elsewhen(ins(31, 22) === 0x00C.U) {
      exWbEn := true.B; exWbVal := Cat(ins(21, 10), rjV(51, 0))
    }.elsewhen(ins(31, 22) === 0x00D.U) {
      exWbEn := true.B; exWbVal := rjV & ui12
    }.elsewhen(ins(31, 22) === 0x00E.U) {
      exWbEn := true.B; exWbVal := rjV | ui12
    }.elsewhen(ins(31, 22) === 0x00F.U) {
      exWbEn := true.B; exWbVal := rjV ^ ui12
    }.elsewhen(ins(31, 26) === 0x04.U) {
      exWbEn := true.B; exWbVal := rjV + (si16 << 16) // ADDU16I.D
    }.elsewhen(ins(31, 25) === 0x0A.U) {
      exWbEn := true.B; exWbVal := sext(Cat(ins(24, 5), 0.U(12.W)), 32) // LU12I.W
    }.elsewhen(ins(31, 25) === 0x0B.U) {
      exWbEn := true.B; exWbVal := Cat(sext(ins(24, 5), 20)(31, 0), rdV(31, 0)) // LU32I.D
    }.elsewhen(ins(31, 25) === 0x0C.U) {
      exWbEn := true.B; exWbVal := exPc + (si20 << 2) // PCADDI
    }.elsewhen(ins(31, 25) === 0x0D.U) {
      exWbEn := true.B; exWbVal := Cat((exPc + (si20 << 12))(63, 12), 0.U(12.W)) // PCALAU12I
    }.elsewhen(ins(31, 25) === 0x0E.U) {
      exWbEn := true.B; exWbVal := exPc + (si20 << 12) // PCADDU12I
    }.elsewhen(ins(31, 25) === 0x0F.U) {
      exWbEn := true.B; exWbVal := exPc + (si20 << 18) // PCADDU18I
    // 8. LAM Atomics (AMSWAP.D / AMADD.D / AMSWAP_DB.D / AMADD_DB.D)
    }.elsewhen(ins(31, 15) === 0x070C1.U || ins(31, 15) === 0x070C3.U ||
               ins(31, 15) === 0x070D3.U || ins(31, 15) === 0x070D5.U) {
      val isAdd = (ins(31, 15) === 0x070C3.U) || (ins(31, 15) === 0x070D5.U)
      exIsAmo   := true.B
      exAmoOp   := Mux(isAdd, 1.U(2.W), 2.U(2.W))
      exMemSz   := 3.U
      exMemAdr  := rjV
      exMemWdat := rkV
      exWbEn    := true.B
    // 9. Loads / Stores (offset si12, 14-bit ptr, indexed)
    }.elsewhen(ins(31, 22) >= 0x0A0.U && ins(31, 22) <= 0x0AA.U) {
      val mop = ins(25, 22)
      exMemAdr := rjV + si12
      when(mop >= 4.U && mop <= 7.U) {
        exIsSt := true.B; exMemSz := mop(1, 0); exMemWdat := rdV
      }.otherwise {
        exIsLd := true.B; exWbEn := true.B
        exMemSz  := mop(1, 0)
        exMemSgn := !mop(3)
      }
    }.elsewhen(ins(31, 24) >= 0x24.U && ins(31, 24) <= 0x27.U) {
      val isStP = ins(24)
      val isD   = ins(25)
      exMemAdr := rjV + (sext(ins(23, 10), 14) << 2)
      exMemSz  := Mux(isD, 3.U, 2.U)
      exMemSgn := !isD
      when(isStP) { exIsSt := true.B; exMemWdat := rdV }.otherwise { exIsLd := true.B; exWbEn := true.B }
    }.elsewhen(ins(31, 21) === 0x1C0.U && ins(17, 15) === 0.U) {
      // LDX / STX (0x38000000..0x38280000)
      val sub = ins(20, 18)
      exMemAdr := rjV + rkV
      when(ins(21) === 0.U) {
        when(sub < 4.U) {
          exIsLd := true.B; exWbEn := true.B; exMemSz := sub(1, 0); exMemSgn := true.B
        }.otherwise {
          exIsSt := true.B; exMemSz := sub(1, 0); exMemWdat := rdV
        }
      }
    }.elsewhen(ins(31, 21) === 0x1C1.U && ins(17, 15) === 0.U) {
      // LDX.BU / LDX.HU / LDX.WU
      exMemAdr := rjV + rkV
      exIsLd := true.B; exWbEn := true.B; exMemSz := ins(19, 18); exMemSgn := false.B
    // 10. Branches & Jumps
    }.elsewhen(ins(31, 26) === 0x10.U || ins(31, 26) === 0x11.U) {
      val si21 = sext(Cat(ins(4, 0), ins(25, 10)), 21)
      exIsBr := true.B; exBrTgt := exPc + (si21 << 2)
      exBrTaken := Mux(ins(26), rjV =/= 0.U, rjV === 0.U) // BEQZ / BNEZ
    }.elsewhen(ins(31, 26) === 0x13.U) {
      exIsBr := true.B; exBrTaken := true.B; exBrTgt := rjV + (si16 << 2)
      exWbEn := true.B; exWbVal := exPc + 4.U // JIRL
    }.elsewhen(ins(31, 26) === 0x14.U) {
      exIsBr := true.B; exBrTaken := true.B; exBrTgt := exPc + (si26 << 2) // B
    }.elsewhen(ins(31, 26) === 0x15.U) {
      exIsBr := true.B; exBrTaken := true.B; exBrTgt := exPc + (si26 << 2)
      exWbEn := true.B; exWbRd := 1.U; exWbVal := exPc + 4.U // BL
    }.elsewhen(ins(31, 26) >= 0x16.U && ins(31, 26) <= 0x1B.U) {
      exIsBr := true.B; exBrTgt := exPc + (si16 << 2)
      exBrTaken := MuxLookup(ins(28, 26), false.B)(Seq(
        6.U -> (rjV === rdV),                  // BEQ
        7.U -> (rjV =/= rdV),                  // BNE
        0.U -> (rjV.asSInt < rdV.asSInt),      // BLT
        1.U -> (rjV.asSInt >= rdV.asSInt),     // BGE
        2.U -> (rjV < rdV),                    // BLTU
        3.U -> (rjV >= rdV)                    // BGEU
      ))
    }
  }

  // Multi-cycle MulDiv stall control
  val mdStart = exValid && exIsMulDiv && !mdBusy && !memStall && !memFaultTake
  val mdStall = exValid && exIsMulDiv && (!mdBusy || mdCnt =/= 3.U)
  when(mdStart) {
    mdBusy := true.B; mdCnt := 1.U; mdRes := exMdVal
  }.elsewhen(mdBusy) {
    when(mdCnt === 3.U) { mdBusy := false.B; mdCnt := 0.U }
    .otherwise { mdCnt := mdCnt + 1.U }
  }

  // Secondary dual-ALU lane evaluated in EX (exact same forwarding timing as lane 1!)
  val exDualRd = exInsn2(4, 0)
  val dRjV     = readReg(exInsn2(9, 5))
  val dRkV     = readReg(exInsn2(14, 10))
  val dSi12    = sext(exInsn2(21, 10), 12)
  val dIsAddi  = (exInsn2(31, 22) === 0x00B.U) || (exInsn2(31, 22) === 0x00A.U)
  val dIsW     = (exInsn2(31, 22) === 0x00A.U) || (exInsn2(31, 15) === 0x00020.U)
  val dSum     = Mux(dIsAddi, dRjV + dSi12, dRjV + dRkV)
  val exDualRes = Mux(dIsW, sext32(dSum), dSum)

  // Trap / IRQ / Redirect
  val irqEnabled = crmd(2) && !inTrap && (eentry =/= 0.U)
  val takeIrq    = active && io.extIrq && irqEnabled && !memStall && !mdStall && !memFaultTake && !exValid && !memValidR
  val takeSys    = exValid && exIsSys && !memStall && !mdStall && !memFaultTake
  val takeErtn   = exValid && exIsErtn && !memStall && !mdStall && !memFaultTake
  val brMispred  = exValid && (exIsBr || exSysFlush) && !memStall && !mdStall && !memFaultTake &&
                   ((exBrTaken =/= exPredTk) || (exBrTaken && exBrTgt =/= exPredTg) || exSysFlush)

  // Load-use interlock across both lanes
  val idRj = idInsn(9, 5); val idRk = idInsn(14, 10); val idRd = idInsn(4, 0)
  val id2Rj = idInsn2(9, 5); val id2Rk = idInsn2(14, 10)
  val loadUseHazard = exValid && (exIsLd || exIsAmo) && idValid &&
                      (exWbRd =/= 0.U) && (
                        exWbRd === idRj || exWbRd === idRk || exWbRd === idRd ||
                        (idDualV && (exWbRd === id2Rj || exWbRd === id2Rk))
                      )

  // Dual-issue eligibility (strictly hazard-free when cfg.issueWidth >= 2)
  val canDual = if (cfg.issueWidth >= 2) {
    val i1 = io.ifInsn; val i2 = io.ifInsn2
    val i1PureAlu = (i1(31, 22) === 0x00A.U || i1(31, 22) === 0x00B.U || i1(31, 22) === 0x00D.U ||
                     i1(31, 22) === 0x00E.U || i1(31, 22) === 0x00F.U || i1(31, 15) === 0x00021.U ||
                     i1(31, 15) === 0x00023.U || i1(31, 15) === 0x00029.U || i1(31, 15) === 0x0002A.U ||
                     i1(31, 15) === 0x0002B.U) && (i1(4, 0) =/= 0.U)
    val i2IsAddi  = (i2(31, 22) === 0x00A.U || i2(31, 22) === 0x00B.U) && (i2(4, 0) =/= 0.U)
    val i2IsAdd   = (i2(31, 15) === 0x00020.U || i2(31, 15) === 0x00021.U) && (i2(4, 0) =/= 0.U)
    val i1Rd = i1(4, 0); val i2Rj = i2(9, 5); val i2Rk = i2(14, 10); val i2Rd = i2(4, 0)
    val noDepI1 = (i2Rj =/= i1Rd) && (i2IsAddi || i2Rk =/= i1Rd) && (i2Rd =/= i1Rd)
    (pc(2) === 0.U) && i1PureAlu && (i2IsAddi || i2IsAdd) && noDepI1
  } else false.B

  // WB register file write
  when(wbValidR) {
    cmtCnt := cmtCnt + Mux(wbDualR, 2.U, 1.U)
    when(wbDualR) { dualCnt := dualCnt + 1.U }
    when(wbEnR && wbRdR =/= 0.U) { r(wbRdR) := wbDataR }
    when(wb2EnR && wbRd2R =/= 0.U) { r(wbRd2R) := wbData2R }
  }

  // MEM -> WB & Traps
  when(memFaultTake) {
    era     := memPcR
    badv    := memAddrR
    estat   := Cat(0.U(42.W), io.memEcode, 0.U(16.W)) // ESTAT.Ecode at bits [21:16]
    prmd    := crmd(2, 0)
    crmd    := crmd & ~4.U(64.W)
    inTrap  := true.B
    trapCnt := trapCnt + 1.U
    pc      := eentry
    memValidR := false.B; exValid := false.B; idValid := false.B; wbValidR := false.B
  }.elsewhen(!memStall) {
    when(memValidR && memHaltR) {
      halted := true.B; wbValidR := false.B
    }.otherwise {
      wbValidR := memValidR
      wbEnR    := memWbEn
      wbRdR    := memRdR
      wbDataR  := Mux(memIsLd || memIsAmo, ldFinal, memAluRes)
      wb2EnR   := memWb2En
      wbRd2R   := memRd2R
      wbData2R := memVal2R
      wbDualR  := memDualR
    }

    when(takeSys) {
      era     := exPc + 4.U
      estat   := Cat(0.U(42.W), 0x0B.U(6.W), 0.U(16.W))
      prmd    := crmd(2, 0)
      crmd    := crmd & ~4.U(64.W)
      inTrap  := true.B
      trapCnt := trapCnt + 1.U
      pc      := eentry
      memValidR := false.B; exValid := false.B; idValid := false.B
    }.elsewhen(takeErtn) {
      inTrap := false.B
      crmd   := Cat(crmd(63, 3), prmd(2, 0))
      pc     := era
      memValidR := false.B; exValid := false.B; idValid := false.B
    }.elsewhen(takeIrq) {
      era     := pc
      estat   := 0x00000004L.U(64.W) // ESTAT.IS[2] = HWI0, Ecode=0
      prmd    := crmd(2, 0)
      crmd    := crmd & ~4.U(64.W)
      inTrap  := true.B
      trapCnt := trapCnt + 1.U
      pc      := eentry
      memValidR := false.B; exValid := false.B; idValid := false.B
    }.elsewhen(!mdStall) {
      memValidR := exValid
      memPcR    := exPc
      memIsLd   := exIsLd
      memIsSt   := exIsSt
      memIsAmo  := exIsAmo
      memAmoOpR := exAmoOp
      memSize   := exMemSz
      memSign   := exMemSgn
      memAddrR  := exMemAdr
      memWdatR  := exMemWdat
      memWbEn   := exWbEn
      memRdR    := exWbRd
      memAluRes := Mux(exIsMulDiv, mdRes, exWbVal)
      memWb2En  := exDualV
      memRd2R   := exDualRd
      memVal2R  := exDualRes
      memDualR  := exDualV
      memHaltR  := exDoHalt

      when(exValid && exIsBr) {
        val bi = exPc(4, 2)
        btbV(bi)   := true.B
        btbTag(bi) := exPc(20, 5)
        btbTgt(bi) := exBrTgt
        when(exBrTaken && btbCtr(bi) =/= 3.U) { btbCtr(bi) := btbCtr(bi) + 1.U }
        when(!exBrTaken && btbCtr(bi) =/= 0.U) { btbCtr(bi) := btbCtr(bi) - 1.U }
      }

      when(brMispred) {
        pc      := Mux(exSysFlush, exPc + 4.U, Mux(exBrTaken, exBrTgt, exPc + 4.U))
        exValid := false.B
        idValid := false.B
      }.elsewhen(loadUseHazard) {
        exValid := false.B
      }.otherwise {
        exValid  := idValid
        exPc     := idPc
        exInsn   := idInsn
        exPredTk := idPredTk
        exPredTg := idPredTg
        exDualV  := idDualV
        exInsn2  := idInsn2

        val bIdx = pc(4, 2)
        val bHit = btbV(bIdx) && btbTag(bIdx) === pc(20, 5)
        val pTk  = bHit && btbCtr(bIdx)(1)
        val pTg  = Mux(pTk, btbTgt(bIdx), pc + Mux(canDual, 8.U, 4.U))
        when(active && io.ifReady && !exDoHalt) {
          idValid  := true.B
          idPc     := pc
          idInsn   := io.ifInsn
          idPredTk := pTk
          idPredTg := pTg
          idDualV  := canDual && !pTk
          idInsn2  := io.ifInsn2
          pc       := pTg
        }.otherwise {
          idValid := false.B
        }
      }
    }
  }

  io.ifValid     := active && !loadUseHazard && !mdBusy
  io.ifVa        := pc
  io.mmuEn       := crmd(4) // CRMD.PG
  io.pgdl        := pgdl
  io.dmw0        := dmw0
  io.halted      := halted
  io.pcOut       := pc
  io.commitCount := cmtCnt
  io.dualCount   := dualCnt
  io.trapCount   := trapCnt
  io.r4Out       := r(4)
}
