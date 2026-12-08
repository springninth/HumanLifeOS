package cn.djlife.knowledge;

import cn.djlife.memory.MemoryEvidence;
import cn.djlife.platform.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Consumer;

/** Canonical one-hop edges over existing facts. No inferred edges or second relationship store. */
final class KnowledgeRelations {
    interface EndpointResolver { Map<String,Object> resolve(String type,String id,String version); }
    private final JdbcTemplate db;private final ObjectMapper json;private final EndpointResolver resolver;private final MemoryEvidence memories;
    KnowledgeRelations(JdbcTemplate db,ObjectMapper json,EndpointResolver resolver,MemoryEvidence memories){this.db=db;this.json=json;this.resolver=resolver;this.memories=memories;}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
    private Map<String,Object> decode(String value){try{return json.readValue(value,new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String,Object>>(){});}catch(Exception e){throw new IllegalStateException(e);}}
    private static String hash(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    private static ApiException fail(int status,String code,String message){return new ApiException(status,code,message);}
    @SuppressWarnings("unchecked") private static Map<String,Object> map(Object value){return (Map<String,Object>)value;}
    private static String key(String type,String id){return type+":"+id;}
    private static String key(Map<String,Object> reference){return key(reference.get("type").toString(),reference.get("id").toString());}
    private static String versionKey(Map<String,Object> reference){return key(reference)+"@"+reference.get("version");}
    private Map<String,Object> endpoint(String type,String id,String version,Map<String,Map<String,Object>> cache){return cache.computeIfAbsent(key(type,id)+"@"+version,k->resolver.resolve(type,id,version));}
    private static Map<String,Object> exposed(Map<String,Object> endpoint){var value=new LinkedHashMap<>(endpoint);value.keySet().removeIf(k->k.startsWith("_"));return value;}

    Map<String,Object> page(KnowledgeAccess.Relations input){
        if(input==null||input.anchor()==null||input.anchor().type()==null||input.anchor().id()==null)throw fail(400,"KNOWLEDGE_INVALID_INPUT","缺少关系起点身份。");
        String direction=input.direction()==null?"both":input.direction();if(!Set.of("in","out","both").contains(direction))throw fail(400,"KNOWLEDGE_INVALID_INPUT","关系方向无效。");
        int limit=input.limit()==null?20:input.limit();if(limit<1||limit>50)throw fail(400,"KNOWLEDGE_LIMIT","关系每页须为1至50条。");
        var cache=new HashMap<String,Map<String,Object>>();var ref=input.anchor();var anchor=endpoint(ref.type(),ref.id(),ref.version(),cache);
        if(anchor.get("current_reference")==null)throw fail(404,"KNOWLEDGE_NOT_FOUND","关系起点不存在。");
        var coverage=new LinkedHashMap<String,Object>();coverage.put("scope","current_explicit_links");coverage.put("version_scope","current_relation_state_with_recorded_evidence_versions");coverage.put("inference",false);coverage.put("recursive",false);coverage.put("unsupported",List.of("historical_relation_sets","unindexed_entity_types","implicit_transitive_links"));
        if(!Boolean.TRUE.equals(anchor.get("version_current"))){if(input.cursor()!=null)throw fail(409,"KNOWLEDGE_CURSOR_STALE","起点当前版本已变化，请重新查询。");coverage.put("complete",false);coverage.put("reason","relation_history_not_retained");var response=new LinkedHashMap<String,Object>();response.put("anchor",exposed(anchor));response.put("current_anchor",exposed(endpoint(ref.type(),ref.id(),null,cache)));response.put("state","history_unavailable");response.put("items",List.of());response.put("total",0);response.put("counts",Map.of());response.put("has_more",false);response.put("next_cursor",null);response.put("as_of",hash(encode(exposed(anchor))));response.put("coverage",coverage);return response;}
        var types=input.types()==null?new TreeSet<String>():new TreeSet<>(input.types());
        String filter=hash(encode(Arrays.asList(anchor.get("reference"),direction,types,Boolean.TRUE.equals(input.include_unavailable()))));
        var items=new ArrayList<Map<String,Object>>();var relevant=new ArrayList<Map<String,Object>>();int[] excluded={0};
        walk(ref.type(),ref.id(),raw->{
            boolean outgoing=ref.type().equals(raw.get("s_type"))&&ref.id().equals(raw.get("s_id"));
            boolean incoming=ref.type().equals(raw.get("t_type"))&&ref.id().equals(raw.get("t_id"));
            if(direction.equals("in")&&!incoming||direction.equals("out")&&!outgoing)return;String relative=direction.equals("in")?"in":outgoing?"out":"in";
            String neighbor=raw.get(outgoing?"t_type":"s_type").toString();if(!types.isEmpty()&&!types.contains(neighbor))return;
            var edge=enrich(raw,cache);edge.put("direction",relative);relevant.add(edge);
            if(!Boolean.TRUE.equals(input.include_unavailable())){boolean transition="memory_transition".equals(edge.get("relationship"));var source=map(edge.get("source"));var target=map(edge.get("target"));boolean supportedTransition=transition&&"current".equals(source.get("source_review_state"))&&"current".equals(target.get("source_review_state"))&&source.get("current_reference")!=null&&target.get("current_reference")!=null;if(transition?!supportedTransition:!Boolean.TRUE.equals(source.get("available"))||!Boolean.TRUE.equals(target.get("available"))){excluded[0]++;return;}}
            items.add(edge);
        });
        relevant.sort(Comparator.comparing(e->e.get("id").toString()));items.sort(Comparator.comparing(e->e.get("id").toString()));
        var guards=new TreeMap<String,Object>();cache.forEach((identity,endpoint)->guards.put(identity,endpoint.get("_guard")));
        String asOf=hash(encode(List.of(exposed(anchor),relevant,guards))),last=null;
        if(input.cursor()!=null){Map<String,Object> cursor;try{cursor=decode(new String(Base64.getUrlDecoder().decode(input.cursor()),StandardCharsets.UTF_8));}catch(Exception e){throw fail(400,"KNOWLEDGE_INVALID_CURSOR","关系游标无效。");}if(!filter.equals(cursor.get("filter")))throw fail(400,"KNOWLEDGE_INVALID_CURSOR","关系游标与筛选不一致。");if(!asOf.equals(cursor.get("as_of")))throw fail(409,"KNOWLEDGE_CURSOR_STALE","显式关系或相关版本已变化，请重新查询。");if(!(cursor.get("last") instanceof String))throw fail(400,"KNOWLEDGE_INVALID_CURSOR","关系游标位置无效。");last=cursor.get("last").toString();}
        var counts=new TreeMap<String,Integer>();for(var edge:items)counts.merge(edge.get("relationship").toString(),1,Integer::sum);
        var page=new ArrayList<Map<String,Object>>();boolean more=false;for(var edge:items){if(last!=null&&edge.get("id").toString().compareTo(last)<=0)continue;if(page.size()==limit){more=true;break;}page.add(edge);}
        coverage.put("complete",true);coverage.put("excluded_unavailable",excluded[0]);
        var result=new LinkedHashMap<String,Object>();result.put("anchor",exposed(anchor));result.put("state","current");result.put("items",page);result.put("total",items.size());result.put("counts",counts);result.put("has_more",more);result.put("next_cursor",more?Base64.getUrlEncoder().withoutPadding().encodeToString(encode(Map.of("filter",filter,"as_of",asOf,"last",page.get(page.size()-1).get("id"))).getBytes(StandardCharsets.UTF_8)):null);result.put("as_of",asOf);result.put("coverage",coverage);return result;
    }

    /** A single streaming edge walk, not a relations() call for every archived node. */
    long[] export(Set<String> selectedIdentities,Set<String> selectedVersions,Consumer<Map<String,Object>> consumer){
        var cache=new HashMap<String,Map<String,Object>>();long[] counts={0,0};
        walk(null,null,raw->{if(!selectedIdentities.contains(key(raw.get("s_type").toString(),raw.get("s_id").toString()))&&!selectedIdentities.contains(key(raw.get("t_type").toString(),raw.get("t_id").toString())))return;
            var edge=enrich(raw,cache);edge.put("direction","out");for(String side:List.of("source","target")){var endpoint=map(edge.get(side));boolean included=selectedVersions.contains(versionKey(map(endpoint.get("reference"))));if(included)endpoint.put("archive_state","included");else{counts[1]++;var outside=new LinkedHashMap<String,Object>();for(String field:List.of("reference","version_basis","recorded_version"))outside.put(field,endpoint.get(field));outside.put("archive_state","outside_archive");edge.put(side,outside);}}
            if("outside_archive".equals(map(edge.get("source")).get("archive_state")))for(String field:List.of("quote","quote_start","quote_end","quote_truncated"))edge.remove(field);
            consumer.accept(edge);counts[0]++;
        });return counts;
    }
    private Map<String,Object> enrich(Map<String,Object> raw,Map<String,Map<String,Object>> cache){
        var source=endpoint(raw.get("s_type").toString(),raw.get("s_id").toString(),Objects.toString(raw.get("s_version"),null),cache);var target=endpoint(raw.get("t_type").toString(),raw.get("t_id").toString(),Objects.toString(raw.get("t_version"),null),cache);
        var edge=new LinkedHashMap<String,Object>();for(String field:List.of("id","origin","relationship"))edge.put(field,raw.get(field));edge.put("source",exposed(source));edge.put("target",exposed(target));
        var extra=map(raw.get("extra"));if(extra!=null){for(String field:List.of("quote_start","quote_end","association_id","association_revision","association_state","acceptance_origin","binding_origin","evidence_class","reference_id","candidate_id","evidence_id","source_review_state","locator","transition_direction","operation_origin","old_memory","new_memory"))if(extra.get(field)!=null)edge.put(field,extra.get(field));if(extra.get("quote")!=null){String quote=extra.get("quote").toString();String snippet=UnicodeSlices.prefix(quote,500);edge.put("quote",snippet);edge.put("quote_truncated",snippet.length()<quote.length());}
            if(extra.get("source_hash")!=null)edge.put("source_current",Boolean.TRUE.equals(source.get("version_current"))&&Boolean.TRUE.equals(source.get("current_available"))&&Objects.equals(extra.get("source_hash"),source.get("_current_content_hash")));
        }return edge;
    }
    private static String literal(String value){return "'"+value+"'";}
    private static String select(String id,String origin,String relationship,String st,String sid,String sv,String tt,String tid,String tv,String extra,String from){String relationSql=relationship.startsWith("CASE WHEN ")?relationship:literal(relationship);return "SELECT ("+id+")::text AS id,"+literal(origin)+"::text AS origin,("+relationSql+")::text AS relationship,("+st+")::text AS s_type,("+sid+")::text AS s_id,("+sv+")::text AS s_version,("+tt+")::text AS t_type,("+tid+")::text AS t_id,("+tv+")::text AS t_version,"+extra+" AS extra FROM "+from;}
    private static List<String> statements(){
        var sql=new ArrayList<String>();
        String[][] fields={{"tasks","task","project_id","project",null},{"daily_events","daily_event","project_id","project",null},{"collections","collection","project_id","project",null},{"collections","collection","parent_id","collection",null},{"daily_events","daily_event","collection_id","collection",null},{"finance_manual_records","finance_manual_record","collection_id","collection",null},{"daily_events","daily_event","source_capture_id","capture","source_capture_revision"},{"daily_events","daily_event","source_journal_id","journal","source_journal_revision"},{"collections","collection","source_document_id","source",null}};
        for(var field:fields){String relationship=field[2].startsWith("source_")?"source_provenance":field[3].equals("project")?"project_membership":field[2].equals("parent_id")?"collection_membership":"registered_collection_link";sql.add(select("'fk:"+field[1]+":'||id||':"+field[2]+"'",field[0],relationship,literal(field[1]),"id","NULL",literal(field[3]),field[2],field[4]==null?"NULL":field[4],"'{}'::jsonb",field[0]+" WHERE "+field[2]+" IS NOT NULL"));}
        sql.add(select("'inline:'||record_type||':'||record_id||':'||reference_id||':'||target_type||':'||target_id","editor_record_links","inline_reference","record_type","record_id","NULL","target_type","target_id","NULL","jsonb_build_object('reference_id',reference_id)","editor_record_links"));
        sql.add(select("'understanding:'||l.candidate_id||':'||l.target_type||':'||l.target_id","understanding_record_links","created_from_understanding","l.source_type","l.source_id","l.source_revision","CASE WHEN l.target_type='event' THEN 'daily_event' ELSE l.target_type END","l.target_id","(SELECT target->>'version' FROM jsonb_array_elements(c.accepted_targets) target WHERE target->>'type'=l.target_type AND target->>'id'=l.target_id::text LIMIT 1)","jsonb_build_object('candidate_id',l.candidate_id,'quote',c.quote,'quote_start',c.quote_start,'quote_end',c.quote_end,'source_hash',c.source_hash)","understanding_record_links l JOIN understanding_candidates c ON c.id=l.candidate_id WHERE c.status='accepted'"));
        sql.add(select("'association:'||a.id","understanding_associations","CASE WHEN a.acceptance_origin='automatic' THEN 'automatic_association' ELSE 'confirmed_association' END","j.source_type","j.source_id","j.source_revision","coalesce(a.bound_target_type,a.target_type)","coalesce(a.bound_target_id,a.target_id)","coalesce(a.bound_target_version,a.target_version)","jsonb_build_object('association_id',a.id,'association_revision',a.revision,'association_state',a.status,'acceptance_origin',a.acceptance_origin,'binding_origin',a.binding_origin,'evidence_class',CASE WHEN a.acceptance_origin='automatic' THEN 'system_derived' ELSE 'human_confirmed' END,'quote',a.quote,'quote_start',a.quote_start,'quote_end',a.quote_end,'source_hash',j.source_hash)","understanding_associations a JOIN understanding_jobs j ON j.id=a.job_id WHERE a.status='accepted'"));
        sql.add(select("'record_link:'||id","record_links","same_experience","'daily_event'","left_id","NULL","right_type","right_id","NULL","'{}'::jsonb","record_links WHERE deleted_at IS NULL"));
        sql.add(select("'collection_evidence:'||id","record_candidates","accepted_collection_evidence","source_type","source_id","source_revision","'collection'","accepted_collection_id","NULL","jsonb_build_object('candidate_id',id,'quote',quote,'quote_start',quote_start,'quote_end',quote_end)","record_candidates WHERE status='accepted' AND accepted_collection_id IS NOT NULL"));
        sql.add(select("'intake:'||r.id","intake_capture_references","registered_source_file","'capture'","r.capture_id","NULL","'source_file'","r.source_id","NULL","jsonb_build_object('locator',r.locator)","intake_capture_references r"));return sql;
    }
    private void walk(String anchorType,String anchorId,Consumer<Map<String,Object>> consumer){
        String sql="SELECT * FROM ("+String.join(" UNION ALL ",statements())+") edges"+(anchorType==null?"":" WHERE (s_type=? AND s_id=?) OR (t_type=? AND t_id=?)");
        db.query(connection->{var statement=connection.prepareStatement(sql);statement.setFetchSize(100);if(anchorType!=null){statement.setString(1,anchorType);statement.setString(2,anchorId);statement.setString(3,anchorType);statement.setString(4,anchorId);}return statement;},(org.springframework.jdbc.core.RowCallbackHandler)rs->{var row=new LinkedHashMap<String,Object>();for(String field:List.of("id","origin","relationship","s_type","s_id","s_version","t_type","t_id","t_version"))row.put(field,rs.getString(field));row.put("extra",decode(rs.getString("extra")));consumer.accept(row);});
        walkMemory(anchorType,anchorId,consumer);
    }
    private void walkMemory(String type,String id,Consumer<Map<String,Object>> consumer){
        String scope="";var args=new ArrayList<Object>();if(type!=null){if(type.equals("memory")){scope=" WHERE m.id::text=? OR EXISTS(SELECT 1 FROM memory_understanding_candidates c WHERE c.replacement_applied AND ((c.replaces_memory_id=m.id AND c.accepted_memory_id::text=?) OR (c.accepted_memory_id=m.id AND c.replaces_memory_id::text=?)))";args.add(id);args.add(id);args.add(id);}else{scope=" WHERE (m.source_type=? AND m.source_id::text=?) OR EXISTS(SELECT 1 FROM memory_understanding_candidates c WHERE c.status='accepted' AND c.accepted_memory_id=m.id AND c.source_type=? AND c.source_id::text=?)";args.add(type.equals("daily_event")?"daily_event":type);args.add(id);args.add(type);args.add(id);}}
        var seen=new HashSet<String>();for(var raw:db.queryForList("SELECT m.* FROM memory_items m"+scope+" ORDER BY m.id",args.toArray())){var memory=CommandBus.normalize(raw);String memoryId=memory.get("id").toString();for(var evidence:memories.all(memory,false)){var reference=map(evidence.get("source_reference"));if(reference==null)continue;var edge=raw("memory_evidence:"+memoryId+":"+evidence.get("id"),"memory_items","confirmed_memory_evidence",reference.get("type").toString(),reference.get("id").toString(),reference.get("version").toString(),"memory",memoryId,null,evidence);if(touches(edge,type,id))consumer.accept(edge);}
            for(var replacement:memories.replacements(memory,false)){if(!"replaces".equals(replacement.get("relationship")))continue;var old=map(replacement.get("old_memory"));var next=map(replacement.get("new_memory"));String edgeId="memory_replacement:"+replacement.get("candidate_id");if(!seen.add(edgeId))continue;var extra=new LinkedHashMap<String,Object>();for(String field:List.of("candidate_id","transition_direction","operation_origin","old_memory","new_memory"))extra.put(field,replacement.get(field));var edge=raw(edgeId,"memory_understanding_candidates","memory_transition","memory",old.get("id").toString(),old.get("recorded_version").toString(),"memory",next.get("id").toString(),null,extra);if(touches(edge,type,id))consumer.accept(edge);}
        }
    }
    private static boolean touches(Map<String,Object> edge,String type,String id){return type==null||(type.equals(edge.get("s_type"))&&id.equals(edge.get("s_id")))||(type.equals(edge.get("t_type"))&&id.equals(edge.get("t_id")));}
    private static Map<String,Object> raw(String identity,String origin,String relationship,String st,String sid,String sv,String tt,String tid,String tv,Map<String,Object> extra){var row=new LinkedHashMap<String,Object>();row.put("id",identity);row.put("origin",origin);row.put("relationship",relationship);row.put("s_type",st);row.put("s_id",sid);row.put("s_version",sv);row.put("t_type",tt);row.put("t_id",tid);row.put("t_version",tv);row.put("extra",extra);return row;}
}
