package org.example.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 国网实际电费的「分钱」算法与快照序列化（2026-12-04，变更-292）。
 *
 * <p>财务只看一个数：四组金额加起来是不是**正好**等于国网那张账单。差一分钱都要解释，
 * 所以这里把两件事钉死：
 * <ul>
 *   <li>前三组各自四舍五入到分，最后一组用「总额 − 已分」补差 —— 合计必须精确等于总额；</li>
 *   <li>比例写进 shares_json 再读回来不能掉精度（用 Double 读会把 12345.67 变成 12345.669999999）。</li>
 * </ul>
 * 只测纯函数，不碰数据库、不碰登录态。
 */
class ElectricityActualControllerTest {

    private static final ElectricityActualController CONTROLLER = new ElectricityActualController();

    @Test
    @DisplayName("四组金额加起来正好等于国网总额，且最后一组是补差的那个")
    void allocateSumsToTotal() throws Exception {
        Map<String, Object> bill = billOf(
                row("公用工程", "0.928800"),
                row("一车间", "0.055300"),
                row("二车间", "0.006800"),
                row("乙炔车间", "0.009100"));

        BigDecimal total = new BigDecimal("20346.50");
        List<Map<String, Object>> shares = allocate(bill, total);

        assertEquals(4, shares.size());
        BigDecimal sum = BigDecimal.ZERO;
        for (Map<String, Object> share : shares) {
            BigDecimal amount = (BigDecimal) share.get("actualAmount");
            assertEquals(2, amount.scale(), "金额都保留到分");
            sum = sum.add(amount);
        }
        assertEquals(0, sum.compareTo(total), "四组合计必须精确等于总额，实际 " + sum);

        // 最后一组 = 总额 − 前三组，不是自己按比例四舍五入
        BigDecimal firstThree = BigDecimal.ZERO;
        for (int i = 0; i < 3; i++) {
            firstThree = firstThree.add((BigDecimal) shares.get(i).get("actualAmount"));
        }
        BigDecimal last = (BigDecimal) shares.get(3).get("actualAmount");
        assertEquals(0, last.compareTo(total.subtract(firstThree)));
    }

    @Test
    @DisplayName("总额除不尽时也不许出现 19999.99 这种差一分")
    void allocateHandlesRepeatingDecimals() throws Exception {
        Map<String, Object> bill = billOf(
                row("公用工程", "0.333333"),
                row("一车间", "0.333333"),
                row("二车间", "0.166667"),
                row("乙炔车间", "0.166667"));

        BigDecimal total = new BigDecimal("100.01");
        List<Map<String, Object>> shares = allocate(bill, total);

        BigDecimal sum = BigDecimal.ZERO;
        for (Map<String, Object> share : shares) {
            sum = sum.add((BigDecimal) share.get("actualAmount"));
        }
        assertEquals(0, sum.compareTo(total), "合计 " + sum + " 应等于 " + total);
    }

    @Test
    @DisplayName("比例快照写进去再读回来不掉精度")
    void shareSnapshotKeepsDecimals() throws Exception {
        List<Map<String, Object>> shares = new ArrayList<>();
        Map<String, Object> share = new LinkedHashMap<>();
        share.put("section", "公用工程");
        share.put("ratio", new BigDecimal("0.928800"));
        share.put("estimateKwh", new BigDecimal("17761.25"));
        share.put("actualAmount", new BigDecimal("12345.67"));
        shares.add(share);

        String json = writeShares(shares);
        List<Map<String, Object>> back = readShares(json);

        assertEquals(1, back.size());
        assertEquals(0, decimal(back.get(0).get("actualAmount")).compareTo(new BigDecimal("12345.67")),
                "金额不能因为序列化变成 12345.669999999");
        assertEquals(0, decimal(back.get(0).get("ratio")).compareTo(new BigDecimal("0.928800")));
        assertEquals("公用工程", back.get(0).get("section"));
    }

    @Test
    @DisplayName("快照坏了不抛异常，返回空列表让页面自己提示")
    void brokenSnapshotDoesNotExplode() throws Exception {
        assertTrue(readShares("not json at all").isEmpty());
        assertTrue(readShares("").isEmpty());
    }

    // ---------- 反射拿私有方法：不想为了测试把生产方法的可见性放宽 ----------

    private static List<Map<String, Object>> allocate(Map<String, Object> bill, BigDecimal total) throws Exception {
        var method = ElectricityActualController.class
                .getDeclaredMethod("allocate", Map.class, BigDecimal.class);
        method.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) method.invoke(CONTROLLER, bill, total);
        return result;
    }

    private static String writeShares(List<Map<String, Object>> shares) throws Exception {
        var method = ElectricityActualController.class.getDeclaredMethod("writeShares", List.class);
        method.setAccessible(true);
        return (String) method.invoke(CONTROLLER, shares);
    }

    private static List<Map<String, Object>> readShares(String json) throws Exception {
        var method = ElectricityActualController.class.getDeclaredMethod("readShares", String.class);
        method.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) method.invoke(CONTROLLER, json);
        return result;
    }

    private static BigDecimal decimal(Object value) {
        return new BigDecimal(String.valueOf(value)).setScale(6, RoundingMode.HALF_UP);
    }

    private static Map<String, Object> row(String section, String ratio) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("section", section);
        row.put("ratio", new BigDecimal(ratio));
        return row;
    }

    private static Map<String, Object> billOf(Map<String, Object>... rows) {
        Map<String, Object> bill = new LinkedHashMap<>();
        bill.put("shares", new ArrayList<>(List.of(rows)));
        return bill;
    }
}
