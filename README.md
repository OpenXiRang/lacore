<div align="center">
  <h1>lacore</h1>
  <p><strong>LoongArch64 coherent 64-bit processor tile</strong></p>
  <p>Part of the OpenXiRang hardware ecosystem · Managed by XiRang</p>
</div><hr>
<p>Synthesizable LoongArch64 Chisel 7 coherent 5-stage processor tile (<code>LaCoreTile</code>) with parameterized <code>CohL1Cache</code> (<code>l1dWays</code> / <code>mshrs</code>), 3-level <code>PGDL</code>/<code>CRMD.PG</code> hardware PTW (<code>LaPtw</code>), LAM atomics (<code>AMADD_DB.D</code> / <code>AMSWAP_DB.D</code>), dual-ALU issue lane, and <code>CoreSocketIO</code>, verified against QEMU 10.2.1.</p>
<ul>
  <li><code>ran test lacore</code></li>
  <li><code>python3 htest/c_kernel_ptw_difftest.py</code></li>
</ul>
