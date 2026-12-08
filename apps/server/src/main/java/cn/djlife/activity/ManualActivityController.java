package cn.djlife.activity;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.text.Normalizer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;

/** Human assertions stay separate from replaceable ManicTime observations. */
@RestController
@RequestMapping("/api/v1/manual-activities")
public class ManualActivityController {
    private final JdbcTemplate db;
    private final CommandBus commands;

    public ManualActivityController(JdbcTemplate db, CommandBus commands) { this.db = db; this.commands = commands; }

    public record ActivityInput(LocalDate date, String kind, String name,
                                @JsonProperty("duration_seconds") Integer durationSeconds,
                                @JsonProperty("start_local") LocalTime startLocal,
                                @JsonProperty("end_local") LocalTime endLocal,
                                String note,
                                @JsonProperty("steam_account_id") String steamAccountId,
                                @JsonProperty("steam_app_id") Integer steamAppId,
                                Long revision) {}

    public record ReconciliationInput(Long revision, String decision,
                                      @JsonProperty("manic_common_id") Integer manicCommonId,
                                      @JsonProperty("manic_application") String manicApplication) {}

    public record DeleteInput(Long revision) {}

    private ApiException invalid(String message) { return new ApiException(400, "INVALID_MANUAL_ACTIVITY", message); }
    private ApiException missing() { return new ApiException(404, "MANUAL_ACTIVITY_NOT_FOUND", "找不到这条手动活动。"); }
    private ApiException conflict() { return new ApiException(409, "REVISION_CONFLICT", "活动已被修改，请刷新后重试。"); }

    private void validate(ActivityInput input) {
        if (input == null || input.date() == null || input.kind() == null || !Set.of("software", "game").contains(input.kind()) ||
            input.name() == null || input.name().isBlank() || input.name().strip().length() > 200 ||
            (input.durationSeconds() != null && (input.durationSeconds() < 1 || input.durationSeconds() > 86400)) ||
            ((input.startLocal() == null) != (input.endLocal() == null)) ||
            (input.startLocal() != null && !input.startLocal().isBefore(input.endLocal())) ||
            (input.note() != null && input.note().length() > 4000) ||
            (input.steamAccountId() != null && (input.steamAccountId().isBlank() || input.steamAccountId().length() > 100)) ||
            (input.steamAppId() != null && input.steamAppId() <= 0) ||
            (!"game".equals(input.kind()) && (input.steamAccountId() != null || input.steamAppId() != null)))
            throw invalid("活动日期、类别、名称或时长无效。");
        if (input.startLocal() != null && input.durationSeconds() != null &&
            Duration.between(input.startLocal(), input.endLocal()).getSeconds() != input.durationSeconds())
            throw invalid("开始结束时间与填写的时长不一致。");
        if (input.startLocal() != null && Duration.between(input.startLocal(),input.endLocal()).getSeconds() < 1)
            throw invalid("开始结束时间至少相隔一秒。");
    }

    private Integer duration(ActivityInput input) {
        return input.durationSeconds() != null ? input.durationSeconds() :
            input.startLocal() == null ? null : Math.toIntExact(Duration.between(input.startLocal(),input.endLocal()).getSeconds());
    }

    @PostMapping
    @Transactional
    public Map<String,Object> create(@RequestHeader(value="Idempotency-Key",required=false) String key,
                                     @RequestBody ActivityInput input) {
        if (key == null) return create(input);
        return commands.execute(key,"manual-activity.create",input,null,()->insert(input));
    }

    /** Retain the direct create contract used by callers without an operation key. */
    public Map<String,Object> create(@RequestBody ActivityInput input) {
        return insert(input);
    }

    private Map<String,Object> insert(ActivityInput input) {
        validate(input);
        if (input.revision() != null) throw invalid("新增活动不能指定 revision。");
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO manual_activities(id,activity_date,kind,name,duration_seconds,start_local,end_local,note,steam_account_id,steam_app_id) VALUES(?,?,?,?,?,?,?,?,?,?)",
            id,input.date(),input.kind(),input.name().strip(),duration(input),input.startLocal(),input.endLocal(),input.note(),input.steamAccountId(),input.steamAppId());
        return item(id);
    }

    @PatchMapping("/{id}")
    @Transactional
    public Map<String,Object> replace(@PathVariable UUID id, @RequestBody ActivityInput input) {
        validate(input);
        if (input.revision() == null || input.revision() < 1) throw invalid("修改活动需要 revision。");
        Map<String,Object> current = active(id);
        if (((Number)current.get("revision")).longValue() != input.revision()) throw conflict();
        boolean relationshipChanged = !dateOf(current).equals(input.date()) ||
            !Objects.equals(current.get("kind"),input.kind()) ||
            !Objects.equals(current.get("name"),input.name().strip()) ||
            !Objects.equals(current.get("duration_seconds"),duration(input)) ||
            !Objects.equals(timeOf(current.get("start_local")),input.startLocal()) ||
            !Objects.equals(timeOf(current.get("end_local")),input.endLocal()) ||
            !Objects.equals(current.get("steam_account_id"),input.steamAccountId()) ||
            !Objects.equals(current.get("steam_app_id"),input.steamAppId());
        int changed = db.update("UPDATE manual_activities SET activity_date=?,kind=?,name=?,duration_seconds=?,start_local=?,end_local=?,note=?,steam_account_id=?,steam_app_id=?,"+
            "reconciliation=CASE WHEN ? THEN NULL ELSE reconciliation END,manic_common_id=CASE WHEN ? THEN NULL ELSE manic_common_id END,"+
            "manic_application=CASE WHEN ? THEN NULL ELSE manic_application END,"+
            "manic_observation_fingerprint=CASE WHEN ? THEN NULL ELSE manic_observation_fingerprint END,"+
            "revision=revision+1,updated_at=now() WHERE id=? AND revision=? AND deleted_at IS NULL",
            input.date(),input.kind(),input.name().strip(),duration(input),input.startLocal(),input.endLocal(),input.note(),input.steamAccountId(),input.steamAppId(),
            relationshipChanged,relationshipChanged,relationshipChanged,relationshipChanged,id,input.revision());
        if (changed == 0) throw conflict();
        return item(id);
    }

    @DeleteMapping("/{id}")
    @Transactional
    public Map<String,Object> delete(@PathVariable UUID id,@RequestBody DeleteInput input) {
        if (input == null || input.revision() == null || input.revision() < 1) throw invalid("删除活动需要 revision。");
        Map<String,Object> current = active(id);
        if (((Number)current.get("revision")).longValue() != input.revision()) throw conflict();
        int changed = db.update("UPDATE manual_activities SET deleted_at=now(),revision=revision+1,updated_at=now() WHERE id=? AND revision=? AND deleted_at IS NULL",id,input.revision());
        if (changed == 0) throw conflict();
        return Map.of("id",id.toString(),"deleted",true,"revision",input.revision()+1);
    }

    @PutMapping("/{id}/reconciliation")
    @Transactional
    public Map<String,Object> reconcile(@PathVariable UUID id,@RequestBody ReconciliationInput input) {
        if (input == null || input.revision() == null || input.revision() < 1 ||
            input.decision() == null || !Set.of("same_activity", "separate").contains(input.decision()) ||
            input.manicCommonId() == null || input.manicApplication() == null || input.manicApplication().isBlank())
            throw invalid("确认关系需要 revision、决定和 ManicTime 应用标识。");
        Map<String,Object> current = active(id);
        String fingerprint = observationFingerprint(dateOf(current),input.manicCommonId(),input.manicApplication());
        if (fingerprint == null) throw invalid("该日期没有这条 ManicTime 应用观测，请先刷新。");
        long revision = ((Number)current.get("revision")).longValue();
        boolean unchanged = Objects.equals(current.get("reconciliation"),input.decision()) &&
            Objects.equals(current.get("manic_common_id"),input.manicCommonId()) &&
            Objects.equals(current.get("manic_application"),input.manicApplication()) &&
            Objects.equals(current.get("manic_observation_fingerprint"),fingerprint);
        if (revision != input.revision()) {
            if (unchanged && revision == input.revision()+1) return item(id);
            throw conflict();
        }
        if (unchanged) return item(id);
        int changed = db.update("UPDATE manual_activities SET reconciliation=?,manic_common_id=?,manic_application=?,manic_observation_fingerprint=?,revision=revision+1,updated_at=now() WHERE id=? AND revision=? AND deleted_at IS NULL",
            input.decision(),input.manicCommonId(),input.manicApplication(),fingerprint,id,input.revision());
        if (changed == 0) throw conflict();
        return item(id);
    }

    @GetMapping
    @Transactional(readOnly=true)
    public Map<String,Object> day(@RequestParam LocalDate date) {
        if (date == null) throw invalid("需要日期。");
        List<Map<String,Object>> observations = observations(date);
        List<Map<String,Object>> activities = db.queryForList("SELECT * FROM manual_activities WHERE activity_date=? AND deleted_at IS NULL ORDER BY created_at,id",date);
        List<Map<String,Object>> result = new ArrayList<>();
        long manualKnown = 0, combined = 0, unresolved = 0;
        long manicTotal = db.query("SELECT total_seconds FROM manictime_days WHERE activity_date=?",rs -> rs.next()?rs.getLong(1):0L,date);
        combined += manicTotal;
        for (Map<String,Object> activity : activities) {
            Map<String,Object> rendered = render(activity,observations);
            result.add(rendered);
            Number duration = (Number)rendered.get("duration_seconds");
            if (duration != null) {
                manualKnown += duration.longValue();
                String status = (String)rendered.get("relationship_status");
                if (Set.of("possible_overlap","source_changed","source_missing").contains(status)) unresolved += duration.longValue();
                else if (!"same_activity".equals(status)) combined += duration.longValue();
            }
        }
        Map<String,Object> response = new LinkedHashMap<>();
        response.put("date",date.toString());
        response.put("activities",result);
        response.put("manictime_applications",observations);
        response.put("manual_known_seconds",manualKnown);
        response.put("manictime_foreground_seconds",manicTotal);
        response.put("combined_known_seconds",combined);
        response.put("unresolved_manual_seconds",unresolved);
        response.put("note","合并时长仅把已确认分开的手动时长与 ManicTime 前台观测相加；同一活动不重复计入，待确认重叠或来源变更先不计入。前台观测不等于主动使用或游戏时长。");
        return response;
    }

    private Map<String,Object> item(UUID id) {
        Map<String,Object> row = active(id);
        return render(row,observations(dateOf(row)));
    }

    private Map<String,Object> active(UUID id) {
        try { return db.queryForMap("SELECT * FROM manual_activities WHERE id=? AND deleted_at IS NULL",id); }
        catch (EmptyResultDataAccessException ex) { throw missing(); }
    }

    private LocalDate dateOf(Map<String,Object> row) { return LocalDate.parse(row.get("activity_date").toString()); }

    private LocalTime timeOf(Object value) {
        return value == null ? null : value instanceof LocalTime time ? time : LocalTime.parse(value.toString());
    }

    private List<Map<String,Object>> observations(LocalDate date) {
        return db.queryForList("SELECT common_id AS manic_common_id,application AS manic_application,sum(seconds) AS seconds " +
            "FROM manictime_observations WHERE activity_date=? GROUP BY common_id,application ORDER BY seconds DESC,application,common_id",date);
    }

    private String observationFingerprint(LocalDate date,Integer id,String application) {
        List<Map<String,Object>> rows = db.queryForList("SELECT report_id,hour_local,seconds FROM manictime_observations " +
            "WHERE activity_date=? AND common_id=? AND application=? ORDER BY report_id,hour_local,seconds",date,id,application);
        if (rows.isEmpty()) return null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (Map<String,Object> row : rows) {
                String canonical = row.get("report_id") + "\u0000" + row.get("hour_local") + "\u0000" + row.get("seconds") + "\n";
                digest.update(canonical.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable",ex);
        }
    }

    private Map<String,Object> render(Map<String,Object> row,List<Map<String,Object>> observations) {
        Map<String,Object> result = new LinkedHashMap<>();
        for (String key : List.of("id","activity_date","kind","name","duration_seconds","start_local","end_local","note",
            "steam_account_id","steam_app_id","revision","reconciliation","manic_common_id","manic_application","created_at","updated_at"))
            result.put(key,row.get(key));
        result.put("date",dateOf(row).toString());
        List<Map<String,Object>> matches = observations.stream()
            .filter(o -> normalize((String)o.get("manic_application")).equals(normalize((String)row.get("name")))).toList();
        result.put("possible_overlaps",matches);
        String decision=(String)row.get("reconciliation");
        Map<String,Object> selected = decision == null ? null : observations.stream().filter(o ->
            Objects.equals(o.get("manic_common_id"),row.get("manic_common_id")) &&
            Objects.equals(o.get("manic_application"),row.get("manic_application"))).findFirst().orElse(null);
        result.put("matched_manictime",selected);
        String fingerprint = selected == null ? null : observationFingerprint(dateOf(row),(Integer)row.get("manic_common_id"),(String)row.get("manic_application"));
        result.put("relationship_status",decision != null ? (selected == null ? "source_missing" :
            !Objects.equals(row.get("manic_observation_fingerprint"),fingerprint) ? "source_changed" : decision) :
            (matches.isEmpty() ? "unmatched" : "possible_overlap"));
        result.put("steam_note",row.get("steam_app_id") == null ? null : "Steam 标识只作身份引用，不推断当天游戏时长。");
        return result;
    }

    private String normalize(String value) {
        return Normalizer.normalize(value,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
            .replaceAll("[\\p{P}\\p{Z}\\s_]+", "");
    }
}
