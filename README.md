<div align="center">

<h1>lacore</h1>

<a href="https://github.com/OpenXiRang/xrspec"><img alt="spec" src="https://img.shields.io/badge/spec-v2.0.0-4C6A92?style=flat-square"></a>
<img alt="lang" src="https://img.shields.io/badge/lang-Chisel%207-4C6A92?style=flat-square">
<a href="LICENSE-MIT"><img alt="MIT" src="https://img.shields.io/badge/MIT-5E81AC?style=flat-square"></a>
<a href="LICENSE-APACHE"><img alt="Apache-2.0" src="https://img.shields.io/badge/Apache--2.0-6D8CB5?style=flat-square"></a>
<a href="LICENSE-MULAN"><img alt="MulanPSL-2.0" src="https://img.shields.io/badge/MulanPSL--2.0-8FC6D6?style=flat-square"></a>

<sub>LoongArch64 coherent 64-bit processor tile.</sub>

</div>

<hr>

### Architecture

Synthesizable LoongArch64 Chisel 7 coherent 5-stage processor tile (`LaCoreTile`) with parameterized `CoreTier` `CohL1Cache` (`l1dWays` / `mshrs`), 3-level `PGDL`/`CRMD.PG` hardware PTW (`LaPtw`), LAM atomics (`AMADD_DB.D` / `AMSWAP_DB.D`), dual-ALU issue lane, zero Verilator 5.053 `-Wall` warnings (split-SV), and `CoreSocketIO`, verified lockstep against QEMU 10.2.1.

### Usage

```console
$ ran lint lacore
$ ran test lacore
$ python3 htest/c_kernel_ptw_difftest.py
```

<hr>

### License

Licensed under [MIT](LICENSE-MIT), [Apache-2.0](LICENSE-APACHE), or [MulanPSL-2.0](LICENSE-MULAN).
