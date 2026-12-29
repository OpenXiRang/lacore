package lacore.cfg

/// Clean-room parameterized LA32R / LA64 core configuration.
sealed trait CoreTier
object CoreTier {
  case object Tiny   extends CoreTier
  case object Little extends CoreTier
  case object Medium extends CoreTier
  case object Big    extends CoreTier
  case object Huge   extends CoreTier
}

final case class LaTransform(applyFn: LaConfig => LaConfig) {
  def apply(c: LaConfig): LaConfig = applyFn(c)
  def ++(next: LaTransform): LaTransform = LaTransform(c => next.applyFn(applyFn(c)))
}

case class LaConfig(
  tier: CoreTier = CoreTier.Big,
  targetMhz: Int = 150,
  pipeCuts: Boolean = true,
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
  customSlots: Int = 3,
  oooRobEntries: Int = 16,
  vlen: Int = 128,
  matrixTile: Int = 4,
  extHypervisor: Boolean = true
) {
  require(xlen == 32 || xlen == 64, s"Invalid xlen=$xlen")
  require(issueWidth >= 1 && issueWidth <= 4, s"Invalid issueWidth=$issueWidth")
  require(l1dWays >= mshrs && (l1dWays & (l1dWays - 1)) == 0, "l1dWays must be pow2 >= mshrs")
  require(!(extLam && xlen != 64), "LAM atomics require LA64 (xlen=64)")
  require(customSlots >= 0 && customSlots <= 3, "customSlots out of range")
  require(targetMhz >= 50 && targetMhz <= 3400, s"targetMhz=$targetMhz out of range")
  require(!(tier == CoreTier.Tiny && issueWidth > 1), "Tiny tier must be single-issue")
  require(oooRobEntries >= 8 && (oooRobEntries & (oooRobEntries - 1)) == 0, s"oooRobEntries must be pow2 >= 8")
  require(vlen == 128 || vlen == 256 || vlen == 512, s"Invalid vlen=$vlen")
  require(matrixTile == 2 || matrixTile == 4, s"Invalid matrixTile=$matrixTile")
  require(!(targetMhz > 200 && !pipeCuts), s"targetMhz=$targetMhz requires pipeCuts=true")
}

object LaConfig {
  def WithTier(t: CoreTier): LaTransform = LaTransform { c =>
    t match {
      case CoreTier.Tiny   => la32r.copy(tier = CoreTier.Tiny, issueWidth = 1, l1dWays = 2, mshrs = 1)
      case CoreTier.Little => la32r.copy(targetMhz = c.targetMhz, pipeCuts = c.targetMhz > 200 || c.pipeCuts)
      case CoreTier.Medium => la64.copy(tier = CoreTier.Medium, issueWidth = 2, l1dWays = 2, mshrs = 2, targetMhz = c.targetMhz)
      case CoreTier.Big    => la64.copy(targetMhz = c.targetMhz, pipeCuts = true)
      case CoreTier.Huge   => la64.copy(tier = CoreTier.Huge, issueWidth = 2, l1dWays = 8, mshrs = 4, targetMhz = math.max(c.targetMhz, 500), pipeCuts = true)
    }
  }
  def WithTargetMhz(mhz: Int): LaTransform = LaTransform { c =>
    c.copy(targetMhz = mhz, pipeCuts = c.pipeCuts || mhz > 200)
  }
  def la32r: LaConfig = LaConfig(tier = CoreTier.Little, targetMhz = 100, pipeCuts = false, xlen = 32, issueWidth = 1, extLam = false, extLsx = false)
  def la64: LaConfig = LaConfig(tier = CoreTier.Big, targetMhz = 150, pipeCuts = true, xlen = 64, issueWidth = 2)
}
