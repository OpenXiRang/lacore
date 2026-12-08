`timescale 1ns/1ps
module lacore_top (
  input  logic        clk,
  input  logic        rst_n,
  input  logic        imem_we,
  input  logic [5:0]  imem_addr,
  input  logic [31:0] imem_wdata,
  output logic        done_o,
  output logic        err_o,
  output logic [31:0] result_o
);
  logic [31:0] imem [0:63];
  logic [31:0] dmem [0:63];
  logic [31:0] r    [0:31];
  logic [5:0]  pc;

  always_ff @(posedge clk) begin
    if (imem_we) imem[imem_addr] <= imem_wdata;
  end

  always_ff @(posedge clk or negedge rst_n) begin
    if (!rst_n) begin
      pc <= 6'd0; done_o <= 1'b0; err_o <= 1'b0; result_o <= 32'd0;
      for (int i = 0; i < 32; i++) r[i] <= 32'd0;
      for (int i = 0; i < 64; i++) dmem[i] <= 32'd0;
    end else if (!done_o) begin
      logic [31:0] ir;
      logic [4:0] rd, rj, rk;
      ir = imem[pc]; rd = ir[4:0]; rj = ir[9:5]; rk = ir[14:10];
      r[0] <= 32'd0;
      if (ir[31:22] == 10'b0000001010) begin
        // ADDI.W rd, rj, si12
        if (rd != 0) r[rd] <= r[rj] + {{20{ir[21]}}, ir[21:10]};
        pc <= pc + 6'd1;
      end else if (ir[31:15] == 17'b00000000000100000) begin
        // ADD.W rd, rj, rk
        if (rd != 0) r[rd] <= r[rj] + r[rk];
        pc <= pc + 6'd1;
      end else if (ir[31:22] == 10'b0010100110) begin
        // ST.W rd, rj, si12
        logic [31:0] ea; ea = r[rj] + {{20{ir[21]}}, ir[21:10]};
        dmem[ea[7:2]] <= r[rd];
        pc <= pc + 6'd1;
      end else if (ir[31:22] == 10'b0010100010) begin
        // LD.W rd, rj, si12
        logic [31:0] ea; ea = r[rj] + {{20{ir[21]}}, ir[21:10]};
        if (rd != 0) r[rd] <= dmem[ea[7:2]];
        result_o <= dmem[ea[7:2]];
        pc <= pc + 6'd1;
      end else if (ir[31:15] == 17'b00000000001010100) begin
        // BREAK
        done_o <= 1'b1;
      end else begin
        err_o <= 1'b1; done_o <= 1'b1;
      end
    end
  end
endmodule
