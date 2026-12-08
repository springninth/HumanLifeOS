package cn.djlife.journal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.*;

/** Read-only projection of the independently saved writing for one day. */
@RestController
@RequestMapping("/api/v1/day-writing")
public class DayWritingController {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    public DayWritingController(JdbcTemplate db,ObjectMapper json){this.db=db;this.json=json;}

    @GetMapping("/{date}")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> readHttp(@PathVariable LocalDate date,@RequestParam(name="include_sources",defaultValue="false") boolean includeSources){return read(date,includeSources);}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> read(LocalDate date){return read(date,false);}
    private Map<String,Object> read(LocalDate date,boolean includeSources){
        var rows=new ArrayList<>(db.queryForList("""
            SELECT 'capture' AS source_type,id,revision,source_label AS title,content AS body,
                   content_doc::text AS content_doc,created_at AS recorded_at,occurred_on,
                   CASE WHEN (created_at AT TIME ZONE 'Asia/Shanghai')::date=occurred_on
                        THEN 'recorded_same_day' ELSE 'backfilled' END AS time_basis
            FROM captures WHERE deleted_at IS NULL AND occurred_on=?
            UNION ALL
            SELECT 'journal',id,revision,NULL AS title,body,content_doc::text,created_at,journal_date,'undated'
            FROM journals WHERE deleted_at IS NULL AND journal_date=?
            ORDER BY recorded_at,id
            """,date,date));
        if(includeSources)rows.addAll(db.queryForList("SELECT 'source' AS source_type,id,revision,relative_path AS title,body,NULL::text AS content_doc,NULL::timestamptz AS recorded_at,document_date AS occurred_on,'undated' AS time_basis FROM source_documents WHERE present=true AND document_date=? AND body ~ '[^[:space:]]' ORDER BY relative_path,id",date));
        var entries=new ArrayList<Map<String,Object>>();
        var bodies=new ArrayList<String>();
        for(var row:rows){
            var entry=new LinkedHashMap<String,Object>(row);
            String doc=(String)entry.get("content_doc");
            if(doc!=null){
                try{JsonNode parsed=json.readTree(doc);entry.put("content_doc",parsed);}
                catch(Exception error){throw new IllegalStateException("Invalid stored writing document",error);}
            }
            String text=(String)entry.get("body");
            if(text!=null&&!text.isBlank())bodies.add(text);
            entries.add(entry);
        }
        var phaseReferences=db.queryForList("""
            SELECT id,COALESCE(NULLIF(trim(source_label),''),NULLIF(left(regexp_replace(split_part(content,chr(10),1),'^#+[[:space:]]*',''),72),''),'阶段记录') AS title,
                   occurred_on,revision
            FROM captures WHERE deleted_at IS NULL AND phase_dates @> jsonb_build_array(?::text)
            ORDER BY occurred_on,id
            """,date.toString())
            .stream().map(cn.djlife.platform.CommandBus::normalize).toList();
        return Map.of("date",date,"entries",entries,"body",String.join("\n\n",bodies),"phase_references",phaseReferences);
    }
}
