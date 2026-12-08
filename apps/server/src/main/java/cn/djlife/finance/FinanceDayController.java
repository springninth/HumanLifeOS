package cn.djlife.finance;

import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.*;

@RestController @RequestMapping("/api/v1/finance")
public class FinanceDayController {
    private final FinanceDayService days;
    public FinanceDayController(FinanceDayService days) { this.days = days; }
    @GetMapping("/days") Map<String,Object> days(@RequestParam UUID batch) { return days.days(batch); }
    @GetMapping("/day-summary") Map<String,Object> daySummary(@RequestParam LocalDate date,
        @RequestParam(required=false) UUID batch) { return days.daySummary(date,batch); }
}
