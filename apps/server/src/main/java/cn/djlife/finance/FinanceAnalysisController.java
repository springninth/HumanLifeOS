package cn.djlife.finance;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/finance")
public class FinanceAnalysisController {
    private final JdbcTemplate db;
    private final CommandBus commands;

    public FinanceAnalysisController(JdbcTemplate db, CommandBus commands) {
        this.db = db;
        this.commands = commands;
    }

    @GetMapping("/analysis")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String,Object> analysis(@RequestParam UUID batch,
                                        @RequestParam(required = false) String from,
                                        @RequestParam(required = false) String to) {
        LocalDate start = date(from), end = date(to);
        if (start != null && end != null && start.isAfter(end))
            throw new ApiException(400, "INVALID_DATE_RANGE", "起始日期不能晚于结束日期。");
        commands.one("SELECT id FROM finance_batches WHERE id=?", batch);
        List<FinanceAnalysis.Group> groups = new ArrayList<>();
        for (Map<String,Object> row : db.queryForList(
            "SELECT id,direction,payload FROM finance_groups WHERE batch_id=? ORDER BY id", batch)) {
            Map<String,Object> payload = commands.decode(row.get("payload").toString());
            Object observations = payload.get("observations");
            groups.add(new FinanceAnalysis.Group(row.get("id").toString(), row.get("direction").toString(),
                observations instanceof List<?> list ? list : List.of()));
        }
        return FinanceAnalysis.analyze(batch, start, end, groups);
    }

    private static LocalDate date(String value) {
        if (value == null || value.isBlank()) return null;
        try { return LocalDate.parse(value); }
        catch (DateTimeParseException e) { throw new ApiException(400, "INVALID_DATE", "日期请使用 YYYY-MM-DD。"); }
    }
}
