#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
O=$(realpath -m "${1:-build/verify}")
rm -rf "$O"; mkdir -p "$O"
verilator --binary --assert -Wall -Wno-DECLFILENAME -Wno-UNUSEDSIGNAL -Mdir "$O/obj" --top-module lacore_tb rtl/lacore_top.sv htest/lacore_tb.sv
"$O/obj/Vlacore_tb" | tee "$O/verify.log"
grep -q '^PASS lacore:' "$O/verify.log"
