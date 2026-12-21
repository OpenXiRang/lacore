`timescale 1ns/1ps
module lacore_tb;
  logic clk, rst_n = 0, imem_we = 0, done_o, err_o;
  logic [5:0] imem_addr = 0;
  logic [31:0] imem_wdata = 0, result_o;
  initial clk = 0;
  always #5 clk <= ~clk;
  lacore_top dut (.*);

  task automatic wr(input int a, input logic [31:0] d);
    @(negedge clk); imem_we = 1; imem_addr = a[5:0]; imem_wdata = d;
    @(posedge clk); #1; imem_we = 0;
  endtask

  initial begin
    wr(0, 32'h02804004); // ADDI.W r4, r0, 16
    wr(1, 32'h02808405); // ADDI.W r5, r0, 33
    wr(2, 32'h02802406); // ADDI.W r6, r0, 9
    wr(3, 32'h001018A7); // ADD.W r7, r5, r6 -> 42
    wr(4, 32'h29800087); // ST.W r7, r4, 0
    wr(5, 32'h28800088); // LD.W r8, r4, 0
    wr(6, 32'h002A0000); // BREAK 0
    @(negedge clk); rst_n = 1;
    for (int i = 0; i < 40; i++) begin @(posedge clk); if (done_o) break; end
    if (!done_o || err_o || result_o !== 32'd42) $finish(1);
    $display("PASS lacore: LoongArch32R ADDI.W/ADD.W/ST.W/LD.W result=%0d verified", result_o);
    $finish(0);
  end
endmodule
