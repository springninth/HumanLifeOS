package cn.djlife.knowledge.answers;

import cn.djlife.analysis.AiFailure;
import cn.djlife.memory.ProfileLifeEvidence;
import cn.djlife.platform.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;

/** Durable answers; an explicit topic request can save a source-backed memory. */
@Service
public class HistoryAnswerService {
 public record Create(String title){}
 public record PageContext(LocalDate from,LocalDate to,String page){}
 public record Question(String question,UUID parent_turn_id,Long expected_conversation_revision,PageContext page_context,String memory_topic){public Question(String question,UUID parent_turn_id,Long expected_conversation_revision){this(question,parent_turn_id,expected_conversation_revision,null,null);}public Question(String question,UUID parent_turn_id,Long expected_conversation_revision,PageContext page_context){this(question,parent_turn_id,expected_conversation_revision,page_context,null);}}
 private cn.djlife.memory.TopicMemoryWriter topicWriter;
 @org.springframework.beans.factory.annotation.Autowired public void topicWriter(cn.djlife.memory.TopicMemoryWriter value){this.topicWriter=value;}
 private LifeAgentService lifeAgent;
 @org.springframework.beans.factory.annotation.Autowired(required=false) public void lifeAgent(LifeAgentService value){this.lifeAgent=value;}
 private cn.djlife.ai.AiCallGate control;
 @org.springframework.beans.factory.annotation.Autowired private AutomaticTopicMemory automaticTopics;
 public void discoverAutomaticTopics(){automaticTopics.discover(provider.model());}
 @org.springframework.beans.factory.annotation.Autowired public void control(cn.djlife.ai.AiCallGate value){this.control=value;}
 private final JdbcTemplate db;private final CommandBus commands;private final ObjectMapper json;private final HistoryAnswerProvider provider;private final HistoryAnswerEvidence evidence;private final TransactionTemplate tx;
 private final ProfileLifeEvidence lifeEvidence;
 public HistoryAnswerService(JdbcTemplate db,CommandBus commands,ObjectMapper json,HistoryAnswerProvider provider,HistoryAnswerEvidence evidence,PlatformTransactionManager manager,ProfileLifeEvidence lifeEvidence){this.db=db;this.commands=commands;this.json=json;this.provider=provider;this.evidence=evidence;this.lifeEvidence=lifeEvidence;tx=new TransactionTemplate(manager);}
 private static ApiException invalid(String text){return new ApiException(400,"INVALID_REQUEST",text);}
 private Map<String,Object> conversation(UUID id){return commands.one("SELECT * FROM knowledge_conversations WHERE id=?",id);}
 private Map<String,Object> row(UUID conversation,UUID id){return commands.one("SELECT * FROM knowledge_answer_turns WHERE id=? AND conversation_id=?",id,conversation);}
 private Map<String,Object> object(Object value){return json.convertValue(value,new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String,Object>>(){});}
 private static int limit(Integer value){int limit=value==null?20:value;if(limit<1||limit>50)throw invalid("每页1至50项。");return limit;}
 private static int offset(Integer value){int offset=value==null?0:value;if(offset<0)throw invalid("分页位置无效。");return offset;}
 private static boolean expired(Map<String,Object> row){return row.get("lease_until")!=null&&Instant.parse(row.get("lease_until").toString()).isBefore(Instant.now());}
 public Map<String,Object> create(Create input,String key){String title=input==null||input.title()==null?"个人历史问答":input.title().strip();if(title.isBlank()||title.length()>120)throw invalid("会话标题应为1至120字符。");return commands.execute(key,"knowledge.conversations.create",Map.of("title",title),null,()->{UUID id=UUID.randomUUID();db.update("INSERT INTO knowledge_conversations(id,title) VALUES(?,?)",id,title);return new LinkedHashMap<>(Map.of("conversation",conversation(id)));});}
 public Map<String,Object> list(Integer off,Integer size){int offset=offset(off),limit=limit(size);var rows=db.queryForList("SELECT * FROM knowledge_conversations ORDER BY updated_at DESC,id LIMIT ? OFFSET ?",limit,offset).stream().map(CommandBus::normalize).toList();long total=db.queryForObject("SELECT count(*) FROM knowledge_conversations",Long.class);var result=new LinkedHashMap<String,Object>();result.put("items",rows);result.put("total",total);result.put("has_more",offset+rows.size()<total);result.put("next_offset",offset+rows.size()<total?offset+rows.size():null);return result;}
 public Map<String,Object> turns(UUID id,Integer off,Integer size){var conversation=conversation(id);int offset=offset(off),limit=limit(size);var rows=db.queryForList("SELECT * FROM knowledge_answer_turns WHERE conversation_id=? ORDER BY created_at,id LIMIT ? OFFSET ?",id,limit,offset).stream().map(CommandBus::normalize).map(this::view).toList();long total=db.queryForObject("SELECT count(*) FROM knowledge_answer_turns WHERE conversation_id=?",Long.class,id);var result=new LinkedHashMap<String,Object>();result.put("conversation",conversation);result.put("items",rows);result.put("total",total);result.put("has_more",offset+rows.size()<total);result.put("next_offset",offset+rows.size()<total?offset+rows.size():null);return result;}
 public Map<String,Object> get(UUID conversation,UUID id){return Map.of("conversation",conversation(conversation),"turn",view(row(conversation,id)));}
 public Map<String,Object> ask(UUID conversation,Question input,String key){
  if(input==null||input.question()==null||input.question().isBlank()||input.question().length()>2000||input.expected_conversation_revision()==null)throw invalid("请填写问题并提交会话版本。");
  String topic=input.memory_topic()==null?null:input.memory_topic().strip();if(topic!=null&&(topic.isBlank()||topic.length()>120||topic.chars().anyMatch(Character::isISOControl)))throw invalid("主题须为1至120个字符，不能包含控制字符。");
  PageContext scope=input.page_context();Map<String,Object> pageContext=null;
  if(scope!=null){if(scope.from()==null||scope.to()==null||scope.from().isAfter(scope.to())||java.time.temporal.ChronoUnit.DAYS.between(scope.from(),scope.to())>730||scope.page()==null||scope.page().isBlank()||scope.page().length()>80||scope.page().chars().anyMatch(Character::isISOControl))throw invalid("页面选期须有有效起止日期、页面名称且不超过731天。");pageContext=Map.of("from",scope.from().toString(),"to",scope.to().toString(),"page",scope.page());}
  var payload=new LinkedHashMap<String,Object>();payload.put("question",input.question());payload.put("parent_turn_id",input.parent_turn_id());payload.put("expected_conversation_revision",input.expected_conversation_revision());if(pageContext!=null)payload.put("page_context",pageContext);if(topic!=null)payload.put("memory_topic",topic);
  Map<String,Object> selectedContext=pageContext;
  return commands.execute(key,"knowledge.conversations.ask/"+conversation,payload,null,()->{
   var current=commands.one("SELECT * FROM knowledge_conversations WHERE id=? FOR UPDATE",conversation);if(((Number)current.get("revision")).longValue()!=input.expected_conversation_revision())throw new ApiException(412,"REVISION_MISMATCH","会话已更新，请先读取最新记录。");
   var parent=new LinkedHashMap<String,Object>();if(input.parent_turn_id()!=null){var previous=row(conversation,input.parent_turn_id());if(!"succeeded".equals(previous.get("status")))throw invalid("追问只能引用本会话已完成的一轮。");parent.put("turn_id",previous.get("id"));parent.put("question",previous.get("question"));var answer=object(previous.get("answer"));parent.put("ai_answer_context",HistoryAnswerEvidence.prefix(Objects.toString(answer.get("text"),""),1500));parent.put("not_original_evidence",true);var refs=new ArrayList<Object>();if(answer.get("citations") instanceof List<?> citations)for(Object raw:citations){var citation=HistoryAnswerEvidence.map(raw);if(citation.get("reference")!=null&&refs.size()<4)refs.add(citation.get("reference"));}parent.put("references",refs);}if(selectedContext!=null&&topic==null)parent.put("page_context",selectedContext);if(topic!=null)parent.put("memory_topic",topic);
   UUID id=UUID.randomUUID();db.update("INSERT INTO knowledge_answer_turns(id,conversation_id,parent_turn_id,question,status,stage,model,parent_context,request_key) VALUES(?,?,?,?,'queued','plan',?,?::jsonb,?)",id,conversation,input.parent_turn_id(),input.question(),provider.model(),commands.encode(parent),key);
   if(topic!=null)db.update("UPDATE knowledge_answer_turns SET grant_limit=1,grant_remaining=1 WHERE id=?",id);
   else if(lifeAgent!=null&&provider.supportsAgent())db.update("UPDATE knowledge_answer_turns SET grant_limit=8,grant_remaining=8 WHERE id=?",id);
   db.update("UPDATE knowledge_conversations SET revision=revision+1,updated_at=now() WHERE id=?",conversation);return new LinkedHashMap<>(get(conversation,id));
  });
 }
 public Map<String,Object> retry(UUID conversation,UUID id,String key){return commands.execute(key,"knowledge.conversations.retry/"+conversation+"/"+id,Map.of(),null,()->{
  commands.one("SELECT * FROM knowledge_conversations WHERE id=? FOR UPDATE",conversation);var current=commands.one("SELECT * FROM knowledge_answer_turns WHERE id=? AND conversation_id=? FOR UPDATE",id,conversation);if("running".equals(current.get("status"))&&expired(current)){db.update("UPDATE knowledge_answer_turns SET status='interrupted',lease_token=NULL,lease_until=NULL,error_code='WORKER_LEASE_EXPIRED' WHERE id=?",id);current=row(conversation,id);}
  if(Set.of("failed","interrupted").contains(current.get("status"))){if("TOPIC_EVIDENCE_INSUFFICIENT".equals(current.get("error_code"))){db.update("UPDATE knowledge_answer_turns SET evidence=NULL WHERE id=?",id);current=row(conversation,id);}var parentContext=object(current.get("parent_context"));if(parentContext.containsKey("automatic_topic"))return new LinkedHashMap<>(get(conversation,id));boolean topic=parentContext.get("memory_topic")!=null;boolean agent=!topic&&lifeAgent!=null&&provider.supportsAgent();int grants=topic?1:agent?8:current.get("plan")==null?2:1;String stage=agent?"plan":current.get("plan")==null?"plan":current.get("evidence")==null?"evidence":"answer";db.update("UPDATE knowledge_answer_turns SET status='queued',stage=?,grant_limit=?,grant_remaining=?,grant_used=0,error_code=NULL,message=NULL,lease_token=NULL,lease_until=NULL,revision=revision+1,updated_at=now() WHERE id=?",stage,grants,grants,id);}
  return new LinkedHashMap<>(get(conversation,id));
 });}
 private Map<String,Object> view(Map<String,Object> row){var result=new LinkedHashMap<String,Object>();for(String field:List.of("id","conversation_id","parent_turn_id","question","revision","status","stage","provider","model","model_effort","model_settings_revision","stage_runtimes","plan","evidence","answer","error_code","message","created_at","updated_at","request_key"))result.put(field,row.get(field));result.put("stored_status",row.get("status"));boolean expired="running".equals(row.get("status"))&&expired(row);String state=expired?"interrupted":row.get("status").toString();result.put("status",state);result.put("lease_state",expired?"expired":"running".equals(state)?"active":"none");if(expired){result.put("error_code","WORKER_LEASE_EXPIRED");result.put("message","任务状态未按时更新；读取不会重试，请主动恢复。");}result.put("attempts",Map.of("plan",row.get("plan_attempts"),"answer",row.get("answer_attempts"),"scope","cumulative_stage_attempts"));result.put("grant",Map.of("limit",row.get("grant_limit"),"remaining",row.get("grant_remaining"),"used",row.get("grant_used")));result.put("can_retry",(row.get("parent_context")==null||!object(row.get("parent_context")).containsKey("automatic_topic"))&&Set.of("failed","interrupted").contains(state));result.put("recovery",Set.of("failed","interrupted").contains(state)?AiFailure.recovery(Objects.toString(result.get("error_code"),"UNKNOWN")):null);result.put("evidence_current",evidence.current(row.get("evidence")));return result;}
 private Map<String,Object> claim(boolean savedOnly){return tx.execute(status->{db.update("UPDATE knowledge_answer_turns SET status='interrupted',error_code='WORKER_LEASE_EXPIRED',message='任务未按时完成，等待主动恢复',lease_token=NULL,lease_until=NULL,revision=revision+1,updated_at=now() WHERE status='running' AND lease_until<=now()");var rows=db.queryForList("SELECT * FROM knowledge_answer_turns WHERE status='queued' AND "+AutomaticTopicMemory.eligibleSql()+(savedOnly?" AND "+AutomaticTopicMemory.savedOutputSql():"")+" ORDER BY coalesce("+AutomaticTopicMemory.AUTO+",false),created_at,id FOR UPDATE SKIP LOCKED LIMIT 1");if(rows.isEmpty())return null;UUID id=(UUID)rows.get(0).get("id"),token=UUID.randomUUID();db.update("UPDATE knowledge_answer_turns SET status='running',lease_token=?,lease_until=now()+interval '240 seconds',updated_at=now() WHERE id=?",token,id);return commands.one("SELECT * FROM knowledge_answer_turns WHERE id=?",id);});}
 private boolean reserve(UUID id,UUID token,String stage){return Boolean.TRUE.equals(tx.execute(status->{var rows=db.queryForList("SELECT * FROM knowledge_answer_turns WHERE id=? AND lease_token=? AND status='running' AND lease_until>now() FOR UPDATE",id,token);if(rows.isEmpty())return false;var row=rows.get(0);if(((Number)row.get("grant_remaining")).intValue()<1)throw invalid("本轮授权已用完，请主动恢复。");if(automaticTopics!=null&&row.get("parent_context")!=null)automaticTopics.reserve(id,object(CommandBus.normalize(row).get("parent_context")));db.update("UPDATE knowledge_answer_turns SET "+(stage.equals("plan")?"plan_attempts":"answer_attempts")+"="+(stage.equals("plan")?"plan_attempts":"answer_attempts")+"+1,grant_remaining=grant_remaining-1,grant_used=grant_used+1,lease_until=now()+interval '240 seconds',updated_at=now() WHERE id=?",id);return true;}));}
 private boolean store(UUID id,UUID token,String column,Object value,String stage,boolean complete){return Boolean.TRUE.equals(tx.execute(status->db.update("UPDATE knowledge_answer_turns SET "+column+"=?::jsonb,stage=?,status=?,lease_token=CASE WHEN ? THEN NULL ELSE lease_token END,lease_until=CASE WHEN ? THEN NULL ELSE now()+interval '240 seconds' END,revision=revision+1,updated_at=now() WHERE id=? AND status='running' AND lease_token=? AND lease_until>now()",commands.encode(value),stage,complete?"succeeded":"running",complete,complete,id,token)>0));}
 private void raw(UUID id,UUID token,String column,JsonNode value){if(value!=null&&commands.encode(value).length()<=100000)db.update("UPDATE knowledge_answer_turns SET "+column+"=?::jsonb WHERE id=? AND lease_token=? AND status='running' AND lease_until>now()",commands.encode(value),id,token);}
 public boolean runOne(){
  String queued="SELECT EXISTS(SELECT 1 FROM knowledge_answer_turns WHERE status='queued' AND "+AutomaticTopicMemory.eligibleSql();
  if(Boolean.TRUE.equals(db.queryForObject(queued+" AND "+AutomaticTopicMemory.savedOutputSql()+")",Boolean.class)))return runClaimed(true);
  boolean pending=Boolean.TRUE.equals(db.queryForObject(queued+")",Boolean.class));
  try(var permit=control==null?null:control.worker(pending)){if(control!=null&&permit==null)return false;return runClaimed(false);}
 }
 private JsonNode invoke(UUID id,UUID token,String stage,String input)throws Exception{try(var call=control==null?null:control.begin(selected->{db.update("UPDATE knowledge_answer_turns SET model=?,model_effort=?,model_settings_revision=?,provider=?,stage_runtimes=jsonb_set(stage_runtimes,ARRAY[?],?::jsonb) WHERE id=? AND status='running' AND lease_token=?",selected.model(),selected.effort(),selected.settings_revision(),selected.provider(),stage,commands.encode(selected.asMap()),id,token);})){if(!reserve(id,token,stage))throw new ApiException(409,"SOURCE_CHANGED","本次任务已失去执行租约。");return provider.invoke(stage,input);}}
 private boolean runClaimed(boolean savedOnly){var run=claim(savedOnly);if(run==null)return false;UUID id=UUID.fromString(run.get("id").toString()),token=UUID.fromString(run.get("lease_token").toString());String stage=run.get("stage").toString();try{
  var parent=object(run.get("parent_context"));String topic=Objects.toString(parent.get("memory_topic"),null);
  if(topic==null&&lifeAgent!=null&&provider.supportsAgent()){
   UUID conversationId=UUID.fromString(run.get("conversation_id").toString());
   var outcome=lifeAgent.run(conversationId,id,run.get("question").toString(),parent,
       (step,stepInput)->invoke(id,token,"agent",stepInput),
       (nextStage,msg)->tx.executeWithoutResult(s->db.update("UPDATE knowledge_answer_turns SET stage=?,message=?,lease_until=now()+interval '240 seconds',updated_at=now() WHERE id=? AND status='running' AND lease_token=?",nextStage,HistoryAnswerEvidence.prefix(msg,800),id,token)));
   if(!store(id,token,"plan",outcome.plan(),"evidence",false))return true;
   if(!store(id,token,"evidence",outcome.evidence(),"answer",false))return true;
   store(id,token,"answer",outcome.answer(),"complete",true);
   return true;
  }
  if(stage.equals("plan")&&topic!=null){var query=new LinkedHashMap<String,Object>();query.put("q",topic);query.put("types",List.of("capture","journal","source"));query.put("from",null);query.put("to",null);query.put("match","literal");query.put("version_intent","current");var plan=json.valueToTree(Map.of("queries",List.of(query),"relation_hops",0,"reason",parent.containsKey("automatic_topic")?"已授权的跨日主题原文":"用户明确请求的主题原文检索"));evidence.validatePlan(plan);if(!store(id,token,"plan",plan,"evidence",false))return true;run=commands.one("SELECT * FROM knowledge_answer_turns WHERE id=?",id);stage="evidence";}
  if(stage.equals("plan")){var input=new LinkedHashMap<String,Object>();input.put("question",run.get("question"));input.put("parent",parent);if(parent.get("page_context")!=null)input.put("page_context",parent.get("page_context"));input.put("today",LocalDate.now(ZoneId.of("Asia/Shanghai")).toString());input.put("timezone","Asia/Shanghai");input.put("supported_types",new TreeSet<>(HistoryAnswerEvidence.TYPES));input.put("limits",Map.of("queries",3,"relation_hops",2,"evidence_chars",15000));var plan=invoke(id,token,"plan",commands.encode(input));raw(id,token,"plan_output",plan);evidence.validatePlan(plan);if(!store(id,token,"plan",plan,"evidence",false))return true;run=commands.one("SELECT * FROM knowledge_answer_turns WHERE id=?",id);stage="evidence";}
  if(stage.equals("evidence")){var frozen=evidence.freeze(json.valueToTree(run.get("plan")),topic==null?run.get("question").toString():topic,parent);if(topic!=null&&((List<?>)frozen.get("items")).size()<2)throw new ApiException(422,"TOPIC_EVIDENCE_INSUFFICIENT","主题相关原文不足两份，请补充资料或调整主题后重试。");if(!store(id,token,"evidence",frozen,"answer",false))return true;run=commands.one("SELECT * FROM knowledge_answer_turns WHERE id=?",id);stage="answer";}
  if(stage.equals("answer")){var frozen=object(run.get("evidence"));var answerInput=new LinkedHashMap<String,Object>();answerInput.put("question",run.get("question"));answerInput.put("parent",parent.containsKey("automatic_topic")?Map.of("memory_topic",topic):parent);answerInput.put("evidence",json.readTree(frozen.get("context_text").toString()));
  boolean replay=parent.get("automatic_topic") instanceof Map<?,?> auto&&Boolean.TRUE.equals(auto.get("replay_saved"));
  List<Map<String,Object>> observations=topic!=null&&!replay?phaseObservations(frozen):List.of();
  if(topic!=null)answerInput.put("life_evidence",observations);
  String input=commands.encode(answerInput);if(input.length()>15000)throw new ApiException(400,"ANALYSIS_CONTEXT_LIMIT","问答资料超过本轮预算，已保留计划与证据。");
  JsonNode answer;
  if(replay)answer=json.valueToTree(run.get("answer_output"));
  else{answer=invoke(id,token,"answer",input);raw(id,token,"answer_output",answer);}
  var citedLife=topic==null?List.<Map<String,Object>>of():takeLifeCitations(answer,observations);
  var validated=evidence.validateAnswer(answer,frozen);if(topic==null)store(id,token,"answer",validated,"complete",true);else{var refs=new HashSet<String>();for(var citation:validated.path("citations")){var ref=citation.path("reference");if(Set.of("capture","journal","source").contains(ref.path("type").asText()))refs.add(ref.path("type").asText()+":"+ref.path("id").asText());}if(refs.size()<2)throw new ApiException(422,"TOPIC_EVIDENCE_INSUFFICIENT","至少需要两份独立原文支持，请补充资料或调整主题后重试。");
  if(!citedLife.isEmpty())((com.fasterxml.jackson.databind.node.ObjectNode)validated).set("life_evidence",json.valueToTree(citedLife));
  tx.executeWithoutResult(status->{var locked=db.queryForList("SELECT id FROM knowledge_answer_turns WHERE id=? AND status='running' AND lease_token=? AND lease_until>now() FOR UPDATE",id,token);if(locked.isEmpty())throw new ApiException(409,"SOURCE_CHANGED","任务租约已失效。");if(automaticTopics!=null)automaticTopics.assertScope(parent);UUID memory=topicWriter.save(topic,validated,frozen,id);((com.fasterxml.jackson.databind.node.ObjectNode)validated).put("memory_id",memory.toString());if(!store(id,token,"answer",validated,"complete",true))throw new ApiException(409,"SOURCE_CHANGED","任务租约已失效。");});}}
 }catch(Exception failure){String code=AiFailure.code(failure);if(cn.djlife.ai.AiCallGate.waiting(code)||"AUTO_MEMORY_DAILY_LIMIT".equals(code)){tx.executeWithoutResult(status->db.update("UPDATE knowledge_answer_turns SET status='queued',lease_token=NULL,lease_until=NULL,message='等待AI控制恢复，保留本轮授权' WHERE id=? AND lease_token=? AND status='running'",id,token));return true;}tx.executeWithoutResult(status->db.update("UPDATE knowledge_answer_turns SET status='failed',error_code=?,message=?,lease_token=NULL,lease_until=NULL,revision=revision+1,updated_at=now() WHERE id=? AND status='running' AND lease_token=? AND lease_until>now()",code,"TOPIC_EVIDENCE_INSUFFICIENT".equals(code)?"主题相关原文或有效引用不足，请补充资料或调整主题后重试。":AiFailure.message(code),id,token));if(failure instanceof InterruptedException)Thread.currentThread().interrupt();}return true;}
 private List<Map<String,Object>> phaseObservations(Map<String,Object> frozen){
  var dates=new TreeSet<LocalDate>();
  for(Object raw:(List<?>)frozen.get("items")){
   var item=HistoryAnswerEvidence.map(raw);Object date=item.get("date");
   if("text_span".equals(item.get("scope"))&&date!=null){
    var observed=LocalDate.parse(date.toString());
    if(!observed.isAfter(LocalDate.now(ZoneId.of("Asia/Shanghai"))))dates.add(observed);
   }
  }
  if(dates.size()<2||dates.last().toEpochDay()-dates.first().toEpochDay()>=730)return List.of();
  var candidates=new ArrayList<>(lifeEvidence.collectForTopic(dates.first(),dates.last()));
  var priority=List.of("health","computer","finance","projects","collections","games");
  candidates.sort(Comparator.comparingInt(item->item.get("id").toString().startsWith("finance-purchases:")?1:2+priority.indexOf(item.get("domain"))));
  var included=new ArrayList<Map<String,Object>>();
  for(var item:candidates){
   included.add(item);
   if(commands.encode(included).length()>3900)included.remove(included.size()-1);
  }
  return included;
 }

 private List<Map<String,Object>> takeLifeCitations(JsonNode answer,List<Map<String,Object>> observations){
  if(!(answer instanceof com.fasterxml.jackson.databind.node.ObjectNode object))return List.of();
  var ids=object.remove("life_evidence_ids"); // Older saved topic outputs contain only original citations.
  if(ids==null)return List.of();
  if(!ids.isArray()||ids.size()>8)throw HistoryAnswerEvidence.invalid();
  var byId=new LinkedHashMap<String,Map<String,Object>>();
  for(var item:observations)byId.put(item.get("id").toString(),item);
  var selected=new LinkedHashSet<Map<String,Object>>();
  for(var id:ids){
   var item=byId.get(id.asText());
   if(!id.isTextual()||item==null)throw HistoryAnswerEvidence.invalid();
   selected.add(item);
  }
  return List.copyOf(selected);
 }
}
