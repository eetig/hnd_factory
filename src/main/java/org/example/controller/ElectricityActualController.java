package org.example.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.audit.RequestMetadata;
import org.example.dto.Result;
import org.example.entity.ElectricityActual;
import org.example.exception.BusinessException;
import org.example.mapper.ElectricityActualMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 国网实际电费：按月录入总额，并按当月预提单的四组比例分摊（2026-12-04）。
 *
 * <h2>使用方要的</h2>
 * 「每个月电费会由国家电网下发，需要根据这个预估的比例进行分配实际金额」——
 * 一张账单就一个总额，四组各摊多少，按预提时那版比例算，四组合计必须正好等于总额。
 *
 * <h2>几条不能动的口径</h2>
 * <ol>
 *   <li>比例只在**第一次录入**时从预提单取一次并存快照；之后改总额只按快照重分。
 *       理由：财务已经按这个比例走了 OA，事后改读数不能让已发出的数变形。</li>
 *   <li>四组金额里最后一组用「总额 − 前三组」补差，保证合计不是 19999.99 这类差一分。</li>
 *   <li>实际金额只有 admin 能录、能看（使用方 2026-12-04 定），不复用抄表员权限。</li>
 *   <li>只存「实际」，不存「差额」：使用方明确说不需要差额（m00071）。</li>
 * </ol>
 */
@RestController
@RequestMapping("/api/electricity")
public class ElectricityActualController {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** 一个月一亿封顶：挡住手滑多打几个 0，不是业务上限 */
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("100000000");

    @Autowired
    private ElectricityActualMapper actualMapper;

    @Autowired
    private ElectricityBillController billController;

    /** 实际金额只对 admin 开放：录与看同一个判据 */
    private void requireMoneyAdmin() {
        if (!StpUtil.isLogin()) {
            throw new BusinessException("请先登录");
        }
        if (!StpUtil.hasRole("admin")) {
            throw new BusinessException("只有管理员能看和录实际电费");
        }
    }

    /**
     * 某月的实际电费；没录过返回 data = null（不是错误）。
     * 手机端靠这个区分「还没录」和「加载失败」。
     */
    @GetMapping("/actual")
    public Result<Map<String, Object>> get(@RequestParam(value = "month", required = false) String month) {
        requireMoneyAdmin();
        String billMonth = normalizeMonth(month);
        ElectricityActual row = actualMapper.selectOne(new LambdaQueryWrapper<ElectricityActual>()
                .eq(ElectricityActual::getBillMonth, billMonth));
        return Result.success(row == null ? null : view(row));
    }

    /** 往月入口：已录入的月份，新的在前（默认 12 条，最多 36 条） */
    @GetMapping("/actual/months")
    public Result<List<Map<String, Object>>> months(
            @RequestParam(value = "limit", required = false) Integer limit) {
        requireMoneyAdmin();
        int size = (limit == null || limit <= 0 || limit > 36) ? 12 : limit;
        List<ElectricityActual> rows = actualMapper.selectList(new LambdaQueryWrapper<ElectricityActual>()
                .orderByDesc(ElectricityActual::getBillMonth)
                .last("limit " + size));
        List<Map<String, Object>> out = new ArrayList<>();
        for (ElectricityActual row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("month", row.getBillMonth());
            item.put("totalAmount", row.getTotalAmount());
            item.put("totalKwh", row.getTotalKwh());
            out.add(item);
        }
        return Result.success(out);
    }

    /**
     * 录入 / 修改某月的实际电费。
     *
     * body: { month: "2026-11", totalAmount: 20346.50, totalKwh: 20100（选填） }
     *
     * 第一次录入时把当月预提单的四组比例快照下来；已存在则只换总额与电量，比例不动。
     */
    @PostMapping("/actual")
    public Result<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        requireMoneyAdmin();

        String billMonth = normalizeMonth(text(body.get("month")));
        BigDecimal totalAmount = decimal(body.get("totalAmount"));
        if (totalAmount == null || totalAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException("实际电费要填一个大于 0 的金额");
        }
        if (totalAmount.compareTo(MAX_AMOUNT) > 0) {
            throw new BusinessException("金额太大了，核对一下是不是多打了几位");
        }
        totalAmount = totalAmount.setScale(2, RoundingMode.HALF_UP);

        BigDecimal totalKwh = decimal(body.get("totalKwh"));
        if (totalKwh != null && totalKwh.compareTo(BigDecimal.ZERO) <= 0) {
            totalKwh = null; // 填 0 等于没填：不拿它算单价
        }
        if (totalKwh != null) {
            totalKwh = totalKwh.setScale(2, RoundingMode.HALF_UP);
        }

        String operator = RequestMetadata.username();
        ElectricityActual existing = actualMapper.selectOne(new LambdaQueryWrapper<ElectricityActual>()
                .eq(ElectricityActual::getBillMonth, billMonth));

        if (existing != null) {
            existing.setTotalAmount(totalAmount);
            existing.setTotalKwh(totalKwh);
            existing.setUpdatedBy(operator);
            existing.setUpdatedAt(LocalDateTime.now());
            actualMapper.updateById(existing);
            return Result.success(view(existing));
        }

        /*
         * 第一次录入：现算一次预提单（与 GET /bill 同一份算法），
         * 取它的四组比例与预提金额做快照。算不出来就把话说清楚，不要存一条没有比例的空记录。
         */
        Map<String, Object> bill;
        try {
            bill = billController.computeBill(billMonth, null, null);
        } catch (BusinessException e) {
            throw new BusinessException("这个月还没有抄表数据，算不出四组比例，先补抄表再录实际电费");
        }

        /*
         * computeBill 在没有读数时不抛异常，只会返回 0 度 / 0 组用量；
         * 那种情况四组比例全是 0，分下去会把整笔钱都算到最后一组，必须在这里拦掉。
         */
        BigDecimal estimateKwh = decimal(bill.get("estimateKwh"));
        BigDecimal groupSum = decimal(bill.get("groupSum"));
        if (estimateKwh == null || estimateKwh.compareTo(BigDecimal.ZERO) <= 0
                || groupSum == null || groupSum.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException("这个月还没有抄表数据，算不出四组比例，先补抄表再录实际电费");
        }

        List<Map<String, Object>> shares = allocate(bill, totalAmount);

        ElectricityActual row = new ElectricityActual();
        row.setBillMonth(billMonth);
        row.setTotalAmount(totalAmount);
        row.setTotalKwh(totalKwh);
        row.setEstimateAmount(decimal(bill.get("advanceTotal")));
        row.setEstimateKwh(estimateKwh);
        row.setSharesJson(writeShares(shares));
        row.setCreatedBy(operator);
        row.setCreatedAt(LocalDateTime.now());
        actualMapper.insert(row);
        return Result.success(view(row));
    }

    /**
     * 按预提单的四组比例分总额。
     * 前三组各自四舍五入到分，第四组 = 总额 − 已分，合计永远等于总额。
     */
    private List<Map<String, Object>> allocate(Map<String, Object> bill, BigDecimal total) {
        Object raw = bill.get("shares");
        if (!(raw instanceof List<?> rows) || rows.isEmpty()) {
            throw new BusinessException("这个月的预提单没有四组数据，暂时分不了");
        }
        List<Map<String, Object>> out = new ArrayList<>();
        BigDecimal allocated = BigDecimal.ZERO;
        for (int i = 0; i < rows.size(); i++) {
            Object item = rows.get(i);
            if (!(item instanceof Map<?, ?> row)) {
                continue;
            }
            String section = String.valueOf(row.get("section"));
            BigDecimal ratio = decimal(row.get("ratio"));
            if (ratio == null) {
                ratio = BigDecimal.ZERO;
            }
            BigDecimal amount;
            if (i == rows.size() - 1) {
                amount = total.subtract(allocated);
            } else {
                amount = total.multiply(ratio).setScale(2, RoundingMode.HALF_UP);
                allocated = allocated.add(amount);
            }
            Map<String, Object> share = new LinkedHashMap<>();
            share.put("section", section);
            share.put("ratio", ratio);
            share.put("estimateKwh", decimal(row.get("estimateKwh")));
            share.put("actualAmount", amount);
            out.add(share);
        }
        return out;
    }

    /** 落库形态 → 接口形态：补上实际单价、四组合计、锁定时间戳 */
    private Map<String, Object> view(ElectricityActual row) {
        List<Map<String, Object>> shares = readShares(row.getSharesJson());
        BigDecimal shareTotal = BigDecimal.ZERO;
        for (Map<String, Object> share : shares) {
            BigDecimal amount = decimal(share.get("actualAmount"));
            if (amount != null) {
                shareTotal = shareTotal.add(amount);
            }
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("month", row.getBillMonth());
        data.put("totalAmount", row.getTotalAmount());
        data.put("totalKwh", row.getTotalKwh());
        data.put("unitPrice", unitPrice(row.getTotalAmount(), row.getTotalKwh()));
        data.put("estimateAmount", row.getEstimateAmount());
        data.put("estimateKwh", row.getEstimateKwh());
        data.put("shares", shares);
        data.put("shareTotal", shareTotal.setScale(2, RoundingMode.HALF_UP));
        data.put("lockedAt", row.getCreatedAt() == null ? null : row.getCreatedAt().format(STAMP));
        data.put("updatedAt", row.getUpdatedAt() == null ? null : row.getUpdatedAt().format(STAMP));
        data.put("updatedBy", row.getUpdatedBy());
        return data;
    }

    /** 实际单价：填了电量才有；4 位小数够看清分档，不做二次四舍五入到分 */
    private BigDecimal unitPrice(BigDecimal amount, BigDecimal kwh) {
        if (amount == null || kwh == null || kwh.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        return amount.divide(kwh, 4, RoundingMode.HALF_UP);
    }

    /*
     * 快照 JSON 读写。
     * 用 readTree + decimalValue 而不是 Map<String,Object>：Jackson 默认把小数读成 Double，
     * 0.485714 和 12345.67 走一遍 double 就可能变成 12345.669999999，金额不能这么抖。
     */
    private String writeShares(List<Map<String, Object>> shares) {
        try {
            return JSON.writeValueAsString(shares);
        } catch (Exception e) {
            throw new BusinessException("四组快照保存失败，稍后再试");
        }
    }

    private List<Map<String, Object>> readShares(String json) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (json == null || json.isBlank()) {
            return out;
        }
        try {
            JsonNode array = JSON.readTree(json);
            if (array == null || !array.isArray()) {
                return out;
            }
            for (JsonNode node : array) {
                Map<String, Object> share = new LinkedHashMap<>();
                share.put("section", node.path("section").asText(""));
                share.put("ratio", node.path("ratio").decimalValue());
                JsonNode kwh = node.path("estimateKwh");
                share.put("estimateKwh",
                        kwh.isMissingNode() || kwh.isNull() ? null : kwh.decimalValue());
                share.put("actualAmount", node.path("actualAmount").decimalValue());
                out.add(share);
            }
        } catch (Exception e) {
            // 快照坏了就当成"没有四组"：页面会说清楚，而不是抛 500
            return new ArrayList<>();
        }
        return out;
    }

    /** YYYY-MM 校验：只认自然月（使用方定：账单就按自然月对应） */
    private String normalizeMonth(String month) {
        String value = month == null ? "" : month.trim();
        if (!value.matches("\\d{4}-\\d{2}")) {
            throw new BusinessException("月份格式应为 2026-11 这样");
        }
        try {
            LocalDate.parse(value + "-01");
        } catch (Exception e) {
            throw new BusinessException("月份不存在，检查一下年和月");
        }
        return value;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /** body 里的数字：接受数字或字符串，认不出来返回 null */
    private static BigDecimal decimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal bd) {
            return bd;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        String text = String.valueOf(value).trim().replace(",", "");
        if (text.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
