package cn.djlife.analysis;

import cn.djlife.memory.MemoryContextService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;
import java.util.List;

@RestController
@RequestMapping("/api/v1/day-analyses")
public class CodexDayAnalysisController {
    record HealthRef(String id,String version) {}
    record DraftInput(@NotBlank @Size(max=15000) String context_text,@Size(max=1000) String question,Boolean include_history,List<HealthRef> health_refs) {DraftInput(String context_text){this(context_text,null,null,null);}}
    private final CodexDayAnalysisService service;
    private final MemoryContextService memory;
    private final cn.djlife.knowledge.KnowledgeAccess knowledge;
    public CodexDayAnalysisController(CodexDayAnalysisService service,MemoryContextService memory,cn.djlife.knowledge.KnowledgeAccess knowledge) {
        this.service = service; this.memory=memory;this.knowledge=knowledge;
    }

    @GetMapping("/provider") Map<String,Object> provider() { return service.provider(); }
    @GetMapping("/{date}/memory-context") Map<String,Object> memoryContext(@PathVariable LocalDate date) {
        var result=new java.util.LinkedHashMap<String,Object>(memory.modelContext());
        result.put("date",date.toString());
        result.put("context_hash",RangeEvidenceService.hash(result.get("context_text").toString()));
        return result;
    }
    @PostMapping("/{date}/draft") Map<String,Object> draft(@PathVariable LocalDate date,
        @Valid @RequestBody DraftInput input) { validateHealth(date,input.health_refs());return service.draft(date,input.context_text(),input.question(),input.include_history()); }
    private void validateHealth(LocalDate date,List<HealthRef> refs){if(refs==null||refs.isEmpty())return;if(refs.size()!=1||refs.get(0)==null||!date.toString().equals(refs.get(0).id())||refs.get(0).version()==null||refs.get(0).version().isBlank())throw new cn.djlife.platform.ApiException(400,"HEALTH_CONTEXT_INVALID","健康摘要引用与分析日期不一致，请刷新当天资料。");try{knowledge.read(new cn.djlife.knowledge.KnowledgeAccess.Read("health_day",date.toString(),refs.get(0).version(),0,2));}catch(RuntimeException error){throw new cn.djlife.platform.ApiException(409,"HEALTH_CONTEXT_STALE","健康摘要授权或版本已变化，请刷新当天资料后再生成。");}}
}
