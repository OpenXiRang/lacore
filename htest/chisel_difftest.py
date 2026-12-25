#!/usr/bin/env python3
"""Differential test: Chisel LaIsaPipeline RTL vs qemu-system-loongarch64 10.2.1."""
import os, re, socket, subprocess, sys, tempfile, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RTL = ROOT / "rtl" / "LaIsaPipeline.sv"

ASM = r'''
.globl _start
_start:
    addi.d $r4, $r0, 42
    addi.d $r5, $r0, 17
    add.d  $r6, $r4, $r5
    sub.d  $r7, $r6, $r5
    and    $r8, $r4, $r5
    or     $r9, $r4, $r5
    xor    $r10, $r4, $r5
    mul.d  $r11, $r4, $r5
    lu12i.w $r12, 0x200
    st.d   $r11, $r12, 0
    ld.d   $r13, $r12, 0
    beq    $r4, $r4, br_ok
    addi.d $r14, $r0, 99
br_ok:
    bne    $r4, $r5, br2_ok
    addi.d $r14, $r0, 88
br2_ok:
    addi.d $r15, $r0, 123
    break  0
'''
LDS = "OUTPUT_ARCH(loongarch)\nENTRY(_start)\nSECTIONS { . = 0x1c000000; .text : { *(.text*) } }\n"
TB = r'''
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <vector>
#include "VLaIsaPipeline.h"
#include "verilated.h"
static constexpr uint64_t BASE = 0x1c000000ULL;
static constexpr size_t SZ = 0x20000;
int main(int argc, char** argv) {
    Verilated::commandArgs(argc, argv);
    std::vector<uint8_t> mem(SZ, 0);
    std::ifstream f(argv[1], std::ios::binary);
    f.read(reinterpret_cast<char*>(mem.data()), SZ);
    auto r32 = [&](uint64_t a){ uint32_t v=0; if (a>=BASE && a-BASE+4<=SZ) std::memcpy(&v, mem.data()+(a-BASE), 4); return v; };
    std::vector<uint8_t> dram(0x10000, 0);
    auto r64 = [&](uint64_t a){ uint64_t v=0; if (a>=0x200000ULL && a-0x200000ULL+8<=dram.size()) std::memcpy(&v, dram.data()+(a-0x200000ULL), 8); return v; };
    auto w64 = [&](uint64_t a, uint64_t d){ if (a>=0x200000ULL && a-0x200000ULL+8<=dram.size()) std::memcpy(dram.data()+(a-0x200000ULL), &d, 8); };
    VLaIsaPipeline dut;
    dut.clock=0; dut.reset=1; dut.io_resetVec=BASE; dut.io_runEn=0; dut.io_imemRdata=0; dut.io_dmemRdata=0;
    dut.io_timerIrq=0; dut.io_trapVecIn=0; dut.io_mmuEn=0; dut.io_tlbWrValid=0; dut.io_tlbWrIdx=0; dut.io_tlbWrVpn=0; dut.io_tlbWrPpn=0; dut.io_tlbWrRo=0;
    for(int i=0;i<4;i++){ dut.clock=0; dut.eval(); dut.clock=1; dut.eval(); }
    dut.reset=0; dut.io_runEn=1;
    uint64_t regs[32]={0};
    for(int c=0;c<100;c++){
        dut.clock=0; dut.eval();
        dut.io_imemRdata = r32(dut.io_imemAddr); dut.eval();
        if (dut.io_dmemValid) dut.io_dmemRdata = r64(dut.io_dmemAddr);
        dut.eval();
        if (dut.io_commitValid && dut.io_commitRd > 0) regs[dut.io_commitRd] = dut.io_commitWdata;
        if (dut.io_dmemValid && dut.io_dmemWrite) w64(dut.io_dmemAddr, dut.io_dmemWdata);
        dut.clock=1; dut.eval();
        if (dut.io_halted) break;
    }
    for(int i=4;i<=15;i++) std::printf("r%d=%016llx\n", i, (unsigned long long)regs[i]);
    return 0;
}
'''

def qemu_regs(binf: Path) -> dict[int, int]:
    with tempfile.TemporaryDirectory() as qt:
        sock = f"{qt}/m.sock"
        p = subprocess.Popen(
            ["qemu-system-loongarch64", "-M", "virt", "-cpu", "la464", "-bios", str(binf),
             "-display", "none", "-serial", "none", "-monitor", f"unix:{sock},server,nowait"],
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
        )
        try:
            for _ in range(40):
                if Path(sock).exists(): break
                time.sleep(0.05)
            s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            s.connect(sock); s.settimeout(1.0); s.recv(4096)
            out = ""; prev = None
            for _ in range(30):
                time.sleep(0.1)
                s.sendall(b"info registers\n"); time.sleep(0.05)
                cur = s.recv(16384).decode(errors="replace")
                if re.search(r"\br4\s+(?!0000000000000000)[0-9a-f]{16}", cur) and cur == prev:
                    out = cur; break
                if re.search(r"\br4\s+(?!0000000000000000)[0-9a-f]{16}", cur):
                    out = cur
                prev = cur
            s.sendall(b"q\n"); s.close()
        finally:
            p.terminate()
            try: p.wait(timeout=2)
            except Exception: p.kill()
    return {int(m.group(1)): int(m.group(2), 16) for m in re.finditer(r"\br(\d+)\s+([0-9a-f]{16})", out)}

def main() -> int:
    with tempfile.TemporaryDirectory() as td:
        t = Path(td)
        (t/"p.S").write_text(ASM)
        (t/"q.S").write_text(ASM.replace("break  0", "b      ."))
        (t/"l.ld").write_text(LDS)
        (t/"tb.cpp").write_text(TB)
        for nm in ("p", "q"):
            subprocess.run(["loongarch64-linux-gnu-gcc", "-nostdlib", "-T", str(t/"l.ld"), str(t/f"{nm}.S"), "-o", str(t/f"{nm}.elf")], check=True)
            subprocess.run(["loongarch64-linux-gnu-objcopy", "-O", "binary", str(t/f"{nm}.elf"), str(t/f"{nm}.bin")], check=True)
        env = os.environ.copy()
        env["PATH"] = f"{Path.home() / 'tools/oss-cad-suite/bin'}:{env['PATH']}" if (Path.home() / "tools/oss-cad-suite/bin").is_dir() else env['PATH']
        subprocess.run(["verilator", "--cc", "--exe", "--build", "-j", "4", "-Wno-fatal",
                        "--Mdir", str(t/"obj"), str(RTL), str(t/"tb.cpp"), "-o", "sim"],
                       env=env, check=True, stdout=subprocess.DEVNULL)
        rtl_txt = subprocess.check_output([str(t/"obj/sim"), str(t/"p.bin")], text=True)
        rtl = {int(m.group(1)): int(m.group(2), 16) for m in re.finditer(r"r(\d+)=([0-9a-f]{16})", rtl_txt)}
        q = qemu_regs(t/"q.bin")
        for r in range(4, 16):
            if rtl.get(r) != q.get(r):
                print(f"MISMATCH r{r}: RTL={rtl.get(r):#x} QEMU={q.get(r):#x}")
                return 1
        print("LACORE_CHISEL_QEMU_DIFFTEST_PASS (12/12 GPRs exact match)")
        return 0

if __name__ == "__main__":
    sys.exit(main())
