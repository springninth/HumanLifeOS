package cn.djlife.platform;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/v1")
public class EditorReferenceController {
    private final EditorReferences references;
    public EditorReferenceController(EditorReferences references) { this.references=references; }
    @PostMapping("/editor-references/resolve")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> resolve(@RequestBody JsonNode body) { return Map.of("items",references.resolve(body)); }
    @GetMapping("/editor-reference-options")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> options(@RequestParam String type,@RequestParam(defaultValue="") String q,@RequestParam(required=false) LocalDate date,@RequestParam(required=false) LocalDate from,@RequestParam(required=false) LocalDate to,@RequestParam(required=false) java.math.BigDecimal min_amount,@RequestParam(required=false) java.math.BigDecimal max_amount,@RequestParam(required=false) String category,@RequestParam(required=false) String source,@RequestParam(defaultValue="0") int offset,@RequestParam(required=false) String kind,@RequestParam(required=false) String account) { return references.options(type,q,date,from,to,min_amount,max_amount,category,source,offset,kind,account); }
}
