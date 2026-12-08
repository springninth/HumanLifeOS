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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/finance")
public class FinanceRelationshipCandidateController {
    private final JdbcTemplate db;
    private final CommandBus commands;
    public FinanceRelationshipCandidateController(JdbcTemplate db, CommandBus commands) {
        this.db = db;
        this.commands = commands;
    }

    @GetMapping("/relationship-candidates")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String,Object> candidates(@RequestParam UUID batch,
                                          @RequestParam(defaultValue = "all") String kind,
                                          @RequestParam(defaultValue = "0") int offset) {
        if (!Set.of("all", "refund_link", "transfer_pair", "cross_platform_same_amount").contains(kind))
            throw new ApiException(400, "INVALID_KIND", "候选类型无效。");
        if (offset < 0 || offset > 100_000) throw new ApiException(400, "INVALID_OFFSET", "偏移量超出范围。");
        commands.one("SELECT id FROM finance_batches WHERE id=?", batch);
        List<FinanceRelationshipCandidates.Group> groups = new ArrayList<>();
        for (Map<String,Object> row : db.queryForList(
            "SELECT id,platform,transaction_id,direction,payload FROM finance_groups WHERE batch_id=? ORDER BY id", batch)) {
            Object observations = commands.decode(row.get("payload").toString()).get("observations");
            groups.add(new FinanceRelationshipCandidates.Group(batch, UUID.fromString(row.get("id").toString()),
                row.get("platform").toString(), row.get("transaction_id").toString(), row.get("direction").toString(),
                observations instanceof List<?> list ? list : List.of()));
        }
        return FinanceRelationshipCandidates.analyze(batch, kind, offset, groups);
    }
}
