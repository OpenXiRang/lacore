module lacore_sva (
  input logic        clk,
  input logic [63:0] sa, sb, da, db,
  input logic        start
);
  logic rst = 1'b1;
  always @(posedge clk) rst <= 1'b0;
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
  always @(posedge clk) begin
    if (!rst) begin
      p_ct_busy: assert (ba == bb);
      p_ct_done: assert (da_o == db_o);
    end
  end
endmodule
