module lacore_sva (
  input logic        clk,
  input logic [63:0] sa, sb, da, db,
  input logic        start,
  input logic        mmu_en, ptw_tlbi, ptw_req_valid, ptw_req_write, ptw_mem_hit,
  input logic [63:0] ptw_pgdl, ptw_dmw0, ptw_va, ptw_mem_rdata
);
  logic rst = 1'b1;
  always @(posedge clk) rst <= 1'b0;

  logic prev_tlbi = 1'b0;
  always @(posedge clk) begin
    if (rst) prev_tlbi <= 1'b0;
    else     prev_tlbi <= ptw_tlbi;
  end

  logic ba, da_o, bb, db_o;
  LaCoreChisel copy_a (
    .clock(clk), .reset(rst), .io_start(start), .io_op(4'd6), .io_a(sa), .io_b(da),
    .io_ctMode(1'b1), .io_fetchPc(64'h1c00_0000), .io_isExec(1'b0),
    .io_busPending(1'b0), .io_busRsp(1'b0), .io_busy(ba), .io_done(da_o)
  );
  LaCoreChisel copy_b (
    .clock(clk), .reset(rst), .io_start(start), .io_op(4'd6), .io_a(sb), .io_b(db),
    .io_ctMode(1'b1), .io_fetchPc(64'h1c00_0000), .io_isExec(1'b0),
    .io_busPending(1'b0), .io_busRsp(1'b0), .io_busy(bb), .io_done(db_o)
  );

  logic        ptw_hit, ptw_fault, ptw_valid;
  logic [63:0] ptw_pa;
  wire         dmw_hit = mmu_en && ptw_dmw0[0] && (ptw_va[63:60] == ptw_dmw0[63:60]);

  LaPtw u_ptw (
    .clock(clk), .reset(rst),
    .io_mmuEn(mmu_en), .io_pgdl(ptw_pgdl), .io_dmw0(ptw_dmw0), .io_tlbi(ptw_tlbi),
    .io_reqValid(ptw_req_valid), .io_reqWrite(ptw_req_write), .io_reqVa(ptw_va),
    .io_respHit(ptw_hit), .io_respPa(ptw_pa), .io_respFault(ptw_fault), .io_respEcode(),
    .io_ptwValid(ptw_valid), .io_ptwAddr(), .io_ptwHit(ptw_mem_hit), .io_ptwRdata(ptw_mem_rdata),
    .io_walkCount()
  );

  always @(posedge clk) begin
    if (!rst) begin
      p_ct_busy: assert (ba == bb);
      p_ct_done: assert (da_o == db_o);

      if (!mmu_en) begin
        p_ptw_bypass_hit: assert (ptw_hit == 1'b1);
        p_ptw_bypass_pa:  assert (ptw_pa == ptw_va);
      end
      if (dmw_hit) begin
        p_ptw_dmw_hit: assert (ptw_hit == 1'b1);
        p_ptw_dmw_pa:  assert (ptw_pa == {4'h0, ptw_va[59:0]});
      end
      if (mmu_en && !dmw_hit) begin
        p_ptw_hit_fault_mutex: assert (!(ptw_hit && ptw_fault));
        p_ptw_hit_walk_mutex:  assert (!(ptw_hit && ptw_valid));
      end
      if (prev_tlbi) begin
        p_ptw_tlbi_quiesce: assert (!ptw_valid && !ptw_fault);
        if (mmu_en && !dmw_hit) p_ptw_tlbi_flush: assert (!ptw_hit);
      end
    end
  end
endmodule
