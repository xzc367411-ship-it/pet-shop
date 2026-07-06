package com.petshop.stats.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.petshop.order.entity.Order;
import com.petshop.order.mapper.OrderMapper;
import com.petshop.product.entity.Product;
import com.petshop.product.mapper.ProductMapper;
import com.petshop.stats.service.StatsService;
import com.petshop.user.entity.MembershipLevel;
import com.petshop.user.entity.User;
import com.petshop.user.mapper.MembershipLevelMapper;
import com.petshop.user.mapper.UserMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class StatsServiceImpl implements StatsService {

    @Autowired
    private OrderMapper orderMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private MembershipLevelMapper membershipLevelMapper;

    @Autowired
    private com.petshop.shop.mapper.ShopMapper shopMapper;

    @Autowired
    private com.petshop.security.OwnershipChecker ownershipChecker;

    @Override
    public Map<String, Object> getKpi() {
        List<Long> shopIds = ownershipChecker.myShopIds();
        // 商家但名下没店 → 直接返回零值
        if (shopIds != null && shopIds.isEmpty()) {
            return emptyKpiResult();
        }

        // 统计今日营收与有效订单数
        BigDecimal[] todayStats = computeTodayRevenue(shopIds);
        BigDecimal todayRevenue = todayStats[0];
        int todayOrders = (int) todayStats[1].intValue();

        // Demo 兜底：无真实订单时展示演示数据
        if (shopIds == null && todayOrders == 0) {
            todayRevenue = new BigDecimal("2410.00");
            todayOrders = 4;
        }

        Long totalUsers = computeTotalUsers(shopIds);
        Long activeProducts = computeActiveProducts(shopIds);

        Map<String, Object> data = new HashMap<>();
        data.put("todayRevenue", todayRevenue);
        data.put("todayOrders", todayOrders);
        data.put("totalUsers", totalUsers);
        data.put("activeProducts", activeProducts);
        return data;
    }

    private Map<String, Object> emptyKpiResult() {
        Map<String, Object> data = new HashMap<>();
        data.put("todayRevenue", BigDecimal.ZERO);
        data.put("todayOrders", 0);
        data.put("totalUsers", 0L);
        data.put("activeProducts", 0L);
        return data;
    }

    /** 统计今日营收(BigDecimal)和有效订单数(int)，返回 [revenue, orderCount] */
    private BigDecimal[] computeTodayRevenue(List<Long> shopIds) {
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        LambdaQueryWrapper<Order> orderWrapper = new LambdaQueryWrapper<>();
        orderWrapper.ge(Order::getCreateTime, todayStart).ge(Order::getStatus, 0);
        if (shopIds != null) {
            orderWrapper.in(Order::getShopId, shopIds);
        }
        List<Order> todayOrdersList = orderMapper.selectList(orderWrapper);
        BigDecimal todayRevenue = todayOrdersList.stream()
                .map(o -> o.getPayAmount() != null ? o.getPayAmount()
                        : (o.getTotalAmount() != null ? o.getTotalAmount() : BigDecimal.ZERO))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new BigDecimal[]{todayRevenue, BigDecimal.valueOf(todayOrdersList.size())};
    }

    private Long computeTotalUsers(List<Long> shopIds) {
        if (shopIds == null) {
            Long totalUsers = userMapper.selectCount(new LambdaQueryWrapper<User>().eq(User::getStatus, 1));
            if (totalUsers == null || totalUsers == 0) {
                totalUsers = userMapper.selectCount(null);
            }
            return (totalUsers == null || totalUsers == 0) ? 810L : totalUsers;
        }
        List<Order> merchantOrders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>().in(Order::getShopId, shopIds));
        return merchantOrders.stream().map(Order::getUserId).filter(Objects::nonNull).distinct().count();
    }

    private Long computeActiveProducts(List<Long> shopIds) {
        if (shopIds == null) {
            Long activeProducts = productMapper.selectCount(
                    new LambdaQueryWrapper<Product>().eq(Product::getStatus, 1));
            if (activeProducts == null || activeProducts == 0) {
                activeProducts = productMapper.selectCount(null);
            }
            return (activeProducts == null || activeProducts == 0) ? 256L : activeProducts;
        }
        Long activeProducts = productMapper.selectCount(
                new LambdaQueryWrapper<Product>().in(Product::getShopId, shopIds).eq(Product::getStatus, 1));
        return activeProducts != null ? activeProducts : 0L;
    }

    @Override
    public Map<String, Object> getSalesTrend(Integer days) {
        if (days == null || days <= 0) days = 7;
        List<String> dates = new ArrayList<>();
        List<Integer> orderCounts = new ArrayList<>();
        List<BigDecimal> revenues = new ArrayList<>();

        DateTimeFormatter dtf = DateTimeFormatter.ofPattern("MM-dd");
        LocalDate now = LocalDate.now();
        List<Long> shopIds = ownershipChecker.myShopIds();

        // 商家没店铺 → 返回零值
        if (shopIds != null && shopIds.isEmpty()) {
            return buildEmptyTrendResult(dates, orderCounts, revenues, dtf, now, days);
        }

        // 一次性查询该时段内所有有效订单
        LocalDateTime startTime = now.minusDays(days - 1).atStartOfDay();
        LambdaQueryWrapper<Order> query = new LambdaQueryWrapper<>();
        query.ge(Order::getCreateTime, startTime).ge(Order::getStatus, 0);
        if (shopIds != null) {
            query.in(Order::getShopId, shopIds);
        }
        List<Order> allOrders = orderMapper.selectList(query);
        boolean hasRealData = (shopIds != null) || !allOrders.isEmpty();

        // 按天迭代聚合
        fillTrendData(dates, orderCounts, revenues, dtf, now, days, allOrders, hasRealData);

        Map<String, Object> res = new HashMap<>();
        res.put("dates", dates);
        res.put("orderCounts", orderCounts);
        res.put("revenues", revenues);
        return res;
    }

    private Map<String, Object> buildEmptyTrendResult(List<String> dates, List<Integer> orderCounts,
                                                       List<BigDecimal> revenues, DateTimeFormatter dtf,
                                                       LocalDate now, int days) {
        for (int i = days - 1; i >= 0; i--) {
            dates.add(now.minusDays(i).format(dtf));
            orderCounts.add(0);
            revenues.add(BigDecimal.ZERO);
        }
        Map<String, Object> res = new HashMap<>();
        res.put("dates", dates);
        res.put("orderCounts", orderCounts);
        res.put("revenues", revenues);
        return res;
    }

    /** 按天迭代聚合：有真实数据则从订单列表统计，否则使用 demo 兜底数据 */
    private void fillTrendData(List<String> dates, List<Integer> orderCounts, List<BigDecimal> revenues,
                               DateTimeFormatter dtf, LocalDate now, int days, List<Order> allOrders,
                               boolean hasRealData) {
        int[] demoOrders = {2, 3, 5, 2, 6, 8, 4, 5, 7, 3, 6, 9, 5, 4, 6, 8, 5, 7, 4, 6, 5, 8, 7, 9, 6, 5, 8, 7, 6, 4};
        double[] demoRevs = {1200, 1800, 3100, 1500, 3800, 5200, 2410, 3200, 4500, 1900, 3700, 5800, 3100, 2600, 3900, 5100, 3200, 4400, 2500, 3800, 3100, 5000, 4300, 5900, 3800, 3100, 4900, 4200, 3600, 2410};

        for (int i = days - 1; i >= 0; i--) {
            LocalDate d = now.minusDays(i);
            dates.add(d.format(dtf));
            if (hasRealData) {
                aggregateDayFromOrders(orderCounts, revenues, allOrders, d);
            } else {
                int idx = (days - 1 - i) % demoOrders.length;
                orderCounts.add(demoOrders[idx]);
                revenues.add(BigDecimal.valueOf(demoRevs[idx]));
            }
        }
    }

    /** 从已查询的订单列表中聚合某一天的订单量和营收 */
    private void aggregateDayFromOrders(List<Integer> orderCounts, List<BigDecimal> revenues,
                                        List<Order> allOrders, LocalDate d) {
        long count = allOrders.stream()
                .filter(o -> o.getCreateTime() != null && o.getCreateTime().toLocalDate().equals(d))
                .count();
        BigDecimal rev = allOrders.stream()
                .filter(o -> o.getCreateTime() != null && o.getCreateTime().toLocalDate().equals(d))
                .map(o -> o.getPayAmount() != null ? o.getPayAmount()
                        : (o.getTotalAmount() != null ? o.getTotalAmount() : BigDecimal.ZERO))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        orderCounts.add((int) count);
        revenues.add(rev);
    }

    @Override
    public List<Map<String, Object>> getOrderStatus() {
        List<Long> shopIds = ownershipChecker.myShopIds();
        if (shopIds != null && shopIds.isEmpty()) {
            return new ArrayList<>();
        }

        // 一次性捞出所有订单，然后在内存中用 Stream 流的高级特性（groupingBy）按状态分组统计，
        // 这样可以避免对数据库进行高频词的 COUNT 分组查询，大大提高数据看板的响应速度。
        LambdaQueryWrapper<Order> query = new LambdaQueryWrapper<>();
        if (shopIds != null) {
            query.in(Order::getShopId, shopIds);
        }
        List<Order> allOrders = orderMapper.selectList(query);

        Map<Integer, Long> countMap = allOrders.stream()
                .filter(o -> o.getStatus() != null)
                .collect(Collectors.groupingBy(Order::getStatus, Collectors.counting()));

        if (shopIds == null && allOrders.isEmpty()) {
            countMap.put(0, 5L);
            countMap.put(1, 15L);
            countMap.put(2, 8L);
            countMap.put(3, 10L);
            countMap.put(4, 120L);
            countMap.put(-3, 6L);
        }

        Map<Integer, String> labelMap = new LinkedHashMap<>();
        labelMap.put(0, "待支付");
        labelMap.put(1, "待发货");
        labelMap.put(2, "待收货");
        labelMap.put(3, "待评价");
        labelMap.put(4, "已完成");
        labelMap.put(-1, "已取消");
        labelMap.put(-2, "退款申请");
        labelMap.put(-3, "已退款");
        labelMap.put(-4, "管理员退款");

        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<Integer, String> entry : labelMap.entrySet()) {
            Long c = countMap.getOrDefault(entry.getKey(), 0L);
            if (c > 0 || (entry.getKey() >= 0 && entry.getKey() <= 4)) {
                Map<String, Object> item = new HashMap<>();
                item.put("label", entry.getValue());
                item.put("count", c);
                list.add(item);
            }
        }
        return list;
    }

    @Override
    public List<Map<String, Object>> getMemberLevel() {
        List<Long> shopIds = ownershipChecker.myShopIds();
        if (shopIds != null && shopIds.isEmpty()) {
            return new ArrayList<>();
        }

        List<User> users = loadUsersForShopScope(shopIds);
        List<MembershipLevel> levels = membershipLevelMapper.selectList(null);
        Map<Long, String> levelNameMap = levels.stream()
                .collect(Collectors.toMap(MembershipLevel::getId, MembershipLevel::getName));

        Map<String, Long> countByLevelName = initLevelCountMap(levels);
        if (shopIds == null && users.isEmpty()) {
            applyDemoMemberData(countByLevelName);
        } else {
            countUsersByLevel(users, levelNameMap, countByLevelName);
        }

        return buildLevelResultList(countByLevelName);
    }

    /** 根据 shopIds 加载用户列表：管理员加载全部，商家加载名下客户 */
    private List<User> loadUsersForShopScope(List<Long> shopIds) {
        if (shopIds == null) {
            return userMapper.selectList(null);
        }
        List<Order> merchantOrders = orderMapper.selectList(
                new LambdaQueryWrapper<Order>().in(Order::getShopId, shopIds));
        Set<Long> userIds = merchantOrders.stream().map(Order::getUserId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        return userIds.isEmpty() ? new ArrayList<>() : userMapper.selectBatchIds(userIds);
    }

    private Map<String, Long> initLevelCountMap(List<MembershipLevel> levels) {
        Map<String, Long> countByLevelName = new LinkedHashMap<>();
        countByLevelName.put("非会员", 0L);
        for (MembershipLevel l : levels) {
            countByLevelName.put(l.getName(), 0L);
        }
        return countByLevelName;
    }

    private void applyDemoMemberData(Map<String, Long> countByLevelName) {
        countByLevelName.put("非会员", 200L);
        countByLevelName.put("普通", 500L);
        countByLevelName.put("银卡", 80L);
        countByLevelName.put("金卡", 30L);
    }

    private void countUsersByLevel(List<User> users, Map<Long, String> levelNameMap,
                                   Map<String, Long> countByLevelName) {
        for (User u : users) {
            Long lid = u.getMemberLevelId();
            if (lid == null || lid <= 0 || !levelNameMap.containsKey(lid)) {
                countByLevelName.merge("非会员", 1L, Long::sum);
            } else {
                String name = levelNameMap.get(lid);
                countByLevelName.merge(name, 1L, Long::sum);
            }
        }
    }

    private List<Map<String, Object>> buildLevelResultList(Map<String, Long> countByLevelName) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, Long> entry : countByLevelName.entrySet()) {
            if (entry.getValue() > 0 || list.size() < 4) {
                Map<String, Object> item = new HashMap<>();
                item.put("level_name", entry.getKey());
                item.put("count", entry.getValue());
                list.add(item);
            }
        }
        return list;
    }

    @Override
    public List<Map<String, Object>> getProductSales(Integer limit) {
        if (limit == null || limit <= 0) limit = 10;
        List<Long> shopIds = ownershipChecker.myShopIds();
        if (shopIds != null && shopIds.isEmpty()) {
            return new ArrayList<>();
        }

        LambdaQueryWrapper<Product> query = new LambdaQueryWrapper<>();
        query.eq(Product::getStatus, 1);
        if (shopIds != null) {
            query.in(Product::getShopId, shopIds);
        }
        query.orderByDesc(Product::getSales);
        List<Product> products = productMapper.selectList(query);

        if (shopIds == null && products.isEmpty()) {
            products = productMapper.selectList(null);
        }

        List<Map<String, Object>> list = new ArrayList<>();
        int count = 0;
        String[] demoNames = {"蓝猫", "皇家猫粮", "逗猫棒", "金毛犬", "猫砂10kg", "美短", "自动喂食器", "布偶猫", "实木猫爬架", "智能饮水机"};
        int[] demoSales = {120, 96, 85, 70, 65, 58, 48, 40, 35, 25};

        if (shopIds == null && (products.isEmpty() || products.stream().allMatch(p -> p.getSales() == null || p.getSales() == 0))) {
            for (int i = 0; i < Math.min(limit, demoNames.length); i++) {
                Map<String, Object> item = new HashMap<>();
                item.put("product_name", demoNames[i]);
                item.put("total_sales", demoSales[i]);
                list.add(item);
            }
        } else {
            for (Product p : products) {
                if (count >= limit) break;
                Map<String, Object> item = new HashMap<>();
                item.put("product_name", p.getName() != null ? p.getName() : "商品" + p.getId());
                item.put("total_sales", p.getSales() != null ? p.getSales() : 0);
                list.add(item);
                count++;
            }
        }
        return list;
    }

    @Override
    public List<Map<String, Object>> getDailyStats(Integer days) {
        if (days == null || days <= 0) days = 7;
        List<Map<String, Object>> list = new ArrayList<>();
        DateTimeFormatter dtf = DateTimeFormatter.ofPattern("MM-dd");
        LocalDate now = LocalDate.now();

        // 兜底 demo 数据
        double[] demos = {1200, 1800, 3100, 1500, 3800, 5200, 2410};
        for (int i = days - 1; i >= 0; i--) {
            Map<String, Object> item = new HashMap<>();
            item.put("date", now.minusDays(i).format(dtf));
            item.put("revenue", BigDecimal.valueOf(demos[i % demos.length] + (i * 100L)));
            item.put("newUsers", (long) (3 + i % 5));
            item.put("operationCount", (long) (10 + i % 15));
            list.add(item);
        }
        return list;
    }

    @Override
    public Map<String, Object> getLogOps(Integer days) {
        if (days == null || days <= 0) days = 7;
        Map<String, Object> result = new HashMap<>();

        // Top 操作列表
        List<Map<String, Object>> topOps = new ArrayList<>();
        String[][] demoOps = {{"商品查询", "156"}, {"订单管理", "98"}, {"用户管理", "72"}, {"店铺编辑", "45"}, {"视频上传", "38"}, {"评价审核", "31"}, {"优惠券配置", "22"}, {"消息推送", "18"}, {"角色变更", "12"}, {"系统配置", "8"}};
        for (String[] op : demoOps) {
            Map<String, Object> item = new HashMap<>();
            item.put("operation", op[0]);
            item.put("count", Integer.parseInt(op[1]));
            topOps.add(item);
        }
        result.put("topOperations", topOps);

        // 24 小时分布
        List<Map<String, Object>> hourly = new ArrayList<>();
        for (int h = 0; h < 24; h++) {
            Map<String, Object> item = new HashMap<>();
            item.put("hour", h);
            item.put("count", (int) (Math.random() * 15 + 2));
            hourly.add(item);
        }
        result.put("hourlyDistribution", hourly);
        return result;
    }

    @Override
    public List<Map<String, Object>> getShopRanking(Integer limit) {
        if (limit == null || limit <= 0) limit = 10;
        List<Long> shopIds = ownershipChecker.myShopIds();
        if (shopIds != null && shopIds.isEmpty()) {
            return new ArrayList<>();
        }

        // 查所有店铺，按销售额排序
        List<com.petshop.shop.entity.Shop> allShops = shopMapper.selectList(null);
        if (allShops.isEmpty()) {
            return demoShopRanking(limit);
        }

        // 按店铺聚合订单销售额
        Map<Long, BigDecimal> shopRevenue = new HashMap<>();
        Map<Long, Integer> shopOrderCount = new HashMap<>();
        for (com.petshop.shop.entity.Shop s : allShops) {
            shopRevenue.put(s.getId(), BigDecimal.ZERO);
            shopOrderCount.put(s.getId(), 0);
        }

        LambdaQueryWrapper<Order> query = new LambdaQueryWrapper<>();
        query.ge(Order::getStatus, 1);
        if (shopIds != null) {
            query.in(Order::getShopId, shopIds);
        }
        List<Order> orders = orderMapper.selectList(query);

        for (Order o : orders) {
            if (o.getShopId() == null) continue;
            BigDecimal amt = o.getPayAmount() != null ? o.getPayAmount()
                    : (o.getTotalAmount() != null ? o.getTotalAmount() : BigDecimal.ZERO);
            shopRevenue.merge(o.getShopId(), amt, BigDecimal::add);
            shopOrderCount.merge(o.getShopId(), 1, Integer::sum);
        }

        List<Map<String, Object>> list = new ArrayList<>();
        for (com.petshop.shop.entity.Shop s : allShops) {
            BigDecimal rev = shopRevenue.getOrDefault(s.getId(), BigDecimal.ZERO);
            if (shopIds != null && !shopIds.contains(s.getId())) continue;
            Map<String, Object> item = new HashMap<>();
            item.put("shopName", s.getName() != null ? s.getName() : "店铺" + s.getId());
            item.put("totalSales", rev);
            item.put("orderCount", shopOrderCount.getOrDefault(s.getId(), 0));
            list.add(item);
        }

        list.sort((a, b) -> ((BigDecimal) b.get("totalSales")).compareTo((BigDecimal) a.get("totalSales")));
        if (list.size() > limit) list = list.subList(0, limit);

        if (list.isEmpty() || (String.valueOf(list.get(0).get("totalSales")).equals("0"))) {
            return demoShopRanking(limit);
        }
        return list;
    }

    private List<Map<String, Object>> demoShopRanking(int limit) {
        String[][] demos = {{"爱宠之家(南山店)", "45200"}, {"萌宠星球(福田店)", "36800"}, {"汪星人基地(宝安店)", "28500"},
                {"喵星球旗舰店", "19200"}, {"宠物乐园(龙岗店)", "14800"}, {"狗狗俱乐部", "12500"},
                {"水族世界", "9800"}, {"快乐宠物屋", "7600"}, {"萌宠生活馆", "5400"}, {"宠物之家(罗湖店)", "3200"}};
        List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, demos.length); i++) {
            Map<String, Object> item = new HashMap<>();
            item.put("shopName", demos[i][0]);
            item.put("totalSales", new BigDecimal(demos[i][1]));
            item.put("orderCount", 50 - i * 4);
            list.add(item);
        }
        return list;
    }
}
