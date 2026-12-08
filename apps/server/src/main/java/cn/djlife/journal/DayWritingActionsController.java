package cn.djlife.journal;

import cn.djlife.understanding.RecordUnderstandingService;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.*;

/** Day-level discovery only; all decisions continue through record-understanding confirmation. */
@RestController
@RequestMapping("/api/v1/day-writing/{date}/actions")
public class DayWritingActionsController {
    private final JdbcTemplate db;private final RecordUnderstandingService understanding;
    public DayWritingActionsController(JdbcTemplate db,RecordUnderstandingService understanding){this.db=db;this.understanding=understanding;}
    @GetMapping @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> read(@PathVariable LocalDate date){
        var sources=db.queryForList("SELECT s.*,EXISTS (SELECT 1 FROM understanding_jobs j WHERE j.source_type=s.source_type AND j.source_id=s.id AND j.purpose='record') AS has_job FROM (SELECT 'capture' AS source_type,id,revision FROM captures WHERE deleted_at IS NULL AND occurred_on=? UNION ALL SELECT 'journal',id,revision FROM journals WHERE deleted_at IS NULL AND journal_date=?) s ORDER BY source_type,id",date,date);
        var items=new ArrayList<Map<String,Object>>();
        for(var source:sources){
            String type=source.get("source_type").toString();UUID id=(UUID)source.get("id");long revision=((Number)source.get("revision")).longValue();
            var state=Boolean.TRUE.equals(source.get("has_job"))?understanding.view(type,id):Map.<String,Object>of();@SuppressWarnings("unchecked") var job=(Map<String,Object>)state.get("job");
            boolean current=job!=null && ((Number)job.get("source_revision")).longValue()==revision && !Set.of("stale","cancelled").contains(job.get("status"));
            var money=new ArrayList<Map<String,Object>>();var finance=new ArrayList<Map<String,Object>>();var projects=new ArrayList<Map<String,Object>>();var projectSpans=new ArrayList<Map<String,Object>>();var projectSuggestions=new ArrayList<Map<String,Object>>();
            if(current){
                for(var candidate:maps(state.get("candidates"))){if("pending".equals(candidate.get("status"))&&"occurred".equals(candidate.get("classification")))projectSpans.add(Map.of("id",candidate.get("id"),"quote",candidate.get("quote"),"quote_start",candidate.get("quote_start"),"quote_end",candidate.get("quote_end")));Object proposal=candidate.get("proposal");if("pending".equals(candidate.get("status"))&&proposal instanceof JsonNode node&&node.hasNonNull("finance"))money.add(candidate);}
                if("succeeded".equals(job.get("status")))for(var candidate:maps(state.get("candidates"))){
                    Object proposal=candidate.get("proposal");
                    if(!Set.of("pending","accepted").contains(candidate.get("status")) || !Set.of("occurred","planned").contains(candidate.get("classification")) || !(proposal instanceof JsonNode node) || !node.hasNonNull("project_suggestion"))continue;
                    int start=((Number)candidate.get("quote_start")).intValue(),end=((Number)candidate.get("quote_end")).intValue();
                    boolean linked=maps(state.get("association_candidates")).stream().anyMatch(a->Set.of("pending","accepted").contains(a.get("status")) && ((Number)a.get("quote_start")).intValue()<end && ((Number)a.get("quote_end")).intValue()>start && a.get("target") instanceof Map<?,?> target && "project".equals(target.get("type")));
                    if(!linked)projectSuggestions.add(Map.of("candidate_id",candidate.get("id"),"title",node.path("project_suggestion").path("title").asText(),"quote",candidate.get("quote"),"quote_start",start,"quote_end",end));
                }
                for(var candidate:maps(state.get("association_candidates"))){
                    if(!Set.of("pending","accepted").contains(candidate.get("status")))continue;
                    @SuppressWarnings("unchecked") var target=(Map<String,Object>)candidate.get("target");if(target==null)continue;
                    String targetType=Objects.toString(target.get("type"),"");
                    if(Set.of("finance_manual_record","finance_ledger_event").contains(targetType))finance.add(candidate);
                    if(Set.of("project","task").contains(targetType))projects.add(candidate);
                }
            }
            var item=new LinkedHashMap<String,Object>();item.put("source_type",type);item.put("source_id",id);item.put("source_revision",revision);var jobSummary=new LinkedHashMap<String,Object>();if(job!=null)for(String key:List.of("id","status","source_revision","message","error_code","lease_state","can_retry"))jobSummary.put(key,job.get(key));item.put("job",job==null?null:jobSummary);item.put("money_candidates",money);item.put("finance_references",finance);item.put("project_associations",projects);item.put("project_spans",projectSpans);item.put("project_suggestions",projectSuggestions);items.add(item);
        }
        return Map.of("date",date,"items",items);
    }
    @SuppressWarnings("unchecked") private static List<Map<String,Object>> maps(Object value){return value instanceof List<?> list?(List<Map<String,Object>>)list:List.of();}
}
