package lacore.pipe

import chisel3._
import _root_.circt.stage.ChiselStage
import java.nio.file.{Files, Paths}

/// Clean-room LA64/LA32R pipeline with PLV0/PLV3, SYSCALL/ERTN, 4-entry page TLB, fault trap, and timer IRQ.
class LaIsaPipeline extends Module {
  val io = IO(new Bundle {
    val resetVec    = Input(UInt(64.W))
    val runEn       = Input(Bool())
    val imemAddr    = Output(UInt(64.W))
    val imemRdata   = Input(UInt(32.W))
    val dmemValid   = Output(Bool())
    val dmemWrite   = Output(Bool())
    val dmemAddr    = Output(UInt(64.W))
    val dmemWdata   = Output(UInt(64.W))
    val dmemRdata   = Input(UInt(64.W))
    val halted      = Output(Bool())
    val commitValid = Output(Bool())
    val commitPc    = Output(UInt(64.W))
    val commitRd    = Output(UInt(5.W))
    val commitWdata = Output(UInt(64.W))
    val timerIrq    = Input(Bool())
    val trapVecIn   = Input(UInt(64.W))
    val mmuEn       = Input(Bool())
    val tlbWrValid  = Input(Bool())
    val tlbWrIdx    = Input(UInt(2.W))
    val tlbWrVpn    = Input(UInt(52.W))
    val tlbWrPpn    = Input(UInt(52.W))
    val tlbWrRo     = Input(Bool())
    val privLevel   = Output(UInt(2.W))
    val trapValid   = Output(Bool())
    val trapCause   = Output(UInt(8.W))
    val epcOut      = Output(UInt(64.W))
  })
  val pc = RegInit(0x1c000000L.U(64.W))
  val booted = RegInit(false.B)
  val halted = RegInit(false.B)
  val r = RegInit(VecInit(Seq.fill(32)(0.U(64.W))))
  val plv = RegInit(3.U(2.W))        // 0=PLV0 (kernel), 3=PLV3 (user)
  val era = RegInit(0.U(64.W))
  val estat = RegInit(0.U(8.W))
  val savedPlv = RegInit(3.U(2.W))
  val inHandler = RegInit(false.B)

  val tlbV = RegInit(VecInit(Seq.fill(4)(false.B)))
  val tlbVpn = RegInit(VecInit(Seq.fill(4)(0.U(52.W))))
  val tlbPpn = RegInit(VecInit(Seq.fill(4)(0.U(52.W))))
  val tlbRo = RegInit(VecInit(Seq.fill(4)(false.B)))
  when(io.tlbWrValid) {
    tlbV(io.tlbWrIdx) := true.B
    tlbVpn(io.tlbWrIdx) := io.tlbWrVpn
    tlbPpn(io.tlbWrIdx) := io.tlbWrPpn
    tlbRo(io.tlbWrIdx) := io.tlbWrRo
  }

  val insn = io.imemRdata
  val rd = insn(4, 0); val rj = insn(9, 5); val rk = insn(14, 10)
  val rv = (i: UInt) => Mux(i === 0.U, 0.U(64.W), r(i))
  val rjV = rv(rj); val rkV = rv(rk); val rdV = rv(rd)
  val si12 = chisel3.util.Cat(Mux(insn(21), chisel3.util.Fill(52, 1.U(1.W)), 0.U(52.W)), insn(21, 10))
  val ui12 = chisel3.util.Cat(0.U(52.W), insn(21, 10))

  val active = io.runEn && booted && !halted
  when(!booted && io.runEn) { pc := io.resetVec; booted := true.B }

  val nextPc = WireDefault(pc + 4.U)
  val wbEn = WireDefault(false.B); val wbD = WireDefault(0.U(64.W))
  val dVal = WireDefault(false.B); val dWr = WireDefault(false.B)
  val dAddr = WireDefault(0.U(64.W)); val dWdat = WireDefault(0.U(64.W))
  val doHalt = WireDefault(false.B)
  val isSyscall = WireDefault(false.B)
  val isErtn = WireDefault(false.B)

  when(insn(31, 15) === "b00000000001010100".U) { doHalt := true.B }                              // BREAK
  .elsewhen(insn(31, 15) === "b00000000001010110".U) { isSyscall := true.B }                        // SYSCALL
  .elsewhen(insn === "h06483800".U) { isErtn := true.B }                                            // ERTN
  .elsewhen(insn(31, 22) === "b0000001010".U) { wbEn := true.B; wbD := rjV + si12 }                // ADDI.W
  .elsewhen(insn(31, 22) === "b0000001011".U) { wbEn := true.B; wbD := rjV + si12 }                // ADDI.D
  .elsewhen(insn(31, 22) === "b0000001110".U) { wbEn := true.B; wbD := rjV | ui12 }                // ORI
  .elsewhen(insn(31, 22) === "b0000001101".U) { wbEn := true.B; wbD := rjV & ui12 }                // ANDI
  .elsewhen(insn(31, 25) === "b0001010".U) {                                                       // LU12I.W
    val si20 = chisel3.util.Cat(Mux(insn(24), chisel3.util.Fill(32, 1.U(1.W)), 0.U(32.W)), insn(24, 5), 0.U(12.W))
    wbEn := true.B; wbD := si20
  }.elsewhen(insn(31, 15) === "b00000000000100000".U) { wbEn := true.B; wbD := rjV + rkV }         // ADD.W
  .elsewhen(insn(31, 15) === "b00000000000100001".U) { wbEn := true.B; wbD := rjV + rkV }          // ADD.D
  .elsewhen(insn(31, 15) === "b00000000000100011".U) { wbEn := true.B; wbD := rjV - rkV }          // SUB.D
  .elsewhen(insn(31, 15) === "b00000000000101001".U) { wbEn := true.B; wbD := rjV & rkV }          // AND
  .elsewhen(insn(31, 15) === "b00000000000101010".U) { wbEn := true.B; wbD := rjV | rkV }          // OR
  .elsewhen(insn(31, 15) === "b00000000000101011".U) { wbEn := true.B; wbD := rjV ^ rkV }          // XOR
  .elsewhen(insn(31, 15) === "b00000000000111011".U) { wbEn := true.B; wbD := (rjV * rkV)(63, 0) } // MUL.D
  .elsewhen(insn(31, 22) === "b0010100111".U) {                                                    // ST.D
    dVal := active; dWr := true.B; dAddr := rjV + si12; dWdat := rdV
  }.elsewhen(insn(31, 22) === "b0010100011".U) {                                                   // LD.D
    dVal := active; dAddr := rjV + si12; wbEn := true.B; wbD := io.dmemRdata
  }.elsewhen(insn(31, 26) === "b010110".U) {                                                       // BEQ
    val off = chisel3.util.Cat(Mux(insn(25), chisel3.util.Fill(46, 1.U(1.W)), 0.U(46.W)), insn(25, 10), 0.U(2.W))
    when(rjV === rdV) { nextPc := pc + off }
  }.elsewhen(insn(31, 26) === "b010111".U) {                                                       // BNE
    val off = chisel3.util.Cat(Mux(insn(25), chisel3.util.Fill(46, 1.U(1.W)), 0.U(46.W)), insn(25, 10), 0.U(2.W))
    when(rjV =/= rdV) { nextPc := pc + off }
  }

  val hits = (0 until 4).map(i => tlbV(i) && tlbVpn(i) === dAddr(63, 12))
  val tlbHit = hits.reduce(_ || _)
  val tlbPpnHit = chisel3.util.Mux1H(hits, tlbPpn)
  val tlbRoHit = chisel3.util.Mux1H(hits, tlbRo)
  val physAddr = Mux(io.mmuEn, chisel3.util.Cat(tlbPpnHit, dAddr(11, 0)), dAddr)
  val pfUnmapped = io.mmuEn && dVal && !tlbHit
  val pfRo = io.mmuEn && dVal && tlbHit && dWr && tlbRoHit
  val takeIrq = active && !doHalt && !isErtn && io.timerIrq && !inHandler && (io.trapVecIn =/= 0.U)
  val takeTrap = active && !doHalt && (takeIrq || isSyscall || pfUnmapped || pfRo) && (io.trapVecIn =/= 0.U)
  val causeW = Mux(takeIrq, 7.U(8.W), Mux(pfUnmapped, 2.U(8.W), Mux(pfRo, 3.U(8.W), 1.U(8.W))))

  when(active) {
    when(doHalt) { halted := true.B }
    .elsewhen(takeTrap) {
      era := Mux(isSyscall, pc + 4.U, pc)
      estat := causeW
      savedPlv := plv
      plv := 0.U
      inHandler := true.B
      pc := io.trapVecIn
    }.elsewhen(isErtn) {
      plv := savedPlv
      inHandler := false.B
      pc := era
    }.otherwise { pc := nextPc; when(wbEn && rd =/= 0.U) { r(rd) := wbD } }
  }
  io.imemAddr := pc
  io.dmemValid := dVal && !pfUnmapped && !pfRo
  io.dmemWrite := dWr && !pfUnmapped && !pfRo
  io.dmemAddr := physAddr
  io.dmemWdata := dWdat
  io.halted := halted
  io.commitValid := active && !doHalt && !takeTrap
  io.commitPc := pc
  io.commitRd := Mux(wbEn && !takeTrap, rd, 0.U)
  io.commitWdata := Mux(wbEn && rd =/= 0.U && !takeTrap, wbD, 0.U)
  io.privLevel := plv
  io.trapValid := takeTrap
  io.trapCause := Mux(takeTrap, causeW, estat)
  io.epcOut := era
}

object GenLaIsaPipeline extends App {
  val outDir = if (args.nonEmpty) args(0) else "../rtl"
  Files.createDirectories(Paths.get(outDir))
  val sv = ChiselStage.emitSystemVerilog(
    new LaIsaPipeline,
    firtoolOpts = Array("-disable-all-randomization", "-strip-debug-info", "--lowering-options=disallowLocalVariables,disallowPackedArrays", "-disable-layers=Verification")
  )
  val clean = "/* verilator lint_off DECLFILENAME */\n/* verilator lint_off UNUSEDSIGNAL */\n" +
    sv.linesIterator.filterNot(_.contains("layers-")).mkString("\n") +
    "\n/* verilator lint_on UNUSEDSIGNAL */\n/* verilator lint_on DECLFILENAME */\n"
  Files.writeString(Paths.get(outDir, "LaIsaPipeline.sv"), clean)
}
