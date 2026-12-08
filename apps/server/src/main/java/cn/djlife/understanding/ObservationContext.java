package cn.djlife.understanding;

import cn.djlife.knowledge.KnowledgeAccess;
import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.time.LocalDate;
import java.util.*;

/** Small, source-dated device background. It never enters the memory evidence whitelist. */
@Service
public class ObservationContext {
    private final KnowledgeAccess knowledge;private final JdbcTemplate db;private final CommandBus commands;
    public ObservationContext(KnowledgeAccess knowledge,JdbcTemplate db,CommandBus commands){this.knowledge=knowledge;this.db=db;this.commands=commands;}
    @SuppressWarnings("unchecked") private static Map<String,Object> map(Object value){return (Map<String,Object>)value;}
    private static String prefix(String value,int limit){int end=Math.min(value.length(),limit);if(end>0&&end<value.length()&&Character.isHighSurrogate(value.charAt(end-1))&&Character.isLowSurrogate(value.charAt(end)))end--;return value.substring(0,end);}
    private static Map<?,?> section(Map<String,Object> fields,String key){return fields.get(key) instanceof Map<?,?> value?value:Map.of();}
    private static void measure(List<String> parts,String label,Object value,String unit){if(value!=null){Object shown=value instanceof Number number&&Double.isFinite(number.doubleValue())&&number.doubleValue()==Math.rint(number.doubleValue())?number.longValue():value;parts.add(label+" "+shown+unit);}}
    private static String excerpt(String type,Map<String,Object> read){
        Map<String,Object> fields=map(read.get("fields"));var parts=new ArrayList<String>();
        if(type.equals("health_day")){
            measure(parts,"睡眠",section(fields,"sleep").get("total_asleep_minutes"),"分钟");
            measure(parts,"心率均值",section(fields,"heart_rate").get("avg_bpm"),"次/分");
            measure(parts,"步数",section(fields,"activity").get("steps"),"步");
            measure(parts,"血氧均值",section(fields,"spo2").get("avg_pct"),"%");
            measure(parts,"设备压力均分",section(fields,"stress").get("avg_score"),"");
            var workouts=section(fields,"workouts");
            if(workouts.get("session_count") instanceof Number count&&count.intValue()>0){
                var sessions=new ArrayList<String>();
                if(workouts.get("sessions") instanceof List<?> values)for(Object value:values)if(value instanceof Map<?,?> session){
                    var bits=new ArrayList<String>();
                    if(session.get("activity_type")!=null)bits.add(prefix(session.get("activity_type").toString(),32));
                    measure(bits,"",session.get("duration_minutes"),"分钟");
                    if(!bits.isEmpty())sessions.add(String.join(" ",bits).strip());
                    if(sessions.size()==2)break;
                }
                parts.add("专项运动 "+count+"次"+(workouts.get("total_duration_minutes")==null?"":"，来源时长 "+workouts.get("total_duration_minutes")+"分钟")+(sessions.isEmpty()?"":"（"+String.join("、",sessions)+"）"));
            }
            return parts.isEmpty()?"":"设备健康观测："+String.join("；",parts)+"。缺失不补零，不作诊断。";
        }
        measure(parts,"前台观测",fields.get("total_seconds"),"秒");
        if(read.get("observations") instanceof List<?> observations){int count=0;for(Object raw:observations)if(raw instanceof Map<?,?> item&&item.get("application")!=null){parts.add("应用 "+prefix(item.get("application").toString(),40)+" "+item.get("seconds")+"秒");if(++count==2)break;}}
        return parts.isEmpty()?"":"ManicTime "+String.join("；",parts)+"。不代表注意力或人工活动。";
    }
    public Map<String,Object> prepare(Map<String,Object> job,int budget){
        if(job.get("source_date")==null||budget<350)return null;
        LocalDate to=LocalDate.parse(job.get("source_date").toString()),from=to.minusDays(6);
        var candidates=new LinkedHashMap<String,Object>();var included=new LinkedHashMap<String,Object>();var unavailable=new LinkedHashMap<String,Object>();
        var byType=new LinkedHashMap<String,List<Map<String,Object>>>();boolean healthAllowed=Boolean.TRUE.equals(db.queryForObject("SELECT enabled FROM health_knowledge_policy LIMIT 1",Boolean.class));
        for(String type:List.of("health_day","manictime")){
            included.put(type,0);candidates.put(type,null);unavailable.put(type,type.equals("health_day")&&!healthAllowed?"not_authorized":null);
            if(type.equals("health_day")&&!healthAllowed)continue;
            try{var page=knowledge.query(new KnowledgeAccess.Query("",List.of(type),from,to,false,false,null,50,8000,"literal"));candidates.put(type,page.getOrDefault("total",0));byType.put(type,new ArrayList<>());for(Object raw:(List<?>)page.getOrDefault("items",List.of()))byType.get(type).add(map(raw));if(Boolean.TRUE.equals(page.get("has_more")))unavailable.put(type,"query_page_limited");}
            catch(RuntimeException failure){unavailable.put(type,"query_unavailable");}
        }
        var coverage=new LinkedHashMap<String,Object>();coverage.put("window_days",7);coverage.put("candidates",candidates);coverage.put("included",included);coverage.put("omitted_budget",0);coverage.put("unavailable",unavailable);coverage.put("partial",true);
        var items=new ArrayList<Map<String,Object>>();var result=new LinkedHashMap<String,Object>();result.put("state","prepared");result.put("source_date",to.toString());result.put("from",from.toString());result.put("to",to.toString());result.put("items",items);result.put("coverage",coverage);result.put("budget_chars",budget);
        if(commands.encode(result).length()>budget)return null;
        int omitted=0;
        for(LocalDate day=to;!day.isBefore(from);day=day.minusDays(1))for(String type:List.of("health_day","manictime"))for(var identity:byType.getOrDefault(type,List.of())){
            if(!day.toString().equals(Objects.toString(identity.get("date"),"")))continue;
            var ref=map(identity.get("reference"));try{
                var read=map(knowledge.read(new KnowledgeAccess.Read(type,ref.get("id").toString(),ref.get("version").toString(),0,2000)).get("item"));
                if(!Boolean.TRUE.equals(read.get("available")))continue;
                String excerpt=excerpt(type,read);if(excerpt.isBlank())continue;
                items.add(Map.of("reference",Map.of("type",type,"id",ref.get("id"),"version",ref.get("version")),"date",day.toString(),"excerpt",excerpt));
                if(commands.encode(result).length()>budget){items.remove(items.size()-1);omitted++;}else included.put(type,((Number)included.get(type)).intValue()+1);
            }catch(RuntimeException failure){unavailable.put(type,"read_unavailable");}
        }
        coverage.put("omitted_budget",omitted);boolean partial=omitted>0||unavailable.values().stream().anyMatch(Objects::nonNull);for(String type:List.of("health_day","manictime")){Object total=candidates.get(type);if(total instanceof Number n&&n.longValue()>((Number)included.get(type)).longValue())partial=true;}coverage.put("partial",partial);
        while(commands.encode(result).length()>budget&&!items.isEmpty()){var removed=items.remove(items.size()-1);String type=map(removed.get("reference")).get("type").toString();included.put(type,((Number)included.get(type)).intValue()-1);omitted++;coverage.put("omitted_budget",omitted);coverage.put("partial",true);}
        return commands.encode(result).length()<=budget?result:null;
    }
    public void persist(Map<String,Object> job,Map<String,Object> snapshot){
        String table=job.get("chunk_id")==null?"understanding_jobs":"understanding_chunks";UUID id=UUID.fromString(job.get(job.get("chunk_id")==null?"id":"chunk_id").toString()),token=UUID.fromString(job.get("lease_token").toString());
        int updated=db.update("UPDATE "+table+" SET observation_context=?::jsonb WHERE id=? AND status='running' AND lease_token=? AND lease_until>now()",snapshot==null?null:commands.encode(snapshot),id,token);
        if(updated!=1)throw new ApiException(409,"SOURCE_CHANGED","理解租约已变化，未使用设备背景。");
    }
    public void markUsed(Map<String,Object> job){
        String table=job.get("chunk_id")==null?"understanding_jobs":"understanding_chunks";UUID id=UUID.fromString(job.get(job.get("chunk_id")==null?"id":"chunk_id").toString()),token=UUID.fromString(job.get("lease_token").toString());
        db.update("UPDATE "+table+" SET observation_context=jsonb_set(observation_context,'{state}','\"used\"'::jsonb) WHERE id=? AND status='running' AND lease_token=? AND lease_until>now() AND observation_context->>'state'='prepared'",id,token);
    }
}
