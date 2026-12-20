package lacore.cfg

/// Clean-room parameterized LA32R / LA64 core configuration.
case class LaConfig(
  xlen: Int = 64,
  issueWidth: Int = 2,
  l1dWays: Int = 4,
  mshrs: Int = 2,
  busTimeoutCycles: Int = 64,
  extLam: Boolean = true,
  extFp: Boolean = true,
  extLsx: Boolean = true,
  extCrc: Boolean = true,
  extConstTime: Boolean = true,
  secdedEcc: Boolean = true,
  customSlots: Int = 3
) {
  require(xlen == 32 || xlen == 64, s"Invalid xlen=$xlen")
  require(issueWidth == 1 || issueWidth == 2, s"Invalid issueWidth=$issueWidth")
  require(l1dWays >= mshrs && (l1dWays & (l1dWays - 1)) == 0, "l1dWays must be pow2 >= mshrs")
  require(!(extLam && xlen != 64), "LAM atomics require LA64 (xlen=64)")
  require(customSlots >= 0 && customSlots <= 3, "customSlots out of range")
}

object LaConfig {
  def la32r: LaConfig = LaConfig(xlen = 32, issueWidth = 1, extLam = false, extLsx = false)
  def la64: LaConfig = LaConfig(xlen = 64, issueWidth = 2)
}
