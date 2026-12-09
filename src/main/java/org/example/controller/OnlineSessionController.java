package org.example.controller;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import org.example.dto.Result;
import org.example.entity.SysUser;
import org.example.exception.BusinessException;
import org.example.mapper.SysUserMapper;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 在线会话（变更-294）：管理员看「谁在哪台设备上登录着」，并把指定设备下线。
 *
 * <p>为什么要有这一页：token 从 2026-12-09 起**永不过期**（application.yml 的 timeout=-1），
 * 换来的是"登录一次就一直自动登录"（使用方要求，参照 B 站客户端）。
 * 代价是**没人会自然掉线**了 —— 手机丢了、电脑换了人用、账号借给别人，都还挂着。
 * 所以必须有一个管理员能手动收人的口子，否则"永久登录"就是纯风险。
 *
 * <p>为什么按设备而不是按账号：application.yml 的 is-share 已改成 false，
 * 同账号每台设备各一个 token（原先共用一个，踢一台等于全踢）。
 * 这里列表按 token 一行，一行就是一台设备。
 *
 * <p>安全边界：列表里**不回完整 token**（回了等于把会话送人），
 * 只回 token 的 sha256 前 24 位作为 sid，下线时按 sid 反查真实 token。
 */
@RestController
@RequestMapping("/api/online-session")
public class OnlineSessionController {

    private final SysUserMapper userMapper;

    public OnlineSessionController(SysUserMapper userMapper) {
        this.userMapper = userMapper;
    }

    /** 全部在线会话，最后活跃时间倒序（刚在用的在最上面） */
    @GetMapping("/list")
    public Result<List<Map<String, Object>>> list() {
        requireAdmin();
        List<Map<String, Object>> out = collect(null);
        return Result.success(out);
    }

    /** 下线一台设备（sid 来自列表） */
    @PostMapping("/kick")
    public Result<Map<String, Object>> kick(@RequestBody Map<String, String> body) {
        requireAdmin();
        String sid = body == null ? null : body.get("sid");
        if (sid == null || sid.isBlank()) {
            throw new BusinessException("没指定要下线哪台设备");
        }
        String selfSid = sidOf(StpUtil.getTokenValue());
        if (sid.equals(selfSid)) {
            // 允许，但要拦一次误操作：把自己踢了自己会立刻掉回登录页，很吓人。
            throw new BusinessException("这是你自己当前这台设备，不能下线自己");
        }
        for (Map<String, Object> row : collect(sid)) {
            String token = (String) row.remove("_token");
            StpUtil.getStpLogic().kickoutByTokenValue(token);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("username", row.get("username"));
            r.put("device", row.get("device"));
            return Result.success(r);
        }
        throw new BusinessException("这台设备已经不在线了（可能已经退出或已被下线）");
    }

    /** 下线某个账号的全部设备 */
    @PostMapping("/kick-all")
    public Result<Map<String, Object>> kickAll(@RequestBody Map<String, Object> body) {
        requireAdmin();
        Object raw = body == null ? null : body.get("userId");
        Long userId = raw == null ? null : Long.valueOf(String.valueOf(raw));
        if (userId == null) {
            throw new BusinessException("没指定要下线哪个账号");
        }
        List<String> tokens = new ArrayList<>(StpUtil.getStpLogic().getTokenValueListByLoginId(userId));
        // 自己也在里头时别把自己踢了 —— 管理员点"全部下线"通常是想清掉别人的旧设备。
        String self = StpUtil.getTokenValue();
        int kicked = 0;
        for (String t : tokens) {
            if (t == null || t.isBlank() || t.equals(self)) {
                continue;
            }
            StpUtil.getStpLogic().kickoutByTokenValue(t);
            kicked++;
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("kicked", kicked);
        return Result.success(r);
    }

    /**
     * 汇总在线会话。
     *
     * @param onlySid 只回这一条（下线时用来反查 token）；null = 全部
     */
    private List<Map<String, Object>> collect(String onlySid) {
        StpLogic logic = StpUtil.getStpLogic();
        String selfToken = StpUtil.getTokenValue();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (SysUser user : userMapper.selectList(null)) {
            List<String> tokens = logic.getTokenValueListByLoginId(user.getId());
            if (tokens == null) {
                continue;
            }
            for (String token : tokens) {
                if (token == null || token.isBlank()) {
                    continue;
                }
                String sid = sidOf(token);
                if (onlySid != null && !onlySid.equals(sid)) {
                    continue;
                }
                SaSession ts = logic.getTokenSessionByToken(token);
                long lastActive = logic.getTokenLastActiveTime(token);

                Map<String, Object> row = new LinkedHashMap<>();
                row.put("sid", sid);
                row.put("userId", user.getId());
                row.put("username", user.getUsername());
                row.put("realName", user.getRealName());
                row.put("device", str(ts, "device", "未知设备"));
                row.put("ip", str(ts, "ip", ""));
                row.put("loginAt", num(ts, "loginAt"));
                row.put("lastActive", lastActive);
                row.put("self", token.equals(selfToken));
                row.put("_token", token);
                rows.add(row);
            }
        }
        rows.sort(Comparator.comparingLong(r -> -((Long) r.get("lastActive"))));
        if (onlySid == null) {
            rows.forEach(r -> r.remove("_token"));
        }
        return rows;
    }

    private static void requireAdmin() {
        if (!StpUtil.hasRole("admin")) {
            throw new BusinessException("只有管理员能管理在线会话");
        }
    }

    /** token 的 sha256 前 24 位：够唯一，又不可反推 token 本身 */
    private static String sidOf(String token) {
        if (token == null) {
            return "";
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(token.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 12; i++) {
                sb.append(String.format("%02x", d[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(token.hashCode());
        }
    }

    private static String str(SaSession s, String key, String fallback) {
        Object v = s == null ? null : s.get(key);
        if (v == null) {
            return fallback;
        }
        String t = String.valueOf(v);
        return t.isBlank() ? fallback : t;
    }

    private static long num(SaSession s, String key) {
        Object v = s == null ? null : s.get(key);
        if (v instanceof Number) {
            return ((Number) v).longValue();
        }
        return 0L;
    }
}
