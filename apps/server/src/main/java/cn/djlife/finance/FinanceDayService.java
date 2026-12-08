package cn.djlife.finance;

import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.math.BigDecimal;
import java.util.*;

/** Read-only, tentative day membership from an immutable staged finance batch. */
@Service
public class FinanceDayService {
    private static final int DAY_LIMIT = 200;
    private static final DateTimeFormatter GROUP_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT);
    private final JdbcTemplate db;
    private final CommandBus commands;

    public FinanceDayService(JdbcTemplate db, CommandBus commands) {
        this.db = db;
        this.commands = commands;
    }

    private record Group(UUID id, UUID batchId, String platform, String direction,
                         List<Map<String,Object>> observations, SortedSet<LocalDate> dates) {}

    private List<Group> groups(UUID batch) {
        List<Group> result = new ArrayList<>();
        for (var row : db.queryForList("SELECT id,batch_id,platform,direction,payload FROM finance_groups WHERE batch_id=? ORDER BY id", batch)) {
            Map<String,Object> payload = commands.decode(row.get("payload").toString());
            List<Map<String,Object>> observations = new ArrayList<>();
            SortedSet<LocalDate> dates = new TreeSet<>();
            for (Object value : (List<?>)payload.get("observations")) {
                @SuppressWarnings("unchecked") Map<String,Object> observation = (Map<String,Object>)value;
                observations.add(observation);
                String time = text(((Map<?,?>)observation.get("normalized")).get("time"));
                // Imported rows can have no usable transaction date. Keep their source
                // observations in the batch, but never assign them an invented day.
                if (time.length() >= 10) {
                    try {
                        dates.add(LocalDate.parse(time.substring(0, 10)));
                    } catch (DateTimeParseException ignored) {
                        // The undated row remains available in the staged finance group.
                    }
                }
            }
            result.add(new Group((UUID)row.get("id"), (UUID)row.get("batch_id"),
                text(row.get("platform")), text(row.get("direction")), observations, dates));
        }
        return result;
    }

    private Map<String,Object> batch(UUID id) {
        return commands.one("SELECT id,content_hash FROM finance_batches WHERE id=?", id);
    }

    /** One caller-owned read, reused only inside the caller's database transaction. */
    public BatchRead readBatch(UUID id) { return new BatchRead(id,batch(id),groups(id)); }

    /** A snapshot for dates inside this window; retain full groups whenever relevance is uncertain. */
    public BatchRead readBatch(UUID id,LocalDate from,LocalDate to) {
        var batch=batch(id);
        boolean outside=from!=null&&to!=null&&!to.isBefore(from)&&batchEndsBefore(id,from);
        return new BatchRead(id,batch,outside?List.of():groups(id));
    }

    boolean batchEndsBefore(UUID id,LocalDate from) {
        LocalDate latest=null;
        // BillPreview stores the greatest normalized observation time per group.
        // Only a window strictly after every group's bound can skip its payload;
        // filtering groups by last_time would lose earlier cross-day observations.
        for(String time:db.queryForList("SELECT last_time FROM finance_groups WHERE batch_id=?",String.class,id)) {
            if(time==null||time.length()!=19)return false;
            LocalDate day;
            try { day=LocalDateTime.parse(time,GROUP_TIME).toLocalDate(); }
            catch(DateTimeParseException ignored) { return false; }
            if(latest==null||day.isAfter(latest))latest=day;
        }
        return latest==null||from.isAfter(latest);
    }

    public final class BatchRead {
        private final UUID id;
        private final String hash;
        private final List<Group> groups;
        private Map<String,Map<String,Object>> reviews;
        private BatchRead(UUID id,Map<String,Object> batch,List<Group> groups) {
            this.id=id;this.hash=text(batch.get("content_hash"));this.groups=groups;
        }
        private Map<String,Map<String,Object>> reviews() {
            if(reviews==null) {
                reviews=new HashMap<>();
                for(var row:db.queryForList("SELECT r.* FROM finance_reviews r JOIN finance_groups g ON g.id=r.id WHERE g.batch_id=?",id))
                    reviews.put(row.get("id").toString(),CommandBus.normalize(row));
            }
            return reviews;
        }
        public Map<String,Object> days() { return FinanceDayService.this.days(this); }
        public Map<String,Object> dayEvidence(LocalDate date,List<Map<String,Object>> target) {
            return FinanceDayService.this.dayEvidence(date,this,target);
        }
        public Map<String,Object> daySummary(LocalDate date) { return FinanceDayService.this.daySummary(date,this); }
    }

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> days(UUID batchId) {
        return readBatch(batchId).days();
    }
    private Map<String,Object> days(BatchRead read) {
        UUID batchId=read.id;
        SortedMap<LocalDate,int[]> byDay = new TreeMap<>();
        for (Group group : read.groups) for (LocalDate date : group.dates()) {
            int[] counts = byDay.computeIfAbsent(date, unused -> new int[2]);
            counts[0]++;
            if (group.dates().size() > 1) counts[1]++;
        }
        List<Map<String,Object>> items = new ArrayList<>();
        byDay.forEach((date, counts) -> items.add(Map.of("date",date.toString(),
            "group_count",counts[0],"ambiguous_count",counts[1])));
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("batch_id",batchId.toString());
        result.put("items",items);
        result.put("from",byDay.isEmpty()?null:byDay.firstKey().toString());
        result.put("to",byDay.isEmpty()?null:byDay.lastKey().toString());
        result.put("total_days",items.size());
        return result;
    }

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> dayEvidence(LocalDate date, UUID batchId, List<Map<String,Object>> target) {
        return readBatch(batchId).dayEvidence(date,target);
    }
    private Map<String,Object> dayEvidence(LocalDate date,BatchRead read,List<Map<String,Object>> target) {
        UUID batchId=read.id;
        String hash = read.hash;
        List<Group> matching = read.groups.stream().filter(group -> group.dates().contains(date))
            .sorted(Comparator.comparing((Group group) -> firstTime(group,date)).thenComparing(Group::id)).toList();
        int total = matching.size();
        var reviews=read.reviews();
        for (Group group : matching.subList(0,Math.min(total,DAY_LIMIT))) {
            var item=evidence(group,hash);var review=reviews.get(group.id().toString());
            if(review!=null){item.put("review",review);item.put("review_reference","finance_review:"+group.id()+"@"+review.get("revision"));item.put("review_stale",((Number)review.get("rule_version")).intValue()!=FinanceReviewRules.VERSION);}
            target.add(item);
        }
        return Map.of("batch_id",batchId.toString(),"total",total,"shown",Math.min(total,DAY_LIMIT),
            "truncated",total>DAY_LIMIT);
    }

    /** A daily spending view from staged observations; review state is not payment confirmation. */
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> daySummary(LocalDate date, UUID requestedBatch) {
        UUID batchId = requestedBatch;
        if (batchId == null) {
            List<UUID> latest = db.queryForList("SELECT id FROM finance_batches ORDER BY created_at DESC,id DESC LIMIT 1", UUID.class);
            if (!latest.isEmpty()) batchId = latest.get(0);
        }
        return daySummary(date,batchId==null?null:readBatch(batchId));
    }
    private Map<String,Object> daySummary(LocalDate date,BatchRead read) {
        UUID batchId=read==null?null:read.id;
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("date", date.toString());
        result.put("batch_id", batchId == null ? null : batchId.toString());
        result.put("mode", "provisional_source_analysis");
        result.put("note", "账单为导入线索；候选支出不是已确认消费。转账、退款、状态异常及冲突记录不计入候选金额；人工标记已核对也不代表资金已结算。");
        List<Group> matching = read == null ? List.of() : read.groups.stream()
            .filter(group -> group.dates().contains(date))
            .sorted(Comparator.comparing((Group group) -> firstTime(group,date)).thenComparing(Group::id)).toList();
        result.put("available", !matching.isEmpty());
        List<Map<String,Object>> categories = new ArrayList<>(), merchants = new ArrayList<>(), exclusions = new ArrayList<>(), items = new ArrayList<>();
        BigDecimal candidateExpense = BigDecimal.ZERO;
        int candidateCount = 0, excludedCount = 0;
        if (!matching.isEmpty()) {
            List<FinanceAnalysis.Group> input = matching.stream()
                .map(group -> new FinanceAnalysis.Group(group.id().toString(),group.direction(),group.observations())).toList();
            // Matching already limits membership to this day. Do not let a group with
            // conflicting source dates disappear via the aggregate's range filter;
            // it must remain visible as ambiguous evidence for this day.
            Map<String,Object> analysis = FinanceAnalysis.analyze(batchId,null,null,input);
            @SuppressWarnings("unchecked") Map<String,Object> financeSummary = (Map<String,Object>)analysis.get("summary");
            candidateExpense = (BigDecimal)financeSummary.get("candidate_expense");
            candidateCount = ((Number)financeSummary.get("candidate_expense_group_count")).intValue();
            @SuppressWarnings("unchecked") List<String> candidates = (List<String>)financeSummary.get("candidate_expense_group_ids");
            Set<String> candidateIds = new HashSet<>(candidates);
            @SuppressWarnings("unchecked") List<Map<String,Object>> categoryBuckets = (List<Map<String,Object>>)analysis.get("categories");
            categories.addAll(categoryBuckets);
            Map<String,String> categoryById = new HashMap<>();
            for (var bucket : categoryBuckets) {
                @SuppressWarnings("unchecked") List<String> ids = (List<String>)bucket.get("group_ids");
                for (String id : ids) categoryById.put(id,text(bucket.get("key")));
            }
            Map<String,String> reasonById = new HashMap<>();
            @SuppressWarnings("unchecked") List<Map<String,Object>> excludedBuckets = (List<Map<String,Object>>)analysis.get("exclusions");
            for (var exclusion : excludedBuckets) {
                if ("duplicate_observations".equals(exclusion.get("reason"))) continue;
                exclusions.add(exclusion);
                @SuppressWarnings("unchecked") List<String> ids = (List<String>)exclusion.get("group_ids");
                for (String id : ids) reasonById.put(id,text(exclusion.get("reason")));
            }
            excludedCount = matching.size() - candidateCount;
            Map<String,MerchantBucket> byMerchant = new TreeMap<>();
            var reviews=read.reviews();
            for (Group group : matching) {
                String id=group.id().toString();
                String merchant=merchant(group);
                BigDecimal amount=uniqueAmount(group);
                boolean candidate=candidateIds.contains(id);
                if (candidate) byMerchant.computeIfAbsent(merchant,unused -> new MerchantBucket()).add(amount,id);
                if (items.size() < DAY_LIMIT) {
                    Map<String,Object> item=new LinkedHashMap<>();
                    Description description=description(group);
                    item.put("id",id);item.put("time",firstTime(group,date));item.put("merchant",merchant);
                    item.put("description",description.value());item.put("description_source",description.source());
                    item.put("category",categoryById.get(id));item.put("amount",amount);
                    item.put("classification",candidate?"candidate_expense":"excluded");
                    item.put("reason",reasonById.get(id));item.put("platform",group.platform());
                    var review=reviews.get(id);
                    item.put("review_status",review==null?null:text(review.get("status")));item.put("observation_count",group.observations().size());
                    items.add(item);
                }
            }
            byMerchant.forEach((name,bucket) -> merchants.add(Map.of("key",name,"amount",bucket.amount,
                "group_count",bucket.ids.size(),"group_ids",List.copyOf(bucket.ids))));
            merchants.sort(Comparator.<Map<String,Object>,BigDecimal>comparing(row -> (BigDecimal)row.get("amount"))
                .reversed().thenComparing(row -> text(row.get("key"))));
        }
        Map<String,Object> summary=new LinkedHashMap<>();
        summary.put("candidate_expense",candidateExpense);
        summary.put("candidate_expense_group_count",candidateCount);
        summary.put("confirmed_expense",null);
        summary.put("group_count",matching.size());
        summary.put("excluded_group_count",excludedCount);
        result.put("summary",summary);
        result.put("categories",categories);result.put("merchants",merchants);
        result.put("exclusions",exclusions);result.put("items",items);
        result.put("total",matching.size());result.put("shown",items.size());result.put("truncated",matching.size()>DAY_LIMIT);
        return result;
    }

    private static final class MerchantBucket {
        BigDecimal amount=BigDecimal.ZERO;
        final List<String> ids=new ArrayList<>();
        void add(BigDecimal value,String id) { amount=amount.add(value); ids.add(id); }
    }

    private static String merchant(Group group) {
        SortedSet<String> names=new TreeSet<>();
        for (var observation:group.observations()) {
            String value=text(observation.get("counterparty")).strip();
            if(!value.isBlank()) names.add(value);
        }
        return names.isEmpty()?"交易对方未填":String.join("、",names);
    }

    private record Description(String value,String source) {}

    private static Description description(Group group) {
        // Keep the source column so the UI never presents a guessed product as a fact.
        for (String field : List.of("商品名称","商品","商品说明","商品描述","付款说明","交易说明","交易备注","备注")) {
            LinkedHashSet<String> values=new LinkedHashSet<>();
            for (var observation:group.observations()) {
                Object raw=observation.get("raw");
                if (!(raw instanceof Map<?,?> fields)) continue;
                String value=text(fields.get(field)).replaceAll("\\s+"," ").strip();
                if (!value.isBlank()) values.add(value);
            }
            if (!values.isEmpty()) {
                String joined=String.join("、",values);
                int points=joined.codePointCount(0,joined.length());
                if (points>160) joined=joined.substring(0,joined.offsetByCodePoints(0,159))+"…";
                return new Description(joined,field);
            }
        }
        return new Description(null,null);
    }

    private static BigDecimal uniqueAmount(Group group) {
        Set<String> amounts=new HashSet<>();
        for (var observation:group.observations()) amounts.add(text(((Map<?,?>)observation.get("normalized")).get("amount")));
        if (amounts.size()!=1) return null;
        try { return new BigDecimal(amounts.iterator().next()); }
        catch (NumberFormatException e) { return null; }
    }

    private static String firstTime(Group group, LocalDate date) {
        String prefix=date.toString();
        return group.observations().stream().map(o -> text(((Map<?,?>)o.get("normalized")).get("time")))
            .filter(time -> time.startsWith(prefix)).min(String::compareTo).orElse(prefix);
    }

    private Map<String,Object> evidence(Group group, String hash) {
        SortedSet<String> times = new TreeSet<>(), directions = new TreeSet<>(), amounts = new TreeSet<>();
        SortedSet<String> statuses = new TreeSet<>(), categories = new TreeSet<>(), descriptions = new TreeSet<>(), counterparties = new TreeSet<>();
        for (Map<String,Object> observation : group.observations()) {
            Map<?,?> normalized = (Map<?,?>)observation.get("normalized");
            Map<?,?> raw = (Map<?,?>)observation.get("raw");
            times.add(text(normalized.get("time")));
            directions.add(text(normalized.get("direction")));
            amounts.add(text(normalized.get("amount")));
            statuses.add(text(normalized.get("status")));
            String counterparty=text(observation.get("counterparty"));
            if (!counterparty.isBlank()) counterparties.add(counterparty);
            for (String key : List.of("交易类型","交易分类","业务类型","类型","分类")) {
                String value = text(raw.get(key));
                if (!value.isBlank()) categories.add(value);
            }
            for (String key : List.of("商品名称","商品","商品说明","商品描述","付款说明")) {
                String value = text(raw.get(key));
                if (!value.isBlank()) descriptions.add(value);
            }
        }
        List<String> parts = new ArrayList<>();
        parts.add("交易时间 " + String.join("、",times));
        parts.add("方向 " + String.join("、",directions));
        parts.add("金额 " + String.join("、",amounts) + "元");
        parts.add("状态 " + String.join("、",statuses));
        if (!categories.isEmpty()) parts.add("类型 " + String.join("、",categories));
        if (!descriptions.isEmpty()) parts.add("商品 " + String.join("、",descriptions));
        if (group.observations().size()>1) parts.add("保留" + group.observations().size() + "份原始来源");
        List<String> flags=FinanceReviewRules.assess(group.observations()).stream()
            .filter(r->!r.get("code").equals("repeated")).map(r->r.get("label").toString()).toList();
        Map<String,Object> item = new LinkedHashMap<>();
        item.put("id",group.id().toString());
        item.put("source_type","finance_observation");
        item.put("reference","finance_observation:"+group.id()+"@"+hash);
        item.put("title",(group.platform().equals("wechat")?"微信":group.platform().equals("alipay")?"支付宝":group.platform())+" · "+(counterparties.isEmpty()?"交易对方未填":String.join("、",counterparties)));
        item.put("text",String.join("；",parts));
        item.put("label","账单线索 · 未确认");
        item.put("finance_group_id",group.id().toString());
        item.put("finance_batch_id",group.batchId().toString());
        item.put("review_flags",flags);
        item.put("event_dates",group.dates().stream().map(LocalDate::toString).toList());
        return item;
    }

    private static String text(Object value) { return value == null ? "" : value.toString(); }
    private static boolean containsAny(String value, String... words) {
        String lower = value.toLowerCase(Locale.ROOT);
        for (String word : words) if (lower.contains(word)) return true;
        return false;
    }
}
