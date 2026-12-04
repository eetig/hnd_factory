package org.example.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 国网实际电费（2026-12-04）。
 *
 * <h2>为什么单独一张表，而不是塞进 electricity_reading</h2>
 * 预提单是「按读数现算」的，每次打开都可能变；实际电费是国家电网下发的**一个月的总额**，
 * 只该录一次、只该分一次。所以它必须是落库的一条记录，而且要把分账时用的那版预提快照下来。
 *
 * <h2>为什么 shares_json 存快照</h2>
 * 财务按预提比例走了 OA，事后有人把某块表读数改对，预提单的比例就会变。
 * 如果四组实际金额跟着重算，已经发出去的数字就对不上了 —— 所以比例在**第一次录入时锁死**，
 * 之后只改总额、按锁住的比例重分。这也是使用方要的「按这个预估的比例分配实际金额」。
 *
 * <h2>唯一键</h2>
 * bill_month 唯一：一个月只对一张国网账单。重复提交就是改，不是新增。
 */
@Data
@TableName("electricity_actual")
public class ElectricityActual {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 账单月份 YYYY-MM（自然月） */
    private String billMonth;

    /** 国网实际电费总额（元） */
    private BigDecimal totalAmount;

    /** 国网实际总电量（度，选填；填了才能算实际单价） */
    private BigDecimal totalKwh;

    /** 录入时那版预提总额（元，快照） */
    private BigDecimal estimateAmount;

    /** 录入时那版预估总电量（度，快照） */
    private BigDecimal estimateKwh;

    /** 四组快照 JSON：[{section, ratio, estimateKwh, actualAmount}] */
    private String sharesJson;

    private String createdBy;

    private LocalDateTime createdAt;

    private String updatedBy;

    private LocalDateTime updatedAt;
}
